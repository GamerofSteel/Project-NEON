package Datenbanken;

import Config.Lang;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Inhalt der Panels pro Server: Texte, Farben, Ticket-Kategorien, Bewerbungsfragen und Rollen im Rollen-Panel.
 * Eingestellt wird alles mit /setup panel ... und gespeichert in der Datenbank (über GuildSettings).
 * Solange auf einem Server nichts eingestellt ist, gelten die Standardwerte unten.
 *
 * Panel-IDs: "ticket", "bewerbung", "rollen"
 */
public class PanelConfig {

    private PanelConfig() {}

    public static final String TICKET = "ticket";
    public static final String APPLICATION = "bewerbung";
    public static final String ROLES = "rollen";

    // Grenzen von Discord
    public static final int MAX_TOPICS = 25;     // Optionen in einem Auswahlmenü
    public static final int MAX_QUESTIONS = 15;  // 3 Seiten à 5 Felder (Discord: 5 pro Formular)
    public static final int MAX_ROLES = 20;      // Reaktionen pro Nachricht

    // Trennzeichen zum Speichern von Listen (kommen in normalem Text nicht vor)
    private static final String ITEM_SEP = "\u001E";
    private static final String FIELD_SEP = "\u001F";

    // ------------------------------------------------------------------
    // Standardwerte
    // ------------------------------------------------------------------

    // Standardtexte auf Deutsch (Sprache des Servers: Config/Lang.java)
    private static final Map<String, Map<String, String>> DEFAULT_TEXTS_DE = Map.of(
            TICKET, Map.of(
                    "title", "Support",
                    "description", "Du brauchst Hilfe? Klicke auf den Button, um ein Support-Ticket zu erstellen.",
                    "button", "🎫 Ticket erstellen"),
            APPLICATION, Map.of(
                    "title", "Lust, unser Team zu unterstützen?",
                    "intro", """
                            Wir suchen immer motivierte Leute, die unsere Community unterstützen wollen.
                            Wenn du Teil des Teams werden möchtest, klicke unten auf den Button und fülle die Bewerbung aus.""",
                    "roles", """
                            • **Moderator** – sorgt für eine freundliche und sichere Community
                            • **Support** – hilft Mitgliedern bei Fragen und Tickets
                            • **Event-Manager** – plant und leitet Community-Events""",
                    "guidelines", """
                            • Sei respektvoll und halte dich jederzeit an die Serverregeln
                            • Beantworte alle Fragen ehrlich und in eigenen Worten
                            • Bewirb dich nur einmal – wir melden uns bei dir
                            • Unvollständige oder kopierte Bewerbungen werden abgelehnt""",
                    "button", "Jetzt bewerben"),
            ROLES, Map.of(
                    "title", "🎭 Rollen auswählen",
                    "description", "Reagiere mit dem passenden Emoji, um dir eine Rolle zu geben.\n"
                            + "Entferne deine Reaktion, um die Rolle wieder abzugeben.")
    );

    // Standardtexte auf Englisch
    private static final Map<String, Map<String, String>> DEFAULT_TEXTS_EN = Map.of(
            TICKET, Map.of(
                    "title", "Support",
                    "description", "Need help? Click the button below to open a support ticket.",
                    "button", "🎫 Open ticket"),
            APPLICATION, Map.of(
                    "title", "Interested in helping our team?",
                    "intro", """
                            We are always looking for motivated people who want to support our community.
                            If you would like to be part of the team, click the button below and fill out the application.""",
                    "roles", """
                            • **Moderator** – keeps the community friendly and safe
                            • **Support** – helps members with questions and tickets
                            • **Event Manager** – plans and hosts community events""",
                    "guidelines", """
                            • Be respectful and follow the server rules at all times
                            • Answer all questions honestly and in your own words
                            • Only apply once – we will get back to you
                            • Incomplete or copied applications will be declined""",
                    "button", "Apply now"),
            ROLES, Map.of(
                    "title", "🎭 Choose your roles",
                    "description", "React with the matching emoji to get a role.\n"
                            + "Remove your reaction to give the role back.")
    );

    private static Map<String, Map<String, String>> defaultTexts(String guildId) {
        return Lang.isEnglish(guildId) ? DEFAULT_TEXTS_EN : DEFAULT_TEXTS_DE;
    }

    private static final Map<String, Integer> DEFAULT_COLORS = Map.of(
            TICKET, 0x5865F2,
            APPLICATION, 0x5865F2,
            ROLES, 0xE74C3C
    );

    /** Eine Auswahl "Worum geht es?" im Ticket-Formular. */
    public record TicketTopic(String value, String emoji, String label, String description) { }

    /** Eine Frage im Bewerbungsformular. */
    public record Question(String label, String placeholder, boolean longAnswer, int minLength) { }

    /** Ein Eintrag im Rollen-Panel (der Name kommt von der Discord-Rolle selbst). */
    public record RoleEntry(String emoji, String roleId, String description) { }

    private static final List<TicketTopic> DEFAULT_TOPICS_DE = List.of(
            new TicketTopic("frage", "❓", "Allgemeine Frage", "Du hast eine Frage zum Server"),
            new TicketTopic("bug", "🐛", "Bug melden", "Etwas funktioniert nicht richtig"),
            new TicketTopic("spieler", "🚨", "Spieler melden", "Ein Spieler hält sich nicht an die Regeln"),
            new TicketTopic("entbannung", "🔓", "Entbannungsantrag", "Du wurdest gebannt und möchtest Einspruch einlegen"),
            new TicketTopic("sonstiges", "📩", "Sonstiges", "Etwas anderes")
    );

    private static final List<TicketTopic> DEFAULT_TOPICS_EN = List.of(
            new TicketTopic("frage", "❓", "General question", "You have a question about the server"),
            new TicketTopic("bug", "🐛", "Report a bug", "Something is not working correctly"),
            new TicketTopic("spieler", "🚨", "Report a player", "A player is breaking the rules"),
            new TicketTopic("entbannung", "🔓", "Ban appeal", "You were banned and want to appeal"),
            new TicketTopic("sonstiges", "📩", "Other", "Something else")
    );

    private static final List<Question> DEFAULT_QUESTIONS_DE = List.of(
            new Question("Für welche Rolle bewirbst du dich?", "z. B. Moderator", false, 0),
            new Question("Wie viel Zeit hast du pro Woche?", "z. B. etwa 10 Stunden", false, 0),
            new Question("Warum möchtest du ins Team?", "Erzähl uns, warum du ins Team möchtest", true, 30),
            new Question("Bisherige Erfahrung", "Frühere Team-Erfahrung. Wenn keine, schreib \"Keine\".", true, 0)
    );

    private static final List<Question> DEFAULT_QUESTIONS_EN = List.of(
            new Question("Which role are you applying for?", "e.g. Moderator", false, 0),
            new Question("How much time can you invest per week?", "e.g. about 10 hours", false, 0),
            new Question("Why do you want to join our team?", "Tell us why you want to join the team", true, 30),
            new Question("Relevant experience", "Previous staff experience. If you have none, write \"None\".", true, 0)
    );

    // Rollen im Rollen-Panel gibt es standardmäßig keine (Rollen-IDs sind pro Server verschieden).
    // Hinzufügen mit /setup panel rolle-add.

    // ------------------------------------------------------------------
    // Texte und Farben
    // ------------------------------------------------------------------

    /** Text eines Panels, z. B. text(guildId, "ticket", "title"). */
    public static String text(String guildId, String panel, String field) {
        String value = GuildSettings.getRaw(guildId, "panel." + panel + "." + field);
        if (value != null) return value;
        Map<String, String> defaults = defaultTexts(guildId).get(panel);
        return defaults == null ? "" : defaults.getOrDefault(field, "");
    }

    public static void setText(String guildId, String panel, String field, String value) {
        GuildSettings.setRaw(guildId, "panel." + panel + "." + field, clean(value));
    }

    /** Embed-Farbe eines Panels. */
    public static int color(String guildId, String panel) {
        String value = GuildSettings.getRaw(guildId, "panel." + panel + ".color");
        if (value != null) {
            try {
                return Integer.parseInt(value, 16);
            } catch (NumberFormatException ignored) {
                // ungültig -> Standard
            }
        }
        return DEFAULT_COLORS.getOrDefault(panel, 0x5865F2);
    }

    /** Farbe als Hex ohne #, z. B. "E74C3C". */
    public static void setColor(String guildId, String panel, String hex) {
        GuildSettings.setRaw(guildId, "panel." + panel + ".color", hex);
    }

    /** Setzt Texte und Farbe eines Panels auf die Standardwerte zurück. */
    public static void resetTexts(String guildId, String panel) {
        Map<String, String> defaults = DEFAULT_TEXTS_DE.get(panel);
        if (defaults != null) {
            for (String field : defaults.keySet()) {
                GuildSettings.removeRaw(guildId, "panel." + panel + "." + field);
            }
        }
        GuildSettings.removeRaw(guildId, "panel." + panel + ".color");
    }

    // ------------------------------------------------------------------
    // Ticket-Kategorien
    // ------------------------------------------------------------------

    public static List<TicketTopic> topics(String guildId) {
        List<String[]> rows = readList(guildId, "panel.ticket.topics");
        if (rows == null) return Lang.isEnglish(guildId) ? DEFAULT_TOPICS_EN : DEFAULT_TOPICS_DE;
        List<TicketTopic> result = new ArrayList<>();
        for (String[] r : rows) {
            if (r.length >= 4) result.add(new TicketTopic(r[0], r[1], r[2], r[3]));
        }
        return result;
    }

    public static void setTopics(String guildId, List<TicketTopic> topics) {
        List<String[]> rows = new ArrayList<>();
        for (TicketTopic t : topics) {
            rows.add(new String[]{t.value(), t.emoji(), t.label(), t.description()});
        }
        writeList(guildId, "panel.ticket.topics", rows);
    }

    // ------------------------------------------------------------------
    // Bewerbungsfragen
    // ------------------------------------------------------------------

    public static List<Question> questions(String guildId) {
        List<String[]> rows = readList(guildId, "panel.bewerbung.questions");
        if (rows == null) return Lang.isEnglish(guildId) ? DEFAULT_QUESTIONS_EN : DEFAULT_QUESTIONS_DE;
        List<Question> result = new ArrayList<>();
        for (String[] r : rows) {
            if (r.length >= 4) {
                int min;
                try {
                    min = Integer.parseInt(r[3]);
                } catch (NumberFormatException e) {
                    min = 0;
                }
                result.add(new Question(r[0], r[1], "1".equals(r[2]), min));
            }
        }
        return result;
    }

    public static void setQuestions(String guildId, List<Question> questions) {
        List<String[]> rows = new ArrayList<>();
        for (Question q : questions) {
            rows.add(new String[]{q.label(), q.placeholder(), q.longAnswer() ? "1" : "0", String.valueOf(q.minLength())});
        }
        writeList(guildId, "panel.bewerbung.questions", rows);
    }

    // ------------------------------------------------------------------
    // Rollen im Rollen-Panel
    // ------------------------------------------------------------------

    public static List<RoleEntry> roleEntries(String guildId) {
        List<String[]> rows = readList(guildId, "panel.rollen.entries");
        if (rows == null) return List.of();
        List<RoleEntry> result = new ArrayList<>();
        for (String[] r : rows) {
            if (r.length >= 3) result.add(new RoleEntry(r[0], r[1], r[2]));
        }
        return result;
    }

    public static void setRoleEntries(String guildId, List<RoleEntry> entries) {
        List<String[]> rows = new ArrayList<>();
        for (RoleEntry e : entries) {
            rows.add(new String[]{e.emoji(), e.roleId(), e.description()});
        }
        writeList(guildId, "panel.rollen.entries", rows);
    }

    // ------------------------------------------------------------------
    // Speichern von Listen
    // ------------------------------------------------------------------

    /** Liest eine Liste; null bedeutet "noch nie gespeichert" (dann gelten die Standardwerte). */
    private static List<String[]> readList(String guildId, String setting) {
        String raw = GuildSettings.getRaw(guildId, setting);
        if (raw == null) return null;
        List<String[]> rows = new ArrayList<>();
        if (raw.isEmpty()) return rows; // bewusst leere Liste
        for (String item : raw.split(ITEM_SEP, -1)) {
            rows.add(item.split(FIELD_SEP, -1));
        }
        return rows;
    }

    private static void writeList(String guildId, String setting, List<String[]> rows) {
        List<String> items = new ArrayList<>();
        for (String[] row : rows) {
            String[] cleaned = new String[row.length];
            for (int i = 0; i < row.length; i++) cleaned[i] = clean(row[i]);
            items.add(String.join(FIELD_SEP, cleaned));
        }
        GuildSettings.setRaw(guildId, setting, String.join(ITEM_SEP, items));
    }

    // Entfernt die Trennzeichen aus Texten, damit gespeicherte Listen nicht kaputtgehen
    private static String clean(String text) {
        if (text == null) return "";
        return text.replace(ITEM_SEP, "").replace(FIELD_SEP, "");
    }
}