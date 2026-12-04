package MinecraftChat;

import Datenbanken.GuildSettings;
import Rcon_Zugriff.RconClient;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Leitet Nachrichten aus dem Minecraft-Chat-Kanal in den Minecraft-Chat weiter: über das Plugin NEON-Connect,
 * wenn ein Server verbunden ist (Connect/ConnectHub.java), sonst per RCON
 * (an den Minecraft-Server des jeweiligen Discord-Servers, siehe /setup rcon).
 * Der Kanal wird pro Server mit /setup kanal -> Minecraft-Chat-Kanal festgelegt.
 *
 * Anzeige im Spiel:  [Discord | Rang] Name: Nachricht
 *  - "Discord" in Blurple
 *  - Rang = höchste Discord-Rolle, in der Farbe dieser Rolle
 *
 * Nachrichten von Webhooks (= der MC-Chat vom eigenen Chat-Plugin) und von Bots werden ignoriert,
 * sonst würde alles im Kreis laufen.
 */
public class DiscordChatBridge extends ListenerAdapter {

    private static final String DISCORD_COLOR = "#5865F2";
    private static final String BRACKET_COLOR = "#555555";
    private static final String NAME_COLOR = "#FFFFFF";
    private static final String SEPARATOR_COLOR = "#AAAAAA";
    private static final String MESSAGE_COLOR = "#FFFFFF";
    private static final String DEFAULT_RANK_COLOR = "#AAAAAA";
    private static final String DEFAULT_RANK = "Member";

    // RCON-Pakete sind begrenzt, daher lange Nachrichten kürzen
    private static final int MAX_MESSAGE_LENGTH = 200;

    // Eigener Thread für RCON, damit der Bot nicht blockiert und die Reihenfolge erhalten bleibt
    private final ExecutorService rconThread = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "DiscordChatBridge-RCON");
        thread.setDaemon(true);
        return thread;
    });

    @Override
    public void onMessageReceived(MessageReceivedEvent event) {
        if (!event.isFromGuild()) return;

        // Nur Nachrichten aus dem Minecraft-Chat-Kanal dieses Servers (aus /setup)
        String chatChannelId = GuildSettings.get(event.getGuild().getId(), GuildSettings.Key.MC_CHAT_CHANNEL);
        if (chatChannelId == null || !event.getChannel().getId().equals(chatChannelId)) return;

        // Webhooks (MC-Chat), Bots und Systemnachrichten nicht zurück ins Spiel schicken
        User author = event.getAuthor();
        if (event.isWebhookMessage() || author.isBot() || author.isSystem()) return;

        Member member = event.getMember();
        if (member == null) return;

        Message message = event.getMessage();
        String text = buildText(message);
        if (text.isBlank()) return;

        String guildId = event.getGuild().getId();

        // Mit Plugin NEON-Connect: direkt über die Verbindung (schneller, ohne RCON)
        String[] rank = rank(member);
        if (Connect.ConnectHub.sendDiscordChat(guildId, member.getEffectiveName(), rank[0], rank[1], text) > 0) return;

        // Ohne Plugin: per RCON
        String command = buildTellraw(member, text);

        rconThread.submit(() -> {
            try {
                // RCON-Zugang des Minecraft-Servers dieses Discord-Servers (/setup rcon)
                RconClient.execute(guildId, command);
            } catch (Exception e) {
                System.err.println("Discord -> Minecraft fehlgeschlagen: " + e.getMessage());
                // Kleines Warnsymbol unter die Nachricht, damit man sieht, dass sie nicht angekommen ist
                message.addReaction(Emoji.fromUnicode("⚠️")).queue(null, error -> { });
            }
        });
    }

    // ------------------------------------------------------------------
    // Nachricht aufbereiten
    // ------------------------------------------------------------------

    private static String buildText(Message message) {
        // getContentDisplay: Erwähnungen werden als @Name statt <@123...> angezeigt
        String text = message.getContentDisplay()
                .replace('\n', ' ')
                .replace('\r', ' ')
                .replace("§", "") // Minecraft-Farbcodes entfernen
                .trim();

        if (!message.getAttachments().isEmpty()) {
            text = (text + " [Anhang]").trim();
        }
        if (!message.getStickers().isEmpty() && text.isEmpty()) {
            text = "[Sticker]";
        }

        if (text.length() > MAX_MESSAGE_LENGTH) {
            text = text.substring(0, MAX_MESSAGE_LENGTH - 3) + "...";
        }
        return text;
    }

    // {Rangname, Farbe #RRGGBB} der höchsten Discord-Rolle
    private static String[] rank(Member member) {
        List<Role> roles = member.getRoles();
        if (roles.isEmpty()) return new String[]{DEFAULT_RANK, DEFAULT_RANK_COLOR};
        Role top = roles.get(0);
        int raw = top.getColors().getPrimaryRaw();
        return new String[]{top.getName(), raw != Role.DEFAULT_COLOR_RAW ? String.format("#%06X", raw & 0xFFFFFF) : DEFAULT_RANK_COLOR};
    }

    private static String buildTellraw(Member member, String text) {
        List<Role> roles = member.getRoles(); // höchste Rolle zuerst, ohne @everyone

        String rankName = DEFAULT_RANK;
        String rankColor = DEFAULT_RANK_COLOR;
        if (!roles.isEmpty()) {
            Role topRole = roles.get(0);
            rankName = topRole.getName();
            int raw = topRole.getColors().getPrimaryRaw();
            if (raw != Role.DEFAULT_COLOR_RAW) {
                rankColor = String.format("#%06X", raw & 0xFFFFFF);
            }
        }

        String name = member.getEffectiveName().replace("§", "");

        // [Discord | Rang] Name: Nachricht
        return "tellraw @a ["
                + part("[", BRACKET_COLOR) + ","
                + part("Discord", DISCORD_COLOR) + ","
                + part(" | ", BRACKET_COLOR) + ","
                + part(rankName, rankColor) + ","
                + part("] ", BRACKET_COLOR) + ","
                + part(name, NAME_COLOR) + ","
                + part(": ", SEPARATOR_COLOR) + ","
                + part(text, MESSAGE_COLOR)
                + "]";
    }

    /** Ein farbiges Textstück für tellraw: {"text":"...","color":"#RRGGBB"} */
    private static String part(String text, String color) {
        return "{\"text\":" + quote(text) + ",\"color\":\"" + color + "\"}";
    }

    /** Text sicher in Anführungszeichen setzen (Sonderzeichen escapen, Steuerzeichen entfernen). */
    private static String quote(String text) {
        StringBuilder sb = new StringBuilder(text.length() + 2).append('"');
        for (char c : text.toCharArray()) {
            if (c == '"') sb.append("\\\"");
            else if (c == '\\') sb.append("\\\\");
            else if (c >= 0x20) sb.append(c);
        }
        return sb.append('"').toString();
    }
}