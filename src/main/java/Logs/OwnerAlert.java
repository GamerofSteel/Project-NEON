package Logs;

import Config.BotConfig;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.User;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Schickt dem Bot-Besitzer (BotConfig.OWNER_ID) eine DM bei Fehlern, beim Start und beim Beenden.
 * So merkst du Probleme auf allen Servern, ohne in die Konsole schauen zu müssen.
 *
 * Schutz vor DM-Spam:
 *  - gleiche Meldung (gleicher Titel + Server) höchstens einmal pro Stunde, Wiederholungen werden mitgezählt
 *  - insgesamt höchstens MAX_PER_HOUR DMs pro Stunde
 *
 * Damit die DMs ankommen, musst du mit dem Bot mindestens einen Server teilen und DMs von Server-Mitgliedern erlauben.
 */
public final class OwnerAlert {

    private OwnerAlert() {}

    private static final long DEDUPE_MS = TimeUnit.HOURS.toMillis(1);
    private static final int MAX_PER_HOUR = 20;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss");

    private static volatile JDA jda;

    // Schlüssel -> Zeitpunkt der letzten DM bzw. Anzahl unterdrückter Wiederholungen
    private static final Map<String, Long> LAST_SENT = new ConcurrentHashMap<>();
    private static final Map<String, Integer> SUPPRESSED = new ConcurrentHashMap<>();
    private static final Deque<Long> SENT_TIMES = new ArrayDeque<>();

    /** Einmal nach dem Start aufrufen (vorher werden Meldungen nur in die Konsole geschrieben). */
    public static void init(JDA instance) {
        jda = instance;
    }

    // ------------------------------------------------------------------ Meldungen

    /** Info-Nachricht (z. B. "Bot gestartet") – ohne Spamschutz. */
    public static void info(String text) {
        send(null, text);
    }

    /** Fehler ohne Exception, z. B. "LuckPerms-Datenbank nicht erreichbar". */
    public static void error(String title, String details, Guild guild) {
        String key = title + "|" + (guild == null ? "-" : guild.getId());
        send(key, format(title, details, guild));
    }

    /** Fehler mit Exception (Stacktrace wird gekürzt mitgeschickt). */
    public static void exception(String title, Throwable error, Guild guild) {
        String key = title + "|" + error.getClass().getName() + "|" + (guild == null ? "-" : guild.getId());
        send(key, format(title, shortStackTrace(error), guild));
    }

    /**
     * Schickt eine Nachricht sofort und wartet darauf (höchstens ein paar Sekunden).
     * Nur für das Beenden des Bots gedacht – danach ist JDA weg.
     */
    public static void sendNow(String text) {
        JDA instance = jda;
        if (instance == null) return;
        try {
            User owner = instance.retrieveUserById(BotConfig.OWNER_ID).complete();
            owner.openPrivateChannel().complete().sendMessage(text).complete();
        } catch (Exception e) {
            System.err.println("[Alert] DM beim Beenden fehlgeschlagen: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ Senden

    private static void send(String dedupeKey, String text) {
        System.err.println("[Alert] " + text.replace("\n", " | "));

        JDA instance = jda;
        if (instance == null) return;

        // Gleiche Meldung kürzlich schon geschickt? -> nur mitzählen
        if (dedupeKey != null) {
            long now = System.currentTimeMillis();
            Long last = LAST_SENT.get(dedupeKey);
            if (last != null && now - last < DEDUPE_MS) {
                SUPPRESSED.merge(dedupeKey, 1, Integer::sum);
                return;
            }
            LAST_SENT.put(dedupeKey, now);
            Integer suppressed = SUPPRESSED.remove(dedupeKey);
            if (suppressed != null && suppressed > 0) {
                text += "\n-# (" + suppressed + " gleiche Meldung(en) in der letzten Stunde unterdrückt)";
            }
        }

        if (!allowedByRateLimit()) return;

        String message = text.length() > 1990 ? text.substring(0, 1990) + "…" : text;
        instance.retrieveUserById(BotConfig.OWNER_ID)
                .flatMap(User::openPrivateChannel)
                .flatMap(channel -> channel.sendMessage(message))
                .queue(null, error -> System.err.println("[Alert] DM an den Bot-Besitzer fehlgeschlagen "
                        + "(DMs erlaubt? gemeinsamer Server?): " + error.getMessage()));
    }

    // Höchstens MAX_PER_HOUR DMs pro Stunde
    private static synchronized boolean allowedByRateLimit() {
        long now = System.currentTimeMillis();
        while (!SENT_TIMES.isEmpty() && now - SENT_TIMES.peekFirst() > TimeUnit.HOURS.toMillis(1)) {
            SENT_TIMES.pollFirst();
        }
        if (SENT_TIMES.size() >= MAX_PER_HOUR) {
            System.err.println("[Alert] DM-Limit erreicht, Meldung nur in der Konsole.");
            return false;
        }
        SENT_TIMES.addLast(now);
        return true;
    }

    // ------------------------------------------------------------------ Formatierung

    private static String format(String title, String details, Guild guild) {
        StringBuilder sb = new StringBuilder("⚠️ **").append(title).append("**\n");
        if (guild != null) {
            sb.append("**Server:** ").append(guild.getName()).append(" (`").append(guild.getId()).append("`)\n");
        }
        sb.append("**Zeit:** ").append(LocalDateTime.now().format(TIME)).append("\n");
        if (details != null && !details.isBlank()) {
            String shortDetails = details.length() > 1500 ? details.substring(0, 1500) + "\n…" : details;
            sb.append("```\n").append(shortDetails.replace("```", "'''")).append("\n```");
        }
        return sb.toString();
    }

    private static String shortStackTrace(Throwable error) {
        StringWriter writer = new StringWriter();
        error.printStackTrace(new PrintWriter(writer));
        String trace = writer.toString();
        // Die ersten Zeilen reichen, um die Stelle im Code zu finden
        String[] lines = trace.split("\n");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length && i < 15; i++) {
            sb.append(lines[i].stripTrailing()).append("\n");
        }
        return sb.toString().trim();
    }
}