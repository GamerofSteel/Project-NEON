package Connect;

import Config.BotConfig;
import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Datenbanken.SQ_LITE_Database;
import Logs.BotLog;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;
import net.dv8tion.jda.api.utils.data.DataObject;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Moderation zwischen Minecraft und Discord:
 *  - Strafen ingame (über JEDES Ban-Plugin, erkannt am Befehl) → Eintrag im Mod-Log
 *  - /mc ban|kick|mute|unban|unmute aus Discord → nach Bestätigung führt das Ban-Plugin des Servers sie aus
 * NEON-Connect speichert selbst keine Strafen – die Wahrheit liegt im Ban-Plugin.
 */
public class McModeration extends ListenerAdapter {

    private static final String CONFIRM = "mcmod:ok:";
    private static final String CANCEL = "mcmod:no:";
    private static final Pattern NAME = Pattern.compile("^\\.?[A-Za-z0-9_]{3,16}$");
    private static final Pattern DURATION = Pattern.compile("^\\d+[a-zA-Z]{1,7}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    private record Pending(String guildId, String userId, String serverId, String action, String player,
                           String reason, String duration, long expiresAt) { }

    private static final Map<String, Pending> PENDING = new ConcurrentHashMap<>();

    // ------------------------------------------------------------------ Mod-Log (Strafen ingame)

    /** {"t":"punish","action","target","targetUuid","by","reason","duration"} vom Plugin */
    static void onPunish(McSession session, DataObject data) {
        Guild guild = ConnectHub.guildOf(session.guildId);
        if (guild == null) return;
        log(guild, session.serverName(), data.getString("action", "?"), data.getString("target", "?"),
                data.getString("targetUuid", null), data.getString("by", "?"), data.getString("reason", null),
                data.getString("duration", null), false);
    }

    private static void log(Guild guild, String server, String action, String target, String uuid, String by,
                            String reason, String duration, boolean viaDiscord) {
        GuildMessageChannel channel = GuildSettings.getMessageChannel(guild, Key.MOD_LOG_CHANNEL);
        if (channel == null) channel = GuildSettings.getMessageChannel(guild, Key.LOG_CHANNEL);
        if (channel == null) return;

        EmbedBuilder embed = new EmbedBuilder()
                .setTitle(icon(action) + " " + label(action) + " · " + MarkdownSanitizer.escape(target))
                .setColor(color(action))
                .setThumbnail(NAME.matcher(target).matches()
                        ? "https://mc-heads.net/avatar/" + (uuid != null && !uuid.isBlank() ? uuid : target) + "/64" : null)
                .addField("Von", MarkdownSanitizer.escape(by) + (viaDiscord ? " (über Discord)" : ""), true)
                .addField("Server", server, true)
                .setTimestamp(Instant.now());
        if (duration != null && !duration.isBlank()) embed.addField("Dauer", "`" + duration + "`", true);
        if (reason != null && !reason.isBlank()) embed.addField("Grund", MarkdownSanitizer.escape(reason), false);

        // Verknüpfter Discord-Account des Spielers
        Optional<SQ_LITE_Database.Link> link = uuid == null || uuid.isBlank() ? Optional.empty()
                : SQ_LITE_Database.getLinkByUuid(guild.getId(), uuid.toLowerCase());
        if (link.isEmpty() && NAME.matcher(target).matches()) {
            link = SQ_LITE_Database.getAllLinks(guild.getId()).stream()
                    .filter(l -> target.equalsIgnoreCase(l.mcName())).findFirst();
        }
        link.ifPresent(l -> embed.addField("Discord", "<@" + l.discordId() + ">", true));

        channel.sendMessageEmbeds(embed.build())
                .setAllowedMentions(EnumSet.noneOf(Message.MentionType.class))
                .queue(null, e -> System.err.println("[McModeration] Mod-Log: " + e.getMessage()));
    }

    // ------------------------------------------------------------------ /mc aus Discord

    public static SlashCommandData data() {
        OptionData player = new OptionData(OptionType.STRING, "spieler", "Minecraft-Name", true);
        OptionData reason = new OptionData(OptionType.STRING, "grund", "Grund (sieht der Spieler)", false).setMaxLength(200);
        OptionData duration = new OptionData(OptionType.STRING, "dauer", "z. B. 30m, 12h, 7d – leer = dauerhaft", false);
        OptionData server = new OptionData(OptionType.STRING, "server", "Nur nötig, wenn mehrere Server verbunden sind", false);
        return Commands.slash("mc", "Minecraft-Moderation (Team)")
                .addSubcommands(
                        new SubcommandData("ban", "Spieler bannen (über das Ban-Plugin des Servers)").addOptions(player, reason, duration, server),
                        new SubcommandData("kick", "Spieler vom Server werfen").addOptions(player, reason, server),
                        new SubcommandData("mute", "Spieler stummschalten").addOptions(player, reason, duration, server),
                        new SubcommandData("unban", "Bann aufheben").addOptions(player, server),
                        new SubcommandData("unmute", "Stummschaltung aufheben").addOptions(player, server));
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (!event.getName().equals("mc")) return;
        Guild guild = event.getGuild();
        Member member = event.getMember();
        String sub = event.getSubcommandName();
        if (guild == null || member == null || sub == null) return;
        if (!isStaff(member)) {
            event.reply("❌ Nur das Team darf Minecraft-Strafen vergeben.").setEphemeral(true).queue();
            return;
        }

        String player = event.getOption("spieler", "", OptionMapping::getAsString).trim();
        String reason = event.getOption("grund", "", OptionMapping::getAsString).trim();
        String duration = event.getOption("dauer", "", OptionMapping::getAsString).trim().replace(" ", "");
        String serverName = event.getOption("server", "", OptionMapping::getAsString).trim();
        if (!NAME.matcher(player).matches()) {
            event.reply("❌ **" + MarkdownSanitizer.escape(player) + "** ist kein gültiger Minecraft-Name.").setEphemeral(true).queue();
            return;
        }
        if (!duration.isEmpty() && !DURATION.matcher(duration).matches()) {
            event.reply("❌ Dauer bitte wie `30m`, `12h`, `7d` oder `2w` angeben.").setEphemeral(true).queue();
            return;
        }

        // Welcher Server?
        Collection<McSession> sessions = ConnectHub.sessions(guild.getId());
        McSession session;
        if (!serverName.isEmpty()) {
            session = ConnectHub.sessionByName(guild.getId(), serverName);
        } else if (sessions.size() == 1) {
            session = sessions.iterator().next();
        } else {
            session = null;
        }
        if (session == null) {
            List<String> names = new ArrayList<>();
            for (McSession s : sessions) names.add("`" + s.serverName() + "`");
            event.reply(sessions.isEmpty() ? "❌ Gerade ist kein Minecraft-Server verbunden."
                    : "ℹ️ Welcher Server? `server:` angeben – verbunden: " + String.join(", ", names)).setEphemeral(true).queue();
            return;
        }

        String action = switch (sub) {
            case "ban" -> duration.isEmpty() ? "ban" : "tempban";
            case "mute" -> duration.isEmpty() ? "mute" : "tempmute";
            default -> sub;
        };
        String token = Long.toString(Math.abs(RANDOM.nextLong()), 36);
        PENDING.put(token, new Pending(guild.getId(), member.getId(), session.serverId(), action, player, reason, duration,
                System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(2)));

        EmbedBuilder preview = new EmbedBuilder()
                .setTitle(icon(action) + " " + label(action) + " · " + MarkdownSanitizer.escape(player) + " – wirklich?")
                .setColor(color(action))
                .setThumbnail("https://mc-heads.net/avatar/" + player + "/64")
                .addField("Server", session.serverName(), true)
                .setFooter("Läuft über das Ban-Plugin des Servers · Bestätigung gilt 2 Minuten");
        if (!duration.isEmpty()) preview.addField("Dauer", "`" + duration + "`", true);
        if (!reason.isEmpty()) preview.addField("Grund", MarkdownSanitizer.escape(reason), false);

        event.replyEmbeds(preview.build()).setEphemeral(true)
                .setComponents(ActionRow.of(
                        Button.danger(CONFIRM + token, "✅ Ausführen"),
                        Button.secondary(CANCEL + token, "Abbrechen")))
                .queue();
    }

    @Override
    public void onButtonInteraction(ButtonInteractionEvent event) {
        String id = event.getComponentId();
        boolean confirm = id.startsWith(CONFIRM);
        if (!confirm && !id.startsWith(CANCEL)) return;
        String token = id.substring(confirm ? CONFIRM.length() : CANCEL.length());
        Pending p = PENDING.remove(token);

        if (!confirm) {
            event.editMessage("Abgebrochen.").setEmbeds().setComponents().queue();
            return;
        }
        Member member = event.getMember();
        if (p == null || p.expiresAt() < System.currentTimeMillis() || member == null
                || !member.getId().equals(p.userId()) || !isStaff(member)) {
            event.editMessage("⌛ Abgelaufen – bitte den Befehl nochmal ausführen.").setEmbeds().setComponents().queue();
            return;
        }
        McSession session = null;
        for (McSession s : ConnectHub.sessions(p.guildId())) {
            if (s.serverId().equals(p.serverId())) session = s;
        }
        if (session == null) {
            event.editMessage("❌ Der Server ist nicht mehr verbunden.").setEmbeds().setComponents().queue();
            return;
        }

        event.deferEdit().queue();
        McSession target = session;
        DataObject args = DataObject.empty().put("action", p.action()).put("player", p.player())
                .put("reason", p.reason()).put("duration", p.duration()).put("by", member.getEffectiveName());
        target.request("punish", args, 10).whenComplete((data, error) -> {
            if (error != null) {
                Throwable cause = error.getCause() != null ? error.getCause() : error;
                event.getHook().editOriginal("❌ " + cause.getMessage()).setEmbeds().setComponents().queue();
                return;
            }
            event.getHook().editOriginal("✅ Ausgeführt auf **" + target.serverName() + "**: `/" + data.getString("command", "?") + "`")
                    .setEmbeds().setComponents().queue();
            Guild guild = event.getGuild();
            if (guild != null) {
                log(guild, target.serverName(), p.action(), p.player(), null, member.getEffectiveName(),
                        p.reason(), p.duration(), true);
                BotLog.log(guild, icon(p.action()) + " Minecraft-Strafe über Discord", member.getAsMention() + ": **"
                        + label(p.action()) + "** " + p.player() + " auf " + target.serverName(), BotLog.ORANGE);
            }
        });
    }

    // ------------------------------------------------------------------ Hilfen

    private static boolean isStaff(Member member) {
        return BotConfig.isOwner(member.getId())
                || member.hasPermission(Permission.BAN_MEMBERS)
                || member.hasPermission(Permission.MANAGE_SERVER)
                || GuildSettings.hasAnyRole(member, Key.TEAM_ROLES);
    }

    private static String label(String action) {
        return switch (action) {
            case "ban" -> "Bann";
            case "tempban" -> "Zeitbann";
            case "ipban" -> "IP-Bann";
            case "mute" -> "Mute";
            case "tempmute" -> "Zeit-Mute";
            case "kick" -> "Kick";
            case "warn" -> "Verwarnung";
            case "unban" -> "Entbannt";
            case "unmute" -> "Mute aufgehoben";
            default -> action;
        };
    }

    private static String icon(String action) {
        return switch (action) {
            case "ban", "tempban", "ipban" -> "🔨";
            case "mute", "tempmute" -> "🔇";
            case "kick" -> "👢";
            case "warn" -> "⚠️";
            case "unban", "unmute" -> "✅";
            default -> "🛡️";
        };
    }

    private static int color(String action) {
        return switch (action) {
            case "ban", "tempban", "ipban" -> 0xED4245;
            case "mute", "tempmute", "warn" -> 0xF1C40F;
            case "kick" -> 0xE67E22;
            case "unban", "unmute" -> 0x3BA55D;
            default -> 0x5865F2;
        };
    }
}