package Connect;

import java.security.SecureRandom;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Kopplungscodes ("NEON-4F7K-92QD"): erzeugt im Assistenten, eingegeben ingame mit /neon pair <Code>.
 *  - gilt genau EINMAL und 10 Minuten
 *  - pro Discord-Server gibt es höchstens einen offenen Code (ein neuer ersetzt den alten)
 *  - pro IP-Adresse höchstens 10 Versuche pro Minute (gegen Durchprobieren)
 * Codes liegen nur im Arbeitsspeicher – nach einem Neustart des Bots muss ein neuer erzeugt werden.
 */
public final class Pairing {

    private Pairing() {}

    private static final long VALID_MS = 10 * 60 * 1000L;
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // ohne 0/O, 1/I
    private static final SecureRandom RANDOM = new SecureRandom();

    private record Code(String guildId, long expiresAt) {}
    private record Attempts(long windowStart, int count) {}

    private static final Map<String, Code> CODES = new ConcurrentHashMap<>();
    private static final Map<String, Attempts> ATTEMPTS = new ConcurrentHashMap<>();

    /** Neuer Code für einen Discord-Server (ersetzt einen alten, noch offenen Code). */
    public static String create(String guildId) {
        cleanup();
        CODES.values().removeIf(c -> c.guildId().equals(guildId));
        String code;
        do {
            code = "NEON-" + random(4) + "-" + random(4);
        } while (CODES.containsKey(code));
        CODES.put(code, new Code(guildId, System.currentTimeMillis() + VALID_MS));
        return code;
    }

    /** Offener Code eines Discord-Servers oder null. */
    public static String openCode(String guildId) {
        cleanup();
        for (Map.Entry<String, Code> e : CODES.entrySet()) {
            if (e.getValue().guildId().equals(guildId)) return e.getKey();
        }
        return null;
    }

    /** Minuten, bis der offene Code abläuft (0, wenn keiner offen ist). */
    public static long minutesLeft(String guildId) {
        for (Code c : CODES.values()) {
            if (c.guildId().equals(guildId)) return Math.max(0, (c.expiresAt() - System.currentTimeMillis()) / 60000 + 1);
        }
        return 0;
    }

    /** Darf diese IP gerade einen Code probieren? Zählt den Versuch mit. */
    public static boolean allowAttempt(String ip) {
        long now = System.currentTimeMillis();
        Attempts a = ATTEMPTS.get(ip);
        if (a == null || now - a.windowStart() > 60_000) {
            ATTEMPTS.put(ip, new Attempts(now, 1));
            return true;
        }
        if (a.count() >= 10) return false;
        ATTEMPTS.put(ip, new Attempts(a.windowStart(), a.count() + 1));
        return true;
    }

    /** Löst einen Code ein: gibt die Discord-Server-ID zurück (Code ist danach ungültig) oder null. */
    public static String consume(String code) {
        if (code == null) return null;
        String normalized = code.trim().toUpperCase();
        if (!normalized.startsWith("NEON-")) normalized = "NEON-" + normalized;
        Code c = CODES.remove(normalized);
        if (c == null || c.expiresAt() < System.currentTimeMillis()) return null;
        return c.guildId();
    }

    private static void cleanup() {
        long now = System.currentTimeMillis();
        for (Iterator<Code> it = CODES.values().iterator(); it.hasNext(); ) {
            if (it.next().expiresAt() < now) it.remove();
        }
        ATTEMPTS.values().removeIf(a -> now - a.windowStart() > 120_000);
    }

    private static String random(int length) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < length; i++) sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return sb.toString();
    }
}