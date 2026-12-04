import Config.BotConfig;
import Datenbanken.BackupManager;
import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Datenbanken.LuckPermsDatabase;
import Datenbanken.SQ_LITE_Database;
import Datenbanken.SecretCrypto;
import Linking.RoleSync;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * Lasttest für den Bot – OHNE Discord. Testet die Teile, die bei vielen Servern und Spielern eng werden:
 *
 *  1. Datenbanken öffnen      viele Discord-Server = viele SQLite-Dateien und offene Dateien
 *  2. Verknüpfungen schreiben /verify bei vielen Spielern
 *  3. Verknüpfungen lesen     /whois, /link-Prüfung, Rang-Sync (getAllLinks) – auch mit mehreren Threads gleichzeitig
 *  4. Einstellungen           GuildSettings lesen/schreiben
 *  5. Verschlüsselung         Passwörter: richtig ver-/entschlüsselt? Klartext NICHT in der Datei? an Server gebunden?
 *                             manipulierte Werte erkannt? Geschwindigkeit. (Ohne BOT_SECRET_KEY: zufälliger Testschlüssel)
 *  6. Arbeitsspeicher         nachdem alles geladen ist
 *  7. Backup                  VACUUM INTO aller Datenbanken
 *  8. Rang-Sync gegen LuckPerms (optional, siehe unten): Sammelabfrage (neu) gegen Einzelabfragen (alt)
 *  9. Rang-Sync & Discord     Abgleich nachspielen: wie viele Anfragen gehen noch an Discord? Wie groß ist der Cache?
 *
 * Alles läuft in einem eigenen Ordner ("loadtest-data", "loadtest-backups") – die echten Datenbanken in "data"
 * werden NICHT angefasst. Am Ende wird der Ordner gelöscht (außer mit dem Argument "--keep").
 *
 * Starten in IntelliJ: Rechtsklick auf diese Datei → Run 'LoadTest.main()'.
 * Größe ändern: Run → Edit Configurations → Program arguments, z. B.:   guilds=500 links=2000 threads=16
 *
 * Test 8 (LuckPerms) – zwei Möglichkeiten, Werte in loadtest.env:
 *   a) Echte LuckPerms-Datenbank, NUR LESEN:
 *        LOADTEST_LP_HOST, _PORT, _DB, _USER, _PASSWORD, _PREFIX, _PLAYERS (wie viele Spieler, Standard 500)
 *   b) Test-Datenbank mit ERZEUGTEN Spielern (z. B. 10.000), zusätzlich LOADTEST_LP_GENERATE=true:
 *        Legt eigene Tabellen "loadtest_lp_players" / "loadtest_lp_user_permissions" an, füllt sie mit Testspielern
 *        und löscht sie am Ende wieder. Andere Tabellen werden nicht angefasst. Braucht einen Benutzer mit
 *        CREATE/DROP-Rechten – am besten eine lokale MariaDB (z. B. per Docker), NICHT die echte Datenbank.
 *
 * Liegt unter src/test/java – kommt also nicht mit in die DiscordBot.jar.
 */
public class LoadTest {

    // Standardgröße (mit Argumenten änderbar)
    private static int guilds = 200;          // Discord-Server
    private static int linksPerGuild = 500;   // verknüpfte Spieler pro Server
    private static int threads = 8;           // gleichzeitige Zugriffe in Test 3
    private static boolean keep = false;
    private static boolean testKey = false;   // zufälliger Testschlüssel statt BOT_SECRET_KEY

    private static final String DATA = "loadtest-data";
    private static final String BACKUPS = "loadtest-backups";
    private static final long GUILD_ID_BASE = 900_000_000_000_000_000L;

    private static final List<String[]> RESULTS = new ArrayList<>(); // {Test, Ergebnis, Bewertung}

    public static void main(String[] args) throws Exception {
        for (String arg : args) {
            String[] kv = arg.split("=", 2);
            switch (kv[0]) {
                case "guilds" -> guilds = Integer.parseInt(kv[1]);
                case "links" -> linksPerGuild = Integer.parseInt(kv[1]);
                case "threads" -> threads = Integer.parseInt(kv[1]);
                case "--keep" -> keep = true;
                default -> System.err.println("Unbekanntes Argument: " + arg);
            }
        }

        // Ohne BOT_SECRET_KEY: zufälliger Testschlüssel, damit die Verschlüsselung immer mitgetestet wird
        // (muss gesetzt sein, BEVOR SecretCrypto geladen wird)
        String envKey = System.getenv("BOT_SECRET_KEY");
        if (envKey == null || envKey.isBlank()) {
            byte[] key = new byte[32];
            new java.security.SecureRandom().nextBytes(key);
            System.setProperty("bot.secretKey", java.util.Base64.getEncoder().encodeToString(key));
            testKey = true;
        }

        // Eigene Ordner benutzen, BEVOR BotConfig geladen wird
        System.setProperty("bot.dataFolder", DATA);
        System.setProperty("bot.backupFolder", BACKUPS);
        deleteFolder(Path.of(DATA));
        deleteFolder(Path.of(BACKUPS));

        line();
        System.out.println("LASTTEST " + BotConfig.BOT_NAME);
        System.out.printf(Locale.ROOT, "%d Server × %d Spieler = %,d Verknüpfungen · %d Threads%n",
                guilds, linksPerGuild, (long) guilds * linksPerGuild, threads);
        System.out.println("Datenordner: " + Path.of(BotConfig.DATA_FOLDER).toAbsolutePath());
        line();

        if (!BotConfig.DATA_FOLDER.equals(DATA)) {
            System.err.println("Abbruch: BotConfig benutzt nicht den Testordner (" + BotConfig.DATA_FOLDER + ").");
            return;
        }
        SQ_LITE_Database.init();

        List<String> ids = new ArrayList<>();
        for (int i = 0; i < guilds; i++) ids.add(String.valueOf(GUILD_ID_BASE + i));

        try {
            testOpenDatabases(ids);
            Map<String, List<String>> discordIds = testWriteLinks(ids);
            testReadLinks(ids, discordIds);
            testSettings(ids);
            testEncryption(ids);
            testMemory();
            testBackup();
            testLuckPerms();
            estimateDiscord();
        } finally {
            SQ_LITE_Database.closeAll();
            if (!keep) {
                deleteFolder(Path.of(DATA));
                deleteFolder(Path.of(BACKUPS));
            }
        }

        printSummary();
    }

    // ------------------------------------------------------------------ 1. Datenbanken öffnen

    private static void testOpenDatabases(List<String> ids) {
        header("1. Datenbanken öffnen");
        long fdBefore = openFiles();
        long start = System.nanoTime();
        for (String id : ids) SQ_LITE_Database.connection(id);
        double ms = ms(start);
        long fdAfter = openFiles();
        long maxFd = maxFiles();

        System.out.printf(Locale.ROOT, "%d Datenbanken in %.0f ms (%.1f ms pro Server)%n", ids.size(), ms, ms / ids.size());
        String verdict;
        if (fdAfter >= 0 && maxFd > 0) {
            double perGuild = (double) (fdAfter - fdBefore) / ids.size();
            long possible = (long) ((maxFd - fdBefore) / Math.max(perGuild, 0.01));
            System.out.printf(Locale.ROOT, "Offene Dateien: %d → %d (%.1f pro Server), Limit des Systems: %d%n",
                    fdBefore, fdAfter, perGuild, maxFd);
            System.out.printf(Locale.ROOT, "→ Mit diesem Limit wären etwa %,d Server möglich%n", possible);
            verdict = possible < 1000
                    ? "⚠️ Datei-Limit reicht nur für ~" + possible + " Server (auf dem VPS LimitNOFILE erhöhen)"
                    : "✅ reicht für ~" + String.format(Locale.ROOT, "%,d", possible) + " Server";
        } else {
            verdict = "ℹ️ Anzahl offener Dateien auf diesem System nicht messbar";
        }
        result("Datenbanken öffnen", String.format(Locale.ROOT, "%.1f ms/Server", ms / ids.size()), verdict);
    }

    // ------------------------------------------------------------------ 2. Verknüpfungen schreiben

    private static Map<String, List<String>> testWriteLinks(List<String> ids) {
        header("2. Verknüpfungen schreiben (/verify)");
        Map<String, List<String>> discordIds = new HashMap<>();
        long total = (long) ids.size() * linksPerGuild;
        long done = 0;
        long start = System.nanoTime();
        long lastPrint = start;

        for (int g = 0; g < ids.size(); g++) {
            String gid = ids.get(g);
            List<String> users = new ArrayList<>(linksPerGuild);
            for (int i = 0; i < linksPerGuild; i++) {
                // eindeutige, Discord-ähnliche IDs
                String discordId = String.valueOf(100_000_000_000_000_000L + (long) g * 10_000_000L + i);
                SQ_LITE_Database.saveLink(gid, discordId, UUID.randomUUID().toString(), "Spieler" + i);
                users.add(discordId);
                done++;
            }
            discordIds.put(gid, users);
            if (System.nanoTime() - lastPrint > 5_000_000_000L) {
                lastPrint = System.nanoTime();
                System.out.printf(Locale.ROOT, "  … %,d / %,d%n", done, total);
            }
        }
        double ms = ms(start);
        double perSecond = done / (ms / 1000.0);
        System.out.printf(Locale.ROOT, "%,d Verknüpfungen in %.1f s → %,.0f pro Sekunde (%.2f ms pro /verify)%n",
                done, ms / 1000, perSecond, ms / done);
        result("Verknüpfungen schreiben", String.format(Locale.ROOT, "%,.0f/s", perSecond),
                perSecond > 200 ? "✅ /verify ist nie der Engpass" : "⚠️ langsam – Festplatte prüfen");
        return discordIds;
    }

    // ------------------------------------------------------------------ 3. Verknüpfungen lesen

    private static void testReadLinks(List<String> ids, Map<String, List<String>> discordIds) throws Exception {
        header("3. Verknüpfungen lesen");
        Random random = new Random(7);

        // Einzelne Abfragen (/link prüft, /whois, /unlink)
        int lookups = 50_000;
        long start = System.nanoTime();
        for (int i = 0; i < lookups; i++) {
            String gid = ids.get(random.nextInt(ids.size()));
            List<String> users = discordIds.get(gid);
            SQ_LITE_Database.getLinkByDiscord(gid, users.get(random.nextInt(users.size())));
        }
        double single = lookups / (ms(start) / 1000.0);
        System.out.printf(Locale.ROOT, "1 Thread:  %,.0f Abfragen pro Sekunde%n", single);

        // Gleichzeitig aus mehreren Threads (viele Befehle zur selben Zeit)
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        AtomicLong count = new AtomicLong();
        start = System.nanoTime();
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int seed = t;
            futures.add(pool.submit(() -> {
                Random r = new Random(seed);
                for (int i = 0; i < lookups / threads; i++) {
                    String gid = ids.get(r.nextInt(ids.size()));
                    List<String> users = discordIds.get(gid);
                    SQ_LITE_Database.getLinkByDiscord(gid, users.get(r.nextInt(users.size())));
                    count.incrementAndGet();
                }
            }));
        }
        for (Future<?> f : futures) f.get();
        pool.shutdown();
        double multi = count.get() / (ms(start) / 1000.0);
        System.out.printf(Locale.ROOT, "%d Threads: %,.0f Abfragen pro Sekunde (%.1fx)%n", threads, multi, multi / single);
        if (multi < single * 1.3) {
            System.out.println("→ Mehr Threads bringen kaum etwas: alle Datenbank-Zugriffe laufen über EINE Sperre "
                    + "(synchronized in SQ_LITE_Database).");
        }

        // Alle Verknüpfungen eines Servers (macht der Rang-Sync alle 5 Minuten)
        start = System.nanoTime();
        long rows = 0;
        for (String gid : ids) rows += SQ_LITE_Database.getAllLinks(gid).size();
        double allMs = ms(start);
        System.out.printf(Locale.ROOT, "getAllLinks für alle %d Server (%,d Zeilen): %.0f ms%n", ids.size(), rows, allMs);

        result("Verknüpfungen lesen", String.format(Locale.ROOT, "%,.0f/s (1 Thread), %,.0f/s (%d Threads)", single, multi, threads),
                single > 2000 ? "✅ schnell genug" : "⚠️ langsam");
        result("Rang-Sync: Links laden", String.format(Locale.ROOT, "%.0f ms für alle Server", allMs),
                allMs < 5000 ? "✅ kein Engpass" : "⚠️ dauert spürbar");
    }

    // ------------------------------------------------------------------ 4. Einstellungen

    private static void testSettings(List<String> ids) {
        header("4. Einstellungen (GuildSettings)");
        long start = System.nanoTime();
        for (String gid : ids) {
            GuildSettings.set(gid, Key.PROJECT_NAME, "Lasttest " + gid.substring(gid.length() - 4));
            GuildSettings.set(gid, Key.LOG_CHANNEL, "123456789012345678");
            GuildSettings.set(gid, Key.MC_STATUS_ADDRESS, "127.0.0.1:25565");
            GuildSettings.setRaw(gid, "rank_mapping", "default=1,vip=2,mvp=3,team=4");
            GuildSettings.set(gid, Key.RCON_PASSWORD, "geheim-" + gid);
        }
        double writeMs = ms(start) / (ids.size() * 5.0);

        int reads = 200_000;
        Random random = new Random(3);
        start = System.nanoTime();
        for (int i = 0; i < reads; i++) {
            String gid = ids.get(random.nextInt(ids.size()));
            GuildSettings.get(gid, Key.LOG_CHANNEL);
            RoleSync.rankMapping(gid);
        }
        double readPerSecond = reads / (ms(start) / 1000.0);


        System.out.printf(Locale.ROOT, "Schreiben: %.2f ms pro Einstellung%n", writeMs);
        System.out.printf(Locale.ROOT, "Lesen:     %,.0f pro Sekunde (aus dem Zwischenspeicher)%n", readPerSecond);

        result("Einstellungen", String.format(Locale.ROOT, "%,.0f Lesezugriffe/s", readPerSecond),
                readPerSecond > 100_000 ? "✅ kein Engpass" : "⚠️ langsamer als erwartet");
    }

    // ------------------------------------------------------------------ 5. Verschlüsselung

    private static void testEncryption(List<String> ids) throws Exception {
        header("5. Verschlüsselung der Passwörter");
        System.out.println(testKey
                ? "Schlüssel: zufälliger Testschlüssel (BOT_SECRET_KEY ist nicht gesetzt)"
                : "Schlüssel: BOT_SECRET_KEY aus der Umgebung");
        if (!SecretCrypto.isAvailable()) {
            result("Verschlüsselung", "kein Schlüssel", "❌ SecretCrypto hat keinen Schlüssel geladen");
            return;
        }
        List<String> failures = new ArrayList<>();
        String setting = Key.RCON_PASSWORD.key();

        // a) Richtig ver- und entschlüsselt (inkl. Sonderzeichen)
        int rounds = 20_000;
        long start = System.nanoTime();
        for (int i = 0; i < rounds; i++) {
            String gid = ids.get(i % ids.size());
            String plain = "Pässwört#" + i + " äöü€ 🔒";
            String enc = SecretCrypto.encrypt(gid, setting, plain);
            if (!plain.equals(SecretCrypto.decrypt(gid, setting, enc))) {
                failures.add("Ver-/Entschlüsseln liefert falschen Wert");
                break;
            }
        }
        double perSecond = rounds / (ms(start) / 1000.0);
        System.out.printf(Locale.ROOT, "a) %,d× verschlüsseln + entschlüsseln: %,.0f pro Sekunde%n", rounds, perSecond);

        // b) Gespeicherte Passwörter sind verschlüsselt – und der Klartext steht NICHT in der Datenbank-Datei
        int notEncrypted = 0;
        for (String gid : ids) {
            String raw = GuildSettings.getRaw(gid, setting);
            if (raw == null || !SecretCrypto.isEncrypted(raw) || raw.contains("geheim-")) notEncrypted++;
            if (!("geheim-" + gid).equals(GuildSettings.get(gid, Key.RCON_PASSWORD))) {
                failures.add("GuildSettings.get liefert für " + gid + " nicht das richtige Passwort");
                break;
            }
        }
        SQ_LITE_Database.closeAll(); // alles in die Dateien schreiben
        int filesWithPlaintext = 0;
        try (Stream<Path> files = Files.list(Path.of(BotConfig.DATA_FOLDER))) {
            for (Path file : files.toList()) {
                String content = new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.ISO_8859_1);
                if (content.contains("geheim-")) filesWithPlaintext++;
            }
        }
        System.out.printf(Locale.ROOT, "b) verschlüsselt gespeichert: %d/%d Server · Klartext in Dateien gefunden: %d%n",
                ids.size() - notEncrypted, ids.size(), filesWithPlaintext);
        if (notEncrypted > 0) failures.add(notEncrypted + " Passwörter sind NICHT verschlüsselt gespeichert");
        if (filesWithPlaintext > 0) failures.add("Klartext-Passwort in " + filesWithPlaintext + " Datei(en) gefunden");

        // c) An Server und Einstellung gebunden: kopierter Wert lässt sich woanders NICHT entschlüsseln
        String gidA = ids.get(0);
        String gidB = ids.get(Math.min(1, ids.size() - 1));
        String encA = SecretCrypto.encrypt(gidA, setting, "nur-fuer-A");
        // Diese Versuche MÜSSEN scheitern – die Fehlermeldungen von SecretCrypto dabei ausblenden
        boolean otherGuild = gidA.equals(gidB) || quiet(() -> SecretCrypto.decrypt(gidB, setting, encA)) == null;
        boolean otherSetting = quiet(() -> SecretCrypto.decrypt(gidA, Key.LP_DB_PASSWORD.key(), encA)) == null;
        System.out.println("c) Kopie auf anderen Server/andere Einstellung abgelehnt: "
                + (otherGuild && otherSetting ? "ja" : "NEIN"));
        if (!otherGuild || !otherSetting) failures.add("verschlüsselter Wert lässt sich auf einem anderen Server/Feld lesen");

        // d) Manipulation wird erkannt
        int idx = encA.length() / 2; // ein Zeichen mitten im verschlüsselten Teil ändern
        String tampered = encA.substring(0, idx) + (encA.charAt(idx) == 'A' ? 'B' : 'A') + encA.substring(idx + 1);
        boolean tamperDetected = quiet(() -> SecretCrypto.decrypt(gidA, setting, tampered)) == null;
        System.out.println("d) manipulierter Wert erkannt: " + (tamperDetected ? "ja" : "NEIN"));
        if (!tamperDetected) failures.add("manipulierter Wert wurde nicht erkannt");

        // e) Gleiches Passwort ergibt jedes Mal einen anderen verschlüsselten Text (zufälliger IV)
        boolean differs = !SecretCrypto.encrypt(gidA, setting, "x").equals(SecretCrypto.encrypt(gidA, setting, "x"));
        System.out.println("e) gleiches Passwort → unterschiedlicher Text: " + (differs ? "ja" : "NEIN"));
        if (!differs) failures.add("gleiches Passwort ergibt gleichen verschlüsselten Text");

        // f) Falscher Schlüssel: nicht prüfbar ohne zweiten Prozess – Hinweis
        System.out.println("-# Ein falscher BOT_SECRET_KEY führt dazu, dass Passwörter nicht mehr lesbar sind "
                + "(/setup check meldet dann RCON/LuckPerms-Fehler).");

        if (failures.isEmpty()) {
            result("Verschlüsselung", String.format(Locale.ROOT, "%,.0f/s, alle Prüfungen ok", perSecond),
                    "✅ sicher gespeichert" + (testKey ? " (mit Testschlüssel)" : ""));
        } else {
            for (String f : failures) System.out.println("❌ " + f);
            result("Verschlüsselung", failures.size() + " Fehler", "❌ " + failures.get(0));
        }
    }

    // ------------------------------------------------------------------ 6. Arbeitsspeicher

    private static void testMemory() {
        header("6. Arbeitsspeicher");
        Runtime rt = Runtime.getRuntime();
        System.gc();
        long used = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        long max = rt.maxMemory() / (1024 * 1024);
        System.out.printf(Locale.ROOT, "Belegt: %d MB von max. %d MB (%d Server mit geladenen Einstellungen)%n", used, max, guilds);
        System.out.println("-# Dazu kommen im echten Betrieb JDA (Cache aller Server/Mitglieder, ca. 50–300 MB) "
                + "und der Moderations-Log-Speicher (max. 20.000 Nachrichten, ca. 10–20 MB).");
        result("Arbeitsspeicher (ohne JDA)", used + " MB", used < max / 2 ? "✅ genug Luft" : "⚠️ knapp – mehr RAM geben (-Xmx)");
    }

    // ------------------------------------------------------------------ 7. Backup

    private static void testBackup() throws Exception {
        header("7. Backup aller Datenbanken");
        long start = System.nanoTime();
        BackupManager.Result backup = BackupManager.runBackup();
        double s = ms(start) / 1000;
        long size;
        try (Stream<Path> files = Files.walk(backup.folder())) {
            size = files.filter(Files::isRegularFile).mapToLong(p -> p.toFile().length()).sum();
        }
        System.out.printf(Locale.ROOT, "%d Datenbanken in %.1f s gesichert (%.1f MB)%n", backup.files(), s, size / 1048576.0);
        result("Backup", String.format(Locale.ROOT, "%.1f s, %.1f MB", s, size / 1048576.0),
                s < 60 ? "✅ unkritisch (läuft nachts)" : "⚠️ dauert lange");
    }

    // ------------------------------------------------------------------ 8. Rang-Sync gegen LuckPerms

    private static final String GEN_PREFIX = "loadtest_lp_";

    private static void testLuckPerms() throws Exception {
        header("8. Rang-Sync gegen LuckPerms");
        String host = System.getenv("LOADTEST_LP_HOST");
        if (host == null || host.isBlank()) {
            System.out.println("Übersprungen – keine Datenbank angegeben (LOADTEST_LP_* in loadtest.env).");
            result("Rang-Sync LuckPerms", "übersprungen", "ℹ️ LOADTEST_LP_* setzen, um ihn zu messen");
            return;
        }
        boolean generate = "true".equalsIgnoreCase(env("LOADTEST_LP_GENERATE", "false"));
        String port = env("LOADTEST_LP_PORT", "3306");
        String db = env("LOADTEST_LP_DB", "luckperms");
        String user = env("LOADTEST_LP_USER", "");
        String password = env("LOADTEST_LP_PASSWORD", "");
        String prefix = generate ? GEN_PREFIX : env("LOADTEST_LP_PREFIX", "luckperms_");
        int players = Integer.parseInt(env("LOADTEST_LP_PLAYERS", generate ? "5000" : "500"));
        if (!prefix.matches("[A-Za-z0-9_]*")) throw new IllegalArgumentException("Ungültiger Präfix");

        String url = "jdbc:mysql://" + host + ":" + port + "/" + db
                + "?connectTimeout=5000&socketTimeout=60000&allowPublicKeyRetrieval=true&useSSL=false"
                + "&rewriteBatchedStatements=true";

        // Testserver, der auf diese Datenbank zeigt (Passwort wird dabei verschlüsselt gespeichert)
        String gid = String.valueOf(GUILD_ID_BASE - 1);
        GuildSettings.set(gid, Key.LP_DB_HOST, host);
        GuildSettings.set(gid, Key.LP_DB_PORT, port);
        GuildSettings.set(gid, Key.LP_DB_NAME, db);
        GuildSettings.set(gid, Key.LP_DB_USER, user);
        GuildSettings.set(gid, Key.LP_DB_PASSWORD, password);
        GuildSettings.set(gid, Key.LP_TABLE_PREFIX, prefix);
        boolean passwordEncrypted = SecretCrypto.isEncrypted(GuildSettings.getRaw(gid, Key.LP_DB_PASSWORD.key()));
        System.out.println("Modus: " + (generate ? "erzeugte Testspieler (Tabellen " + GEN_PREFIX + "*)" : "echte Datenbank, nur lesen")
                + " · Passwort verschlüsselt gespeichert: " + (passwordEncrypted ? "ja" : "nein"));

        List<String> uuids = new ArrayList<>();
        try {
            if (generate) {
                double genS = generatePlayers(url, user, password, players, uuids);
                System.out.printf(Locale.ROOT, "%,d Testspieler mit Gruppen angelegt (%.1f s)%n", uuids.size(), genS);
            } else {
                try (Connection con = DriverManager.getConnection(url, user, password);
                     PreparedStatement ps = con.prepareStatement("SELECT uuid FROM " + prefix + "players LIMIT ?")) {
                    ps.setInt(1, players);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) uuids.add(rs.getString(1));
                    }
                }
            }
            if (uuids.isEmpty()) {
                System.out.println("Keine Spieler in der Datenbank gefunden.");
                result("Rang-Sync LuckPerms", "keine Spieler", "ℹ️");
                return;
            }

            // Spieler im Testserver verknüpfen – wie nach /verify
            for (int i = 0; i < uuids.size(); i++) {
                SQ_LITE_Database.saveLink(gid, String.valueOf(200_000_000_000_000_000L + i), uuids.get(i), "LP" + i);
            }

            List<SQ_LITE_Database.Link> links = SQ_LITE_Database.getAllLinks(gid);
            List<String> linkedUuids = links.stream().map(SQ_LITE_Database.Link::uuid).toList();

            // NEU (so macht es der Rang-Sync jetzt): EINE Verbindung, Sammelabfrage in Blöcken
            long start = System.nanoTime();
            Map<String, Set<String>> batch = LuckPermsDatabase.getGroupsBatch(gid, linkedUuids);
            double batchMs = ms(start);
            Map<String, Integer> groupCount = new HashMap<>();
            for (Set<String> g : batch.values()) for (String name : g) groupCount.merge(name, 1, Integer::sum);
            System.out.printf(Locale.ROOT, "NEU – Sammelabfrage:             %,d Spieler in %.0f ms%n", batch.size(), batchMs);
            System.out.println("Gruppen gefunden: " + groupCount);
            if (generate && groupCount.containsKey("alt")) {
                System.out.println("❌ Abgelaufene Gruppe \"alt\" wurde mitgezählt!");
            }

            // ALT zum Vergleich: pro Spieler eine eigene Verbindung (höchstens 1.000, sonst dauert der Test zu lange)
            int sample = Math.min(links.size(), 1000);
            start = System.nanoTime();
            int errors = 0, mismatches = 0;
            for (int i = 0; i < sample; i++) {
                String uuid = linkedUuids.get(i);
                try {
                    Set<String> single = LuckPermsDatabase.getGroups(gid, uuid);
                    if (!single.equals(batch.getOrDefault(uuid, Set.of()))) mismatches++;
                } catch (Exception e) {
                    if (errors++ == 0) System.out.println("Erster Fehler: " + e.getMessage());
                }
            }
            double perUserMs = ms(start) / sample;
            System.out.printf(Locale.ROOT, "ALT – 1 Verbindung pro Spieler:  %.1f ms pro Spieler → für %,d Spieler ca. %.1f s%n",
                    perUserMs, links.size(), perUserMs * links.size() / 1000);
            System.out.printf(Locale.ROOT, "→ Sammelabfrage ist ca. %.0fx schneller%n", perUserMs * links.size() / Math.max(batchMs, 1));
            System.out.println("Gleiches Ergebnis wie einzeln abgefragt: " + (mismatches == 0 ? "ja" : "NEIN (" + mismatches + " Unterschiede)"));

            String verdict;
            if (errors > 0) verdict = "❌ " + errors + " Fehler beim Abfragen";
            else if (mismatches > 0) verdict = "❌ Sammelabfrage liefert andere Gruppen als einzeln";
            else if (generate && groupCount.containsKey("alt")) verdict = "❌ abgelaufene Ränge werden mitgezählt";
            else verdict = batchMs < 10_000 ? "✅ schnell genug für jeden Durchlauf" : "⚠️ Sammelabfrage dauert über 10 s";
            result("Rang-Sync LuckPerms", String.format(Locale.ROOT, "%,d Spieler in %.0f ms (alt: %.1f ms/Spieler)",
                    batch.size(), batchMs, perUserMs), verdict);
        } finally {
            if (generate && !keep) {
                try (Connection con = DriverManager.getConnection(url, user, password);
                     java.sql.Statement st = con.createStatement()) {
                    st.execute("DROP TABLE IF EXISTS " + GEN_PREFIX + "user_permissions");
                    st.execute("DROP TABLE IF EXISTS " + GEN_PREFIX + "players");
                    System.out.println("Testtabellen " + GEN_PREFIX + "* wieder gelöscht.");
                } catch (Exception e) {
                    System.out.println("⚠️ Testtabellen konnten nicht gelöscht werden: " + e.getMessage());
                }
            }
        }
    }

    // Legt die Testtabellen (gleicher Aufbau wie bei LuckPerms) an und füllt sie mit Spielern und Gruppen
    private static double generatePlayers(String url, String user, String password, int players, List<String> uuids)
            throws Exception {
        long start = System.nanoTime();
        String[] groups = {"default", "vip", "mvp", "elite", "team", "admin"};
        int[] weights = {60, 20, 10, 6, 3, 1}; // so verteilt wie auf echten Servern
        Random random = new Random(11);

        try (Connection con = DriverManager.getConnection(url, user, password);
             java.sql.Statement st = con.createStatement()) {
            st.execute("DROP TABLE IF EXISTS " + GEN_PREFIX + "user_permissions");
            st.execute("DROP TABLE IF EXISTS " + GEN_PREFIX + "players");
            st.execute("CREATE TABLE " + GEN_PREFIX + "players (uuid VARCHAR(36) NOT NULL PRIMARY KEY, "
                    + "username VARCHAR(16) NOT NULL, primary_group VARCHAR(36) NOT NULL, KEY (username))");
            st.execute("CREATE TABLE " + GEN_PREFIX + "user_permissions (id INT AUTO_INCREMENT PRIMARY KEY, "
                    + "uuid VARCHAR(36) NOT NULL, permission VARCHAR(200) NOT NULL, value BOOL NOT NULL, "
                    + "server VARCHAR(36) NOT NULL DEFAULT 'global', world VARCHAR(64) NOT NULL DEFAULT 'global', "
                    + "expiry BIGINT NOT NULL DEFAULT 0, contexts VARCHAR(200) NOT NULL DEFAULT '{}', KEY (uuid))");

            con.setAutoCommit(false);
            try (PreparedStatement pp = con.prepareStatement("INSERT INTO " + GEN_PREFIX + "players VALUES (?, ?, ?)");
                 PreparedStatement up = con.prepareStatement("INSERT INTO " + GEN_PREFIX
                         + "user_permissions (uuid, permission, value, expiry) VALUES (?, ?, 1, ?)")) {
                for (int i = 0; i < players; i++) {
                    String uuid = UUID.randomUUID().toString();
                    String group = pick(groups, weights, random);
                    pp.setString(1, uuid);
                    pp.setString(2, "spieler" + i);
                    pp.setString(3, group);
                    pp.addBatch();
                    // Jeder hat "default" + ggf. einen höheren Rang, manche zusätzlich ein normales Recht
                    up.setString(1, uuid); up.setString(2, "group.default"); up.setLong(3, 0); up.addBatch();
                    if (!group.equals("default")) {
                        up.setString(1, uuid); up.setString(2, "group." + group); up.setLong(3, 0); up.addBatch();
                    }
                    if (i % 10 == 0) { // abgelaufener Rang – darf NICHT zählen
                        up.setString(1, uuid); up.setString(2, "group.alt"); up.setLong(3, 1); up.addBatch();
                    }
                    if (i % 3 == 0) {
                        up.setString(1, uuid); up.setString(2, "essentials.home"); up.setLong(3, 0); up.addBatch();
                    }
                    uuids.add(uuid);
                    if (i % 1000 == 999) {
                        pp.executeBatch();
                        up.executeBatch();
                    }
                }
                pp.executeBatch();
                up.executeBatch();
            }
            con.commit();
        }
        return ms(start) / 1000;
    }

    private static String pick(String[] values, int[] weights, Random random) {
        int total = 0;
        for (int w : weights) total += w;
        int r = random.nextInt(total);
        for (int i = 0; i < values.length; i++) {
            r -= weights[i];
            if (r < 0) return values[i];
        }
        return values[0];
    }

    // ------------------------------------------------------------------ 9. Discord-Anfragen abschätzen

    private static void estimateDiscord() {
        header("9. Rang-Sync: Discord-Anfragen und Speicher");
        long links = (long) guilds * linksPerGuild;

        // Den Sync-Durchlauf nachspielen (ohne Discord): wie viele Mitglieder brauchen eine Änderung?
        // Annahme wie im echten Betrieb: zwischen zwei Durchläufen (5 Min.) ändert sich bei ~0,5 % der Spieler der Rang.
        Map<String, String> ranks = Map.of("default", "1", "vip", "2", "mvp", "3", "team", "4");
        String[] groupNames = {"default", "vip", "mvp", "team"};
        Random random = new Random(5);
        long start = System.nanoTime();
        long changes = 0;
        for (long i = 0; i < links; i++) {
            String group = groupNames[random.nextInt(groupNames.length)];
            Set<String> current = group.equals("default") ? Set.of("default") : Set.of("default", group);
            Set<String> before = random.nextInt(1000) < 5 ? Set.of("default") : current;
            Set<String> hasRoles = RoleSync.wantedRoles(before, ranks, "9");
            Set<String> wanted = RoleSync.wantedRoles(current, ranks, "9");
            if (!hasRoles.equals(wanted)) changes++; // nur dann geht eine Anfrage an Discord
        }
        double computeMs = ms(start);

        double oldSeconds = links / 50.0;     // alt: 1 Anfrage pro Spieler (retrieveMemberById), ~50/s pro Bot
        double newSeconds = changes / 50.0;   // neu: nur Änderungen, 1 Anfrage pro Mitglied
        long cacheMb = Math.max(1, links * 1536 / (1024 * 1024)); // ~1,5 KB pro Mitglied im Cache

        System.out.printf(Locale.ROOT, "ALT: %,d Anfragen pro Durchlauf → mindestens %.0f s%n", links, oldSeconds);
        System.out.printf(Locale.ROOT, "NEU: %,d Anfragen pro Durchlauf (nur Änderungen) → ca. %.1f s · Abgleich selbst: %.0f ms%n",
                changes, newSeconds, computeMs);
        System.out.printf(Locale.ROOT, "Mitglieder-Cache: ca. %,d MB für %,d Mitglieder%n", cacheMb, links);
        System.out.println("-# Annahme: ~0,5 % Rangänderungen pro Durchlauf. Nach dem ersten Start (alle bekommen ihre "
                + "Rollen) können es einmalig mehr sein – die arbeitet JDA dann nach und nach ab.");

        String verdict = newSeconds < 60 ? "✅ ok"
                : newSeconds < 300 ? "⚠️ viele Änderungen – Durchlauf dauert spürbar"
                : "❌ Durchlauf länger als 5 Minuten";
        result("Rang-Sync: Discord-Anfragen", String.format(Locale.ROOT, "%,d statt %,d pro Durchlauf (~%.0f s)",
                changes, links, newSeconds), verdict);
        result("Mitglieder-Cache (JDA)", String.format(Locale.ROOT, "~%,d MB", cacheMb),
                cacheMb < 512 ? "✅ passt auf einen kleinen VPS" : "⚠️ mehr RAM einplanen (-Xmx)");
    }

    // ------------------------------------------------------------------ Ausgabe

    private static void printSummary() {
        line();
        System.out.println("ZUSAMMENFASSUNG");
        line();
        int w1 = RESULTS.stream().mapToInt(r -> r[0].length()).max().orElse(10);
        int w2 = RESULTS.stream().mapToInt(r -> r[1].length()).max().orElse(10);
        for (String[] r : RESULTS) {
            System.out.printf("%-" + w1 + "s  %-" + w2 + "s  %s%n", r[0], r[1], r[2]);
        }
        line();
        System.out.println(keep ? "Testdaten liegen in " + Path.of(DATA).toAbsolutePath() : "Testdaten wurden gelöscht.");
    }

    private static void header(String title) {
        System.out.println();
        System.out.println("── " + title + " " + "─".repeat(Math.max(0, 60 - title.length())));
    }

    private static void line() {
        System.out.println("═".repeat(72));
    }

    private static void result(String test, String value, String verdict) {
        RESULTS.add(new String[]{test, value, verdict});
    }

    // Führt etwas aus, ohne dass dabei Fehlermeldungen (System.err) erscheinen – für Versuche, die scheitern SOLLEN
    private static <T> T quiet(java.util.function.Supplier<T> action) {
        java.io.PrintStream original = System.err;
        System.setErr(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
        try {
            return action.get();
        } finally {
            System.setErr(original);
        }
    }

    private static double ms(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000.0;
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    // Offene Dateien dieses Prozesses (nur Linux/macOS), -1 wenn nicht messbar
    private static long openFiles() {
        OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        if (os instanceof com.sun.management.UnixOperatingSystemMXBean unix) return unix.getOpenFileDescriptorCount();
        return -1;
    }

    private static long maxFiles() {
        OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        if (os instanceof com.sun.management.UnixOperatingSystemMXBean unix) return unix.getMaxFileDescriptorCount();
        return -1;
    }

    private static void deleteFolder(Path folder) throws IOException {
        if (!Files.exists(folder)) return;
        try (Stream<Path> walk = Files.walk(folder)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
        }
    }
}