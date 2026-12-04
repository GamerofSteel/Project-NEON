package applications;

import Commands.SetupCommand;
import Config.Hooks;
import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Datenbanken.GuildSettings.Type;
import Datenbanken.SQ_LITE_Database;
import Linking.RoleSync;
import Logs.BotLog;
import Logs.OwnerAlert;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.selections.SelectOption;
import net.dv8tion.jda.api.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * /setup entfernen – Entfernen-Assistent, aufgebaut wie /setup start:
 *
 *  1. Auswahl       Liste mit allem, was auf diesem Server eingerichtet ist (Kanäle, Rollen, Projektname,
 *                   Website, Minecraft-Server, RCON, LuckPerms, Rang-Zuordnung) – beliebig viele ankreuzen.
 *                   Schalter: "Kanäle/Rollen auch in Discord löschen" (Standard: aus = nur die Einstellung vergessen).
 *  2. Bestätigen    zeigt genau, was zurückgesetzt und was in Discord gelöscht wird.
 *  3. Entfernen     erst "✅ Ja, endgültig entfernen" ändert etwas und zeigt eine Zusammenfassung.
 *
 * Sicherheitsregeln beim Löschen in Discord:
 *  - Kanäle/Rollen, die noch von einer anderen (nicht entfernten) Einstellung benutzt werden, bleiben bestehen.
 *  - Der Kanal, in dem /setup entfernen gerade benutzt wird, bleibt bestehen.
 *  - Rollen, die über der Bot-Rolle stehen, verwaltete Rollen (Bots/Boosts) und @everyone bleiben bestehen.
 *  - Die Owner-Rolle kann nur der Server-Eigentümer bzw. Bot-Besitzer entfernen.
 *
 * Die Auswahl liegt nur im Speicher (pro Server und Nutzer) – nach einem Neustart des Bots ist sie weg.
 */
public class RemoveWizard {

    private RemoveWizard() {}

    public static final String BUTTON_PREFIX = "rm:";
    public static final String MENU_PREFIX = "rm_menu";

    private static final String MENU = MENU_PREFIX;
    private static final String B_TOGGLE_DISCORD = BUTTON_PREFIX + "discord";
    private static final String B_ALL = BUTTON_PREFIX + "all";
    private static final String B_NONE = BUTTON_PREFIX + "none";
    private static final String B_NEXT = BUTTON_PREFIX + "next";
    private static final String B_BACK = BUTTON_PREFIX + "back";
    private static final String B_CONFIRM = BUTTON_PREFIX + "confirm";
    private static final String B_CANCEL = BUTTON_PREFIX + "cancel";

    private static final int COLOR = 0xE67E22;
    private static final int COLOR_DANGER = 0xE74C3C;
    private static final int COLOR_DONE = 0x2ECC71;

    // ------------------------------------------------------------------ Bündel (mehrere Einstellungen auf einmal)

    private enum Bundle {
        PROJECT("project", "🏷️", "Projektname", Key.PROJECT_NAME),
        WEBSITE("website", "🌐", "Website", Key.WEBSITE_URL),
        MINECRAFT("minecraft", "⛏️", "Minecraft-Server (IP, Status-Adresse, Bedrock-Port)",
                Key.MC_ADDRESS, Key.MC_STATUS_ADDRESS, Key.MC_BEDROCK_PORT),
        RCON("rcon", "🔌", "RCON-Zugang (Host, Port, Passwort)",
                Key.RCON_HOST, Key.RCON_PORT, Key.RCON_PASSWORD),
        LUCKPERMS("luckperms", "🗄️", "LuckPerms-Datenbank (Zugangsdaten)",
                Key.LP_DB_HOST, Key.LP_DB_PORT, Key.LP_DB_NAME, Key.LP_DB_USER, Key.LP_DB_PASSWORD, Key.LP_TABLE_PREFIX),
        RANKS("ranks", "🎖️", "Rang-Zuordnung (LuckPerms → Discord)"),
        PROFILE("profile", "🖼️", "Server-Profil des Bots (Name, Profilbild, Bio)");

        final String id;
        final String emoji;
        final String label;
        final Key[] keys;

        Bundle(String id, String emoji, String label, Key... keys) {
            this.id = id;
            this.emoji = emoji;
            this.label = label;
            this.keys = keys;
        }

        static Bundle byId(String id) {
            for (Bundle b : values()) if (b.id.equals(id)) return b;
            return null;
        }
    }

    // ------------------------------------------------------------------ Auswahl pro Server + Nutzer

    private static final class Selection {
        final Set<String> selected = new LinkedHashSet<>(); // "key:<KEY>" oder "bundle:<id>"
        boolean deleteInDiscord = false;
        String channelId;                                     // Kanal, in dem der Befehl benutzt wurde
        String note;
    }

    private static final Map<String, Selection> SELECTIONS = new ConcurrentHashMap<>();

    private static Selection selection(Guild guild, Member member) {
        return SELECTIONS.computeIfAbsent(guild.getId() + ":" + member.getId(), k -> new Selection());
    }

    // ------------------------------------------------------------------ Start

    public static void start(SlashCommandInteractionEvent event, Guild guild, Member member) {
        Selection s = new Selection(); // jedes /setup entfernen beginnt mit leerer Auswahl
        s.channelId = event.getChannel().getId();
        SELECTIONS.put(guild.getId() + ":" + member.getId(), s);

        Map<String, Entry> entries = entries(guild, member);
        if (entries.isEmpty()) {
            SELECTIONS.remove(guild.getId() + ":" + member.getId());
            event.reply("ℹ️ Auf diesem Server ist noch nichts eingerichtet, was man entfernen könnte. "
                    + "Einrichten mit `/setup start`.").setEphemeral(true).queue();
            return;
        }

        event.replyEmbeds(mainEmbed(guild, member, s, entries))
                .setComponents(mainRows(s, entries))
                .setEphemeral(true)
                .queue();
    }

    // ------------------------------------------------------------------ Was ist eingerichtet?

    /** Ein Eintrag der Auswahlliste. */
    private record Entry(String value, String emoji, String label, String current) {}

    /** Alles, was auf dem Server gerade eingerichtet ist (Reihenfolge = Anzeige). */
    private static Map<String, Entry> entries(Guild guild, Member member) {
        String gid = guild.getId();
        boolean fullAccess = SetupCommand.isFullAccess(member);
        Map<String, Entry> map = new LinkedHashMap<>();

        // Bündel: Projekt, Website, Minecraft, RCON, LuckPerms, Ränge
        for (Bundle b : Bundle.values()) {
            String current = bundleValue(guild, b);
            if (current != null) map.put("bundle:" + b.id, new Entry("bundle:" + b.id, b.emoji, b.label, current));
        }

        // Kanäle und Rollen
        for (Key key : Key.values()) {
            Type type = key.type();
            if (type == Type.INTERNAL || type == Type.TEXT || type == Type.SECRET) continue;
            if (key == Key.OWNER_ROLE && !fullAccess) continue;
            String current = keyValue(guild, key);
            if (current == null) continue;
            map.put("key:" + key.key(), new Entry("key:" + key.key(), emoji(type), key.label(), current));
        }

        // Discord erlaubt höchstens 25 Einträge in einer Auswahlliste
        if (map.size() > 25) {
            Map<String, Entry> limited = new LinkedHashMap<>();
            map.entrySet().stream().limit(25).forEach(e -> limited.put(e.getKey(), e.getValue()));
            return limited;
        }
        return map;
    }

    private static String emoji(Type type) {
        return switch (type) {
            case CATEGORY -> "📁";
            case TEXT_CHANNEL, ANY_CHANNEL -> "💬";
            case ROLE, ROLE_LIST -> "👥";
            default -> "⚙️";
        };
    }

    /** Aktueller Wert als kurzer Klartext oder null, wenn nicht gesetzt. */
    private static String keyValue(Guild guild, Key key) {
        String gid = guild.getId();
        switch (key.type()) {
            case TEXT_CHANNEL, ANY_CHANNEL, CATEGORY -> {
                String id = GuildSettings.get(gid, key);
                if (id == null) return null;
                GuildChannel channel = guild.getGuildChannelById(id);
                return channel == null ? "⚠️ gelöscht" : (key.type() == Type.CATEGORY ? "📁 " : "#") + channel.getName();
            }
            case ROLE -> {
                String id = GuildSettings.get(gid, key);
                if (id == null) return null;
                Role role = guild.getRoleById(id);
                return role == null ? "⚠️ gelöscht" : "@" + role.getName();
            }
            case ROLE_LIST -> {
                Set<String> ids = GuildSettings.getList(gid, key);
                if (ids.isEmpty()) return null;
                List<String> names = new ArrayList<>();
                for (String id : ids) {
                    Role role = guild.getRoleById(id);
                    names.add(role == null ? "⚠️ gelöscht" : "@" + role.getName());
                }
                return String.join(", ", names);
            }
            default -> {
                return null;
            }
        }
    }

    private static String bundleValue(Guild guild, Bundle b) {
        String gid = guild.getId();
        switch (b) {
            case RANKS -> {
                Map<String, String> mapping = RoleSync.rankMapping(gid);
                if (mapping.isEmpty()) return null;
                return mapping.size() + " Gruppe(n): " + String.join(", ", mapping.keySet());
            }
            case PROFILE -> {
                return BotProfile.isEnabled(gid) ? "an – Name: " + BotProfile.nickname(guild) : null;
            }
            case PROJECT -> {
                String name = GuildSettings.get(gid, Key.PROJECT_NAME);
                return name == null ? null : name;
            }
            case WEBSITE -> {
                return GuildSettings.get(gid, Key.WEBSITE_URL);
            }
            default -> {
                List<String> parts = new ArrayList<>();
                for (Key key : b.keys) {
                    if (GuildSettings.get(gid, key) == null) continue;
                    // Passwörter nie anzeigen
                    parts.add(key.type() == Type.SECRET ? "Passwort ✓" : GuildSettings.get(gid, key));
                }
                return parts.isEmpty() ? null : String.join(" · ", parts);
            }
        }
    }

    // ------------------------------------------------------------------ Ansicht 1: Auswahl

    private static MessageEmbed mainEmbed(Guild guild, Member member, Selection s, Map<String, Entry> entries) {
        s.selected.retainAll(entries.keySet()); // nicht mehr vorhandene Einträge aus der Auswahl werfen

        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("🗑️ Entfernen – " + GuildSettings.projectName(guild))
                .setColor(COLOR)
                .setDescription("Wähle unten aus, was zurückgesetzt werden soll – **noch wird nichts geändert**.\n"
                        + "Erst nach **🗑️ Weiter** und der Bestätigung wird etwas entfernt.")
                .setFooter("Neu einrichten: /setup start · Alles ansehen: /setup anzeigen");

        List<String> chosen = new ArrayList<>();
        for (String value : s.selected) {
            Entry e = entries.get(value);
            if (e != null) chosen.add("📝 " + e.emoji() + " **" + e.label() + "** – " + MinecraftSetup.shorten(e.current(), 80));
        }
        embed.addField("Ausgewählt (" + chosen.size() + ")",
                chosen.isEmpty() ? "⬜ noch nichts ausgewählt" : MinecraftSetup.shorten(String.join("\n", chosen), 1000), false);

        embed.addField("Kanäle/Rollen auch in Discord löschen",
                s.deleteInDiscord
                        ? "🟥 **an** – ausgewählte Kanäle und Rollen werden in Discord gelöscht"
                        : "⬜ **aus** – der Bot vergisst sie nur, in Discord bleiben sie bestehen", false);

        if (s.note != null) embed.addField("Hinweis", s.note, false);
        return embed.build();
    }

    private static List<ActionRow> mainRows(Selection s, Map<String, Entry> entries) {
        StringSelectMenu.Builder menu = StringSelectMenu.create(MENU)
                .setPlaceholder("Was soll entfernt werden?")
                .setMinValues(0)
                .setMaxValues(Math.max(1, entries.size()));
        for (Entry e : entries.values()) {
            menu.addOptions(SelectOption.of(MinecraftSetup.shorten(e.label(), 100), e.value())
                    .withDescription(MinecraftSetup.shorten(e.current(), 100))
                    .withEmoji(Emoji.fromUnicode(e.emoji()))
                    .withDefault(s.selected.contains(e.value())));
        }

        int count = s.selected.size();
        return List.of(
                ActionRow.of(menu.build()),
                ActionRow.of(
                        Button.secondary(B_ALL, "Alle auswählen"),
                        Button.secondary(B_NONE, "Auswahl leeren").withDisabled(count == 0),
                        s.deleteInDiscord
                                ? Button.danger(B_TOGGLE_DISCORD, "In Discord löschen: AN")
                                : Button.secondary(B_TOGGLE_DISCORD, "In Discord löschen: AUS")
                ),
                ActionRow.of(
                        Button.danger(B_NEXT, "🗑️ Weiter (" + count + ")").withDisabled(count == 0),
                        Button.secondary(B_CANCEL, "Abbrechen")
                )
        );
    }

    private static void showMain(ButtonInteractionEvent event, Guild guild, Member member, Selection s) {
        Map<String, Entry> entries = entries(guild, member);
        event.editMessageEmbeds(mainEmbed(guild, member, s, entries)).setComponents(mainRows(s, entries)).queue();
    }

    // ------------------------------------------------------------------ Ansicht 2: Bestätigen

    private static MessageEmbed confirmEmbed(Guild guild, Member member, Selection s) {
        Map<String, Entry> entries = entries(guild, member);
        Plan plan = plan(guild, member, s);

        List<String> reset = new ArrayList<>();
        for (String value : s.selected) {
            Entry e = entries.get(value);
            if (e != null) reset.add("• " + e.emoji() + " **" + e.label() + "**");
        }

        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("⚠️ Wirklich entfernen?")
                .setColor(COLOR_DANGER)
                .setDescription("Das kann **nicht rückgängig** gemacht werden. Du kannst alles später mit `/setup start` neu einrichten.")
                .addField("Wird zurückgesetzt", MinecraftSetup.shorten(String.join("\n", reset), 1000), false);

        if (s.deleteInDiscord) {
            List<String> del = new ArrayList<>();
            for (GuildChannel c : plan.channels) del.add("• " + (c instanceof Category ? "📁 " : "#") + c.getName());
            for (Role r : plan.roles) del.add("• @" + r.getName());
            embed.addField("Wird in Discord gelöscht",
                    del.isEmpty() ? "nichts" : MinecraftSetup.shorten(String.join("\n", del), 1000), false);
            if (!plan.kept.isEmpty()) {
                embed.addField("Bleibt in Discord bestehen",
                        MinecraftSetup.shorten(String.join("\n", plan.kept), 1000), false);
            }
        } else {
            embed.addField("In Discord", "Kanäle und Rollen bleiben bestehen – der Bot vergisst sie nur.", false);
        }
        if (plan.panels > 0) {
            embed.addField("Panels", plan.panels + " Panel-Nachricht(en) werden aus ihren Kanälen gelöscht (falls vorhanden).", false);
        }
        return embed.build();
    }

    private static List<ActionRow> confirmRows() {
        return List.of(ActionRow.of(
                Button.danger(B_CONFIRM, "✅ Ja, endgültig entfernen"),
                Button.secondary(B_BACK, "⬅️ Zurück"),
                Button.secondary(B_CANCEL, "Abbrechen")
        ));
    }

    // ------------------------------------------------------------------ Was genau passiert (für Vorschau und Ausführung)

    private static final class Plan {
        final List<Key> keys = new ArrayList<>();
        final List<Bundle> bundles = new ArrayList<>();
        final List<GuildChannel> channels = new ArrayList<>(); // in Discord löschen
        final List<Role> roles = new ArrayList<>();            // in Discord löschen
        final List<String> kept = new ArrayList<>();           // bleibt bestehen (mit Grund)
        int panels;
    }

    private static Plan plan(Guild guild, Member member, Selection s) {
        String gid = guild.getId();
        boolean fullAccess = SetupCommand.isFullAccess(member);
        Plan plan = new Plan();

        for (String value : s.selected) {
            if (value.startsWith("key:")) {
                Key key = Key.byKey(value.substring(4));
                if (key == null || (key == Key.OWNER_ROLE && !fullAccess)) continue;
                plan.keys.add(key);
                PanelManager.Panel panel = PanelManager.Panel.byChannelKey(key);
                if (panel != null) plan.panels++;
            } else if (value.startsWith("bundle:")) {
                Bundle b = Bundle.byId(value.substring(7));
                if (b != null) plan.bundles.add(b);
            }
        }
        if (!s.deleteInDiscord) return plan;

        // IDs, die nach dem Entfernen noch von anderen Einstellungen benutzt werden
        Set<String> stillUsed = new LinkedHashSet<>();
        for (Key key : Key.values()) {
            if (plan.keys.contains(key)) continue;
            switch (key.type()) {
                case TEXT_CHANNEL, ANY_CHANNEL, CATEGORY, ROLE -> {
                    String id = GuildSettings.get(gid, key);
                    if (id != null) stillUsed.add(id);
                }
                case ROLE_LIST -> stillUsed.addAll(GuildSettings.getList(gid, key));
                default -> { }
            }
        }
        if (!plan.bundles.contains(Bundle.RANKS)) stillUsed.addAll(RoleSync.rankMapping(gid).values());

        Set<String> seen = new LinkedHashSet<>();
        Role botRole = null;
        for (Key key : plan.keys) {
            switch (key.type()) {
                case TEXT_CHANNEL, ANY_CHANNEL, CATEGORY -> {
                    String id = GuildSettings.get(gid, key);
                    GuildChannel channel = id == null ? null : guild.getGuildChannelById(id);
                    if (channel == null || !seen.add(id)) continue;
                    if (stillUsed.contains(id)) {
                        plan.kept.add("• #" + channel.getName() + " – wird noch von einer anderen Einstellung benutzt");
                    } else if (id.equals(s.channelId)) {
                        plan.kept.add("• #" + channel.getName() + " – hier benutzt du gerade den Befehl");
                    } else {
                        plan.channels.add(channel);
                    }
                }
                case ROLE -> addRole(guild, GuildSettings.get(gid, key), stillUsed, seen, plan);
                case ROLE_LIST -> {
                    for (String id : GuildSettings.getList(gid, key)) addRole(guild, id, stillUsed, seen, plan);
                }
                default -> { }
            }
        }
        if (plan.bundles.contains(Bundle.RANKS)) {
            for (String id : RoleSync.rankMapping(gid).values()) addRole(guild, id, stillUsed, seen, plan);
        }
        return plan;
    }

    private static void addRole(Guild guild, String id, Set<String> stillUsed, Set<String> seen, Plan plan) {
        if (id == null || !seen.add(id)) return;
        Role role = guild.getRoleById(id);
        if (role == null) return;
        if (stillUsed.contains(id)) {
            plan.kept.add("• @" + role.getName() + " – wird noch von einer anderen Einstellung benutzt");
        } else if (role.isPublicRole() || role.isManaged()) {
            plan.kept.add("• @" + role.getName() + " – kann nicht gelöscht werden");
        } else if (!guild.getSelfMember().canInteract(role)) {
            plan.kept.add("• @" + role.getName() + " – steht über der Bot-Rolle");
        } else {
            plan.roles.add(role);
        }
    }

    // ------------------------------------------------------------------ Ereignisse

    public static void onSelect(StringSelectInteractionEvent event) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null) return;
        if (!SetupCommand.canUse(member)) {
            event.reply("❌ Du darfst den Bot nicht einrichten.").setEphemeral(true).queue();
            return;
        }

        Selection s = selection(guild, member);
        s.note = null;
        s.selected.clear();
        s.selected.addAll(event.getValues());

        Map<String, Entry> entries = entries(guild, member);
        event.editMessageEmbeds(mainEmbed(guild, member, s, entries)).setComponents(mainRows(s, entries)).queue();
    }

    public static void onButton(ButtonInteractionEvent event) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null) return;
        if (!SetupCommand.canUse(member)) {
            event.reply("❌ Du darfst den Bot nicht einrichten.").setEphemeral(true).queue();
            return;
        }

        String id = guild.getId() + ":" + member.getId();
        Selection s = selection(guild, member);
        if (s.channelId == null) s.channelId = event.getChannel().getId();
        s.note = null;

        switch (event.getComponentId()) {
            case B_ALL -> {
                s.selected.clear();
                s.selected.addAll(entries(guild, member).keySet());
                showMain(event, guild, member, s);
            }
            case B_NONE -> {
                s.selected.clear();
                showMain(event, guild, member, s);
            }
            case B_TOGGLE_DISCORD -> {
                s.deleteInDiscord = !s.deleteInDiscord;
                showMain(event, guild, member, s);
            }
            case B_BACK -> showMain(event, guild, member, s);
            case B_NEXT -> {
                if (s.selected.isEmpty()) {
                    s.note = "ℹ️ Wähle zuerst oben aus, was entfernt werden soll.";
                    showMain(event, guild, member, s);
                    return;
                }
                event.editMessageEmbeds(confirmEmbed(guild, member, s)).setComponents(confirmRows()).queue();
            }
            case B_CONFIRM -> {
                if (s.selected.isEmpty()) {
                    showMain(event, guild, member, s);
                    return;
                }
                SELECTIONS.remove(id);
                execute(event, guild, member, s);
            }
            case B_CANCEL -> {
                SELECTIONS.remove(id);
                event.editMessage("❌ Abgebrochen – es wurde nichts entfernt. Neu starten mit `/setup entfernen`.")
                        .setEmbeds().setComponents().queue();
            }
            default -> { }
        }
    }

    // ------------------------------------------------------------------ Ausführen

    private static void execute(ButtonInteractionEvent event, Guild guild, Member member, Selection s) {
        Plan plan = plan(guild, member, s); // vor dem Zurücksetzen berechnen (braucht die gespeicherten IDs)
        event.deferEdit().queue();

        CompletableFuture.runAsync(() -> {
            String gid = guild.getId();
            List<String> done = new ArrayList<>();
            List<String> problems = new ArrayList<>();
            boolean statusChanged = false;

            // 1. Kanäle und Rollen (Einstellungen)
            for (Key key : plan.keys) {
                try {
                    PanelManager.Panel panel = PanelManager.Panel.byChannelKey(key);
                    if (panel != null) PanelManager.remove(guild, panel); // Panel-Nachricht löschen
                    if (key == Key.STATUS_CHANNEL) statusChanged = true;
                    GuildSettings.remove(gid, key);
                    done.add("✅ " + key.label() + (panel != null ? " (Panel gelöscht)" : ""));
                } catch (Exception e) {
                    problems.add("⚠️ " + key.label() + ": " + e.getMessage());
                }
            }

            // 2. Bündel
            for (Bundle b : plan.bundles) {
                try {
                    switch (b) {
                        case RANKS -> RoleSync.clearRanks(gid);
                        case PROFILE -> {
                            BotProfile.setCustomName(gid, null);
                            for (String line : BotProfile.setEnabled(guild, false)) {
                                if (line.startsWith("⚠️")) problems.add(line);
                            }
                        }
                        case PROJECT -> {
                            GuildSettings.remove(gid, Key.PROJECT_NAME);
                            // Datenbank-Datei und Projekt-Kategorie wieder nach dem Discord-Servernamen benennen
                            SQ_LITE_Database.renameForProject(gid, guild.getName());
                            Category category = GuildSettings.getCategory(guild, Key.PROJECT_CATEGORY);
                            if (category != null) {
                                category.getManager().setName(ServerSetup.projectCategoryName(guild)).complete();
                            }
                        }
                        default -> {
                            for (Key key : b.keys) GuildSettings.remove(gid, key);
                            if (b == Bundle.MINECRAFT) statusChanged = true;
                        }
                    }
                    done.add("✅ " + b.label);
                } catch (Exception e) {
                    problems.add("⚠️ " + b.label + ": " + e.getMessage());
                }
            }

            // 3. In Discord löschen
            int deletedChannels = 0;
            int deletedRoles = 0;
            for (GuildChannel channel : plan.channels) {
                try {
                    channel.delete().reason("/setup entfernen von " + member.getUser().getName()).complete();
                    deletedChannels++;
                } catch (Exception e) {
                    problems.add("⚠️ #" + channel.getName() + " konnte nicht gelöscht werden: " + e.getMessage());
                }
            }
            for (Role role : plan.roles) {
                try {
                    role.delete().reason("/setup entfernen von " + member.getUser().getName()).complete();
                    deletedRoles++;
                } catch (Exception e) {
                    problems.add("⚠️ @" + role.getName() + " konnte nicht gelöscht werden: " + e.getMessage());
                }
            }

            if (statusChanged) {
                try {
                    Hooks.statusAddressChanged.accept(guild);
                } catch (Exception ignored) { }
            }

            // Zusammenfassung
            EmbedBuilder embed = new EmbedBuilder()
                    .setTitle(problems.isEmpty() ? "✅ Entfernt" : "🟨 Entfernt – mit Problemen")
                    .setColor(problems.isEmpty() ? COLOR_DONE : COLOR)
                    .addField("Zurückgesetzt", done.isEmpty() ? "nichts" : MinecraftSetup.shorten(String.join("\n", done), 1000), false)
                    .setFooter("Neu einrichten: /setup start");
            if (s.deleteInDiscord) {
                embed.addField("In Discord gelöscht", deletedChannels + " Kanal/Kanäle · " + deletedRoles + " Rolle(n)", false);
                if (!plan.kept.isEmpty()) {
                    embed.addField("Bestehen geblieben", MinecraftSetup.shorten(String.join("\n", plan.kept), 1000), false);
                }
            }
            if (!problems.isEmpty()) {
                embed.addField("Probleme", MinecraftSetup.shorten(String.join("\n", problems), 1000), false);
            }

            event.getHook().editOriginalEmbeds(embed.build()).setComponents().queue(null,
                    error -> System.err.println("[Setup] Zusammenfassung konnte nicht angezeigt werden: " + error.getMessage()));

            BotLog.log(guild, "🗑️ Einstellungen entfernt",
                    member.getAsMention() + " hat mit /setup entfernen zurückgesetzt:\n"
                            + MinecraftSetup.shorten(String.join("\n", done), 3000)
                            + (s.deleteInDiscord
                            ? "\nIn Discord gelöscht: " + deletedChannels + " Kanal/Kanäle, " + deletedRoles + " Rolle(n)"
                            : ""),
                    BotLog.GRAY);
            if (!problems.isEmpty()) {
                OwnerAlert.info("Probleme bei /setup entfernen auf " + guild.getName() + ":\n" + String.join("\n", problems));
            }
        }).exceptionally(e -> {
            OwnerAlert.exception("Fehler bei /setup entfernen", e, guild);
            event.getHook().editOriginal("❌ Fehler beim Entfernen: " + e.getMessage()).setEmbeds().setComponents().queue();
            return null;
        });
    }
}