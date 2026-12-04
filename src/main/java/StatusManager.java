import Connect.ConnectHub;
import Connect.McServerStore;
import Connect.McSession;
import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.utils.data.DataObject;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Status-Kanal pro Discord-Server: "🟢 Server: Online · 12/50" bzw. "🔴 Server: Offline".
 *
 * Woher der Status kommt:
 *  - Mit Plugin NEON-Connect: direkt vom Plugin (verbunden = online, Spielerzahl aus der Statusmeldung).
 *    Braucht keine öffentliche Adresse und keinen offenen Port.
 *  - Ohne Plugin: Minecraft-Server-Liste-Ping an die Status-Adresse aus /setup start → ⛏️ Minecraft.
 *    Jede Adresse wird pro Durchlauf nur einmal gepingt, auch wenn mehrere Discord-Server sie nutzen.
 *
 * Alle 30 Sekunden ein Durchlauf. Discord erlaubt pro Kanal nur 2 Umbenennungen in 10 Minuten –
 * deshalb höchstens eine alle 5 Minuten; Zwischenstände werden übersprungen, nur der neueste Name wird gesetzt.
 *
 * Liegt im obersten Ordner (ohne Paket). ServerWatcher.java gibt es nicht mehr.
 */
public class StatusManager {

    private static final String STATUS_ONLINE = "🟢 Server: Online";
    private static final String STATUS_OFFLINE = "🔴 Server: Offline";
    private static final int DEFAULT_PORT = 25565;
    private static final long CHECK_SECONDS = 30;
    private static final long RENAME_GAP_MS = TimeUnit.MINUTES.toMillis(5);

    private final JDA jda;
    private final Map<String, Long> lastRename = new ConcurrentHashMap<>();   // Kanal-ID -> Zeitpunkt
    private final Map<String, String> pendingName = new ConcurrentHashMap<>(); // Kanal-ID -> gewünschter Name
    private final Map<String, Boolean> lastOnline = new ConcurrentHashMap<>(); // Adresse -> online (nur fürs Log)
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ServerStatus");
        t.setDaemon(true);
        return t;
    });

    public StatusManager(JDA jda) {
        this.jda = jda;
    }

    /** Startet die regelmäßige Prüfung für alle Discord-Server. */
    public void startAll() {
        scheduler.scheduleWithFixedDelay(this::checkAll, 5, CHECK_SECONDS, TimeUnit.SECONDS);
    }

    /** Sofort prüfen (z. B. nachdem im Assistenten die Status-Adresse geändert wurde). */
    public void watch(Guild guild) {
        scheduler.execute(this::checkAll);
    }

    // ------------------------------------------------------------------ Ein Durchlauf

    private void checkAll() {
        try {
            Map<String, String> pinged = new HashMap<>(); // Adresse -> "12/50", "" (online ohne Zahl) oder null (offline)
            for (Guild guild : jda.getGuilds()) {
                GuildChannel channel = GuildSettings.getChannel(guild, Key.STATUS_CHANNEL);
                if (channel == null) continue; // kein Status-Kanal eingerichtet

                String name = viaPlugin(guild);
                if (name == null) {
                    String address = address(guild);
                    if (address == null) continue;
                    if (!pinged.containsKey(address)) pinged.put(address, pingOrNull(address));
                    String count = pinged.get(address);
                    name = count == null ? STATUS_OFFLINE : STATUS_ONLINE + (count.isEmpty() ? "" : " · " + count);
                }

                if (channel.getName().equals(name)) pendingName.remove(channel.getId());
                else pendingName.put(channel.getId(), name);
            }
            flushRenames();
        } catch (Exception e) {
            // Nie den Timer sterben lassen
            System.err.println("[Status] Fehler beim Prüfen: " + e.getMessage());
        }
    }

    /** Name aus den Daten des Plugins – oder null, wenn auf diesem Discord-Server kein Plugin gekoppelt ist. */
    private static String viaPlugin(Guild guild) {
        String gid = guild.getId();
        if (McServerStore.list(gid).isEmpty()) return null;
        if (!ConnectHub.hasServers(gid)) return STATUS_OFFLINE;
        int online = 0, max = 0;
        for (McSession session : ConnectHub.sessions(gid)) {
            DataObject status = session.lastStatus();
            if (status == null) continue;
            online += status.getInt("online", 0);
            max += status.getInt("max", 0);
        }
        return STATUS_ONLINE + (max > 0 ? " · " + online + "/" + max : "");
    }

    /** Ping an eine Adresse: "12/50", "" (antwortet, Zahl unbekannt) oder null (offline). Mit Log beim Wechsel. */
    private String pingOrNull(String address) {
        String result;
        try {
            String count = ping(address);
            result = count == null ? "" : count;
        } catch (Exception e) {
            result = null;
        }
        boolean online = result != null;
        Boolean before = lastOnline.put(address, online);
        if (before == null || before != online) {
            System.out.println("[Status] " + address + " ist jetzt " + (online ? "ONLINE" : "OFFLINE"));
        }
        return result;
    }

    // Setzt vorgemerkte Namen, sobald der Kanal wieder umbenannt werden darf
    private synchronized void flushRenames() {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, String> entry : pendingName.entrySet()) {
            String channelId = entry.getKey();
            String name = entry.getValue();
            if (now - lastRename.getOrDefault(channelId, 0L) < RENAME_GAP_MS) continue; // später nochmal

            GuildChannel channel = jda.getGuildChannelById(channelId);
            pendingName.remove(channelId, name);
            if (channel == null || channel.getName().equals(name)) continue;

            lastRename.put(channelId, now);
            channel.getManager().setName(name).queue(
                    ok -> System.out.println("[Status] " + channel.getGuild().getName() + ": " + name),
                    error -> {
                        // Beim Beenden bricht JDA wartende Umbenennungen ab – das ist kein Fehler
                        if (error instanceof java.util.concurrent.CancellationException) return;
                        System.err.println("[Status] Kanal auf \"" + channel.getGuild().getName()
                                + "\" konnte nicht umbenannt werden: " + error.getMessage());
                    });
        }
    }

    // ------------------------------------------------------------------ Ping

    /** Minecraft "Server List Ping": gibt "online/max" zurück, z. B. "12/50". */
    private static String ping(String address) throws IOException {
        String host = address;
        int port = DEFAULT_PORT;
        int colon = address.lastIndexOf(':');
        if (colon > 0) {
            host = address.substring(0, colon);
            port = Integer.parseInt(address.substring(colon + 1));
        }

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 3000);
            socket.setSoTimeout(3000);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            DataInputStream in = new DataInputStream(socket.getInputStream());

            // Handshake (Paket 0x00, Status-Anfrage)
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream handshake = new DataOutputStream(buffer);
            writeVarInt(handshake, 0x00);
            writeVarInt(handshake, 767);          // Protokollversion (für den Status egal)
            byte[] hostBytes = host.getBytes(StandardCharsets.UTF_8);
            writeVarInt(handshake, hostBytes.length);
            handshake.write(hostBytes);
            handshake.writeShort(port);
            writeVarInt(handshake, 1);            // nächster Zustand: Status
            writeVarInt(out, buffer.size());
            out.write(buffer.toByteArray());

            // Status-Anfrage (Länge 1, Paket 0x00)
            out.writeByte(0x01);
            out.writeByte(0x00);
            out.flush();

            readVarInt(in);                       // Paketlänge
            if (readVarInt(in) != 0x00) return null;
            int length = readVarInt(in);
            if (length <= 0 || length > 1_000_000) return null;
            byte[] data = new byte[length];
            in.readFully(data);
            String json = new String(data, StandardCharsets.UTF_8);

            int start = json.indexOf("\"players\"");
            if (start < 0) return null;
            int end = json.indexOf('}', start);
            String part = end > 0 ? json.substring(start, end) : json.substring(start);
            Matcher max = Pattern.compile("\"max\"\\s*:\\s*(\\d+)").matcher(part);
            Matcher on = Pattern.compile("\"online\"\\s*:\\s*(\\d+)").matcher(part);
            if (!max.find() || !on.find()) return null;
            return on.group(1) + "/" + max.group(1);
        }
    }

    private static void writeVarInt(DataOutputStream out, int value) throws IOException {
        while ((value & ~0x7F) != 0) {
            out.writeByte((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.writeByte(value);
    }

    private static int readVarInt(DataInputStream in) throws IOException {
        int value = 0;
        int position = 0;
        while (true) {
            byte current = in.readByte();
            value |= (current & 0x7F) << position;
            if ((current & 0x80) == 0) return value;
            position += 7;
            if (position >= 32) throw new IOException("VarInt zu lang");
        }
    }

    // Status-Adresse eines Servers (klein geschrieben), null wenn nicht eingetragen
    private static String address(Guild guild) {
        String address = GuildSettings.get(guild.getId(), Key.MC_STATUS_ADDRESS);
        return address == null || address.isBlank() ? null : address.trim().toLowerCase();
    }
}