package Datenbanken;

import Config.BotConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SQLite-Datenbanken des Bots – JEDER Discord-Server hat seine eigene Datei:
 *
 *     <BotConfig.DATA_FOLDER>/<Projektname>_<Server-ID>.db      z. B. data/Project-NEON_1570979908316823672.db
 *
 * Die Server-ID im Namen sorgt dafür, dass es keine Verwechslungen gibt (Projektnamen können doppelt
 * vorkommen oder sich ändern). Ändert sich der Projektname, wird die Datei mit renameForProject umbenannt.
 * Eine ganz neue Datei heißt zuerst "guild-<Server-ID>.db" und bekommt beim nächsten Umbenennen ihren Namen.
 *
 * Darin stehen nur die Daten dieses Servers:
 *  - links        Verknüpfungen Discord <-> Minecraft (/link) – überschneiden sich nicht mit anderen Servern
 *  - settings     alles aus /setup (Passwörter verschlüsselt, siehe SecretCrypto)
 *  - role_panels  IDs der Rollen-Panel-Nachrichten
 *
 * Die Datei wird beim ersten Zugriff automatisch erstellt.
 */
public class SQ_LITE_Database {

    /** Eine Verknüpfung zwischen Discord-User und Minecraft-Account. */
    public record Link(String discordId, String uuid, String mcName) {}

    // Offene Verbindungen: Server-ID -> Verbindung
    private static final Map<String, Connection> CONNECTIONS = new ConcurrentHashMap<>();

    /** Einmal beim Start des Bots aufrufen: legt den Datenordner an. */
    public static synchronized void init() {
        try {
            Path folder = Path.of(BotConfig.DATA_FOLDER);
            Files.createDirectories(folder);
            System.out.println("[Database] Datenordner: " + folder.toAbsolutePath()
                    + " (eine Datei pro Discord-Server)");
        } catch (Exception e) {
            throw new RuntimeException("Datenordner konnte nicht erstellt werden", e);
        }
    }

    /** Verbindung zur Datenbank eines Discord-Servers (wird beim ersten Zugriff erstellt). */
    public static synchronized Connection connection(String guildId) {
        Connection existing = CONNECTIONS.get(guildId);
        if (existing != null) return existing;

        // Nur Ziffern erlauben, die ID landet im Dateinamen
        if (guildId == null || !guildId.matches("\\d{1,25}")) {
            throw new IllegalArgumentException("Ungültige Server-ID: " + guildId);
        }

        Path file = findFile(guildId);
        boolean isNew = file == null;
        if (isNew) file = Path.of(BotConfig.DATA_FOLDER, "guild-" + guildId + ".db");

        try {
            Files.createDirectories(file.getParent());
            Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file);
            try (Statement st = connection.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("""
                        CREATE TABLE IF NOT EXISTS links (
                            discord_id TEXT PRIMARY KEY,
                            mc_uuid    TEXT NOT NULL UNIQUE,
                            mc_name    TEXT NOT NULL,
                            linked_at  INTEGER NOT NULL
                        )
                        """);
                st.execute("""
                        CREATE TABLE IF NOT EXISTS settings (
                            setting TEXT PRIMARY KEY,
                            value   TEXT NOT NULL
                        )
                        """);
                st.execute("CREATE TABLE IF NOT EXISTS role_panels (message_id TEXT PRIMARY KEY)");
            }

            CONNECTIONS.put(guildId, connection);
            if (isNew) System.out.println("[Database] Neue Datenbank: " + file);
            return connection;
        } catch (Exception e) {
            throw new RuntimeException("Datenbank für Server " + guildId + " konnte nicht geöffnet werden", e);
        }
    }

    /** Schließt alle Datenbanken (beim Beenden des Bots), damit SQLite alles sauber in die Dateien schreibt. */
    public static synchronized void closeAll() {
        for (Map.Entry<String, Connection> entry : CONNECTIONS.entrySet()) {
            try {
                entry.getValue().close();
            } catch (SQLException e) {
                System.err.println("[Database] Datenbank " + entry.getKey() + " konnte nicht geschlossen werden: "
                        + e.getMessage());
            }
        }
        CONNECTIONS.clear();
        System.out.println("[Database] Alle Datenbanken geschlossen.");
    }

    // ---------------------------------------------------------------
    // Dateiname mit Projektname
    // ---------------------------------------------------------------

    /**
     * Benennt die Datenbank-Datei eines Servers nach seinem Projektnamen, z. B. "Project-NEON_<ID>.db".
     * Wird beim Start und bei /setup projekt aufgerufen. Macht nichts, wenn der Name schon passt.
     */
    public static synchronized void renameForProject(String guildId, String projectName) {
        Path current = findFile(guildId);
        if (current == null) return; // noch keine Datei, wird beim ersten Zugriff angelegt

        Path wanted = Path.of(BotConfig.DATA_FOLDER, safeName(projectName) + "_" + guildId + ".db");
        if (current.getFileName().toString().equals(wanted.getFileName().toString())) return;

        try {
            // Verbindung schließen, damit SQLite alles in die .db-Datei schreibt und die Datei frei ist
            Connection connection = CONNECTIONS.remove(guildId);
            if (connection != null) connection.close();

            Files.move(current, wanted);
            // Zusatzdateien von SQLite (falls noch vorhanden) mit umbenennen
            for (String suffix : new String[]{"-wal", "-shm"}) {
                Path extra = Path.of(current + suffix);
                if (Files.exists(extra)) {
                    Files.move(extra, Path.of(wanted + suffix));
                }
            }
            System.out.println("[Database] Umbenannt: " + current.getFileName() + " -> " + wanted.getFileName());
        } catch (Exception e) {
            System.err.println("[Database] Datei konnte nicht umbenannt werden: " + e.getMessage());
        }
    }

    // Sucht die Datei eines Servers: "<Name>_<ID>.db" oder (neu/alt) "guild-<ID>.db"; null wenn keine da ist
    private static Path findFile(String guildId) {
        Path folder = Path.of(BotConfig.DATA_FOLDER);
        if (!Files.isDirectory(folder)) return null;
        try (var files = Files.list(folder)) {
            return files.filter(path -> {
                        String name = path.getFileName().toString();
                        return name.equals("guild-" + guildId + ".db") || name.endsWith("_" + guildId + ".db");
                    })
                    .findFirst()
                    .orElse(null);
        } catch (Exception e) {
            System.err.println("[Database] Datenordner konnte nicht gelesen werden: " + e.getMessage());
            return null;
        }
    }

    // Projektname als sicherer Dateiname: nur Buchstaben, Zahlen, - und _, Leerzeichen werden zu "-"
    private static String safeName(String projectName) {
        String name = projectName == null ? "" : projectName.trim()
                .replaceAll("\\s+", "-")
                .replaceAll("[^\\p{L}\\p{N}_-]", "");
        if (name.isEmpty()) name = "server";
        return name.length() > 50 ? name.substring(0, 50) : name;
    }

    // ---------------------------------------------------------------
    // Verknüpfungen (Discord <-> Minecraft) – pro Server
    // ---------------------------------------------------------------

    public static synchronized void saveLink(String guildId, String discordId, String uuid, String mcName) {
        String sql = """
                INSERT INTO links (discord_id, mc_uuid, mc_name, linked_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(discord_id) DO UPDATE SET
                    mc_uuid = excluded.mc_uuid,
                    mc_name = excluded.mc_name,
                    linked_at = excluded.linked_at
                """;
        try (PreparedStatement ps = connection(guildId).prepareStatement(sql)) {
            ps.setString(1, discordId);
            ps.setString(2, uuid);
            ps.setString(3, mcName);
            ps.setLong(4, System.currentTimeMillis());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Verknüpfung konnte nicht gespeichert werden", e);
        }
    }

    public static synchronized Optional<Link> getLinkByDiscord(String guildId, String discordId) {
        return findOne(guildId, "SELECT discord_id, mc_uuid, mc_name FROM links WHERE discord_id = ?", discordId);
    }

    public static synchronized Optional<Link> getLinkByUuid(String guildId, String uuid) {
        return findOne(guildId, "SELECT discord_id, mc_uuid, mc_name FROM links WHERE mc_uuid = ?", uuid);
    }

    public static synchronized boolean removeLink(String guildId, String discordId) {
        try (PreparedStatement ps = connection(guildId).prepareStatement("DELETE FROM links WHERE discord_id = ?")) {
            ps.setString(1, discordId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new RuntimeException("Verknüpfung konnte nicht gelöscht werden", e);
        }
    }

    public static synchronized List<Link> getAllLinks(String guildId) {
        List<Link> list = new ArrayList<>();
        try (Statement st = connection(guildId).createStatement();
             ResultSet rs = st.executeQuery("SELECT discord_id, mc_uuid, mc_name FROM links")) {
            while (rs.next()) {
                list.add(new Link(rs.getString(1), rs.getString(2), rs.getString(3)));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Verknüpfungen konnten nicht gelesen werden", e);
        }
        return list;
    }

    private static Optional<Link> findOne(String guildId, String sql, String value) {
        try (PreparedStatement ps = connection(guildId).prepareStatement(sql)) {
            ps.setString(1, value);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(new Link(rs.getString(1), rs.getString(2), rs.getString(3)));
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Datenbank-Abfrage fehlgeschlagen", e);
        }
        return Optional.empty();
    }
}