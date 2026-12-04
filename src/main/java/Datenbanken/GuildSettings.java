package Datenbanken;

import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Einstellungen pro Discord-Server (Kanäle, Rollen ...), gespeichert in der SQLite-Datenbank
 * (jeder Server in seiner eigenen Datei, Tabelle settings – siehe SQ_LITE_Database).
 * Festgelegt werden sie mit /setup (siehe Commands/SetupCommand.java).
 * Passwörter (Typ SECRET) werden verschlüsselt gespeichert und beim Lesen entschlüsselt (siehe SecretCrypto).
 *
 * Alle Werte liegen zusätzlich im Speicher, damit Abfragen schnell sind.
 * Rollen-Listen werden als kommagetrennte IDs gespeichert.
 */
public class GuildSettings {

    private GuildSettings() {}

    /** Art einer Einstellung (bestimmt, was man bei /setup auswählen darf). */
    public enum Type {
        TEXT_CHANNEL,   // Textkanal (oder Ankündigungskanal)
        ANY_CHANNEL,    // beliebiger Kanal außer Kategorie (z. B. Sprachkanal für den Serverstatus)
        CATEGORY,       // Kategorie
        ROLE,           // eine Rolle
        ROLE_LIST,      // mehrere Rollen
        TEXT,           // freier Text (Projektname, Adressen ...), gesetzt im Assistenten (/setup start)
        SECRET,         // Passwort: wird nie angezeigt, nur "gesetzt" / "nicht gesetzt"
        INTERNAL        // nur intern vom Bot benutzt (z. B. ID einer Panel-Nachricht), nicht in /setup
    }

    /** Alle Einstellungen, die es pro Server gibt. */
    public enum Key {
        OWNER_ROLE("owner_role", "Owner-Rolle", Type.ROLE,
                "Darf /setup benutzen. Festlegen kann sie nur der Server-Eigentümer (/setup start → ⚙️ Grundlagen)"),
        LOG_CHANNEL("log_channel", "Log-Kanal", Type.TEXT_CHANNEL,
                "Hier protokolliert der Bot Tickets, /clear, Ankündigungen, Neustarts usw."),
        TEAM_ROLES("team_roles", "Team-Rollen", Type.ROLE_LIST,
                "Sehen und übernehmen Tickets, dürfen /announce benutzen"),
        RESTART_ROLES("restart_roles", "Neustart-Rollen", Type.ROLE_LIST,
                "Dürfen den Minecraft-Server mit /restart neu starten (Admins immer)"),
        TICKET_CATEGORY("ticket_category", "Ticket-Kategorie", Type.CATEGORY,
                "Kategorie, in der neue Tickets angelegt werden"),
        APPLICATION_CHANNEL("application_channel", "Bewerbungs-Kanal", Type.TEXT_CHANNEL,
                "Hier landen neue Team-Bewerbungen"),
        ANNOUNCE_CHANNEL("announce_channel", "Ankündigungs-Kanal", Type.TEXT_CHANNEL,
                "Hier postet /announce die Ankündigungen"),
        STATUS_CHANNEL("status_channel", "Server-Status-Kanal", Type.ANY_CHANNEL,
                "Wird in \"Server: Online\" / \"Server: Offline\" umbenannt"),
        MC_CHAT_CHANNEL("mc_chat_channel", "Minecraft-Chat-Kanal", Type.TEXT_CHANNEL,
                "Nachrichten aus diesem Kanal werden in den Minecraft-Chat geschickt"),
        LINKED_ROLE("linked_role", "Linked-Rolle", Type.ROLE,
                "Bekommt jeder, der seinen Minecraft-Account mit /link verknüpft hat"),
        ACCEPTED_ROLES("accepted_roles", "Rollen bei angenommener Bewerbung", Type.ROLE_LIST,
                "Bekommt ein Bewerber automatisch, wenn das Team auf \"Annehmen\" klickt"),
        WELCOME_CHANNEL("welcome_channel", "Willkommens-Kanal", Type.TEXT_CHANNEL,
                "Hier begrüßt der Bot neue Mitglieder (Text: /setup start → 👋 Willkommen)"),
        AUTO_ROLES("auto_roles", "Auto-Rollen", Type.ROLE_LIST,
                "Bekommt jedes neue Mitglied automatisch beim Beitreten"),
        MC_LIVE_STATUS_CHANNEL("mc_live_status_channel", "Live-Status-Kanal (Minecraft)", Type.TEXT_CHANNEL,
                "Hier zeigt der Bot eine Live-Nachricht mit Spielern und Servern (braucht das Plugin NEON-Connect)"),
        MOD_LOG_CHANNEL("mod_log_channel", "Moderations-Log-Kanal", Type.TEXT_CHANNEL,
                "Gelöschte/bearbeitete Nachrichten, Beitritte, Austritte und Bans"),

        // Panels: der Bot schickt sie automatisch in diese Kanäle (siehe applications/PanelManager.java)
        TICKET_PANEL_CHANNEL("ticket_panel_channel", "Ticket-Panel-Kanal", Type.TEXT_CHANNEL,
                "Hier schickt der Bot automatisch das Ticket-Panel hin"),
        APPLICATION_PANEL_CHANNEL("application_panel_channel", "Bewerbungs-Panel-Kanal", Type.TEXT_CHANNEL,
                "Hier schickt der Bot automatisch das Bewerbungs-Panel hin"),
        ROLE_PANEL_CHANNEL("role_panel_channel", "Rollen-Panel-Kanal", Type.TEXT_CHANNEL,
                "Hier schickt der Bot automatisch das Rollen-Panel (Reaktionen) hin"),

        // Projekt (/setup start → ⚙️ Grundlagen)
        PROJECT_NAME("project_name", "Projektname", Type.TEXT,
                "Name deines Projekts – für Kategorien, /ip, /website und Ingame-Meldungen"),

        // Minecraft-Server (/setup start → ⛏️ Minecraft)
        MC_ADDRESS("mc_address", "Server-Adresse", Type.TEXT, "Adresse, mit der sich Spieler verbinden (/ip)"),
        MC_BEDROCK_PORT("mc_bedrock_port", "Bedrock-Port", Type.TEXT, "Port für Bedrock-Spieler (/ip), leer = kein Bedrock"),
        MC_STATUS_ADDRESS("mc_status_address", "Status-Adresse", Type.TEXT,
                "host:port, den der Bot für \"Server: Online/Offline\" abfragt"),
        WEBSITE_URL("website_url", "Website", Type.TEXT, "Link für /website"),

        // RCON (/setup start → ⛏️ Minecraft)
        RCON_HOST("rcon_host", "RCON-Host", Type.TEXT, "IP des Minecraft-Servers für RCON"),
        RCON_PORT("rcon_port", "RCON-Port", Type.TEXT, "rcon.port aus der server.properties"),
        RCON_PASSWORD("rcon_password", "RCON-Passwort", Type.SECRET, "rcon.password aus der server.properties"),

        // LuckPerms-Datenbank (/setup start → ⛏️ Minecraft)
        LP_DB_HOST("lp_db_host", "LuckPerms-Host", Type.TEXT, "IP der LuckPerms-Datenbank (MySQL/MariaDB)"),
        LP_DB_PORT("lp_db_port", "LuckPerms-Port", Type.TEXT, "Port der Datenbank (Standard 3306)"),
        LP_DB_NAME("lp_db_name", "LuckPerms-Datenbank", Type.TEXT, "\"database\" aus der LuckPerms-config.yml"),
        LP_DB_USER("lp_db_user", "LuckPerms-Benutzer", Type.TEXT, "Datenbank-Benutzer (am besten nur Leserechte)"),
        LP_DB_PASSWORD("lp_db_password", "LuckPerms-Passwort", Type.SECRET, "Passwort des Datenbank-Benutzers"),
        LP_TABLE_PREFIX("lp_table_prefix", "LuckPerms-Präfix", Type.TEXT, "\"table-prefix\" (Standard luckperms_)"),

        // Intern: IDs der gesendeten Panel-Nachrichten (damit der Bot sie wiederfindet und aktualisiert)
        TICKET_PANEL_MESSAGE("ticket_panel_message", "Ticket-Panel-Nachricht", Type.INTERNAL, ""),
        APPLICATION_PANEL_MESSAGE("application_panel_message", "Bewerbungs-Panel-Nachricht", Type.INTERNAL, ""),
        ROLE_PANEL_MESSAGE("role_panel_message", "Rollen-Panel-Nachricht", Type.INTERNAL, ""),
        MC_LIVE_STATUS_MESSAGE("mc_live_status_message", "Live-Status-Nachricht", Type.INTERNAL, ""),
        // Intern: Kategorie mit dem Projektnamen (vom Assistenten angelegt, wird beim Ändern des Projektnamens umbenannt)
        PROJECT_CATEGORY("project_category", "Projekt-Kategorie", Type.INTERNAL, "");

        private final String key;
        private final String label;
        private final Type type;
        private final String usage;

        Key(String key, String label, Type type, String usage) {
            this.key = key;
            this.label = label;
            this.type = type;
            this.usage = usage;
        }

        public String key() { return key; }
        public String label() { return label; }
        public Type type() { return type; }
        public String usage() { return usage; }

        public static Key byKey(String key) {
            for (Key k : values()) {
                if (k.key.equals(key)) return k;
            }
            return null;
        }
    }

    // guild_id -> (setting -> value), so wie es in der Datenbank steht (Passwörter verschlüsselt)
    private static final Map<String, Map<String, String>> CACHE = new ConcurrentHashMap<>();

    // ------------------------------------------------------------------ Laden

    /**
     * Einstellungen eines Servers aus seiner eigenen Datenbank (siehe SQ_LITE_Database) – beim ersten Zugriff
     * geladen, danach aus dem Speicher. Alte, noch unverschlüsselte Passwörter werden dabei verschlüsselt.
     */
    private static Map<String, String> settings(String guildId) {
        Map<String, String> settings = CACHE.get(guildId);
        if (settings != null) return settings;

        synchronized (GuildSettings.class) {
            settings = CACHE.get(guildId);
            if (settings != null) return settings;

            settings = new ConcurrentHashMap<>();
            try (Statement st = SQ_LITE_Database.connection(guildId).createStatement();
                 ResultSet rs = st.executeQuery("SELECT setting, value FROM settings")) {
                while (rs.next()) {
                    settings.put(rs.getString(1), rs.getString(2));
                }
            } catch (SQLException e) {
                throw new RuntimeException("Einstellungen von Server " + guildId + " konnten nicht geladen werden", e);
            }
            CACHE.put(guildId, settings);

            encryptOldPasswords(guildId, settings);
            return settings;
        }
    }

    // Passwörter, die noch im Klartext gespeichert sind, nachträglich verschlüsseln (wenn ein Schlüssel da ist)
    private static void encryptOldPasswords(String guildId, Map<String, String> settings) {
        if (!SecretCrypto.isAvailable()) return;
        for (Key key : Key.values()) {
            if (key.type() != Type.SECRET) continue;
            String stored = settings.get(key.key());
            if (stored != null && !SecretCrypto.isEncrypted(stored)) {
                setRaw(guildId, key.key(), SecretCrypto.encrypt(guildId, key.key(), stored));
                System.out.println("[Crypto] " + key.label() + " von Server " + guildId + " wurde verschlüsselt.");
            }
        }
    }

    // ------------------------------------------------------------------ Lesen

    /** Wert einer Einstellung, null wenn nicht gesetzt. Passwörter werden automatisch entschlüsselt. */
    public static String get(String guildId, Key key) {
        String stored = getRaw(guildId, key.key());
        if (key.type() == Type.SECRET) {
            return SecretCrypto.decrypt(guildId, key.key(), stored);
        }
        return stored;
    }

    /** Ist ein Passwort verschlüsselt gespeichert? (für die Anzeige in /setup anzeigen) */
    public static boolean isEncrypted(String guildId, Key key) {
        return SecretCrypto.isEncrypted(getRaw(guildId, key.key()));
    }

    /**
     * Roher Wert mit frei wählbarem Namen (z. B. "panel.ticket.title" aus PanelConfig), null wenn nicht gesetzt.
     */
    public static String getRaw(String guildId, String setting) {
        return settings(guildId).get(setting);
    }

    /** IDs einer Rollen-Liste (leer, wenn nicht gesetzt). */
    public static Set<String> getList(String guildId, Key key) {
        String value = get(guildId, key);
        if (value == null || value.isBlank()) return new LinkedHashSet<>();
        return new LinkedHashSet<>(Arrays.asList(value.split(",")));
    }

    // ------------------------------------------------------------------ Schreiben

    /** Speichert eine Einstellung. Passwörter werden automatisch verschlüsselt. */
    public static void set(String guildId, Key key, String value) {
        if (key.type() == Type.SECRET) {
            value = SecretCrypto.encrypt(guildId, key.key(), value);
        }
        setRaw(guildId, key.key(), value);
    }

    public static void remove(String guildId, Key key) {
        removeRaw(guildId, key.key());
    }

    /** Speichert einen Wert mit frei wählbarem Namen (siehe getRaw). */
    public static synchronized void setRaw(String guildId, String setting, String value) {
        Map<String, String> settings = settings(guildId);
        String sql = """
                INSERT INTO settings (setting, value) VALUES (?, ?)
                ON CONFLICT(setting) DO UPDATE SET value = excluded.value
                """;
        try (PreparedStatement ps = SQ_LITE_Database.connection(guildId).prepareStatement(sql)) {
            ps.setString(1, setting);
            ps.setString(2, value);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Einstellung konnte nicht gespeichert werden", e);
        }
        settings.put(setting, value);
    }

    /** Löscht einen Wert mit frei wählbarem Namen (siehe getRaw). */
    public static synchronized void removeRaw(String guildId, String setting) {
        Map<String, String> settings = settings(guildId);
        try (PreparedStatement ps = SQ_LITE_Database.connection(guildId)
                .prepareStatement("DELETE FROM settings WHERE setting = ?")) {
            ps.setString(1, setting);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Einstellung konnte nicht gelöscht werden", e);
        }
        settings.remove(setting);
    }

    /** Fügt eine ID zu einer Liste hinzu. Gibt false zurück, wenn sie schon drin war. */
    public static synchronized boolean addToList(String guildId, Key key, String id) {
        Set<String> ids = getList(guildId, key);
        if (!ids.add(id)) return false;
        set(guildId, key, String.join(",", ids));
        return true;
    }

    /** Entfernt eine ID aus einer Liste. Gibt false zurück, wenn sie nicht drin war. */
    public static synchronized boolean removeFromList(String guildId, Key key, String id) {
        Set<String> ids = getList(guildId, key);
        if (!ids.remove(id)) return false;
        if (ids.isEmpty()) {
            remove(guildId, key);
        } else {
            set(guildId, key, String.join(",", ids));
        }
        return true;
    }

    // ------------------------------------------------------------------ Hilfen für Discord-Objekte

    /** Textkanal einer Einstellung, null wenn nicht gesetzt oder gelöscht. */
    public static GuildMessageChannel getMessageChannel(Guild guild, Key key) {
        String id = get(guild.getId(), key);
        if (id == null) return null;
        try {
            return guild.getChannelById(GuildMessageChannel.class, id);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Beliebiger Kanal einer Einstellung, null wenn nicht gesetzt oder gelöscht. */
    public static GuildChannel getChannel(Guild guild, Key key) {
        String id = get(guild.getId(), key);
        if (id == null) return null;
        try {
            return guild.getGuildChannelById(id);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Kategorie einer Einstellung, null wenn nicht gesetzt oder gelöscht. */
    public static Category getCategory(Guild guild, Key key) {
        String id = get(guild.getId(), key);
        if (id == null) return null;
        try {
            return guild.getCategoryById(id);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Rolle einer Einstellung, null wenn nicht gesetzt oder gelöscht. */
    public static Role getRole(Guild guild, Key key) {
        String id = get(guild.getId(), key);
        if (id == null) return null;
        try {
            return guild.getRoleById(id);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Alle (noch existierenden) Rollen einer Rollen-Liste. */
    public static List<Role> getRoles(Guild guild, Key key) {
        List<Role> roles = new ArrayList<>();
        for (String id : getList(guild.getId(), key)) {
            try {
                Role role = guild.getRoleById(id);
                if (role != null) roles.add(role);
            } catch (NumberFormatException ignored) {
                // ungültige ID überspringen
            }
        }
        return roles;
    }

    /** Projektname des Servers; falls nicht gesetzt, der Name des Discord-Servers. */
    public static String projectName(Guild guild) {
        String name = get(guild.getId(), Key.PROJECT_NAME);
        return name == null || name.isBlank() ? guild.getName() : name;
    }

    /** Hat das Mitglied mindestens eine Rolle aus der Rollen-Liste? */
    public static boolean hasAnyRole(Member member, Key key) {
        Set<String> ids = getList(member.getGuild().getId(), key);
        if (ids.isEmpty()) return false;
        return member.getRoles().stream().anyMatch(role -> ids.contains(role.getId()));
    }
}