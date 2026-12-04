package Datenbanken;

import Datenbanken.GuildSettings.Key;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.Collections;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Liest Ränge und UUIDs direkt aus der LuckPerms-Datenbank (MySQL/MariaDB).
 * Der Bot liest nur, er verändert in LuckPerms nichts.
 *
 * Jeder Discord-Server hat seine eigene LuckPerms-Datenbank: festgelegt mit /setup start (Schritt LuckPerms)
 * (gespeichert in GuildSettings). Ist dort nichts eingetragen, werden die Umgebungsvariablen benutzt:
 *   LP_DB_HOST, LP_DB_PORT (Standard 3306), LP_DB_NAME, LP_DB_USER, LP_DB_PASSWORD,
 *   LP_TABLE_PREFIX (Standard "luckperms_")
 */
public class LuckPermsDatabase {

    private LuckPermsDatabase() {}

    /** Zugangsdaten zur LuckPerms-Datenbank. */
    public record Settings(String host, String port, String name, String user, String password, String prefix) { }

    /** Zugangsdaten eines Discord-Servers (aus /setup start, sonst aus den Umgebungsvariablen). */
    public static Settings settings(String guildId) throws SQLException {
        String host = value(guildId, Key.LP_DB_HOST, "LP_DB_HOST");
        String port = value(guildId, Key.LP_DB_PORT, "LP_DB_PORT");
        String name = value(guildId, Key.LP_DB_NAME, "LP_DB_NAME");
        String user = value(guildId, Key.LP_DB_USER, "LP_DB_USER");
        String password = value(guildId, Key.LP_DB_PASSWORD, "LP_DB_PASSWORD");
        String prefix = value(guildId, Key.LP_TABLE_PREFIX, "LP_TABLE_PREFIX");
        if (host == null || name == null || user == null || password == null) {
            throw new SQLException("LuckPerms-Datenbank ist auf diesem Server nicht eingerichtet (/setup start).");
        }
        return new Settings(host, port == null ? "3306" : port, name, user, password,
                prefix == null ? "luckperms_" : prefix);
    }

    /** Ist für diesen Discord-Server eine LuckPerms-Datenbank eingerichtet? */
    public static boolean isConfigured(String guildId) {
        return value(guildId, Key.LP_DB_HOST, "LP_DB_HOST") != null
                && value(guildId, Key.LP_DB_NAME, "LP_DB_NAME") != null
                && value(guildId, Key.LP_DB_USER, "LP_DB_USER") != null
                && value(guildId, Key.LP_DB_PASSWORD, "LP_DB_PASSWORD") != null;
    }

    /** Direkte LuckPerms-Gruppen eines Spielers (klein geschrieben), z. B. [default, vip]. */
    public static Set<String> getGroups(String guildId, String uuid) throws SQLException {
        Settings s = settings(guildId);
        String prefix = prefix(s);
        Set<String> groups = new HashSet<>();

        try (Connection con = connect(s)) {
            // Gruppen stehen als "group.<name>" in den User-Rechten. Abgelaufene (temporäre) Gruppen auslassen.
            String sql = "SELECT permission FROM " + prefix + "user_permissions "
                    + "WHERE uuid = ? AND value = 1 AND permission LIKE 'group.%' "
                    + "AND (expiry = 0 OR expiry > UNIX_TIMESTAMP())";
            try (PreparedStatement ps = con.prepareStatement(sql)) {
                ps.setString(1, uuid);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        groups.add(rs.getString(1).substring("group.".length()).toLowerCase(Locale.ROOT));
                    }
                }
            }

            // Spieler ohne gespeicherte Gruppen: LuckPerms nutzt dann die Hauptgruppe (meist "default")
            if (groups.isEmpty()) {
                String sql2 = "SELECT primary_group FROM " + prefix + "players WHERE uuid = ?";
                try (PreparedStatement ps = con.prepareStatement(sql2)) {
                    ps.setString(1, uuid);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next() && rs.getString(1) != null) {
                            groups.add(rs.getString(1).toLowerCase(Locale.ROOT));
                        }
                    }
                }
            }
        }
        return groups;
    }

    /**
     * Gruppen VIELER Spieler mit einer Verbindung (für den Rang-Sync): uuid -> Gruppen (klein geschrieben).
     * Fragt in Blöcken zu je 500 UUIDs ab. Spieler ohne gespeicherte Gruppen bekommen ihre Hauptgruppe
     * (wie bei getGroups). Spieler, die LuckPerms gar nicht kennt, fehlen in der Map.
     */
    public static Map<String, Set<String>> getGroupsBatch(String guildId, Collection<String> uuids) throws SQLException {
        Map<String, Set<String>> result = new HashMap<>();
        if (uuids.isEmpty()) return result;
        Settings s = settings(guildId);
        String prefix = prefix(s);
        List<String> all = new ArrayList<>(new LinkedHashSet<>(uuids));

        try (Connection con = connect(s)) {
            for (int from = 0; from < all.size(); from += 500) {
                List<String> chunk = all.subList(from, Math.min(all.size(), from + 500));
                String in = String.join(",", Collections.nCopies(chunk.size(), "?"));

                // Gruppen stehen als "group.<name>" in den User-Rechten. Abgelaufene (temporäre) Gruppen auslassen.
                String sql = "SELECT uuid, permission FROM " + prefix + "user_permissions "
                        + "WHERE uuid IN (" + in + ") AND value = 1 AND permission LIKE 'group.%' "
                        + "AND (expiry = 0 OR expiry > UNIX_TIMESTAMP())";
                try (PreparedStatement ps = con.prepareStatement(sql)) {
                    for (int i = 0; i < chunk.size(); i++) ps.setString(i + 1, chunk.get(i));
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            result.computeIfAbsent(rs.getString(1), k -> new HashSet<>())
                                    .add(rs.getString(2).substring("group.".length()).toLowerCase(Locale.ROOT));
                        }
                    }
                }

                // Spieler ohne gespeicherte Gruppen: Hauptgruppe (meist "default")
                List<String> missing = chunk.stream().filter(u -> !result.containsKey(u)).toList();
                if (missing.isEmpty()) continue;
                String in2 = String.join(",", Collections.nCopies(missing.size(), "?"));
                try (PreparedStatement ps = con.prepareStatement(
                        "SELECT uuid, primary_group FROM " + prefix + "players WHERE uuid IN (" + in2 + ")")) {
                    for (int i = 0; i < missing.size(); i++) ps.setString(i + 1, missing.get(i));
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (rs.getString(2) != null) {
                                result.computeIfAbsent(rs.getString(1), k -> new HashSet<>())
                                        .add(rs.getString(2).toLowerCase(Locale.ROOT));
                            }
                        }
                    }
                }
            }
        }
        return result;
    }

    /** UUID zu einem Spielernamen (nur Spieler, die schon einmal auf dem Server waren). Null, wenn unbekannt. */
    public static String findUuid(String guildId, String mcName) throws SQLException {
        Settings s = settings(guildId);
        String sql = "SELECT uuid FROM " + prefix(s) + "players WHERE username = ?";
        try (Connection con = connect(s);
             PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setString(1, mcName.toLowerCase(Locale.ROOT)); // LuckPerms speichert Namen klein
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1).toLowerCase(Locale.ROOT) : null;
            }
        }
    }

    /** Alle LuckPerms-Gruppen (klein geschrieben, alphabetisch), z. B. [admin, default, vip]. */
    public static List<String> listGroups(String guildId) throws SQLException {
        return listGroups(settings(guildId));
    }

    /** Alle LuckPerms-Gruppen mit bestimmten Zugangsdaten (z. B. noch nicht gespeichert, im Assistenten). */
    public static List<String> listGroups(Settings s) throws SQLException {
        String sql = "SELECT name FROM " + prefix(s) + "groups ORDER BY name";
        List<String> groups = new ArrayList<>();
        try (Connection con = connect(s);
             PreparedStatement ps = con.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                groups.add(rs.getString(1).toLowerCase(Locale.ROOT));
            }
        }
        return groups;
    }

    /** Verbindungstest für /setup luckperms: gibt die Anzahl der Spieler zurück. */
    public static int test(String guildId) throws SQLException {
        Settings s = settings(guildId);
        String sql = "SELECT COUNT(*) FROM " + prefix(s) + "players";
        try (Connection con = connect(s);
             PreparedStatement ps = con.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    // ------------------------------------------------------------------

    private static Connection connect(Settings s) throws SQLException {
        if (s.host() == null || s.host().isBlank() || s.name() == null || s.name().isBlank()
                || s.user() == null || s.user().isBlank() || s.password() == null) {
            throw new SQLException("Host, Datenbank, Benutzer und Passwort müssen ausgefüllt sein.");
        }
        String url = "jdbc:mysql://" + s.host() + ":" + s.port() + "/" + s.name()
                + "?connectTimeout=5000&socketTimeout=10000&allowPublicKeyRetrieval=true&useSSL=false";
        return DriverManager.getConnection(url, s.user(), s.password());
    }

    private static String prefix(Settings s) {
        String prefix = s.prefix() == null || s.prefix().isBlank() ? "luckperms_" : s.prefix();
        // Nur Buchstaben, Zahlen und _ erlauben (der Präfix landet direkt im SQL)
        if (!prefix.matches("[A-Za-z0-9_]*")) {
            throw new IllegalStateException("LuckPerms-Präfix enthält ungültige Zeichen: " + prefix);
        }
        return prefix;
    }

    // Wert aus /setup luckperms, sonst aus der Umgebungsvariable
    private static String value(String guildId, Key key, String envName) {
        String value = GuildSettings.get(guildId, key);
        if (value != null && !value.isBlank()) return value.trim();
        return env(envName);
    }

    /** Liest eine Umgebungsvariable tolerant (Leerzeichen und Groß-/Kleinschreibung im Namen egal). */
    private static String env(String name) {
        for (Map.Entry<String, String> entry : System.getenv().entrySet()) {
            if (entry.getKey().trim().equalsIgnoreCase(name)) {
                String value = entry.getValue().trim();
                return value.isEmpty() ? null : value;
            }
        }
        return null;
    }
}