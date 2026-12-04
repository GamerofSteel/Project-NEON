package applications;

import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.attribute.ICategorizableChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import net.dv8tion.jda.api.requests.restaction.ChannelAction;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/**
 * Grundaufbau des Discord-Servers: legt Rollen, Kanäle und Panels automatisch an.
 * Ausgewählt wird im Einrichtungs-Assistenten (/setup start, SetupWizard) – angelegt wird erst bei "Fertig".
 * Bereits Eingerichtetes wird erkannt und nicht doppelt angelegt.
 */
public class ServerSetup {

    private ServerSetup() {}

    /** Alles, was angelegt werden kann. Reihenfolge = Reihenfolge beim Anlegen (Rollen zuerst). */
    public enum Item {
        TEAM_ROLE("team_role", "👥", "Team-Rolle", "Rolle „Team“: sieht Tickets und Logs, darf /announce"),
        RESTART_ROLE("restart_role", "🔄", "Neustart-Rolle", "Rolle „Server-Neustart“: darf /restart"),
        LINKED_ROLE("linked_role", "🔗", "Linked-Rolle", "Rolle „Verknüpft“ für Spieler mit /link"),
        OWNER_ROLE("owner_role", "👑", "Owner-Rolle", "Rolle „Bot-Owner“: darf /setup benutzen"),
        AUTO_ROLE("auto_role", "🙋", "Auto-Rolle", "Rolle „Mitglied“: bekommt jedes neue Mitglied automatisch"),
        LOG("log", "📜", "Log-Kanal", "#bot-logs, nur für das Team sichtbar"),
        MOD_LOG("mod_log", "🛡️", "Moderations-Log", "#mod-log (nur Team): gelöschte Nachrichten, Beitritte, Bans"),
        TICKETS("tickets", "🎫", "Ticket-System", "Kategorie „Tickets“ mit #tickets und Ticket-Panel"),
        APPLICATIONS("applications", "📝", "Bewerbungen", "#bewerben mit Panel + #bewerbungen (nur Team)"),
        ROLE_PANEL("roles", "🎭", "Rollen-Panel", "#rollen mit Reaktionsrollen"),
        ANNOUNCE("announce", "📢", "Ankündigungen", "#ankündigungen für /announce"),
        WELCOME("welcome", "👋", "Willkommen", "#willkommen: Bot begrüßt neue Mitglieder"),
        MC_CHAT("mc_chat", "💬", "Minecraft-Chat", "#minecraft-chat (Discord ↔ Minecraft)"),
        STATUS("status", "🟢", "Server-Status", "Sprachkanal ganz oben mit Online/Offline-Anzeige");

        final String id;
        final String emoji;
        final String label;
        final String description;

        Item(String id, String emoji, String label, String description) {
            this.id = id;
            this.emoji = emoji;
            this.label = label;
            this.description = description;
        }

        public static Item byId(String id) {
            for (Item item : values()) {
                if (item.id.equals(id)) return item;
            }
            return null;
        }
    }

    /** Wie viele Punkte gibt es insgesamt bzw. sind schon eingerichtet? (für den Assistenten) */
    public static int[] progress(Guild guild, boolean fullAccess) {
        int total = 0, done = 0;
        for (Item item : Item.values()) {
            if (item == Item.OWNER_ROLE && !fullAccess) continue;
            total++;
            if (isDone(guild, item)) done++;
        }
        return new int[]{done, total};
    }

    // Alles, was noch nicht eingerichtet ist (Owner-Rolle nur bei vollem Zugriff)
    public static List<Item> openItems(Guild guild, boolean fullAccess) {
        List<Item> open = new ArrayList<>();
        for (Item item : Item.values()) {
            if (item == Item.OWNER_ROLE && !fullAccess) continue;
            if (!isDone(guild, item)) open.add(item);
        }
        return open;
    }

    // ------------------------------------------------------------------ Anlegen

    // Kategorien werden nur bei Bedarf und höchstens einmal angelegt
    private static class Context {
        Category publicCategory;
        Category teamCategory;
    }

    /** Legt die ausgewählten Punkte an und gibt pro Punkt eine Ergebniszeile zurück (✅ / ❌). */
    public static List<String> create(Guild guild, List<Item> items) {
        List<String> results = new ArrayList<>();
        Context ctx = new Context();

        for (Item item : items) {
            try {
                results.add("✅ " + item.emoji + " **" + item.label + "**: " + createItem(guild, item, ctx));
            } catch (Exception e) {
                System.err.println("[Setup] " + item.label + " konnte nicht angelegt werden: " + e.getMessage());
                results.add("❌ " + item.emoji + " **" + item.label + "**: " + e.getMessage());
            }
        }
        return results;
    }

    private static String createItem(Guild guild, Item item, Context ctx) {
        String gid = guild.getId();

        switch (item) {
            case TEAM_ROLE -> {
                Role role = createRole(guild, "Team");
                GuildSettings.addToList(gid, Key.TEAM_ROLES, role.getId());
                return role.getAsMention();
            }
            case RESTART_ROLE -> {
                Role role = createRole(guild, "Server-Neustart");
                GuildSettings.addToList(gid, Key.RESTART_ROLES, role.getId());
                return role.getAsMention();
            }
            case LINKED_ROLE -> {
                Role role = createRole(guild, "Verknüpft");
                GuildSettings.set(gid, Key.LINKED_ROLE, role.getId());
                return role.getAsMention();
            }
            case OWNER_ROLE -> {
                Role role = createRole(guild, "Bot-Owner");
                GuildSettings.set(gid, Key.OWNER_ROLE, role.getId());
                return role.getAsMention() + " (unter Integrationen → /setup freigeben, damit sie den Befehl sieht)";
            }
            case AUTO_ROLE -> {
                Role role = createRole(guild, "Mitglied");
                GuildSettings.addToList(gid, Key.AUTO_ROLES, role.getId());
                return role.getAsMention() + " (bekommen nur NEUE Mitglieder)";
            }
            case MOD_LOG -> {
                TextChannel channel = teamOnlyChannel(guild, "🛡️│mod-log", teamCategory(guild, ctx));
                GuildSettings.set(gid, Key.MOD_LOG_CHANNEL, channel.getId());
                return channel.getAsMention();
            }
            case WELCOME -> {
                TextChannel channel = readOnlyChannel(guild, "👋│willkommen", publicCategory(guild, ctx));
                GuildSettings.set(gid, Key.WELCOME_CHANNEL, channel.getId());
                return channel.getAsMention() + " (Text: `/setup start` → 👋 Willkommen → ✏️ Texte)";
            }
            case LOG -> {
                TextChannel channel = teamOnlyChannel(guild, "📜│bot-logs", teamCategory(guild, ctx));
                GuildSettings.set(gid, Key.LOG_CHANNEL, channel.getId());
                return channel.getAsMention();
            }
            case TICKETS -> {
                // Vorhandene Ticket-Kategorie (z. B. im Assistenten zugeordnet) wiederverwenden, sonst neu anlegen
                Category category = GuildSettings.getCategory(guild, Key.TICKET_CATEGORY);
                if (category == null) {
                    category = guild.createCategory("🎫 Tickets")
                            // Tickets sind nur für Ersteller und Team sichtbar (setzt das Ticket-System selbst)
                            .addPermissionOverride(guild.getPublicRole(), none(), EnumSet.of(Permission.VIEW_CHANNEL))
                            .addPermissionOverride(guild.getSelfMember(), botPerms(), none())
                            .reason("/setup start").complete();
                }
                TextChannel panelChannel = readOnlyChannel(guild, "🎫│tickets", category);
                GuildSettings.set(gid, Key.TICKET_CATEGORY, category.getId());
                GuildSettings.set(gid, Key.TICKET_PANEL_CHANNEL, panelChannel.getId());
                PanelManager.replace(guild, PanelManager.Panel.TICKET, null);
                return panelChannel.getAsMention() + " in 📁 " + category.getName();
            }
            case APPLICATIONS -> {
                List<String> created = new ArrayList<>();
                if (GuildSettings.getMessageChannel(guild, Key.APPLICATION_PANEL_CHANNEL) == null) {
                    TextChannel panelChannel = readOnlyChannel(guild, "📝│bewerben", publicCategory(guild, ctx));
                    GuildSettings.set(gid, Key.APPLICATION_PANEL_CHANNEL, panelChannel.getId());
                    PanelManager.replace(guild, PanelManager.Panel.APPLICATION, null);
                    created.add(panelChannel.getAsMention() + " (Panel)");
                }
                if (GuildSettings.getMessageChannel(guild, Key.APPLICATION_CHANNEL) == null) {
                    TextChannel inbox = teamOnlyChannel(guild, "📨│bewerbungen", teamCategory(guild, ctx));
                    GuildSettings.set(gid, Key.APPLICATION_CHANNEL, inbox.getId());
                    created.add(inbox.getAsMention() + " (eingehende Bewerbungen)");
                }
                return String.join(", ", created);
            }
            case ROLE_PANEL -> {
                TextChannel channel = readOnlyChannel(guild, "🎭│rollen", publicCategory(guild, ctx));
                GuildSettings.set(gid, Key.ROLE_PANEL_CHANNEL, channel.getId());
                PanelManager.replace(guild, PanelManager.Panel.ROLES, null);
                return channel.getAsMention() + " (Rollen mit `/setup panel rolle-add` hinzufügen)";
            }
            case ANNOUNCE -> {
                TextChannel channel = readOnlyChannel(guild, "📢│ankündigungen", publicCategory(guild, ctx));
                GuildSettings.set(gid, Key.ANNOUNCE_CHANNEL, channel.getId());
                return channel.getAsMention();
            }
            case MC_CHAT -> {
                TextChannel channel = guild.createTextChannel("💬│minecraft-chat", publicCategory(guild, ctx))
                        .addPermissionOverride(guild.getSelfMember(), botPerms(), none())
                        .reason("/setup start").complete();
                GuildSettings.set(gid, Key.MC_CHAT_CHANNEL, channel.getId());
                return channel.getAsMention();
            }
            case STATUS -> {
                // Ohne Kategorie und ganz oben, damit der Status immer als Erstes zu sehen ist
                VoiceChannel channel = guild.createVoiceChannel("🔴 Server: Offline", null)
                        .setPosition(0)
                        // Nur Anzeige: niemand soll beitreten können
                        .addPermissionOverride(guild.getPublicRole(), EnumSet.of(Permission.VIEW_CHANNEL),
                                EnumSet.of(Permission.VOICE_CONNECT))
                        .addPermissionOverride(guild.getSelfMember(),
                                EnumSet.of(Permission.VIEW_CHANNEL, Permission.MANAGE_CHANNEL), none())
                        .reason("/setup start").complete();
                GuildSettings.set(gid, Key.STATUS_CHANNEL, channel.getId());
                String hint = GuildSettings.get(gid, Key.MC_STATUS_ADDRESS) == null
                        ? " (Status-Adresse mit `/setup start` eintragen)"
                        : " (wird beim nächsten Statuswechsel aktualisiert)";
                return channel.getAsMention() + " ganz oben" + hint;
            }
            default -> throw new IllegalStateException("Unbekannter Punkt");
        }
    }

    // ------------------------------------------------------------------ Ist ein Punkt schon eingerichtet?

    public static boolean isDone(Guild guild, Item item) {
        return switch (item) {
            case TEAM_ROLE -> !GuildSettings.getRoles(guild, Key.TEAM_ROLES).isEmpty();
            case RESTART_ROLE -> !GuildSettings.getRoles(guild, Key.RESTART_ROLES).isEmpty();
            case LINKED_ROLE -> GuildSettings.getRole(guild, Key.LINKED_ROLE) != null;
            case OWNER_ROLE -> GuildSettings.getRole(guild, Key.OWNER_ROLE) != null;
            case AUTO_ROLE -> !GuildSettings.getRoles(guild, Key.AUTO_ROLES).isEmpty();
            case MOD_LOG -> GuildSettings.getMessageChannel(guild, Key.MOD_LOG_CHANNEL) != null;
            case WELCOME -> GuildSettings.getMessageChannel(guild, Key.WELCOME_CHANNEL) != null;
            case LOG -> GuildSettings.getMessageChannel(guild, Key.LOG_CHANNEL) != null;
            case TICKETS -> GuildSettings.getMessageChannel(guild, Key.TICKET_PANEL_CHANNEL) != null;
            case APPLICATIONS -> GuildSettings.getMessageChannel(guild, Key.APPLICATION_PANEL_CHANNEL) != null
                    && GuildSettings.getMessageChannel(guild, Key.APPLICATION_CHANNEL) != null;
            case ROLE_PANEL -> GuildSettings.getMessageChannel(guild, Key.ROLE_PANEL_CHANNEL) != null;
            case ANNOUNCE -> GuildSettings.getMessageChannel(guild, Key.ANNOUNCE_CHANNEL) != null;
            case MC_CHAT -> GuildSettings.getMessageChannel(guild, Key.MC_CHAT_CHANNEL) != null;
            case STATUS -> GuildSettings.getChannel(guild, Key.STATUS_CHANNEL) != null;
        };
    }

    // ------------------------------------------------------------------ Live-Status-Kanal (Plugin NEON-Connect)

    /**
     * Legt den Live-Status-Kanal an (nur lesen) und speichert ihn.
     * Landet in derselben Kategorie wie der Minecraft-Chat, sonst in der Projekt-Kategorie.
     * Gibt einen schon eingestellten Kanal unverändert zurück.
     */
    public static synchronized GuildMessageChannel createLiveStatusChannel(Guild guild) {
        GuildMessageChannel existing = GuildSettings.getMessageChannel(guild, Key.MC_LIVE_STATUS_CHANNEL);
        if (existing != null) return existing;

        Category category = null;
        GuildMessageChannel chat = GuildSettings.getMessageChannel(guild, Key.MC_CHAT_CHANNEL);
        if (chat instanceof ICategorizableChannel c) category = c.getParentCategory();
        if (category == null) category = publicCategory(guild, new Context());

        TextChannel channel = readOnlyChannel(guild, "📊│server-status", category);
        GuildSettings.set(guild.getId(), Key.MC_LIVE_STATUS_CHANNEL, channel.getId());
        GuildSettings.remove(guild.getId(), Key.MC_LIVE_STATUS_MESSAGE);
        return channel;
    }

    // ------------------------------------------------------------------ Hilfsmethoden zum Anlegen

    private static Role createRole(Guild guild, String name) {
        return guild.createRole().setName(name).reason("/setup start").complete();
    }

    // Öffentliche Kategorie mit dem Projektnamen, z. B. "📌 Project NEON".
    // Gibt es sie schon (von einem früheren Einrichten), wird sie wiederverwendet.
    private static Category publicCategory(Guild guild, Context ctx) {
        if (ctx.publicCategory == null) {
            Category existing = GuildSettings.getCategory(guild, Key.PROJECT_CATEGORY);
            if (existing != null) {
                ctx.publicCategory = existing;
            } else {
                ctx.publicCategory = guild.createCategory(projectCategoryName(guild))
                        .reason("/setup start").complete();
                GuildSettings.set(guild.getId(), Key.PROJECT_CATEGORY, ctx.publicCategory.getId());
            }
        }
        return ctx.publicCategory;
    }

    /** Name der Projekt-Kategorie, z. B. "📌 Project NEON" (auch beim Umbenennen des Projekts). */
    public static String projectCategoryName(Guild guild) {
        String name = "📌 " + GuildSettings.projectName(guild);
        return name.length() > 100 ? name.substring(0, 100) : name;
    }

    // Kategorie nur für das Team
    private static Category teamCategory(Guild guild, Context ctx) {
        if (ctx.teamCategory == null) {
            ChannelAction<Category> action = guild.createCategory("🔒 Team")
                    .addPermissionOverride(guild.getPublicRole(), none(), EnumSet.of(Permission.VIEW_CHANNEL))
                    .addPermissionOverride(guild.getSelfMember(), botPerms(), none());
            for (Role role : GuildSettings.getRoles(guild, Key.TEAM_ROLES)) {
                action = action.addPermissionOverride(role, teamPerms(), none());
            }
            ctx.teamCategory = action.reason("/setup start").complete();
        }
        return ctx.teamCategory;
    }

    // Jeder sieht den Kanal, aber nur der Bot schreibt (Reaktionen sind erlaubt, z. B. fürs Rollen-Panel)
    private static TextChannel readOnlyChannel(Guild guild, String name, Category category) {
        return guild.createTextChannel(name, category)
                .addPermissionOverride(guild.getPublicRole(),
                        EnumSet.of(Permission.VIEW_CHANNEL, Permission.MESSAGE_HISTORY),
                        EnumSet.of(Permission.MESSAGE_SEND, Permission.CREATE_PUBLIC_THREADS,
                                Permission.CREATE_PRIVATE_THREADS))
                .addPermissionOverride(guild.getSelfMember(), botPerms(), none())
                .reason("/setup start").complete();
    }

    // Nur das Team (Team-Rollen) und der Bot sehen den Kanal
    private static TextChannel teamOnlyChannel(Guild guild, String name, Category category) {
        ChannelAction<TextChannel> action = guild.createTextChannel(name, category)
                .addPermissionOverride(guild.getPublicRole(), none(), EnumSet.of(Permission.VIEW_CHANNEL))
                .addPermissionOverride(guild.getSelfMember(), botPerms(), none());
        for (Role role : GuildSettings.getRoles(guild, Key.TEAM_ROLES)) {
            action = action.addPermissionOverride(role, teamPerms(), none());
        }
        return action.reason("/setup start").complete();
    }

    private static EnumSet<Permission> botPerms() {
        return EnumSet.of(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS,
                Permission.MESSAGE_ADD_REACTION, Permission.MESSAGE_HISTORY, Permission.MESSAGE_MANAGE,
                Permission.MANAGE_CHANNEL);
    }

    private static EnumSet<Permission> teamPerms() {
        return EnumSet.of(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_HISTORY);
    }

    private static EnumSet<Permission> none() {
        return EnumSet.noneOf(Permission.class);
    }
}