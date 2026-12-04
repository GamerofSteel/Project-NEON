package applications;

import Commands.SetupCommand;
import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Datenbanken.GuildSettings.Type;
import Datenbanken.LuckPermsDatabase;
import Datenbanken.PanelConfig;
import Linking.RoleSync;
import Logs.BotLog;
import Rcon_Zugriff.RconClient;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.entities.channel.attribute.IPermissionContainer;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import net.dv8tion.jda.api.requests.GatewayIntent;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * /setup check (auch "🩺 Prüfen" im Assistenten): sucht die typischen Gründe, warum etwas nicht funktioniert,
 * und behebt per Button, was der Bot selbst beheben kann.
 *
 * Geprüft wird:
 *  - Rechte des Bots auf dem Server und in den eingestellten Kanälen        (🔧 Rechte im Kanal setzen)
 *  - gelöschte Kanäle/Rollen, die noch eingestellt sind                      (🔧 neu anlegen bzw. Einstellung entfernen)
 *  - Rollen, die der Bot vergeben soll, aber über seiner Rolle stehen       (⚠️ muss man selbst verschieben)
 *  - fehlende Panel-Nachrichten                                               (🔧 Panel neu senden)
 *  - Status-Adresse ohne Status-Kanal                                         (🔧 Status-Kanal anlegen)
 *  - RCON und LuckPerms erreichbar?                                           (⚠️ Hinweis)
 *  - Server Members Intent für Willkommen/Auto-Rolle/Mod-Log                 (⚠️ Hinweis)
 */
public class SetupCheck {

    private SetupCheck() {}

    public static final String BUTTON_PREFIX = "chk:";
    private static final String B_FIX = BUTTON_PREFIX + "fix";
    private static final String B_RECHECK = BUTTON_PREFIX + "recheck";

    /** Ein gefundenes Problem. fix == null: muss man selbst beheben. */
    private record Problem(String text, Runnable fix) {
        boolean fixable() { return fix != null; }
    }

    // Was der Bot neu anlegen kann, wenn der eingestellte Kanal/die Rolle gelöscht wurde
    private static final Map<Key, ServerSetup.Item> RECREATE = new LinkedHashMap<>();
    static {
        RECREATE.put(Key.LOG_CHANNEL, ServerSetup.Item.LOG);
        RECREATE.put(Key.MOD_LOG_CHANNEL, ServerSetup.Item.MOD_LOG);
        RECREATE.put(Key.WELCOME_CHANNEL, ServerSetup.Item.WELCOME);
        RECREATE.put(Key.ANNOUNCE_CHANNEL, ServerSetup.Item.ANNOUNCE);
        RECREATE.put(Key.MC_CHAT_CHANNEL, ServerSetup.Item.MC_CHAT);
        RECREATE.put(Key.STATUS_CHANNEL, ServerSetup.Item.STATUS);
        RECREATE.put(Key.TICKET_PANEL_CHANNEL, ServerSetup.Item.TICKETS);
        RECREATE.put(Key.APPLICATION_PANEL_CHANNEL, ServerSetup.Item.APPLICATIONS);
        RECREATE.put(Key.APPLICATION_CHANNEL, ServerSetup.Item.APPLICATIONS);
        RECREATE.put(Key.ROLE_PANEL_CHANNEL, ServerSetup.Item.ROLE_PANEL);
        RECREATE.put(Key.LINKED_ROLE, ServerSetup.Item.LINKED_ROLE);
    }

    private static final EnumSet<Permission> GUILD_PERMS = EnumSet.of(
            Permission.VIEW_CHANNEL, Permission.MANAGE_CHANNEL, Permission.MANAGE_ROLES,
            Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS, Permission.MESSAGE_ATTACH_FILES,
            Permission.MESSAGE_HISTORY, Permission.MESSAGE_ADD_REACTION, Permission.MESSAGE_MANAGE);

    private static final EnumSet<Permission> CHANNEL_PERMS = EnumSet.of(
            Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS,
            Permission.MESSAGE_HISTORY, Permission.MESSAGE_ATTACH_FILES, Permission.MESSAGE_ADD_REACTION);

    // ------------------------------------------------------------------ Anzeigen

    /** Prüft und antwortet mit einer neuen (nur für dich sichtbaren) Nachricht. */
    public static void reply(IReplyCallback event, Guild guild) {
        event.deferReply(true).queue();
        CompletableFuture.runAsync(() -> {
            List<Problem> problems = check(guild);
            event.getHook().editOriginalEmbeds(embed(guild, problems, null))
                    .setComponents(rows(problems)).queue();
        });
    }

    public static void onButton(ButtonInteractionEvent event) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null) return;
        if (!SetupCommand.canUse(member)) {
            event.reply("❌ Du darfst den Bot nicht einrichten.").setEphemeral(true).queue();
            return;
        }

        boolean fix = event.getComponentId().equals(B_FIX);
        event.deferEdit().queue();
        CompletableFuture.runAsync(() -> {
            String note = null;
            if (fix) {
                int fixed = 0;
                List<String> failed = new ArrayList<>();
                List<Problem> before = check(guild);
                for (Problem p : before) {
                    if (!p.fixable()) continue;
                    try {
                        p.fix().run();
                        fixed++;
                    } catch (Exception e) {
                        failed.add(e.getMessage());
                    }
                }
                // Gelöschtes neu anlegen (gesammelt, damit nichts doppelt entsteht)
                fixed += recreateMissing(guild, failed);

                note = "🔧 " + fixed + " Problem(e) behoben." + (failed.isEmpty() ? ""
                        : "\n⚠️ Nicht geklappt: " + String.join(" · ", failed));
                BotLog.log(guild, "🩺 Einrichtung geprüft", member.getAsMention()
                        + " hat mit /setup check automatisch " + fixed + " Problem(e) behoben.", BotLog.GRAY);
            }
            List<Problem> problems = check(guild);
            event.getHook().editOriginalEmbeds(embed(guild, problems, note)).setComponents(rows(problems)).queue();
        });
    }

    private static MessageEmbed embed(Guild guild, List<Problem> problems, String note) {
        EmbedBuilder embed = new EmbedBuilder().setTitle("🩺 Prüfung – " + GuildSettings.projectName(guild));
        if (problems.isEmpty()) {
            embed.setColor(0x2ECC71).setDescription("✅ Alles in Ordnung – ich habe keine Probleme gefunden.");
        } else {
            long fixable = problems.stream().filter(Problem::fixable).count();
            List<String> lines = new ArrayList<>();
            for (Problem p : problems) lines.add((p.fixable() ? "🔧 " : "⚠️ ") + p.text());
            embed.setColor(fixable > 0 ? 0xE67E22 : 0xE74C3C)
                    .setDescription(MinecraftSetup.shorten(String.join("\n", lines), 3900))
                    .setFooter("🔧 kann ich selbst beheben · ⚠️ musst du selbst ändern");
        }
        if (note != null) embed.addField("Ergebnis", MinecraftSetup.shorten(note, 1000), false);
        return embed.build();
    }

    private static List<ActionRow> rows(List<Problem> problems) {
        long fixable = problems.stream().filter(Problem::fixable).count();
        List<Button> buttons = new ArrayList<>();
        if (fixable > 0) buttons.add(Button.primary(B_FIX, "🔧 Automatisch beheben (" + fixable + ")"));
        buttons.add(Button.secondary(B_RECHECK, "🔄 Neu prüfen"));
        return List.of(ActionRow.of(buttons));
    }

    // ------------------------------------------------------------------ Prüfen

    private static List<Problem> check(Guild guild) {
        List<Problem> problems = new ArrayList<>();
        String gid = guild.getId();
        Member self = guild.getSelfMember();

        // 1. Rechte auf dem Server
        EnumSet<Permission> missingGuild = EnumSet.noneOf(Permission.class);
        for (Permission perm : GUILD_PERMS) if (!self.hasPermission(perm)) missingGuild.add(perm);
        if (!missingGuild.isEmpty()) {
            problems.add(new Problem("Meiner Rolle fehlen Rechte: **" + names(missingGuild)
                    + "** – Servereinstellungen → Rollen → " + botRoleName(guild), null));
        }

        // 2. Eingestellte Kanäle/Rollen: gelöscht? Rechte im Kanal?
        for (Key key : Key.values()) {
            Type type = key.type();
            switch (type) {
                case TEXT_CHANNEL, ANY_CHANNEL, CATEGORY -> {
                    String id = GuildSettings.get(gid, key);
                    if (id == null) continue;
                    GuildChannel channel = guild.getGuildChannelById(id);
                    if (channel == null) {
                        ServerSetup.Item item = RECREATE.get(key);
                        problems.add(new Problem("**" + key.label() + "** wurde gelöscht"
                                + (item != null ? " → wird neu angelegt" : " → Einstellung wird entfernt"),
                                () -> removeDeleted(gid, key)));
                        continue;
                    }
                    EnumSet<Permission> needed = switch (type) {
                        case CATEGORY -> EnumSet.of(Permission.VIEW_CHANNEL, Permission.MANAGE_CHANNEL);
                        case ANY_CHANNEL -> channel instanceof GuildMessageChannel
                                ? CHANNEL_PERMS : EnumSet.of(Permission.VIEW_CHANNEL, Permission.MANAGE_CHANNEL);
                        default -> CHANNEL_PERMS;
                    };
                    if (key == Key.STATUS_CHANNEL) needed = EnumSet.of(Permission.VIEW_CHANNEL, Permission.MANAGE_CHANNEL);
                    EnumSet<Permission> missing = EnumSet.noneOf(Permission.class);
                    for (Permission perm : needed) if (!self.hasPermission(channel, perm)) missing.add(perm);
                    if (!missing.isEmpty() && channel instanceof IPermissionContainer container) {
                        EnumSet<Permission> grant = missing;
                        problems.add(new Problem("In " + channel.getAsMention() + " (" + key.label() + ") fehlen mir: "
                                + names(missing), () -> container.upsertPermissionOverride(self).grant(grant).complete()));
                    }
                }
                case ROLE -> {
                    String id = GuildSettings.get(gid, key);
                    if (id != null && guild.getRoleById(id) == null) {
                        ServerSetup.Item item = RECREATE.get(key);
                        problems.add(new Problem("**" + key.label() + "** wurde gelöscht"
                                + (item != null ? " → wird neu angelegt" : " → Einstellung wird entfernt"),
                                () -> removeDeleted(gid, key)));
                    }
                }
                case ROLE_LIST -> {
                    for (String id : GuildSettings.getList(gid, key)) {
                        if (guild.getRoleById(id) == null) {
                            problems.add(new Problem("Eine Rolle aus **" + key.label() + "** wurde gelöscht → wird aus der Liste entfernt",
                                    () -> GuildSettings.removeFromList(gid, key, id)));
                        }
                    }
                }
                default -> { }
            }
        }

        // 3. Rollen, die ich vergeben soll, müssen unter meiner Rolle stehen
        Set<Role> handed = new LinkedHashSet<>();
        for (String roleId : RoleSync.rankMapping(gid).values()) addRole(guild, handed, roleId);
        addRole(guild, handed, GuildSettings.get(gid, Key.LINKED_ROLE));
        for (String id : GuildSettings.getList(gid, Key.AUTO_ROLES)) addRole(guild, handed, id);
        for (String id : GuildSettings.getList(gid, Key.ACCEPTED_ROLES)) addRole(guild, handed, id);
        for (PanelConfig.RoleEntry entry : PanelConfig.roleEntries(gid)) addRole(guild, handed, entry.roleId());
        List<String> tooHigh = new ArrayList<>();
        for (Role role : handed) if (!self.canInteract(role)) tooHigh.add(role.getAsMention());
        if (!tooHigh.isEmpty()) {
            problems.add(new Problem("Diese Rollen stehen **über** meiner Rolle, ich kann sie nicht vergeben: "
                    + String.join(", ", tooHigh) + " → Servereinstellungen → Rollen → " + botRoleName(guild)
                    + " darüber ziehen", null));
        }

        // 4. Panels: Kanal eingestellt, aber Nachricht fehlt?
        for (PanelManager.Panel panel : PanelManager.Panel.values()) {
            Key channelKey = channelKey(panel);
            Key messageKey = messageKey(panel);
            GuildMessageChannel channel = GuildSettings.getMessageChannel(guild, channelKey);
            if (channel == null) continue;
            String messageId = GuildSettings.get(gid, messageKey);
            boolean exists = false;
            if (messageId != null) {
                try {
                    channel.retrieveMessageById(messageId).complete();
                    exists = true;
                } catch (Exception ignored) { }
            }
            if (!exists) {
                problems.add(new Problem("Das **" + panel.label() + "** fehlt in " + channel.getAsMention() + " → wird neu gesendet",
                        () -> {
                            GuildSettings.remove(gid, messageKey);
                            PanelManager.ensure(guild, panel);
                        }));
            }
        }
        if (GuildSettings.getMessageChannel(guild, Key.ROLE_PANEL_CHANNEL) != null
                && PanelConfig.roleEntries(gid).stream().noneMatch(e -> guild.getRoleById(e.roleId()) != null)) {
            problems.add(new Problem("Im **Rollen-Panel** sind keine Rollen – `/setup panel rolle-add`", null));
        }

        // 5. Minecraft
        boolean hasAddress = GuildSettings.get(gid, Key.MC_STATUS_ADDRESS) != null;
        boolean hasStatusChannel = GuildSettings.get(gid, Key.STATUS_CHANNEL) != null;
        if (hasAddress && !hasStatusChannel) {
            problems.add(new Problem("Minecraft-Server ist eingetragen, aber es gibt keinen **Status-Kanal** → wird angelegt",
                    () -> { /* wird in recreateMissing angelegt */ }));
        }
        if (!hasAddress && hasStatusChannel) {
            problems.add(new Problem("Status-Kanal ohne Minecraft-Server – Server-IP in `/setup start` → ⛏️ Minecraft eintragen", null));
        }
        if (GuildSettings.get(gid, Key.RCON_PASSWORD) != null) {
            try {
                RconClient.execute(gid, "list");
            } catch (Exception e) {
                problems.add(new Problem("**RCON** nicht erreichbar: " + e.getMessage()
                        + " (server.properties: `enable-rcon=true`, Port beim Hoster freigeben)", null));
            }
        } else if (!Connect.McServerStore.list(gid).isEmpty()) {
            // Plugin gekoppelt: braucht kein RCON. Nur melden, wenn gerade keiner verbunden ist.
            if (!Connect.ConnectHub.hasServers(gid)) {
                problems.add(new Problem("Plugin **NEON-Connect** ist gekoppelt, aber gerade kein Server verbunden "
                        + "– `/neon status` auf dem Minecraft-Server zeigt den Grund", null));
            }
        } else if (GuildSettings.get(gid, Key.MC_CHAT_CHANNEL) != null || hasAddress) {
            problems.add(new Problem("Weder Plugin noch RCON – für Chat, `/restart` und `/link` das Plugin **NEON-Connect** koppeln "
                    + "(`/setup start` → ⛏️ Minecraft → 🔌 Server verbinden)", null));
        }
        if (LuckPermsDatabase.isConfigured(gid)) {
            try {
                LuckPermsDatabase.test(gid);
            } catch (Exception e) {
                problems.add(new Problem("**LuckPerms-Datenbank** nicht erreichbar: " + e.getMessage(), null));
            }
        }

        // 6. Server Members Intent (für Willkommen, Auto-Rolle, Beitritte im Mod-Log)
        boolean needsMembers = GuildSettings.get(gid, Key.WELCOME_CHANNEL) != null
                || !GuildSettings.getList(gid, Key.AUTO_ROLES).isEmpty()
                || GuildSettings.get(gid, Key.MOD_LOG_CHANNEL) != null;
        if (needsMembers && !guild.getJDA().getGatewayIntents().contains(GatewayIntent.GUILD_MEMBERS)) {
            problems.add(new Problem("Der **Server Members Intent** ist aus – Willkommen und Auto-Rolle funktionieren nicht "
                    + "(Developer Portal → Bot → Privileged Gateway Intents)", null));
        }

        // 7. Server-Profil des Bots: Nickname ändern erlaubt?
        if (BotProfile.isEnabled(gid) && !self.hasPermission(Permission.NICKNAME_CHANGE)) {
            problems.add(new Problem("Server-Profil ist an, aber mir fehlt das Recht **Nickname ändern** "
                    + "– Servereinstellungen → Rollen → " + botRoleName(guild), null));
        }

        // 8. Team-Rolle für Tickets/Bewerbungen
        boolean teamFeatures = GuildSettings.get(gid, Key.TICKET_PANEL_CHANNEL) != null
                || GuildSettings.get(gid, Key.APPLICATION_CHANNEL) != null;
        if (teamFeatures && GuildSettings.getRoles(guild, Key.TEAM_ROLES).isEmpty()) {
            problems.add(new Problem("Keine **Team-Rolle** – Tickets sieht dann nur, wer „Kanäle verwalten“ hat "
                    + "(`/setup start` → ⚙️ Grundlagen)", null));
        }
        return problems;
    }

    // Legt alles neu an, was gelöscht wurde (nachdem die Einstellungen entfernt sind)
    private static int recreateMissing(Guild guild, List<String> failed) {
        String gid = guild.getId();
        List<ServerSetup.Item> items = new ArrayList<>();
        for (Map.Entry<Key, ServerSetup.Item> e : RECREATE.entrySet()) {
            ServerSetup.Item item = e.getValue();
            if (GuildSettings.get(gid, e.getKey()) == null && wasConfiguredBefore(guild, e.getKey())
                    && !items.contains(item) && !ServerSetup.isDone(guild, item)) {
                items.add(item);
            }
        }
        // Status-Adresse ohne Status-Kanal
        if (GuildSettings.get(gid, Key.MC_STATUS_ADDRESS) != null && GuildSettings.get(gid, Key.STATUS_CHANNEL) == null
                && !items.contains(ServerSetup.Item.STATUS)) {
            items.add(ServerSetup.Item.STATUS);
        }
        if (items.isEmpty()) return 0;
        int ok = 0;
        for (String line : ServerSetup.create(guild, items)) {
            if (line.startsWith("✅")) ok++;
            else failed.add(line);
        }
        return ok;
    }

    // Merkt sich, welche Einstellungen vor dem Beheben gesetzt waren (nur gelöschte sollen neu angelegt werden)
    private static final Map<String, Set<Key>> REMOVED = new java.util.concurrent.ConcurrentHashMap<>();

    private static void removeDeleted(String gid, Key key) {
        REMOVED.computeIfAbsent(gid, k -> java.util.concurrent.ConcurrentHashMap.newKeySet()).add(key);
        GuildSettings.remove(gid, key);
    }

    private static boolean wasConfiguredBefore(Guild guild, Key key) {
        Set<Key> removed = REMOVED.get(guild.getId());
        return removed != null && removed.remove(key);
    }

    // ------------------------------------------------------------------ Hilfsmethoden

    private static void addRole(Guild guild, Set<Role> roles, String id) {
        if (id == null) return;
        Role role = guild.getRoleById(id);
        if (role != null) roles.add(role);
    }

    private static String botRoleName(Guild guild) {
        Role role = guild.getSelfMember().getRoles().stream().findFirst().orElse(null);
        return role == null ? "meine Rolle" : "**" + role.getName() + "**";
    }

    private static String names(Set<Permission> perms) {
        List<String> names = new ArrayList<>();
        for (Permission p : perms) names.add(p.getName());
        return String.join(", ", names);
    }

    private static Key channelKey(PanelManager.Panel panel) {
        return switch (panel) {
            case TICKET -> Key.TICKET_PANEL_CHANNEL;
            case APPLICATION -> Key.APPLICATION_PANEL_CHANNEL;
            case ROLES -> Key.ROLE_PANEL_CHANNEL;
        };
    }

    private static Key messageKey(PanelManager.Panel panel) {
        return switch (panel) {
            case TICKET -> Key.TICKET_PANEL_MESSAGE;
            case APPLICATION -> Key.APPLICATION_PANEL_MESSAGE;
            case ROLES -> Key.ROLE_PANEL_MESSAGE;
        };
    }
}