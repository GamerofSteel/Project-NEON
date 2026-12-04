package Datenbanken;

import Config.BotConfig;
import Logs.OwnerAlert;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Sichert alle Server-Datenbanken (data/*.db) automatisch einmal am Tag.
 *
 *  - Uhrzeit:      BotConfig.BACKUP_HOUR (Standard 4 Uhr nachts)
 *  - Ziel:         BotConfig.BACKUP_FOLDER/<Datum_Uhrzeit>/  (z. B. backups/2026-11-16_04-00/)
 *  - Aufbewahrung: Backups älter als BotConfig.BACKUP_KEEP_DAYS Tage werden gelöscht
 *  - Von Hand:     /backup (nur Bot-Besitzer)
 *
 * Gesichert wird mit SQLite "VACUUM INTO": eine saubere, vollständige Kopie, auch während der Bot läuft.
 * Passwörter bleiben in der Kopie verschlüsselt – den BOT_SECRET_KEY getrennt aufbewahren!
 * Schlägt ein Backup fehl, bekommt der Bot-Besitzer eine DM.
 */
public final class BackupManager {

    private BackupManager() {}

    private static final DateTimeFormatter FOLDER_NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm");
    private static ScheduledExecutorService scheduler;

    /** Startet das tägliche Backup. */
    public static synchronized void start() {
        if (scheduler != null) return;
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "Backup");
            t.setDaemon(true);
            return t;
        });

        long delay = millisUntilNextRun();
        scheduler.scheduleAtFixedRate(BackupManager::runScheduled, delay, TimeUnit.DAYS.toMillis(1), TimeUnit.MILLISECONDS);
        System.out.println("[Backup] Tägliches Backup um " + BotConfig.BACKUP_HOUR + ":00 Uhr, nächstes in "
                + Duration.ofMillis(delay).toHours() + " Std.");
    }

    /** Stoppt das tägliche Backup (beim Beenden des Bots). */
    public static synchronized void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    private static void runScheduled() {
        try {
            Result result = runBackup();
            System.out.println("[Backup] " + result.files() + " Datenbank(en) gesichert nach " + result.folder());
        } catch (Exception e) {
            OwnerAlert.exception("Backup fehlgeschlagen", e, null);
        }
    }

    /** Ergebnis eines Backups. */
    public record Result(Path folder, int files, int deletedOldBackups) { }

    /** Führt sofort ein Backup aller Server-Datenbanken aus. */
    public static synchronized Result runBackup() throws Exception {
        Path dataFolder = Path.of(BotConfig.DATA_FOLDER);
        Path target = Path.of(BotConfig.BACKUP_FOLDER, LocalDateTime.now().format(FOLDER_NAME));
        Files.createDirectories(target);

        List<Path> databases;
        try (Stream<Path> files = Files.list(dataFolder)) {
            databases = files.filter(p -> p.getFileName().toString().endsWith(".db")).toList();
        }

        int count = 0;
        for (Path database : databases) {
            Path copy = target.resolve(database.getFileName());
            Files.deleteIfExists(copy);
            // Eigene Verbindung nur fürs Backup; "VACUUM INTO" schreibt eine vollständige, saubere Kopie
            try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                 Statement st = connection.createStatement()) {
                st.execute("VACUUM INTO '" + copy.toAbsolutePath().toString().replace("'", "''") + "'");
                count++;
            }
        }

        int deleted = deleteOldBackups();
        return new Result(target, count, deleted);
    }

    // Löscht Backup-Ordner, die älter als BACKUP_KEEP_DAYS Tage sind
    private static int deleteOldBackups() throws Exception {
        Path backups = Path.of(BotConfig.BACKUP_FOLDER);
        if (!Files.isDirectory(backups)) return 0;

        LocalDate oldestToKeep = LocalDate.now().minusDays(BotConfig.BACKUP_KEEP_DAYS);
        int deleted = 0;

        List<Path> folders;
        try (Stream<Path> list = Files.list(backups)) {
            folders = list.filter(Files::isDirectory).toList();
        }
        for (Path folder : folders) {
            String name = folder.getFileName().toString();
            LocalDate date;
            try {
                date = LocalDate.parse(name.substring(0, 10)); // "yyyy-MM-dd..."
            } catch (Exception e) {
                continue; // fremder Ordner, nicht anfassen
            }
            if (date.isBefore(oldestToKeep)) {
                try (Stream<Path> walk = Files.walk(folder)) {
                    for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                        Files.delete(p);
                    }
                }
                deleted++;
            }
        }
        return deleted;
    }

    // Millisekunden bis zur nächsten BACKUP_HOUR
    private static long millisUntilNextRun() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime next = now.withHour(BotConfig.BACKUP_HOUR).withMinute(0).withSecond(0).withNano(0);
        if (!next.isAfter(now)) next = next.plusDays(1);
        return Duration.between(now, next).toMillis();
    }
}