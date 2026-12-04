package Config;

import Datenbanken.GuildSettings;

/**
 * Sprache pro Discord-Server: Deutsch (Standard) oder Englisch.
 * Gewählt in der Begrüßungs-DM nach dem Einladen des Bots oder mit /setup sprache.
 *
 * Übersetzt werden die Texte, die MITGLIEDER sehen (Tickets, Bewerbungen, Willkommen, Standard-Panel-Texte).
 * Die Einrichtung (/setup) ist auf Deutsch.
 *
 * Benutzung: Lang.t(guildId, "Deutscher Text", "English text")
 */
public class Lang {

    private Lang() {}

    private static final String SETTING = "language";

    /** "de" oder "en". */
    public static String get(String guildId) {
        String value = guildId == null ? null : GuildSettings.getRaw(guildId, SETTING);
        return "en".equals(value) ? "en" : "de";
    }

    public static boolean isEnglish(String guildId) {
        return "en".equals(get(guildId));
    }

    /** Wurde schon eine Sprache gewählt? */
    public static boolean isSet(String guildId) {
        return GuildSettings.getRaw(guildId, SETTING) != null;
    }

    public static void set(String guildId, String language) {
        GuildSettings.setRaw(guildId, SETTING, "en".equals(language) ? "en" : "de");
    }

    /** Text in der Sprache des Servers. */
    public static String t(String guildId, String german, String english) {
        return isEnglish(guildId) ? english : german;
    }
}