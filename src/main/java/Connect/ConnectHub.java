package Connect;

import Config.Lang;
import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Logs.BotLog;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.Webhook;
import net.dv8tion.jda.api.entities.channel.attribute.IWebhookContainer;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;
import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;
import org.java_websocket.framing.CloseFrame;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Verbindet die Minecraft-Server (Plugin NEON-Connect) mit Discord:
 *  - Minecraft-Chat → Discord: per Webhook mit Spielername und Kopf als Absender (Minecraft-Chat-Kanal)
 *  - Beitritt, Austritt, erster Beitritt, Tod, Erfolg → kurze Meldung im Minecraft-Chat-Kanal
 *  - Live-Status: EINE Nachricht im Live-Status-Kanal, die alle ~20 s aktualisiert wird (nur bei Änderungen)
 *  - Discord → Minecraft: DiscordChatBridge schickt über das Plugin, wenn eins verbunden ist (sonst RCON)
 *
 * Alles, was an Discord geht, läuft über EINEN eigenen Thread – so bleibt die Reihenfolge erhalten und
 * die Verbindung zum Plugin wird nie durch Discord-Anfragen blockiert.
 */
public final class ConnectHub {

    private ConnectHub() {}

    private static final String WEBHOOK_NAME = "NEON Minecraft-Chat";
    private static final long STATUS_STALE_MS = 60_000; // ohne Status seit 60 s = offline

    private static volatile JDA jda;
    // Discord-Server-ID -> (Minecraft-Server-ID -> Verbindung)
    private static final Map<String, Map<String, McSession>> SESSIONS = new ConcurrentHashMap<>();
    private static final Map<String, Webhook> WEBHOOKS = new ConcurrentHashMap<>();
    private static final Map<String, Integer> LAST_STATUS_HASH = new ConcurrentHashMap<>();

    private static final ExecutorService DISCORD = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Connect-Discord");
        t.setDaemon(true);
        return t;
    });
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Connect-Status");
        t.setDaemon(true);
        return t;
    });

    /** In MainBot einmal aufrufen (vor dem Start des ConnectServers). */
    public static void init(JDA instance) {
        jda = instance;
        TIMER.scheduleWithFixedDelay(ConnectHub::updateAllStatus, 20, 20, TimeUnit.SECONDS);
    }

    // ------------------------------------------------------------------ Verbindungen

    static void register(McSession session, boolean firstPairing) {
        Map<String, McSession> servers = SESSIONS.computeIfAbsent(session.guildId, k -> new ConcurrentHashMap<>());
        McSession old = servers.put(session.serverId, session);
        if (old != null && old != session) old.close(CloseFrame.NORMAL, "Neue Verbindung desselben Servers");
        System.out.println("[Connect] " + session.serverName + " verbunden (" + session.software + ", Discord " + session.guildId + ")");

        Guild guild = guild(session.guildId);
        if (guild != null && firstPairing) {
            BotLog.log(guild, "🔌 Minecraft-Server gekoppelt",
                    "**" + session.serverName + "** · " + session.software + " · Plugin " + session.pluginVersion
                            + (session.integrations.isBlank() ? "" : "\n**Erkannte Plugins:** " + session.integrations),
                    BotLog.GREEN);
        }
        if (guild != null && GuildSettings.getRaw(session.guildId, "connect.live_auto") == null) {
            // Einmalig beim ersten Verbinden: Live-Status-Kanal anlegen, falls noch keiner eingestellt ist.
            // Danach nie wieder automatisch – wer ihn entfernt, will ihn auch nicht zurück.
            GuildSettings.setRaw(session.guildId, "connect.live_auto", "1");
            DISCORD.submit(() -> ensureLiveStatusChannel(guild));
        }
        DISCORD.submit(() -> updateStatus(session.guildId, true));
        if (guild != null) DISCORD.submit(() -> Rewards.deliverPending(guild, session)); // offline verpasste Ereignisse
        if (guild != null && session.hasLuckPerms() && !Linking.RoleSync.rankMapping(session.guildId).isEmpty()) {
            // Rang-Rollen an Minecraft angleichen (Farbe, getrennt anzeigen, Reihenfolge nach Gewicht)
            DISCORD.submit(() -> {
                try {
                    Linking.RankStyle.apply(guild);
                } catch (Exception e) {
                    System.err.println("[Connect] Rang-Rollen konnten nicht angepasst werden: " + e.getMessage());
                }
            });
        }
    }

    /** Legt den Live-Status-Kanal an, wenn noch keiner gesetzt ist (Fehler landen im Bot-Log). */
    public static void ensureLiveStatusChannel(Guild guild) {
        if (GuildSettings.getMessageChannel(guild, Key.MC_LIVE_STATUS_CHANNEL) != null) return;
        try {
            GuildMessageChannel channel = applications.ServerSetup.createLiveStatusChannel(guild);
            BotLog.log(guild, "📊 Live-Status-Kanal angelegt", channel.getAsMention()
                    + " zeigt jetzt Spieler und Server. Ändern: `/setup start` → ⛏️ Minecraft → 🔌 Server verbinden", BotLog.GREEN);
        } catch (Exception e) {
            System.err.println("[Connect] Live-Status-Kanal konnte nicht angelegt werden: " + e.getMessage());
            BotLog.log(guild, "⚠️ Live-Status-Kanal fehlt", "Konnte ihn nicht anlegen (" + e.getMessage()
                    + "). Dem Bot fehlt vermutlich **Kanäle verwalten**. Alternativ im Assistenten einen Kanal auswählen.", BotLog.GRAY);
        }
    }

    static void unregister(McSession session) {
        Map<String, McSession> servers = SESSIONS.get(session.guildId);
        if (servers != null) servers.remove(session.serverId, session);
        System.out.println("[Connect] " + session.serverName + " getrennt (Discord " + session.guildId + ")");
        DISCORD.submit(() -> updateStatus(session.guildId, true));
    }

    /** Verbundene Minecraft-Server eines Discord-Servers. */
    public static Collection<McSession> sessions(String guildId) {
        Map<String, McSession> servers = SESSIONS.get(guildId);
        return servers == null ? List.of() : List.copyOf(servers.values());
    }

    public static boolean hasServers(String guildId) {
        Map<String, McSession> servers = SESSIONS.get(guildId);
        return servers != null && !servers.isEmpty();
    }

    public static boolean isConnected(String guildId, String serverId) {
        Map<String, McSession> servers = SESSIONS.get(guildId);
        return servers != null && servers.containsKey(serverId);
    }

    /** Trennt einen Server sofort (z. B. nach dem Widerrufen im Assistenten). */
    public static void disconnect(String guildId, String serverId) {
        Map<String, McSession> servers = SESSIONS.get(guildId);
        McSession session = servers == null ? null : servers.remove(serverId);
        if (session != null) {
            session.send(DataObject.empty().put("t", "error").put("code", "bad_token")
                    .put("message", "Dieser Server wurde im Discord entfernt – neu koppeln mit /neon pair <Code>"));
            session.close(CloseFrame.POLICY_VALIDATION, "revoked");
        }
        DISCORD.submit(() -> updateStatus(guildId, true));
    }

    /** Ist auf mindestens einem verbundenen Server LuckPerms installiert? */
    public static boolean hasLuckPerms(String guildId) {
        for (McSession session : sessions(guildId)) {
            if (session.hasLuckPerms()) return true;
        }
        return false;
    }

    /** Verbundener Server mit LuckPerms (der erste) oder null. */
    private static McSession luckPermsSession(String guildId) {
        for (McSession session : sessions(guildId)) {
            if (session.hasLuckPerms()) return session;
        }
        return null;
    }

    // ------------------------------------------------------------------ Anfragen an das Plugin (Stufe 2)

    /**
     * Alle LuckPerms-Gruppen (für den Ränge-Assistenten), ohne Datenbank-Zugang.
     * @return null, wenn kein verbundener Server LuckPerms hat
     */
    public static List<String> luckPermsGroups(String guildId) throws Exception {
        McSession session = luckPermsSession(guildId);
        if (session == null) return null;
        DataObject data = session.request("lp_groups", null, 10).get();
        List<String> groups = new ArrayList<>();
        DataArray array = data.optArray("groups").orElse(DataArray.empty());
        for (int i = 0; i < array.length(); i++) groups.add(array.getString(i).toLowerCase(Locale.ROOT));
        return groups;
    }

    /** Gruppe aus LuckPerms: Anzeigename (oder null), Gewicht, Farbe als RGB (oder null). */
    public record GroupInfo(String name, String display, int weight, Integer color) { }

    /**
     * Alle LuckPerms-Gruppen mit Anzeigename, Gewicht und Farbe aus dem Präfix (Plugin ab 0.2.1).
     * @return Gruppe -> Info; leer bei älterem Plugin oder ohne LuckPerms
     */
    public static Map<String, GroupInfo> luckPermsGroupInfo(String guildId) {
        Map<String, GroupInfo> result = new HashMap<>();
        McSession session = luckPermsSession(guildId);
        if (session == null) return result;
        try {
            DataObject data = session.request("lp_groups", null, 10).get();
            DataArray info = data.optArray("info").orElse(DataArray.empty());
            for (int i = 0; i < info.length(); i++) {
                DataObject g = info.getObject(i);
                String name = g.getString("name", "").toLowerCase(Locale.ROOT);
                if (name.isBlank()) continue;
                Integer color = null;
                String hex = g.getString("color", null);
                if (hex != null && hex.matches("#[0-9a-fA-F]{6}")) color = Integer.parseInt(hex.substring(1), 16);
                result.put(name, new GroupInfo(name, g.getString("display", null), g.getInt("weight", 0), color));
            }
        } catch (Exception e) {
            System.err.println("[Connect] Gruppen-Infos nicht lesbar: " + e.getMessage());
        }
        return result;
    }

    /**
     * Direkte LuckPerms-Gruppen vieler Spieler über das Plugin (wie LuckPermsDatabase.getGroupsBatch).
     * Fragt in Paketen zu 150 Spielern, damit keine Nachricht zu groß wird.
     * @return null, wenn kein verbundener Server LuckPerms hat
     */
    public static Map<String, Set<String>> playerGroups(String guildId, Collection<String> uuids) throws Exception {
        McSession session = luckPermsSession(guildId);
        if (session == null) return null;
        Map<String, Set<String>> result = new HashMap<>();
        List<String> all = new ArrayList<>(uuids);
        for (int from = 0; from < all.size(); from += 150) {
            DataArray chunk = DataArray.empty();
            for (String uuid : all.subList(from, Math.min(all.size(), from + 150))) chunk.add(uuid);
            DataObject data = session.request("player_groups", DataObject.empty().put("uuids", chunk), 30).get();
            DataObject groups = data.optObject("groups").orElse(DataObject.empty());
            for (String uuid : groups.keys()) {
                result.put(uuid.toLowerCase(Locale.ROOT), toSet(groups.optArray(uuid).orElse(DataArray.empty())));
            }
        }
        return result;
    }

    /**
     * Schickt den Verknüpfungs-Code an einen Spieler – auf allen verbundenen Servern (im Netzwerk kann er überall sein).
     * @return Antwort des Servers, auf dem der Spieler online ist ({name, uuid, bedrock}), oder null
     */
    public static DataObject sendLinkCode(String guildId, String name, String code, String project) {
        List<CompletableFuture<DataObject>> futures = new ArrayList<>();
        DataObject args = DataObject.empty().put("name", name).put("code", code).put("project", project)
                .put("lang", Lang.isEnglish(guildId) ? "en" : "de");
        for (McSession session : sessions(guildId)) futures.add(session.request("link_code", args, 8));
        for (CompletableFuture<DataObject> future : futures) {
            try {
                DataObject res = future.get();
                if (res.getBoolean("online", false)) return res;
            } catch (Exception ignored) {
                // Server antwortet nicht – die anderen fragen
            }
        }
        return null;
    }

    /** Server nach Namen (ohne Groß/Klein) oder null. */
    public static McSession sessionByName(String guildId, String name) {
        for (McSession session : sessions(guildId)) {
            if (session.serverName.equalsIgnoreCase(name.trim())) return session;
        }
        return null;
    }

    // ------------------------------------------------------------------ Ränge live (LuckPerms-Ereignis im Plugin)

    /** {"t":"rank","uuid":…,"name":…,"groups":[…]} – sofort die Discord-Rollen anpassen. */
    static void onRank(McSession session, DataObject data) {
        String uuid = data.getString("uuid", "").toLowerCase(Locale.ROOT);
        if (uuid.isBlank()) return;
        Set<String> groups = toSet(data.optArray("groups").orElse(DataArray.empty()));
        DISCORD.submit(() -> {
            Guild guild = guild(session.guildId);
            if (guild != null) Linking.RoleSync.applyGroups(guild, uuid, groups);
        });
    }

    private static Set<String> toSet(DataArray array) {
        Set<String> set = new LinkedHashSet<>();
        for (int i = 0; i < array.length(); i++) set.add(array.getString(i).toLowerCase(Locale.ROOT));
        return set;
    }

    /** Einstellungen, die das Plugin bekommt. */
    static DataObject settings(String guildId) {
        return DataObject.empty()
                .put("chat", !"0".equals(GuildSettings.getRaw(guildId, "connect.chat")))
                .put("events", !"0".equals(GuildSettings.getRaw(guildId, "connect.events")))
                .put("lang", Config.Lang.isEnglish(guildId) ? "en" : "de")
                .put("filter", Moderation.ChatFilter.pluginSettings(guildId)); // Wortfilter für Chat, Schilder, Bücher …
    }

    /** Geänderte Einstellungen sofort an alle verbundenen Server schicken (z. B. /filter an). */
    public static void pushSettings(String guildId) {
        for (McSession session : sessions(guildId)) {
            session.send(settings(guildId).put("t", "settings"));
        }
    }

    // ------------------------------------------------------------------ Discord → Minecraft

    /**
     * Schickt eine Discord-Nachricht an alle verbundenen Minecraft-Server dieses Discord-Servers.
     * @return an wie viele Server sie ging (0 = keiner verbunden, dann RCON benutzen)
     */
    public static int sendDiscordChat(String guildId, String author, String rank, String rankColor, String message) {
        int sent = 0;
        DataObject data = DataObject.empty()
                .put("t", "discord_chat")
                .put("author", author)
                .put("rank", rank)
                .put("rankColor", rankColor)
                .put("message", message);
        for (McSession session : sessions(guildId)) {
            session.send(data);
            sent++;
        }
        return sent;
    }

    // ------------------------------------------------------------------ Minecraft → Discord

    static void onStatus(McSession session, DataObject data) {
        session.lastStatus = data;
        session.lastStatusAt = System.currentTimeMillis();
    }

    static void onChat(McSession session, DataObject data) {
        String name = data.getString("name", "?");
        String uuid = data.getString("uuid", "");
        String rank = data.getString("rank", "").trim(); // ab Plugin 0.2.2, z. B. "[VIP]"
        String shown = rank.isEmpty() ? name
                : (rank.startsWith("[") || rank.startsWith("(") ? rank : "[" + rank + "]") + " " + name;
        String message = clip(data.getString("message", ""), 1900);
        if (message.isBlank()) return;
        Moderation.ChatFilter.aiCheckMinecraft(session, name, uuid, message); // KI-Prüfung (falls an), meldet nur
        String guildId = session.guildId;
        String suffix = sessions(guildId).size() > 1 ? " · " + session.serverName : "";

        DISCORD.submit(() -> {
            Guild guild = guild(guildId);
            if (guild == null) return;
            GuildMessageChannel channel = GuildSettings.getMessageChannel(guild, Key.MC_CHAT_CHANNEL);
            if (channel == null) return;

            Webhook webhook = webhook(guild, channel);
            if (webhook != null) {
                try {
                    webhook.sendMessage(message)
                            .setUsername(clip(shown + suffix, 80))
                            .setAvatarUrl("https://mc-heads.net/avatar/" + (uuid.isBlank() ? name : uuid) + "/64")
                            .setAllowedMentions(EnumSet.noneOf(Message.MentionType.class))
                            .complete();
                    return;
                } catch (Exception e) {
                    WEBHOOKS.remove(channel.getId()); // gelöscht? beim nächsten Mal neu holen
                    System.err.println("[Connect] Webhook fehlgeschlagen, sende als Bot: " + e.getMessage());
                }
            }
            // Ohne Webhook-Recht: als normale Bot-Nachricht
            channel.sendMessage("**" + MarkdownSanitizer.escape(shown) + "**" + suffix + ": " + message)
                    .setAllowedMentions(EnumSet.noneOf(Message.MentionType.class))
                    .queue(null, err -> { });
        });
    }

    static void onEvent(McSession session, DataObject data) {
        String guildId = session.guildId;
        if ("0".equals(GuildSettings.getRaw(guildId, "connect.events"))) return;

        String kind = data.getString("kind", "");
        String name = data.getString("name", "?");
        String uuid = data.getString("uuid", "");
        String text = clip(data.getString("text", ""), 240);
        String detail = clip(data.getString("detail", ""), 200);
        String frame = data.getString("frame", "task");
        int online = data.getInt("online", -1);
        int max = data.getInt("max", -1);
        boolean bedrock = data.getBoolean("bedrock", false);
        String serverName = sessions(guildId).size() > 1 ? session.serverName : null;
        String head = "https://mc-heads.net/avatar/" + (uuid.isBlank() ? name : uuid) + "/64";

        DISCORD.submit(() -> {
            Guild guild = guild(guildId);
            if (guild == null) return;
            GuildMessageChannel channel = GuildSettings.getMessageChannel(guild, Key.MC_CHAT_CHANNEL);
            if (channel == null) return;

            // Kompakte Karte: farbiger Balken + Spielerkopf + eine Zeile
            EmbedBuilder embed = new EmbedBuilder();
            switch (kind) {
                case "join" -> embed.setColor(0x3BA55D)
                        .setAuthor(Lang.t(guildId, name + " hat den Server betreten", name + " joined the server"), null, head);
                case "quit" -> embed.setColor(0xED4245)
                        .setAuthor(Lang.t(guildId, name + " hat den Server verlassen", name + " left the server"), null, head);
                case "first_join" -> embed.setColor(0xF1C40F)
                        .setAuthor(Lang.t(guildId, name + " ist zum ersten Mal da!", name + " joined for the first time!"), null, head)
                        .setDescription("🎉 " + Lang.t(guildId,
                                "Willkommen auf **" + GuildSettings.projectName(guild) + "**!",
                                "Welcome to **" + GuildSettings.projectName(guild) + "**!"));
                case "death" -> embed.setColor(0x4F545C)
                        .setAuthor("☠️ " + (text.isBlank() ? name + Lang.t(guildId, " ist gestorben", " died") : text), null, head);
                case "advancement" -> {
                    boolean challenge = "challenge".equals(frame);
                    boolean goal = "goal".equals(frame);
                    embed.setColor(challenge ? 0xA855F7 : 0xE0B84F)
                            .setAuthor(challenge ? Lang.t(guildId, name + " hat eine Herausforderung abgeschlossen", name + " completed a challenge")
                                    : goal ? Lang.t(guildId, name + " hat ein Ziel erreicht", name + " reached a goal")
                                    : Lang.t(guildId, name + " hat einen Erfolg erzielt", name + " made an advancement"), null, head)
                            .setDescription((challenge ? "💎 " : "🏆 ") + "**" + MarkdownSanitizer.escape(text) + "**"
                                    + (detail.isBlank() ? "" : "\n-# " + MarkdownSanitizer.escape(detail)));
                }
                default -> { return; }
            }

            List<String> footer = new ArrayList<>();
            if (online >= 0 && ("join".equals(kind) || "quit".equals(kind) || "first_join".equals(kind))) {
                footer.add("👥 " + online + (max > 0 ? "/" + max : "") + " online");
            }
            if (bedrock) footer.add("📱 Bedrock");
            if (serverName != null) footer.add("🖥️ " + serverName);
            if (!footer.isEmpty()) embed.setFooter(String.join("  ·  ", footer));

            channel.sendMessageEmbeds(embed.build())
                    .setAllowedMentions(EnumSet.noneOf(Message.MentionType.class))
                    .queue(null, err -> System.err.println("[Connect] Ereignis konnte nicht gesendet werden: " + err.getMessage()));
        });
    }

    // Webhook im Minecraft-Chat-Kanal finden oder anlegen (braucht "Webhooks verwalten")
    private static Webhook webhook(Guild guild, GuildMessageChannel channel) {
        Webhook cached = WEBHOOKS.get(channel.getId());
        if (cached != null) return cached;
        if (!(channel instanceof IWebhookContainer container)) return null;
        if (!guild.getSelfMember().hasPermission(channel, Permission.MANAGE_WEBHOOKS)) return null;
        try {
            String selfId = guild.getSelfMember().getId();
            Webhook found = null;
            for (Webhook hook : container.retrieveWebhooks().complete()) {
                if (WEBHOOK_NAME.equals(hook.getName()) && hook.getToken() != null
                        && hook.getOwnerAsUser() != null && selfId.equals(hook.getOwnerAsUser().getId())) {
                    found = hook;
                    break;
                }
            }
            if (found == null) found = container.createWebhook(WEBHOOK_NAME).reason("NEON-Connect: Minecraft-Chat").complete();
            WEBHOOKS.put(channel.getId(), found);
            return found;
        } catch (Exception e) {
            System.err.println("[Connect] Webhook nicht verfügbar: " + e.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------------ Live-Status

    private static void updateAllStatus() {
        JDA j = jda;
        if (j == null) return;
        for (Guild guild : j.getGuilds()) {
            if (GuildSettings.get(guild.getId(), Key.MC_LIVE_STATUS_CHANNEL) == null) continue;
            DISCORD.submit(() -> updateStatus(guild.getId(), false));
        }
    }

    /** Aktualisiert die Live-Status-Nachricht (nur wenn sich etwas geändert hat, außer force). */
    public static void updateStatus(String guildId, boolean force) {
        Guild guild = guild(guildId);
        if (guild == null) return;
        GuildMessageChannel channel = GuildSettings.getMessageChannel(guild, Key.MC_LIVE_STATUS_CHANNEL);
        if (channel == null) return;

        MessageEmbed embed = statusEmbed(guild);
        int hash = embed.getDescription() == null ? 0 : (embed.getTitle() + embed.getDescription() + embed.getFields()).hashCode();
        Integer last = LAST_STATUS_HASH.get(guildId);
        if (!force && last != null && last == hash) return;

        String messageId = GuildSettings.get(guildId, Key.MC_LIVE_STATUS_MESSAGE);
        try {
            if (messageId != null) {
                channel.editMessageEmbedsById(messageId, embed).complete();
            } else {
                Message sent = channel.sendMessageEmbeds(embed).complete();
                GuildSettings.set(guildId, Key.MC_LIVE_STATUS_MESSAGE, sent.getId());
            }
            LAST_STATUS_HASH.put(guildId, hash);
        } catch (Exception e) {
            // Nachricht gelöscht? Beim nächsten Mal neu senden
            GuildSettings.remove(guildId, Key.MC_LIVE_STATUS_MESSAGE);
            LAST_STATUS_HASH.remove(guildId);
        }
    }

    /** Embed mit allen gekoppelten Minecraft-Servern dieses Discord-Servers. */
    public static MessageEmbed statusEmbed(Guild guild) {
        String gid = guild.getId();
        List<McServerStore.McServer> registered = McServerStore.list(gid);
        Map<String, McSession> live = SESSIONS.getOrDefault(gid, Map.of());
        long now = System.currentTimeMillis();

        int totalOnline = 0;
        int totalMax = 0;
        int onlineServers = 0;
        List<String> rows = new ArrayList<>();
        List<String> names = new ArrayList<>();

        for (McServerStore.McServer server : registered) {
            McSession s = live.get(server.id());
            DataObject st = s == null ? null : s.lastStatus;
            boolean up = st != null && now - s.lastStatusAt < STATUS_STALE_MS;
            if (!up) {
                rows.add("🔴 **" + server.name() + "** – " + Lang.t(gid, "offline", "offline"));
                continue;
            }
            onlineServers++;
            int online = st.getInt("online", 0);
            int max = st.getInt("max", 0);
            totalOnline += online;
            totalMax += max;
            String tps = st.isNull("tps") ? null : String.format(Locale.ROOT, "%.1f", st.getDouble("tps", 20));
            double tpsValue = st.isNull("tps") ? 20 : st.getDouble("tps", 20);
            String dot = tpsValue < 15 ? "🟠" : "🟢";
            rows.add(dot + " **" + server.name() + "** – " + online + "/" + max
                    + (tps != null ? " · TPS " + tps : "")
                    + " · " + ramText(st));
            DataArray players = st.optArray("players").orElse(DataArray.empty());
            for (int i = 0; i < players.length() && names.size() < 40; i++) {
                try {
                    DataObject p = players.getObject(i);
                    String n = MarkdownSanitizer.escape(p.getString("name", "?"));
                    names.add(p.getBoolean("bedrock", false) ? n + " 📱" : n);
                } catch (Exception ignored) { }
            }
        }

        boolean anyUp = onlineServers > 0;
        String address = GuildSettings.get(gid, Key.MC_ADDRESS);
        EmbedBuilder embed = new EmbedBuilder()
                .setColor(anyUp ? 0x3BA55D : 0xED4245)
                .setTitle((anyUp ? "🟢 " : "🔴 ") + GuildSettings.projectName(guild)
                        + (anyUp ? Lang.t(gid, " ist online", " is online") : Lang.t(gid, " ist offline", " is offline")))
                .setTimestamp(Instant.ofEpochMilli(now));

        if (registered.isEmpty()) {
            embed.setDescription(Lang.t(gid, "Noch kein Minecraft-Server verbunden.", "No Minecraft server connected yet."));
            return embed.build();
        }

        StringBuilder description = new StringBuilder();
        if (address != null) description.append("`").append(address).append("`\n");
        description.append(Lang.t(gid, "**Spieler:** ", "**Players:** ")).append(totalOnline).append(" / ").append(totalMax);
        embed.setDescription(description.toString());

        if (registered.size() > 1 || !anyUp) {
            embed.addField(Lang.t(gid, "Server", "Servers"), String.join("\n", rows), false);
        } else {
            embed.addField(Lang.t(gid, "Leistung", "Performance"), rows.get(0).replaceFirst("^\\S+ \\*\\*[^*]+\\*\\* – ", ""), false);
        }
        if (!names.isEmpty()) {
            String list = String.join(", ", names);
            if (totalOnline > names.size()) list += Lang.t(gid, " … und " + (totalOnline - names.size()) + " weitere",
                    " … and " + (totalOnline - names.size()) + " more");
            embed.addField(Lang.t(gid, "Gerade online", "Online now"), clip(list, 1000), false);
        }
        embed.setFooter(Lang.t(gid, "Aktualisiert sich automatisch", "Updates automatically"));
        return embed.build();
    }

    // ------------------------------------------------------------------ Hilfsmethoden

    private static String ramText(DataObject st) {
        long used = st.getLong("ramUsed", 0);
        long max = st.getLong("ramMax", 0);
        if (max <= 0) return "RAM ?";
        return String.format(Locale.ROOT, "RAM %.1f/%.1f GB", used / 1024.0, max / 1024.0);
    }

    /** Discord-Server zu einer ID (oder null). */
    public static Guild guildOf(String guildId) {
        return guild(guildId);
    }

    private static Guild guild(String guildId) {
        JDA j = jda;
        return j == null ? null : j.getGuildById(guildId);
    }

    private static String clip(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }
}