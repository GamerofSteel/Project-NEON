package Moderation;

import Config.BotConfig;
import Config.Lang;
import Connect.ConnectHub;
import Connect.McSession;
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
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.automod.AutoModResponse;
import net.dv8tion.jda.api.entities.automod.AutoModRule;
import net.dv8tion.jda.api.entities.automod.build.AutoModRuleData;
import net.dv8tion.jda.api.entities.automod.build.TriggerConfig;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.events.message.MessageUpdateEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;
import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Beleidigungsfilter – in Discord UND in Minecraft (Chat, Schilder, Bücher, Amboss, /msg – siehe Plugin).
 *
 * Discord:
 *  - Discord-AutoMod-Regel "NEON Wortfilter" (blockiert sofort, bevor jemand die Nachricht sieht)
 *  - zusätzlich prüft der Bot jede Nachricht auf Tricks, die AutoMod nicht kennt (h*re, hur3, h u r e) → löschen
 * Minecraft: das Plugin prüft selbst (Wortliste kommt vom Bot) und meldet Treffer.
 *
 * Jeder Treffer landet im Mod-Log mit Knöpfen – über Strafen entscheidet IMMER das Team, der Bot bestraft nie selbst.
 * Standard: aus. Einschalten mit /filter an. Das Team (Team-Rollen) wird in Discord nicht gefiltert.
 */
public class ChatFilter extends ListenerAdapter {

    private static final String ENABLED = "filter.enabled";
    private static final String ADDED = "filter.add";
    private static final String REMOVED = "filter.remove";
    private static final String RULE_NAME = "NEON Wortfilter";
    private static final String BUTTON = "flt:";
    private static final SecureRandom RANDOM = new SecureRandom();

    private record Hit(String guildId, boolean minecraft, String userId, String serverId, String name, String uuid,
                       String channelId, String messageId, long expiresAt) { }

    private static final Map<String, Hit> HITS = new ConcurrentHashMap<>();
    private static final Map<String, WordFilter> CACHE = new ConcurrentHashMap<>();

    // ------------------------------------------------------------------ Einstellungen

    public static boolean enabled(String guildId) {
        return "1".equals(GuildSettings.getRaw(guildId, ENABLED));
    }

    /** Wortliste dieses Discord-Servers: Grundliste + eigene Wörter − gestrichene. */
    public static List<String> words(String guildId) {
        Set<String> removed = split(GuildSettings.getRaw(guildId, REMOVED));
        Set<String> words = new LinkedHashSet<>();
        for (String word : WordFilter.defaults()) {
            if (!removed.contains(word.replace("=", ""))) words.add(word);
        }
        words.addAll(split(GuildSettings.getRaw(guildId, ADDED)));
        return new ArrayList<>(words);
    }

    private static WordFilter filter(String guildId) {
        String key = guildId + "|" + GuildSettings.getRaw(guildId, ADDED) + "|" + GuildSettings.getRaw(guildId, REMOVED);
        return CACHE.computeIfAbsent(key, k -> new WordFilter(words(guildId)));
    }

    private static Set<String> split(String raw) {
        Set<String> set = new LinkedHashSet<>();
        if (raw == null || raw.isBlank()) return set;
        for (String part : raw.split(",")) if (!part.isBlank()) set.add(part.trim());
        return set;
    }

    /** Für ConnectHub.settings(): geht an das Plugin. */
    public static DataObject pluginSettings(String guildId) {
        DataArray list = DataArray.empty();
        if (enabled(guildId)) for (String word : words(guildId)) list.add(word);
        return DataObject.empty().put("enabled", enabled(guildId)).put("words", list);
    }

    // ------------------------------------------------------------------ Discord: Nachrichten prüfen

    @Override
    public void onMessageReceived(MessageReceivedEvent event) {
        if (event.isFromGuild()) check(event.getGuild(), event.getMember(), event.getMessage());
    }

    @Override
    public void onMessageUpdate(MessageUpdateEvent event) {
        if (event.isFromGuild()) check(event.getGuild(), event.getMember(), event.getMessage());
    }

    private static void check(Guild guild, Member member, Message message) {
        if (member == null || message.getAuthor().isBot() || message.isWebhookMessage()) return;
        String gid = guild.getId();
        if (!enabled(gid) || isStaff(member)) return;
        String word = filter(gid).match(message.getContentRaw());
        if (word == null) {
            // Zweite Stufe: KI (nur melden, nicht löschen)
            AiModeration.check(gid, message.getContentRaw()).thenAccept(verdict -> {
                if (verdict != null) aiReportDiscord(guild, member, message, verdict);
            });
            return;
        }

        String text = message.getContentRaw();
        String channel = message.getChannel().getAsMention();
        message.delete().reason("Wortfilter: " + word).queue(null, e -> { });
        member.getUser().openPrivateChannel()
                .flatMap(dm -> dm.sendMessage(Lang.t(gid,
                        "🚫 Deine Nachricht auf **" + GuildSettings.projectName(guild) + "** wurde entfernt, weil sie unangemessene Sprache enthält.",
                        "🚫 Your message on **" + GuildSettings.projectName(guild) + "** was removed because it contains inappropriate language.")))
                .queue(null, e -> { });

        String token = token();
        HITS.put(token, new Hit(gid, false, member.getId(), null, member.getEffectiveName(), null, null, null, expiry()));
        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("🤬 Beleidigung erkannt · Discord")
                .setColor(0xED4245)
                .setAuthor(member.getEffectiveName(), null, member.getEffectiveAvatarUrl())
                .addField("Mitglied", member.getAsMention(), true)
                .addField("Kanal", channel, true)
                .addField("Erkannt", "`" + word + "`", true)
                .addField("Nachricht (gelöscht)", "||" + MarkdownSanitizer.escape(clip(text, 900)) + "||", false)
                .setTimestamp(Instant.now());
        send(guild, embed.build(), ActionRow.of(
                Button.danger(BUTTON + "timeout:" + token, "⏳ Timeout 10 Min"),
                Button.primary(BUTTON + "warn:" + token, "⚠️ Verwarnen"),
                Button.secondary(BUTTON + "ok:" + token, "✔ War okay")));
    }

    // ------------------------------------------------------------------ Minecraft: Treffer vom Plugin

    /** {"t":"flag","source":"chat|sign|book|anvil|msg","uuid","name","text","word","location","blocked"} */
    public static void onMinecraftFlag(McSession session, DataObject data) {
        Guild guild = ConnectHub.guildOf(session.guildId());
        if (guild == null || !enabled(guild.getId())) return;
        String gid = guild.getId();
        String name = data.getString("name", "?");
        String uuid = data.getString("uuid", "");
        String source = data.getString("source", "chat");

        String token = token();
        HITS.put(token, new Hit(gid, true, null, session.serverId(), name, uuid, null, null, expiry()));
        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("🤬 Beleidigung erkannt · Minecraft (" + sourceLabel(source) + ")")
                .setColor(0xED4245)
                .setAuthor(name, null, "https://mc-heads.net/avatar/" + (uuid.isBlank() ? name : uuid) + "/64")
                .addField("Spieler", MarkdownSanitizer.escape(name), true)
                .addField("Server", session.serverName(), true)
                .addField("Erkannt", "`" + data.getString("word", "?") + "`", true)
                .addField(data.getBoolean("blocked", false) ? "Text (blockiert)" : "Text",
                        "||" + MarkdownSanitizer.escape(clip(data.getString("text", ""), 900)) + "||", false)
                .setTimestamp(Instant.now());
        String location = data.getString("location", "");
        if (!location.isBlank()) embed.addField("Position", "`" + location + "`", true);
        Optional<SQ_LITE_Database.Link> link = uuid.isBlank() ? Optional.empty() : SQ_LITE_Database.getLinkByUuid(gid, uuid);
        link.ifPresent(l -> embed.addField("Discord", "<@" + l.discordId() + ">", true));

        send(guild, embed.build(), ActionRow.of(
                Button.danger(BUTTON + "mcmute:" + token, "🔇 Mute 1 Std."),
                Button.danger(BUTTON + "mckick:" + token, "👢 Kick"),
                Button.primary(BUTTON + "warn:" + token, "⚠️ Verwarnen"),
                Button.secondary(BUTTON + "ok:" + token, "✔ War okay")));
    }

    // ------------------------------------------------------------------ KI-Verdacht (nur melden)

    private static void aiReportDiscord(Guild guild, Member member, Message message, AiModeration.Verdict verdict) {
        String gid = guild.getId();
        String token = token();
        HITS.put(token, new Hit(gid, false, member.getId(), null, member.getEffectiveName(), null,
                message.getChannel().getId(), message.getId(), expiry()));
        boolean care = verdict.category().contains("Selbstgefährdung");
        EmbedBuilder embed = new EmbedBuilder()
                .setTitle((care ? "💛 " : "🤖 ") + "KI-Verdacht: " + verdict.category() + " · Discord")
                .setColor(care ? 0xF1C40F : 0xE67E22)
                .setAuthor(member.getEffectiveName(), null, member.getEffectiveAvatarUrl())
                .addField("Mitglied", member.getAsMention(), true)
                .addField("Nachricht", message.getJumpUrl(), true)
                .addField("Sicherheit", Math.round(verdict.score() * 100) + " %", true)
                .addField("Text", "||" + MarkdownSanitizer.escape(clip(message.getContentRaw(), 900)) + "||", false)
                .setFooter(care ? "Bitte persönlich nachfragen – keine Strafe. Die Nachricht wurde nicht gelöscht."
                        : "Die KI kann sich irren – die Nachricht wurde nicht gelöscht.")
                .setTimestamp(Instant.now());
        send(guild, embed.build(), care
                ? ActionRow.of(Button.secondary(BUTTON + "ok:" + token, "✔ Gesehen"))
                : ActionRow.of(
                Button.danger(BUTTON + "delete:" + token, "🗑 Löschen"),
                Button.danger(BUTTON + "timeout:" + token, "⏳ Timeout 10 Min"),
                Button.primary(BUTTON + "warn:" + token, "⚠️ Verwarnen"),
                Button.secondary(BUTTON + "ok:" + token, "✔ War okay")));
    }

    /** Minecraft-Chat (kommt über ConnectHub.onChat): Wortliste hat schon das Plugin geprüft, hier nur noch die KI. */
    public static void aiCheckMinecraft(McSession session, String name, String uuid, String text) {
        String gid = session.guildId();
        if (gid == null || !enabled(gid) || !AiModeration.enabled(gid)) return;
        AiModeration.check(gid, text).thenAccept(verdict -> {
            if (verdict == null) return;
            Guild guild = ConnectHub.guildOf(gid);
            if (guild == null) return;
            String token = token();
            HITS.put(token, new Hit(gid, true, null, session.serverId(), name, uuid, null, null, expiry()));
            boolean care = verdict.category().contains("Selbstgefährdung");
            EmbedBuilder embed = new EmbedBuilder()
                    .setTitle((care ? "💛 " : "🤖 ") + "KI-Verdacht: " + verdict.category() + " · Minecraft (Chat)")
                    .setColor(care ? 0xF1C40F : 0xE67E22)
                    .setAuthor(name, null, "https://mc-heads.net/avatar/" + (uuid.isBlank() ? name : uuid) + "/64")
                    .addField("Spieler", MarkdownSanitizer.escape(name), true)
                    .addField("Server", session.serverName(), true)
                    .addField("Sicherheit", Math.round(verdict.score() * 100) + " %", true)
                    .addField("Text", "||" + MarkdownSanitizer.escape(clip(text, 900)) + "||", false)
                    .setFooter(care ? "Bitte persönlich nachfragen – keine Strafe." : "Die KI kann sich irren – nichts wurde blockiert.")
                    .setTimestamp(Instant.now());
            send(guild, embed.build(), care
                    ? ActionRow.of(Button.secondary(BUTTON + "ok:" + token, "✔ Gesehen"))
                    : ActionRow.of(
                    Button.danger(BUTTON + "mcmute:" + token, "🔇 Mute 1 Std."),
                    Button.danger(BUTTON + "mckick:" + token, "👢 Kick"),
                    Button.primary(BUTTON + "warn:" + token, "⚠️ Verwarnen"),
                    Button.secondary(BUTTON + "ok:" + token, "✔ War okay")));
        });
    }

    // ------------------------------------------------------------------ Knöpfe fürs Team

    @Override
    public void onButtonInteraction(ButtonInteractionEvent event) {
        String id = event.getComponentId();
        if (!id.startsWith(BUTTON)) return;
        Member member = event.getMember();
        if (member == null || !isStaff(member)) {
            event.reply("❌ Nur das Team.").setEphemeral(true).queue();
            return;
        }
        String[] parts = id.substring(BUTTON.length()).split(":", 2);
        if (parts.length < 2) return;
        String action = parts[0];
        Hit hit = HITS.get(parts[1]);
        if (hit == null || hit.expiresAt() < System.currentTimeMillis()) {
            event.reply("⌛ Zu alt (oder der Bot wurde neu gestartet) – bitte per Hand entscheiden.").setEphemeral(true).queue();
            return;
        }
        Guild guild = event.getGuild();
        if (guild == null) return;
        String gid = guild.getId();
        String result;

        switch (action) {
            case "timeout" -> {
                Member target = guild.getMemberById(hit.userId());
                if (target == null || !guild.getSelfMember().canInteract(target)) {
                    event.reply("❌ Mitglied nicht gefunden oder steht über mir.").setEphemeral(true).queue();
                    return;
                }
                target.timeoutFor(Duration.ofMinutes(10)).reason("Wortfilter – von " + member.getUser().getName()).queue();
                result = "⏳ Timeout 10 Min.";
            }
            case "warn" -> {
                String text = Lang.t(gid, "⚠️ **Verwarnung** vom Team von " + GuildSettings.projectName(guild)
                                + ": Bitte achte auf deine Sprache. Beim nächsten Mal gibt es eine Strafe.",
                        "⚠️ **Warning** from the " + GuildSettings.projectName(guild)
                                + " team: please watch your language. Next time there will be a penalty.");
                if (hit.minecraft()) {
                    McSession session = session(gid, hit.serverId());
                    if (session != null) {
                        session.send(DataObject.empty().put("t", "player_msg").put("uuid", hit.uuid()).put("kind", "error")
                                .put("text", text.replace("**", "")));
                    }
                    SQ_LITE_Database.getLinkByUuid(gid, hit.uuid()).ifPresent(l -> dm(guild, l.discordId(), text));
                } else {
                    dm(guild, hit.userId(), text);
                }
                result = "⚠️ Verwarnt";
            }
            case "mcmute", "mckick" -> {
                McSession session = session(gid, hit.serverId());
                if (session == null) {
                    event.reply("❌ Der Minecraft-Server ist gerade nicht verbunden.").setEphemeral(true).queue();
                    return;
                }
                boolean mute = action.equals("mcmute");
                DataObject args = DataObject.empty().put("action", mute ? "tempmute" : "kick").put("player", hit.name())
                        .put("duration", mute ? "1h" : "").put("reason", Lang.t(gid, "Unangemessene Sprache", "Inappropriate language"))
                        .put("by", member.getEffectiveName());
                event.deferEdit().queue();
                session.request("punish", args, 10).whenComplete((data, error) -> {
                    String outcome = error == null ? (mute ? "🔇 Mute 1 Std." : "👢 Kick")
                            : "❌ " + (error.getCause() != null ? error.getCause().getMessage() : error.getMessage());
                    finish(event, member, outcome, true);
                });
                return;
            }
            case "delete" -> {
                var channel = hit.channelId() == null ? null : guild.getChannelById(GuildMessageChannel.class, hit.channelId());
                if (channel == null) {
                    event.reply("❌ Kanal nicht gefunden.").setEphemeral(true).queue();
                    return;
                }
                channel.deleteMessageById(hit.messageId()).reason("KI-Verdacht – von " + member.getUser().getName())
                        .queue(null, e -> { });
                result = "🗑 Gelöscht";
            }
            case "ok" -> result = event.getButton().getLabel().contains("Gesehen") ? "✔ Gesehen" : "✔ War okay";
            default -> {
                return;
            }
        }
        HITS.remove(parts[1]);
        finish(event, member, result, false);
    }

    private static void finish(ButtonInteractionEvent event, Member member, String result, boolean deferred) {
        MessageEmbed old = event.getMessage().getEmbeds().isEmpty() ? null : event.getMessage().getEmbeds().get(0);
        EmbedBuilder updated = old == null ? new EmbedBuilder() : new EmbedBuilder(old);
        updated.addField("Entscheidung", result + " – " + member.getAsMention(), false);
        if (result.startsWith("✔")) updated.setColor(0x95A5A6);
        if (deferred) event.getHook().editOriginalEmbeds(updated.build()).setComponents().queue();
        else event.editMessageEmbeds(updated.build()).setComponents().queue();
    }

    // ------------------------------------------------------------------ /filter

    public static SlashCommandData data() {
        return Commands.slash("filter", "Beleidigungsfilter für Discord und Minecraft (Team)")
                .addSubcommands(
                        new SubcommandData("status", "Zeigt, ob der Filter an ist und welche Wörter er kennt"),
                        new SubcommandData("an", "Filter einschalten (Discord + Minecraft, richtet Discord-AutoMod ein)"),
                        new SubcommandData("aus", "Filter ausschalten"),
                        new SubcommandData("wort-add", "Eigenes Wort hinzufügen (=wort = nur genau so, \"zwei worte\" = Wortgruppe)")
                                .addOption(OptionType.STRING, "wort", "Wort oder Wortgruppe", true),
                        new SubcommandData("wort-remove", "Wort entfernen (auch aus der Grundliste)")
                                .addOption(OptionType.STRING, "wort", "Wort oder Wortgruppe", true),
                        new SubcommandData("ki-an", "KI-Prüfung zusätzlich zur Wortliste (meldet nur, Nachrichten gehen an OpenAI)"),
                        new SubcommandData("ki-aus", "KI-Prüfung ausschalten"));
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (!event.getName().equals("filter")) return;
        Guild guild = event.getGuild();
        Member member = event.getMember();
        String sub = event.getSubcommandName();
        if (guild == null || member == null || sub == null) return;
        if (!isAdmin(member)) {
            event.reply("❌ Nur für Admins und das Team.").setEphemeral(true).queue();
            return;
        }
        String gid = guild.getId();

        switch (sub) {
            case "status" -> {
                List<String> words = words(gid);
                String ai = AiModeration.enabled(gid) ? "🤖 KI-Prüfung an" : "⚪ KI-Prüfung aus (`/filter ki-an`)";
                event.reply((enabled(gid) ? "🟢 **Filter an**" : "⚪ **Filter aus** – einschalten mit `/filter an`")
                                + "\n" + ai
                                + "\n**" + words.size() + " Wörter:** ||" + MarkdownSanitizer.escape(clip(String.join(", ", words), 1700)) + "||"
                                + "\n-# Gilt in Discord (nicht für das Team) und in Minecraft: Chat, Schilder, Bücher, Amboss, /msg.")
                        .setEphemeral(true).queue();
            }
            case "an" -> {
                GuildSettings.setRaw(gid, ENABLED, "1");
                ConnectHub.pushSettings(gid);
                event.deferReply(true).queue();
                syncAutoMod(guild, note -> event.getHook().editOriginal("🟢 **Filter an.**\n" + note
                        + "\n• Minecraft: Chat, Schilder, Bücher, Amboss und /msg werden geprüft (Plugin ab 0.3.2)."
                        + "\n• Treffer kommen ins Mod-Log – über Strafen entscheidet ihr.").queue());
                BotLog.log(guild, "🛡️ Wortfilter an", member.getAsMention() + " hat den Filter eingeschaltet.", BotLog.GREEN);
            }
            case "aus" -> {
                GuildSettings.setRaw(gid, ENABLED, "0");
                ConnectHub.pushSettings(gid);
                removeAutoMod(guild);
                event.reply("⚪ **Filter aus.** Die Discord-AutoMod-Regel wurde entfernt.").setEphemeral(true).queue();
                BotLog.log(guild, "🛡️ Wortfilter aus", member.getAsMention() + " hat den Filter ausgeschaltet.", BotLog.GRAY);
            }
            case "wort-add", "wort-remove" -> {
                String word = event.getOption("wort").getAsString().trim().toLowerCase(Locale.ROOT).replace(",", "");
                if (word.replace("=", "").length() < 3 || word.length() > 60) {
                    event.reply("❌ 3–60 Zeichen bitte.").setEphemeral(true).queue();
                    return;
                }
                boolean add = sub.equals("wort-add");
                Set<String> added = split(GuildSettings.getRaw(gid, ADDED));
                Set<String> removed = split(GuildSettings.getRaw(gid, REMOVED));
                if (add) {
                    added.add(word);
                    removed.remove(word.replace("=", ""));
                } else {
                    added.remove(word);
                    removed.add(word.replace("=", ""));
                }
                GuildSettings.setRaw(gid, ADDED, String.join(",", added));
                GuildSettings.setRaw(gid, REMOVED, String.join(",", removed));
                ConnectHub.pushSettings(gid);
                if (enabled(gid)) syncAutoMod(guild, note -> { });
                event.reply((add ? "✅ Hinzugefügt: " : "✅ Entfernt: ") + "||" + MarkdownSanitizer.escape(word) + "||").setEphemeral(true).queue();
            }
            case "ki-an" -> {
                if (!AiModeration.hasKey()) {
                    event.reply("❌ Die KI-Prüfung ist für diesen Bot noch nicht eingerichtet (kein OpenAI-Schlüssel).")
                            .setEphemeral(true).queue();
                    return;
                }
                GuildSettings.setRaw(gid, AiModeration.ENABLED, "1");
                event.reply("🤖 **KI-Prüfung an.**\n"
                                + "• Prüft Discord-Nachrichten und den Minecraft-Chat, die die Wortliste nicht erkennt.\n"
                                + "• **Meldet nur** (Mod-Log mit Knöpfen) – sie löscht und bestraft nie.\n"
                                + "• ⚠️ **Datenschutz:** Nachrichten gehen zur Prüfung an OpenAI. Bitte in euren Regeln erwähnen.")
                        .setEphemeral(true).queue();
                if (!enabled(gid)) event.getHook().sendMessage("ℹ️ Der Filter selbst ist noch aus – `/filter an`.").setEphemeral(true).queue();
                BotLog.log(guild, "🤖 KI-Prüfung an", member.getAsMention() + " hat die KI-Prüfung eingeschaltet.", BotLog.GREEN);
            }
            case "ki-aus" -> {
                GuildSettings.setRaw(gid, AiModeration.ENABLED, "0");
                event.reply("⚪ **KI-Prüfung aus.** Die Wortliste läuft weiter.").setEphemeral(true).queue();
                BotLog.log(guild, "🤖 KI-Prüfung aus", member.getAsMention() + " hat die KI-Prüfung ausgeschaltet.", BotLog.GRAY);
            }
            default -> { }
        }
    }


    // ------------------------------------------------------------------ Discord-AutoMod

    /** Legt die AutoMod-Regel an bzw. aktualisiert ihre Wörter. Discord blockiert dann sofort. */
    private static void syncAutoMod(Guild guild, java.util.function.Consumer<String> done) {
        if (!guild.getSelfMember().hasPermission(Permission.MANAGE_SERVER)) {
            done.accept("• Discord-AutoMod: ⚠️ dafür fehlt mir das Recht **Server verwalten** – ich lösche Treffer stattdessen selbst.");
            return;
        }
        List<String> keywords = new ArrayList<>();
        for (String word : words(guild.getId())) {
            String k = word.startsWith("=") ? word.substring(1) : word.contains(" ") ? word : word + "*";
            if (k.length() <= 60) keywords.add(k);
            if (keywords.size() >= 1000) break; // Grenze von Discord
        }
        guild.retrieveAutoModRules().queue(rules -> {
            AutoModRule existing = rules.stream().filter(r -> r.getName().equals(RULE_NAME)).findFirst().orElse(null);
            TriggerConfig trigger = TriggerConfig.keywordFilter(keywords);
            if (existing != null) {
                guild.modifyAutoModRuleById(existing.getId()).setTriggerConfig(trigger).queue(
                        ok -> done.accept("• Discord-AutoMod: ✅ Regel **" + RULE_NAME + "** aktualisiert (" + keywords.size() + " Wörter)."),
                        e -> done.accept("• Discord-AutoMod: ⚠️ " + e.getMessage()));
                return;
            }
            GuildMessageChannel log = logChannel(guild);
            List<AutoModResponse> responses = new ArrayList<>();
            responses.add(AutoModResponse.blockMessage(Lang.t(guild.getId(), "Bitte achte auf deine Sprache.", "Please watch your language.")));
            if (log != null) responses.add(AutoModResponse.sendAlert(log));
            List<Role> exempt = GuildSettings.getRoles(guild, Key.TEAM_ROLES);
            AutoModRuleData data = AutoModRuleData.onMessage(RULE_NAME, trigger)
                    .putResponses(responses.toArray(new AutoModResponse[0]))
                    .setExemptRoles(exempt);
            guild.createAutoModRule(data).queue(
                    ok -> done.accept("• Discord-AutoMod: ✅ Regel **" + RULE_NAME + "** angelegt – blockiert sofort (" + keywords.size() + " Wörter)."),
                    e -> done.accept("• Discord-AutoMod: ⚠️ " + e.getMessage() + " – ich lösche Treffer stattdessen selbst."));
        }, e -> done.accept("• Discord-AutoMod: ⚠️ " + e.getMessage()));
    }

    private static void removeAutoMod(Guild guild) {
        if (!guild.getSelfMember().hasPermission(Permission.MANAGE_SERVER)) return;
        guild.retrieveAutoModRules().queue(rules -> rules.stream()
                .filter(r -> r.getName().equals(RULE_NAME))
                .forEach(r -> guild.deleteAutoModRuleById(r.getId()).queue(null, e -> { })), e -> { });
    }

    // ------------------------------------------------------------------ Hilfen

    private static void send(Guild guild, MessageEmbed embed, ActionRow buttons) {
        GuildMessageChannel channel = logChannel(guild);
        if (channel == null) return;
        channel.sendMessageEmbeds(embed).setComponents(buttons)
                .setAllowedMentions(EnumSet.noneOf(Message.MentionType.class))
                .queue(null, e -> System.err.println("[ChatFilter] Mod-Log: " + e.getMessage()));
    }

    private static GuildMessageChannel logChannel(Guild guild) {
        GuildMessageChannel channel = GuildSettings.getMessageChannel(guild, Key.MOD_LOG_CHANNEL);
        return channel != null ? channel : GuildSettings.getMessageChannel(guild, Key.LOG_CHANNEL);
    }

    private static McSession session(String guildId, String serverId) {
        for (McSession s : ConnectHub.sessions(guildId)) if (s.serverId().equals(serverId)) return s;
        return null;
    }

    private static void dm(Guild guild, String userId, String text) {
        guild.getJDA().retrieveUserById(userId).flatMap(u -> u.openPrivateChannel())
                .flatMap(dm -> dm.sendMessage(text)).queue(null, e -> { });
    }

    private static boolean isStaff(Member member) {
        return BotConfig.isOwner(member.getId())
                || member.hasPermission(Permission.MESSAGE_MANAGE)
                || GuildSettings.hasAnyRole(member, Key.TEAM_ROLES);
    }

    private static boolean isAdmin(Member member) {
        return isStaff(member) || member.hasPermission(Permission.MANAGE_SERVER);
    }

    private static String token() {
        return Long.toString(Math.abs(RANDOM.nextLong()), 36);
    }

    private static long expiry() {
        return System.currentTimeMillis() + TimeUnit.HOURS.toMillis(24);
    }

    private static String sourceLabel(String source) {
        return switch (source) {
            case "sign" -> "Schild";
            case "book" -> "Buch";
            case "anvil" -> "Amboss";
            case "msg" -> "Privatnachricht";
            default -> "Chat";
        };
    }

    private static String clip(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }
}