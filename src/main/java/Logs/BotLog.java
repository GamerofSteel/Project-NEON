package Logs;

import Datenbanken.GuildSettings;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;

import java.time.Instant;
import java.util.EnumSet;

/**
 * Schreibt Einträge in den Log-Kanal eines Servers (festgelegt mit /setup kanal -> Log-Kanal).
 * Ist kein Log-Kanal gesetzt, passiert einfach nichts.
 */
public class BotLog {

    private BotLog() {}

    public static final int GREEN = 0x2ECC71;
    public static final int RED = 0xE74C3C;
    public static final int BLUE = 0x3498DB;
    public static final int ORANGE = 0xE67E22;
    public static final int GRAY = 0x95A5A6;

    /**
     * @param guild  Server, auf dem etwas passiert ist
     * @param title  kurzer Titel, z. B. "🎫 Ticket erstellt"
     * @param text   Beschreibung (Erwähnungen wie <@id> werden angezeigt, pingen aber niemanden)
     * @param color  Farbe des Embeds, z. B. BotLog.GREEN
     */
    public static void log(Guild guild, String title, String text, int color) {
        if (guild == null) return;

        GuildMessageChannel channel;
        try {
            channel = GuildSettings.getMessageChannel(guild, GuildSettings.Key.LOG_CHANNEL);
        } catch (Exception e) {
            System.err.println("[Log] Log-Kanal konnte nicht gelesen werden: " + e.getMessage());
            return;
        }
        if (channel == null) return;

        MessageEmbed embed = new EmbedBuilder()
                .setTitle(title)
                .setDescription(text)
                .setColor(color)
                .setTimestamp(Instant.now())
                .build();

        channel.sendMessageEmbeds(embed)
                .setAllowedMentions(EnumSet.noneOf(Message.MentionType.class))
                .queue(null, error -> System.err.println("[Log] Konnte nicht in den Log-Kanal schreiben ("
                        + guild.getName() + "): " + error.getMessage()));
    }
}