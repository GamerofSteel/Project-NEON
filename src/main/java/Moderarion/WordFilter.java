package Moderation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Wortfilter für Beleidigungen – dieselbe Klasse steckt im Plugin (neon.connect.common.WordFilter) und im Bot.
 *
 * Erkennt auch Tricks:  h*re · hur3 · h.u.r.e · h u r e · huuuure · hurens0hn · huren sohn
 * Vermeidet Fehlalarme: verglichen wird pro Wort (Anfang), nicht irgendwo im Text –
 * "marschieren" enthält zwar "arsch", wird aber nicht erkannt.
 *
 * Einträge:  wort      → Wort fängt damit an (hurensohn, hurensöhne …)
 *            =wort     → nur genau dieses Wort (=spast trifft nicht "spaßt")
 *            zwei worte → Wortgruppe ("fick dich")
 */
public final class WordFilter {

    private final List<String> prefixes = new ArrayList<>();
    private final List<String> exact = new ArrayList<>();
    private final List<String> phrases = new ArrayList<>();

    public WordFilter(Collection<String> entries) {
        for (String raw : entries) {
            if (raw == null || raw.isBlank()) continue;
            String entry = raw.trim().toLowerCase(Locale.ROOT);
            boolean isExact = entry.startsWith("=");
            if (isExact) entry = entry.substring(1);
            if (entry.contains(" ")) {
                String phrase = normalizePhrase(entry);
                if (!phrase.isBlank()) phrases.add(" " + phrase + " ");
            } else {
                String word = normalizeToken(entry);
                if (word.length() < 3) continue;
                (isExact ? exact : prefixes).add(word);
            }
        }
    }

    public boolean isEmpty() {
        return prefixes.isEmpty() && exact.isEmpty() && phrases.isEmpty();
    }

    /** @return der erkannte Eintrag (zum Anzeigen) oder null */
    public String match(String text) {
        if (text == null || text.isBlank() || isEmpty()) return null;
        List<String> tokens = tokens(text);

        for (int i = 0; i < tokens.size(); i++) {
            String token = tokens.get(i);
            String hit = matchToken(token);
            if (hit != null) return hit;
            // "huren sohn" → auch mit dem nächsten Wort zusammen prüfen
            if (i + 1 < tokens.size()) {
                hit = matchJoined(token + tokens.get(i + 1), token.length());
                if (hit != null) return hit;
            }
        }
        if (!phrases.isEmpty()) {
            String joined = " " + String.join(" ", tokens) + " ";
            for (String phrase : phrases) {
                if (joined.contains(phrase)) return phrase.trim();
            }
        }
        return null;
    }

    private String matchToken(String token) {
        if (token.length() < 3) return null;
        for (String word : exact) if (token.length() == word.length() && startsWith(token, word)) return word;
        for (String word : prefixes) if (startsWith(token, word)) return word;
        return null;
    }

    /** Wie String.startsWith – aber "." im Text (aus * oder #) steht für einen beliebigen Buchstaben: h*re → hure */
    private static boolean startsWith(String text, String word) {
        if (text.length() < word.length()) return false;
        int masked = 0;
        for (int i = 0; i < word.length(); i++) {
            char c = text.charAt(i);
            if (c == '.') {
                masked++;
                continue;
            }
            if (c != word.charAt(i)) return false;
        }
        return masked * 3 < word.length(); // höchstens jeder dritte Buchstabe verdeckt, sonst zu ungenau
    }

    // Zusammengesetzt nur zählen, wenn das Schimpfwort wirklich über die Wortgrenze geht
    private String matchJoined(String joined, int firstLength) {
        for (String word : prefixes) {
            if (word.length() > firstLength && startsWith(joined, word)) return word;
        }
        for (String word : exact) {
            if (word.length() > firstLength && joined.length() == word.length() && startsWith(joined, word)) return word;
        }
        return null;
    }

    // ------------------------------------------------------------------ Normalisieren

    /** Wörter des Textes, normalisiert; einzelne Buchstaben hintereinander ("h u r e") werden zusammengezogen. */
    static List<String> tokens(String text) {
        String[] raw = text.toLowerCase(Locale.ROOT).split("\\s+");
        List<String> tokens = new ArrayList<>();
        StringBuilder letters = new StringBuilder();
        for (String part : raw) {
            String token = normalizeToken(part);
            if (token.length() == 1) {
                letters.append(token);
                continue;
            }
            if (letters.length() > 0) {
                tokens.add(letters.toString());
                letters.setLength(0);
            }
            if (!token.isEmpty()) tokens.add(token);
        }
        if (letters.length() > 0) tokens.add(letters.toString());
        return tokens;
    }

    /** Kleinbuchstaben, Zahlen-/Zeichen-Tricks zu Buchstaben, Sonderzeichen raus, "huuuure" → "hure". */
    public static String normalizeToken(String token) {
        // Satzzeichen am Rand gehören nicht zum Wort ("Hure!" → "hure", aber "h!re" bleibt ein Trick)
        String trimmed = token.toLowerCase(Locale.ROOT).replaceAll("^[!?.,;:()\"'\\[\\]<>*#-]+|[!?.,;:()\"'\\[\\]<>-]+$", "");
        StringBuilder sb = new StringBuilder(trimmed.length());
        for (char c : trimmed.toCharArray()) {
            if (c == '*' || c == '#') {
                sb.append('.'); // verdeckter Buchstabe
                continue;
            }
            if (c == 'ß') {
                sb.append("ss");
                continue;
            }
            char mapped = switch (c) {
                case '0' -> 'o';
                case '1', '!', '|' -> 'i';
                case '3' -> 'e';
                case '4', '@' -> 'a';
                case '5', '$' -> 's';
                case '7' -> 't';
                case '8' -> 'b';
                case 'ä' -> 'a';
                case 'ö' -> 'o';
                case 'ü' -> 'u';
                default -> c;
            };
            if (mapped >= 'a' && mapped <= 'z') sb.append(mapped);
        }
        // 3+ gleiche Buchstaben → 1 (huuuure → hure), doppelte bleiben (wichser, nigger)
        StringBuilder out = new StringBuilder(sb.length());
        for (int i = 0; i < sb.length(); i++) {
            char c = sb.charAt(i);
            int run = 1;
            while (i + run < sb.length() && sb.charAt(i + run) == c) run++;
            out.append(run >= 3 && c != '.' ? String.valueOf(c) : String.valueOf(c).repeat(run));
            i += run - 1;
        }
        return out.toString();
    }

    static String normalizePhrase(String phrase) {
        return String.join(" ", tokens(phrase));
    }

    // ------------------------------------------------------------------ Standardliste (Deutsch + Englisch)

    /**
     * Grundliste. Bewusst NICHT drin: harmlose Wörter mit gleichem Anfang ("arsch" → Arschbombe, "fag" → Fagott,
     * "hurenkind" → Buchsatz, "niger" → Land). Server-Owner können mit /filter Wörter ergänzen oder streichen.
     */
    public static List<String> defaults() {
        return List.of(
                // Deutsch
                "hurensohn", "huren sohn", "=hure", "=huren", "hundesohn", "wichser", "wixxer", "wixer", "fotze",
                "arschloch", "arschgesicht", "arschgeige", "missgeburt", "=spast", "=spasti", "=spacko", "=mongo",
                "schlampe", "nutte", "=ficker", "fick dich", "fick deine mutter", "ich fick deine", "bastard",
                "schwuchtel", "kanake", "kanacke", "neger",
                // Englisch
                "fuck you", "fuck off", "motherfucker", "=bitch", "bitches", "cunt", "=fag", "faggot", "nigger",
                "nigga", "=retard", "=retarded", "whore", "slut", "=kys", "kill yourself", "go die", "dickhead",
                "asshole", "=twat");
    }
}