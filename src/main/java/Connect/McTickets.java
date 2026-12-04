package Connect;

import Config.Lang;
import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Datenbanken.PanelConfig;
import Datenbanken.SQ_LITE_Database;
import Logs.BotLog;
import Logs.OwnerAlert;
import applications.TicketSystem;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.requests.restaction.ChannelAction;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;
import net.dv8tion.jda.api.utils.data.DataObject;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Tickets aus Minecraft – nutzt das normale Ticketsystem (Kategorie, Team-Rollen, Übernehmen, Schließen, Transkript):
 *  - /report <Spieler> <Grund>  → Ticket "report-<name>" mit Positionen beider Spieler
 *  - /support <Text>            → neues Ticket "support-<name>" oder Antwort in das offene Ticket
 *  - Was das Team im Ticket-Kanal schreibt, bekommt der Spieler ingame (offline: beim nächsten Beitritt)
 *  - Beim Schließen bekommt der Spieler ingame Bescheid
 *
 * Kanal-Topic: "ticket:mc:<uuid>:<serverId>:<name>" (siehe TicketSystem.ownerDisplay).
 * Ist der Spieler mit Discord verknüpft, sieht er den Kanal auch in Discord und kann dort schreiben.
 */
public class McTickets extends ListenerAdapter {

    private static final String TOPIC_PREFIX = "ticket:mc:";
    private static final Pattern NAME = Pattern.compile("^\\.?[A-Za-z0-9_]{3,16}$");
    private static final Pattern UUID = Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    // ------------------------------------------------------------------ Minecraft → Discord

    /** {"t":"ticket","kind":"report|support","uuid","name","text","target","targetUuid","location","targetLocation"} */
    static void onTicket(McSession session, DataObject data) {
        String uuid = data.getString("uuid", "").toLowerCase(Locale.ROOT);
        String name = data.getString("name", "");
        String text = clip(data.getString("text", "").trim(), 1500);
        String kind = "report".equals(data.getString("kind", "")) ? "report" : "support";
        if (!UUID.matcher(uuid).matches() || !NAME.matcher(name).matches() || text.isBlank()) return;

        Guild guild = session.guildId == null ? null : ConnectHub.guildOf(session.guildId);
        if (guild == null) return;
        String gid = guild.getId();

        TextChannel open = find(guild, uuid);
        if (open != null) {
            // Schon ein Ticket offen → hineinschreiben statt ein zweites anzulegen
            open.sendMessageEmbeds(playerEmbed(gid, data, kind, name, uuid, text, session).build())
                    .setAllowedMentions(EnumSet.noneOf(Message.MentionType.class)).queue();
            notify(session, uuid, "ack", null, Lang.t(gid, "Nachricht ans Team geschickt.", "Message sent to the team."));
            return;
        }
        if (GuildSettings.getCategory(guild, Key.TICKET_CATEGORY) == null) {
            notify(session, uuid, "error", null, Lang.t(gid, "Tickets sind im Discord noch nicht eingerichtet.",
                    "Tickets are not set up in Discord yet."));
            return;
        }
        create(guild, session, data, kind, name, uuid, text);
    }

    private static void create(Guild guild, McSession session, DataObject data, String kind, String name, String uuid, String text) {
        String gid = guild.getId();
        EnumSet<Permission> none = EnumSet.noneOf(Permission.class);
        EnumSet<Permission> userPerms = EnumSet.of(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND,
                Permission.MESSAGE_HISTORY, Permission.MESSAGE_ATTACH_FILES);
        EnumSet<Permission> botPerms = EnumSet.of(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND,
                Permission.MESSAGE_EMBED_LINKS, Permission.MESSAGE_HISTORY, Permission.MESSAGE_ATTACH_FILES,
                Permission.MANAGE_CHANNEL);
        List<Role> teamRoles = GuildSettings.getRoles(guild, Key.TEAM_ROLES);
        Category category = GuildSettings.getCategory(guild, Key.TICKET_CATEGORY);

        String channelName = (kind.equals("report") ? "report-" : "support-") + name.replace(".", "").toLowerCase(Locale.ROOT);
        ChannelAction<TextChannel> action = guild.createTextChannel(channelName, category)
                .setTopic(TOPIC_PREFIX + uuid + ":" + session.serverId() + ":" + name)
                .addPermissionOverride(guild.getPublicRole(), none, EnumSet.of(Permission.VIEW_CHANNEL))
                .addMemberPermissionOverride(guild.getSelfMember().getIdLong(), botPerms, none);
        for (Role role : teamRoles) action = action.addPermissionOverride(role, userPerms, none);

        // Verknüpft? Dann sieht der Spieler das Ticket auch in Discord
        Optional<SQ_LITE_Database.Link> link = SQ_LITE_Database.getLinkByUuid(gid, uuid);
        if (link.isPresent()) action = action.addMemberPermissionOverride(Long.parseLong(link.get().discordId()), userPerms, none);

        action.queue(channel -> {
            StringBuilder ping = new StringBuilder();
            for (Role role : teamRoles) ping.append(role.getAsMention()).append(" ");
            link.ifPresent(l -> ping.append("<@").append(l.discordId()).append("> "));

            channel.sendMessage(ping.toString().trim() + "\n" + Lang.t(gid,
                            "Ticket aus **Minecraft** – was ihr hier schreibt, bekommt **" + name + "** ingame.",
                            "Ticket from **Minecraft** – whatever you write here, **" + name + "** gets in-game."))
                    .setEmbeds(playerEmbed(gid, data, kind, name, uuid, text, session).build())
                    .setComponents(TicketSystem.ticketButtons(gid))
                    .queue();

            notify(session, uuid, "ack", null, Lang.t(gid,
                    "Dein Ticket ist beim Team (#" + channel.getName() + "). Antworten bekommst du hier im Chat – "
                            + "zurückschreiben mit /support <Text>.",
                    "Your ticket has reached the team (#" + channel.getName() + "). You will get replies here in chat – "
                            + "answer with /support <text>."));

            BotLog.log(guild, kind.equals("report") ? "🚩 Spieler-Meldung aus Minecraft" : "🎫 Ticket aus Minecraft",
                    "**" + name + "** auf **" + session.serverName() + "** → " + channel.getAsMention()
                            + (kind.equals("report") ? "\n**Gemeldet:** " + data.getString("target", "?") : ""),
                    kind.equals("report") ? BotLog.ORANGE : BotLog.GREEN);
        }, error -> {
            System.err.println("[McTickets] Kanal konnte nicht erstellt werden: " + error.getMessage());
            OwnerAlert.error("Ticket aus Minecraft konnte nicht erstellt werden", error.getMessage(), guild);
            notify(session, uuid, "error", null, Lang.t(gid, "Das Ticket konnte nicht erstellt werden – bitte melde dich im Discord.",
                    "The ticket could not be created – please contact us on Discord."));
        });
    }

    private static EmbedBuilder playerEmbed(String gid, DataObject data, String kind, String name, String uuid, String text,
                                            McSession session) {
        EmbedBuilder embed = new EmbedBuilder()
                .setAuthor(name + " (Minecraft)", null, "https://mc-heads.net/avatar/" + uuid + "/64")
                .setColor(kind.equals("report") ? 0xE67E22 : PanelConfig.color(gid, PanelConfig.TICKET))
                .setTimestamp(Instant.now());
        if (kind.equals("report")) {
            String target = data.getString("target", "?");
            String targetUuid = data.getString("targetUuid", "");
            embed.setTitle("🚩 " + Lang.t(gid, "Meldung gegen ", "Report against ") + MarkdownSanitizer.escape(target))
                    .setDescription(MarkdownSanitizer.escape(text))
                    .setThumbnail("https://mc-heads.net/avatar/" + (UUID.matcher(targetUuid).matches() ? targetUuid : target) + "/64")
                    .addField(Lang.t(gid, "Gemeldeter Spieler", "Reported player"), MarkdownSanitizer.escape(target)
                            + (data.getBoolean("targetOnline", false) ? " 🟢 online" : " ⚪ offline"), true)
                    .addField("Server", session.serverName(), true);
            String loc = data.getString("location", "");
            String targetLoc = data.getString("targetLocation", "");
            if (!loc.isBlank()) embed.addField(Lang.t(gid, "Position Melder", "Reporter position"), "`" + loc + "`", true);
            if (!targetLoc.isBlank()) embed.addField(Lang.t(gid, "Position Gemeldeter", "Reported position"), "`" + targetLoc + "`", true);
        } else {
            embed.setDescription(MarkdownSanitizer.escape(text));
        }
        return embed;
    }

    // ------------------------------------------------------------------ Discord → Minecraft

    /** Was im Ticket-Kanal geschrieben wird, geht ingame an den Spieler. */
    @Override
    public void onMessageReceived(MessageReceivedEvent event) {
        if (!event.isFromGuild() || event.getAuthor().isBot() || event.isWebhookMessage()) return;
        if (!(event.getChannel() instanceof TextChannel channel)) return;
        String topic = channel.getTopic();
        if (topic == null || !topic.startsWith(TOPIC_PREFIX)) return;

        String[] owner = parse(topic);
        if (owner == null) return;
        Guild guild = event.getGuild();

        // Schreibt der Spieler selbst (verknüpft) in Discord, muss es nicht zurück ins Spiel
        Optional<SQ_LITE_Database.Link> link = SQ_LITE_Database.getLinkByUuid(guild.getId(), owner[0]);
        if (link.isPresent() && link.get().discordId().equals(event.getAuthor().getId())) return;

        String text = event.getMessage().getContentDisplay().trim();
        if (!event.getMessage().getAttachments().isEmpty()) {
            text += (text.isEmpty() ? "" : " ") + Lang.t(guild.getId(), "[Anhang – im Discord ansehen]", "[attachment – see Discord]");
        }
        if (text.isEmpty()) return;
        String author = event.getMember() != null ? event.getMember().getEffectiveName() : event.getAuthor().getName();

        McSession session = sessionFor(guild.getId(), owner[1]);
        if (session == null) {
            channel.sendMessage(Lang.t(guild.getId(),
                            "⚠️ Der Minecraft-Server ist gerade nicht verbunden – die Nachricht kommt ingame nicht an.",
                            "⚠️ The Minecraft server is not connected right now – the message will not reach the player."))
                    .queue();
            return;
        }
        // Keine Bestätigung als Reaktion (Discord würde den Verfasser jedes Mal benachrichtigen) –
        // der Bot meldet sich nur, wenn die Nachricht NICHT zugestellt werden kann (siehe oben)
        notify(session, owner[0], "reply", author, clip(text, 1000));
    }

    /** Aus TicketSystem.closeChannel: Spieler ingame Bescheid geben. */
    public static void onClosed(TextChannel channel, String ownerPart, String reason) {
        String[] owner = parse("ticket:" + ownerPart);
        if (owner == null) return;
        McSession session = sessionFor(channel.getGuild().getId(), owner[1]);
        if (session == null) return;
        String gid = channel.getGuild().getId();
        notify(session, owner[0], "closed", null, Lang.t(gid, "Dein Ticket wurde geschlossen.", "Your ticket has been closed.")
                + (reason == null || reason.isBlank() ? "" : " " + Lang.t(gid, "Grund: ", "Reason: ") + reason));
    }

    // ------------------------------------------------------------------ Hilfen

    /** Offenes Minecraft-Ticket eines Spielers oder null. */
    static TextChannel find(Guild guild, String uuid) {
        String prefix = TOPIC_PREFIX + uuid + ":";
        for (TextChannel channel : guild.getTextChannels()) {
            String topic = channel.getTopic();
            if (topic != null && topic.startsWith(prefix)) return channel;
        }
        return null;
    }

    /** "ticket:mc:<uuid>:<serverId>:<name>" → {uuid, serverId, name} */
    private static String[] parse(String topic) {
        if (topic == null || !topic.startsWith(TOPIC_PREFIX)) return null;
        String[] parts = topic.substring(TOPIC_PREFIX.length()).split(":", 3);
        return parts.length == 3 ? parts : null;
    }

    private static McSession sessionFor(String guildId, String serverId) {
        for (McSession s : ConnectHub.sessions(guildId)) {
            if (s.serverId().equals(serverId)) return s;
        }
        return null;
    }

    /** Nachricht an einen Spieler (das Plugin hebt sie auf, wenn er gerade offline ist). */
    private static void notify(McSession session, String uuid, String kind, String author, String text) {
        DataObject message = DataObject.empty().put("t", "player_msg").put("uuid", uuid).put("kind", kind)
                .put("text", text).put("lang", Lang.isEnglish(session.guildId) ? "en" : "de");
        if (author != null) message.put("author", author);
        session.send(message);
    }

    private static String clip(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }
}