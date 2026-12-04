package Config;

/**
 * Globale Einstellungen des Bots (gelten für ALLE Discord-Server).
 *
 * Alles, was pro Discord-Server unterschiedlich ist – Projektname, Kanäle, Rollen, Minecraft-Adresse,
 * RCON-Zugang, LuckPerms-Datenbank, Panels – steht NICHT hier, sondern wird mit /setup festgelegt
 * und in der eigenen Datenbank des Servers gespeichert (Datenbanken/GuildSettings.java, SQ_LITE_Database.java).
 */
public final class BotConfig {

    private BotConfig() {}

    /** Name des Bot-Kontos in Discord (gilt überall gleich, z. B. in der Konsole). */
    public static final String BOT_NAME = "Project NEONBot";

    /**
     * Discord-Benutzer-ID des Bot-Besitzers. Darf auf jedem Server /setup und die Panel-Befehle
     * (/ticketpanel, /applicationpanel, /rolepanel) ausführen und zum Debuggen alle anderen Befehle benutzen.
     * (Rechtsklick auf deinen Namen -> "Benutzer-ID kopieren")
     */
    public static final String OWNER_ID = "444998261267365889";

    /** Ist das der Bot-Besitzer? */
    public static boolean isOwner(String userId) {
        return OWNER_ID.equals(userId);
    }

    /**
     * Setzt beim Start den Namen des Bot-Kontos in Discord auf BOT_NAME.
     * Discord erlaubt nur ca. 2 Namensänderungen pro Stunde – bei false den Namen
     * im Developer Portal (Bot -> Username) selbst ändern.
     */
    public static final boolean SET_DISCORD_NAME = false;

    /**
     * Ordner für die Datenbanken: Jeder Discord-Server bekommt darin seine eigene Datei
     * "guild-<Server-ID>.db" (Verknüpfungen, Einstellungen, Rollen-Panels).
     * Relativ zum Arbeitsverzeichnis des Bots – auf dem VPS z. B. ein voller Pfad wie "/opt/bot/data".
     * Überschreibbar mit der Umgebungsvariable BOT_DATA_FOLDER oder -Dbot.dataFolder=... (der Lasttest nutzt
     * damit einen eigenen Ordner und fasst die echten Datenbanken nicht an).
     */
    public static final String DATA_FOLDER = setting("bot.dataFolder", "BOT_DATA_FOLDER", "data");

    /**
     * Ordner für die täglichen Backups (siehe Datenbanken/BackupManager.java). Auf dem VPS z. B. "/opt/bot/backups".
     * Überschreibbar mit BOT_BACKUP_FOLDER oder -Dbot.backupFolder=...
     */
    public static final String BACKUP_FOLDER = setting("bot.backupFolder", "BOT_BACKUP_FOLDER", "backups");

    /** Wie viele Tage Backups aufbewahrt werden. */
    public static final int BACKUP_KEEP_DAYS = 14;

    /** Uhrzeit (Stunde, 0-23) des täglichen Backups. */
    public static final int BACKUP_HOUR = 4;

    // Wert aus System-Property, sonst Umgebungsvariable / .env, sonst Standard
    private static String setting(String property, String env, String fallback) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) value = env(env);
        return value == null || value.isBlank() ? fallback : value;
    }

    /**
     * Liest einen Wert: zuerst die echte Umgebungsvariable (z. B. aus der IntelliJ-Run-Konfiguration),
     * sonst aus der Datei ".env" im Arbeitsverzeichnis (Projektordner) – oder aus der Datei,
     * auf die die Umgebungsvariable BOT_ENV_FILE zeigt. Liefert null, wenn nichts gesetzt ist.
     */
    public static String env(String name) {
        String value = System.getenv(name);
        if (value != null && !value.isBlank()) return value.trim();
        value = EnvFile.VALUES.get(name);
        return value == null || value.isBlank() ? null : value;
    }

    /** Lädt die .env einmal beim ersten Zugriff. */
    private static final class EnvFile {
        static final java.util.Map<String, String> VALUES = load();

        private static java.util.Map<String, String> load() {
            java.util.Map<String, String> map = new java.util.HashMap<>();
            String custom = System.getenv("BOT_ENV_FILE");
            java.nio.file.Path file = java.nio.file.Path.of(custom != null && !custom.isBlank() ? custom : ".env").toAbsolutePath();
            if (!java.nio.file.Files.isRegularFile(file)) {
                System.out.println("[.env] keine Datei gefunden unter " + file + " – nur Umgebungsvariablen werden genutzt.");
                return map;
            }
            try {
                for (String raw : java.nio.file.Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8)) {
                    String line = raw.strip();
                    if (line.startsWith("\uFEFF")) line = line.substring(1);
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    if (line.startsWith("export ")) line = line.substring(7).strip();
                    int eq = line.indexOf('=');
                    if (eq <= 0) continue;
                    String key = line.substring(0, eq).strip();
                    String value = line.substring(eq + 1).strip();
                    if (value.length() >= 2 && ((value.startsWith("\"") && value.endsWith("\""))
                            || (value.startsWith("'") && value.endsWith("'")))) {
                        value = value.substring(1, value.length() - 1);
                    }
                    map.put(key, value);
                }
                System.out.println("[.env] " + map.size() + " Werte geladen aus " + file);
            } catch (java.io.IOException e) {
                System.err.println("[.env] konnte nicht gelesen werden: " + e.getMessage());
            }
            return map;
        }
    }

    /*
     * Passwörter (RCON, LuckPerms) werden mit dem Schlüssel aus der Umgebungsvariable BOT_SECRET_KEY
     * verschlüsselt (siehe Datenbanken/SecretCrypto.java). Der Schlüssel steht absichtlich NICHT hier im Code.
     */
}