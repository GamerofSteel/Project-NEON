package Moderation;

import Datenbanken.GuildSettings;
import net.dv8tion.jda.api.utils.data.DataObject;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * KI-Prüfung als zweite Stufe hinter der Wortliste – OpenAI Moderation API (kostenlos, Modell omni-moderation-latest).
 * Erkennt Beleidigungen OHNE Schimpfwort, Drohungen, Hass. Die KI MELDET nur (Mod-Log), sie löscht und bestraft nie.
 *
 * Schlüssel: der des Bot-Owners (Umgebungsvariable OPENAI_API_KEY bzw. -Dbot.openaiKey), gilt für alle Server.
 * Ist das Kontingent bei OpenAI erschöpft (kostenloser Tarif), wird die Prüfung übersprungen – die Wortliste schützt weiter.
 * Wächst der Bot: einfach den bezahlten Tarif bei OpenAI nehmen, am Bot ändert sich nichts.
 * Datenschutz: Nachrichten gehen zur Prüfung an OpenAI – deshalb nur nach /filter ki-an.
 */
public final class AiModeration {

    static final String ENABLED = "filter.ai";

    private static final String ENDPOINT = "https://api.openai.com/v1/moderations";
    private static final String KEY = setting("bot.openaiKey", "OPENAI_API_KEY");
    private static final int MIN_LENGTH = 8;          // kurze Nachrichten ("ok", "gg") lohnen sich nicht
    private static final double THRESHOLD = 0.5;      // ab hier gilt eine Kategorie als Verdacht

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    /** Ergebnis: Kategorie (deutsch) und Wahrscheinlichkeit 0–1. */
    public record Verdict(String category, double score) { }

    private AiModeration() { }

    public static boolean enabled(String guildId) {
        return "1".equals(GuildSettings.getRaw(guildId, ENABLED));
    }

    /** Ist ein Schlüssel eingetragen (OPENAI_API_KEY)? */
    public static boolean hasKey() {
        return KEY != null;
    }


    /**
     * Prüft einen Text. Liefert null, wenn nichts auffällt, die KI aus ist, das Tageslimit erreicht ist
     * oder die API nicht antwortet (die Wortliste schützt dann trotzdem weiter).
     */
    public static CompletableFuture<Verdict> check(String guildId, String text) {
        if (!enabled(guildId) || text == null || text.strip().length() < MIN_LENGTH) return CompletableFuture.completedFuture(null);
        if (KEY == null) return CompletableFuture.completedFuture(null);
        String key = KEY;

        String body = DataObject.empty().put("model", "omni-moderation-latest")
                .put("input", text.length() > 2000 ? text.substring(0, 2000) : text).toString();
        HttpRequest request = HttpRequest.newBuilder(URI.create(ENDPOINT))
                .timeout(Duration.ofSeconds(8))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString()).<Verdict>thenApply(response -> {
            if (response.statusCode() != 200) {
                // 429 = Kontingent erschöpft (kostenloser Tarif) – dann eben nur die Wortliste
                if (response.statusCode() != 429) System.err.println("[KI] OpenAI antwortet " + response.statusCode() + " – Prüfung übersprungen");
                return null;
            }
            return verdict(DataObject.fromJson(response.body()));
        }).exceptionally(e -> {
            System.err.println("[KI] Nicht erreichbar: " + e.getMessage());
            return null;
        });
    }


    // Für Beleidigungen relevante Kategorien – sexuelle Inhalte etc. deckt das hier bewusst nicht ab
    private static final Map<String, String> CATEGORIES = Map.of(
            "harassment", "Belästigung",
            "harassment/threatening", "Drohung",
            "hate", "Hass",
            "hate/threatening", "Hass mit Drohung",
            "violence", "Gewalt",
            "self-harm", "Hinweis auf Selbstgefährdung",
            "self-harm/intent", "Hinweis auf Selbstgefährdung");

    private static Verdict verdict(DataObject json) {
        DataObject result = json.getArray("results").getObject(0);
        DataObject scores = result.getObject("category_scores");
        String best = null;
        double bestScore = 0;
        for (Map.Entry<String, String> category : CATEGORIES.entrySet()) {
            double score = scores.getDouble(category.getKey(), 0);
            if (score > bestScore) {
                bestScore = score;
                best = category.getValue();
            }
        }
        return best != null && bestScore >= THRESHOLD ? new Verdict(best, bestScore) : null;
    }


    private static String setting(String property, String env) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) value = Config.BotConfig.env(env);
        return value == null || value.isBlank() ? null : value.trim();
    }

}