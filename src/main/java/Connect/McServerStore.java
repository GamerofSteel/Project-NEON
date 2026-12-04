package Connect;

import Datenbanken.SQ_LITE_Database;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Verbundene Minecraft-Server eines Discord-Servers (Tabelle "mc_servers" in dessen eigener Datenbank).
 *
 * Pro Minecraft-Server wird nur ein SHA-256-HASH des Geheimnisses gespeichert – nie der Token selbst.
 * Token-Format (bekommt nur das Plugin, einmal beim Koppeln):  neon1.<Discord-Server-ID>.<Server-ID>.<Geheimnis>
 */
public final class McServerStore {

    private McServerStore() {}

    /** Ein gekoppelter Minecraft-Server. integrations = Text, z. B. "LuckPerms 5.4, Vault 1.7" */
    public record McServer(String id, String name, String platform, String software, String pluginVersion,
                           String integrations, long createdAt, long lastSeen) {}

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ID_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789";
    private static final Set<String> READY = ConcurrentHashMap.newKeySet();

    // Tabelle einmal pro Discord-Server anlegen (alle Zugriffe über dieselbe Sperre wie SQ_LITE_Database)
    private static Connection db(String guildId) throws Exception {
        Connection con = SQ_LITE_Database.connection(guildId);
        if (READY.add(guildId)) {
            try (Statement st = con.createStatement()) {
                st.execute("""
                        CREATE TABLE IF NOT EXISTS mc_servers (
                            id             TEXT PRIMARY KEY,
                            name           TEXT NOT NULL,
                            token_hash     TEXT NOT NULL,
                            platform       TEXT,
                            software       TEXT,
                            plugin_version TEXT,
                            integrations   TEXT,
                            created_at     INTEGER NOT NULL,
                            last_seen      INTEGER NOT NULL
                        )
                        """);
            }
        }
        return con;
    }

    /** Legt einen neuen Server an und gibt den Token zurück (nur dieses eine Mal im Klartext!). */
    public static String create(String guildId, String name) throws Exception {
        String id = randomId(8);
        byte[] secretBytes = new byte[32];
        RANDOM.nextBytes(secretBytes);
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(secretBytes);
        long now = System.currentTimeMillis();

        synchronized (SQ_LITE_Database.class) {
            try (PreparedStatement ps = db(guildId).prepareStatement(
                    "INSERT INTO mc_servers (id, name, token_hash, created_at, last_seen) VALUES (?, ?, ?, ?, ?)")) {
                ps.setString(1, id);
                ps.setString(2, cleanName(name));
                ps.setString(3, hash(secret));
                ps.setLong(4, now);
                ps.setLong(5, now);
                ps.executeUpdate();
            }
        }
        return "neon1." + guildId + "." + id + "." + secret;
    }

    /**
     * Prüft einen Token. Gibt den Server zurück oder null (falsch, widerrufen, anderes Format).
     * Der Vergleich läuft in konstanter Zeit, damit man das Geheimnis nicht Zeichen für Zeichen erraten kann.
     */
    public static McServer verify(String token) {
        if (token == null) return null;
        String[] parts = token.split("\\.");
        if (parts.length != 4 || !parts[0].equals("neon1") || !parts[1].matches("\\d{1,25}") || !parts[2].matches("[a-z0-9]{8}")) {
            return null;
        }
        String guildId = parts[1];
        String id = parts[2];
        try {
            synchronized (SQ_LITE_Database.class) {
                try (PreparedStatement ps = db(guildId).prepareStatement(
                        "SELECT token_hash, name, platform, software, plugin_version, integrations, created_at, last_seen "
                                + "FROM mc_servers WHERE id = ?")) {
                    ps.setString(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) return null;
                        byte[] expected = rs.getString(1).getBytes(StandardCharsets.UTF_8);
                        byte[] actual = hash(parts[3]).getBytes(StandardCharsets.UTF_8);
                        if (!MessageDigest.isEqual(expected, actual)) return null;
                        return new McServer(id, rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                                rs.getString(6), rs.getLong(7), rs.getLong(8));
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("[Connect] Token-Prüfung fehlgeschlagen: " + e.getMessage());
            return null;
        }
    }

    /** Discord-Server-ID aus einem Token (ohne Prüfung). */
    public static String guildOf(String token) {
        String[] parts = token == null ? new String[0] : token.split("\\.");
        return parts.length == 4 ? parts[1] : null;
    }

    /** Aktualisiert, was das Plugin beim Anmelden über sich erzählt. */
    public static void updateInfo(String guildId, String id, String name, String platform, String software,
                                  String pluginVersion, String integrations) {
        try {
            synchronized (SQ_LITE_Database.class) {
                try (PreparedStatement ps = db(guildId).prepareStatement(
                        "UPDATE mc_servers SET name = ?, platform = ?, software = ?, plugin_version = ?, integrations = ?, "
                                + "last_seen = ? WHERE id = ?")) {
                    ps.setString(1, cleanName(name));
                    ps.setString(2, platform);
                    ps.setString(3, software);
                    ps.setString(4, pluginVersion);
                    ps.setString(5, integrations);
                    ps.setLong(6, System.currentTimeMillis());
                    ps.setString(7, id);
                    ps.executeUpdate();
                }
            }
        } catch (Exception e) {
            System.err.println("[Connect] Server-Info konnte nicht gespeichert werden: " + e.getMessage());
        }
    }

    public static void touch(String guildId, String id) {
        try {
            synchronized (SQ_LITE_Database.class) {
                try (PreparedStatement ps = db(guildId).prepareStatement("UPDATE mc_servers SET last_seen = ? WHERE id = ?")) {
                    ps.setLong(1, System.currentTimeMillis());
                    ps.setString(2, id);
                    ps.executeUpdate();
                }
            }
        } catch (Exception ignored) { }
    }

    /** Alle gekoppelten Server eines Discord-Servers. */
    public static List<McServer> list(String guildId) {
        List<McServer> result = new ArrayList<>();
        try {
            synchronized (SQ_LITE_Database.class) {
                try (PreparedStatement ps = db(guildId).prepareStatement(
                        "SELECT id, name, platform, software, plugin_version, integrations, created_at, last_seen "
                                + "FROM mc_servers ORDER BY created_at");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        result.add(new McServer(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                                rs.getString(5), rs.getString(6), rs.getLong(7), rs.getLong(8)));
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("[Connect] Server-Liste konnte nicht gelesen werden: " + e.getMessage());
        }
        return result;
    }

    /** Widerruft den Token eines Servers (Plugin muss neu gekoppelt werden). */
    public static boolean remove(String guildId, String id) {
        try {
            synchronized (SQ_LITE_Database.class) {
                try (PreparedStatement ps = db(guildId).prepareStatement("DELETE FROM mc_servers WHERE id = ?")) {
                    ps.setString(1, id);
                    return ps.executeUpdate() > 0;
                }
            }
        } catch (Exception e) {
            System.err.println("[Connect] Server konnte nicht entfernt werden: " + e.getMessage());
            return false;
        }
    }

    // ------------------------------------------------------------------

    private static String hash(String secret) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest);
    }

    private static String randomId(int length) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < length; i++) sb.append(ID_ALPHABET.charAt(RANDOM.nextInt(ID_ALPHABET.length())));
        return sb.toString();
    }

    /** Servernamen: nur sichtbare Zeichen, höchstens 32 Zeichen, nie leer. */
    public static String cleanName(String name) {
        if (name == null) return "Minecraft";
        String cleaned = name.replaceAll("[\\p{Cntrl}§`*_~|<>@]", "").trim();
        if (cleaned.isEmpty()) return "Minecraft";
        return cleaned.length() > 32 ? cleaned.substring(0, 32) : cleaned;
    }
}