package Logs;

import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.events.guild.GuildBanEvent;
import net.dv8tion.jda.api.events.guild.GuildUnbanEvent;
import net.dv8tion.jda.api.events.guild.member.GuildMemberJoinEvent;
import net.dv8tion.jda.api.events.guild.member.GuildMemberRemoveEvent;
import net.dv8tion.jda.api.events.guild.member.update.GuildMemberUpdateTimeOutEvent;
import net.dv8tion.jda.api.events.message.MessageBulkDeleteEvent;
import net.dv8tion.jda.api.events.message.MessageDeleteEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.events.message.MessageUpdateEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.utils.TimeFormat;

import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Moderations-Log: schreibt in den Moderations-Log-Kanal (/setup start → 🛡️ Moderation):
 *  - gelöschte und bearbeitete Nachrichten (mit altem Inhalt)
 *  - Beitritte und Austritte (mit Kontoalter)
 *  - Bans, Entbannungen und Timeouts
 * Ist kein Kanal gesetzt, passiert auf dem Server nichts.
 *
 * Discord schickt beim Löschen/Bearbeiten den alten Text nicht mit. Deshalb merkt sich der Bot die letzten
 * Nachrichten im Arbeitsspeicher (CACHE_SIZE, für alle Server zusammen). Ältere oder vor dem Bot-Start
 * geschriebene Nachrichten erscheinen als "Inhalt unbekannt". Nach einem Neustart ist der Speicher leer.
 *
 * Beitritte/Austritte/Timeouts brauchen den "Server Members Intent" im Developer Portal.
 */
public class ModLog extends ListenerAdapter {

    private static final int CACHE_SIZE = 20_000;
    private static final int RED = 0xE74C3C;
    private static final int ORANGE = 0xE67E22;
    private static final int GREEN = 0x2ECC71;
    private static final int GRAY = 0x95A5A6;

    private record Cached(long guildId, long channelId, long authorId, String authorName, String content, int files) {}

    // Älteste Einträge fliegen automatisch raus
    private static final Map<Long, Cached> CACHE = new LinkedHashMap<>(1024, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Cached> eldest) {
            return size() > CACHE_SIZE;
        }
    };

    // ------------------------------------------------------------------ Nachrichten merken

    @Override
    public void onMessageReceived(MessageReceivedEvent event) {
        if (!event.isFromGuild() || event.getAuthor().isBot() || event.isWebhookMessage()) return;
        if (channel(event.getGuild()) == null) return; // Server ohne Moderations-Log: nichts merken
        remember(event.getMessage());
    }

    private static void remember(Message m) {
        synchronized (CACHE) {
            CACHE.put(m.getIdLong(), new Cached(m.getGuild().getIdLong(), m.getChannel().getIdLong(),
                    m.getAuthor().getIdLong(), m.getAuthor().getName(), m.getContentRaw(), m.getAttachments().size()));
        }
    }

    private static Cached take(long messageId) {
        synchronized (CACHE) {
            return CACHE.remove(messageId);
        }
    }

    // ------------------------------------------------------------------ Gelöscht / bearbeitet

    @Override
    public void onMessageDelete(MessageDeleteEvent event) {
        if (!event.isFromGuild()) return;
        Cached c = take(event.getMessageIdLong());
        if (c == null) return; // unbekannt (z. B. Bot-Nachricht oder vor dem Start) – nicht loggen, sonst nur Spam

        String text = "**Autor:** <@" + c.authorId() + "> (" + c.authorName() + ")\n"
                + "**Kanal:** <#" + c.channelId() + ">\n"
                + (c.files() > 0 ? "**Dateien:** " + c.files() + "\n" : "")
                + "**Inhalt:**\n" + quote(c.content());
        send(event.getGuild(), "🗑️ Nachricht gelöscht", text, RED);
    }

    @Override
    public void onMessageBulkDelete(MessageBulkDeleteEvent event) {
        int known = 0;
        StringBuilder sb = new StringBuilder();
        for (String id : event.getMessageIds()) {
            Cached c = take(Long.parseLong(id));
            if (c == null) continue;
            known++;
            if (sb.length() < 3000) {
                sb.append("**").append(c.authorName()).append(":** ")
                        .append(shorten(c.content().replace("\n", " "), 150)).append('\n');
            }
        }
        send(event.getGuild(), "🧹 " + event.getMessageIds().size() + " Nachrichten gelöscht",
                "**Kanal:** " + event.getChannel().getAsMention() + "\n"
                        + (known > 0 ? sb.toString() : "Inhalte unbekannt"), RED);
    }

    @Override
    public void onMessageUpdate(MessageUpdateEvent event) {
        if (!event.isFromGuild() || event.getAuthor().isBot()) return;
        if (channel(event.getGuild()) == null) return;

        Message now = event.getMessage();
        Cached before = take(now.getIdLong());
        remember(now);
        if (before != null && before.content().equals(now.getContentRaw())) return; // z. B. nur Link-Vorschau geladen

        String text = "**Autor:** " + now.getAuthor().getAsMention() + " (" + now.getAuthor().getName() + ")\n"
                + "**Kanal:** " + now.getChannel().getAsMention() + " · [zur Nachricht](" + now.getJumpUrl() + ")\n"
                + "**Vorher:**\n" + (before == null ? "> *Inhalt unbekannt*" : quote(before.content())) + "\n"
                + "**Nachher:**\n" + quote(now.getContentRaw());
        send(event.getGuild(), "✏️ Nachricht bearbeitet", text, ORANGE);
    }

    // ------------------------------------------------------------------ Mitglieder

    @Override
    public void onGuildMemberJoin(GuildMemberJoinEvent event) {
        User user = event.getUser();
        send(event.getGuild(), "📥 Beigetreten",
                user.getAsMention() + " (" + user.getName() + ")\n"
                        + "**Konto erstellt:** " + TimeFormat.RELATIVE.format(user.getTimeCreated())
                        + "\n**Mitglieder:** " + event.getGuild().getMemberCount(), GREEN);
    }

    @Override
    public void onGuildMemberRemove(GuildMemberRemoveEvent event) {
        User user = event.getUser();
        String roles = event.getMember() == null ? "" : event.getMember().getRoles().stream()
                .map(r -> r.getAsMention()).collect(Collectors.joining(", "));
        send(event.getGuild(), "📤 Verlassen",
                user.getAsMention() + " (" + user.getName() + ")"
                        + (roles.isEmpty() ? "" : "\n**Rollen:** " + roles)
                        + "\n**Mitglieder:** " + event.getGuild().getMemberCount(), GRAY);
    }

    @Override
    public void onGuildBan(GuildBanEvent event) {
        send(event.getGuild(), "🔨 Gebannt",
                event.getUser().getAsMention() + " (" + event.getUser().getName() + ")", RED);
    }

    @Override
    public void onGuildUnban(GuildUnbanEvent event) {
        send(event.getGuild(), "♻️ Entbannt",
                event.getUser().getAsMention() + " (" + event.getUser().getName() + ")", GREEN);
    }

    @Override
    public void onGuildMemberUpdateTimeOut(GuildMemberUpdateTimeOutEvent event) {
        User user = event.getUser();
        if (event.getNewTimeOutEnd() != null) {
            send(event.getGuild(), "🔇 Timeout",
                    user.getAsMention() + " (" + user.getName() + ")\n**Bis:** "
                            + TimeFormat.DATE_TIME_SHORT.format(event.getNewTimeOutEnd()), ORANGE);
        } else {
            send(event.getGuild(), "🔊 Timeout aufgehoben", user.getAsMention() + " (" + user.getName() + ")", GREEN);
        }
    }

    // ------------------------------------------------------------------ Hilfsmethoden

    private static GuildMessageChannel channel(Guild guild) {
        try {
            return GuildSettings.getMessageChannel(guild, Key.MOD_LOG_CHANNEL);
        } catch (Exception e) {
            return null;
        }
    }

    private static void send(Guild guild, String title, String text, int color) {
        GuildMessageChannel channel = channel(guild);
        if (channel == null) return;
        channel.sendMessageEmbeds(new EmbedBuilder()
                        .setTitle(title)
                        .setDescription(shorten(text, 4000))
                        .setColor(color)
                        .setTimestamp(Instant.now())
                        .build())
                .setAllowedMentions(EnumSet.noneOf(Message.MentionType.class))
                .queue(null, error -> System.err.println("[ModLog] Konnte nicht schreiben (" + guild.getName()
                        + "): " + error.getMessage()));
    }

    private static String quote(String content) {
        if (content == null || content.isBlank()) return "> *(kein Text)*";
        return "> " + shorten(content, 1500).replace("\n", "\n> ");
    }

    private static String shorten(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 3) + "...";
    }
}