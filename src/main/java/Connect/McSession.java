package Connect;

import net.dv8tion.jda.api.utils.data.DataObject;
import org.java_websocket.WebSocket;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Eine Verbindung eines Minecraft-Servers (Plugin) zum Bot.
 * Erst nach erfolgreichem "hello" ist sie angemeldet (guildId und serverId gesetzt).
 */
public final class McSession {

    final WebSocket socket;
    final String ip;
    final long openedAt = System.currentTimeMillis();

    volatile String guildId;
    volatile String serverId;
    volatile String serverName;
    volatile String platform;
    volatile String software;
    volatile String pluginVersion;
    volatile String integrations;

    /** Letzte Statusmeldung des Plugins (oder null). */
    volatile DataObject lastStatus;
    volatile long lastStatusAt;

    // Offene Anfragen an das Plugin (id -> Antwort)
    private final AtomicLong nextRequestId = new AtomicLong(1);
    private final Map<Long, CompletableFuture<DataObject>> pending = new ConcurrentHashMap<>();

    // Einfache Begrenzung: Nachrichten in der aktuellen Sekunde
    private long rateWindow;
    private int rateCount;

    McSession(WebSocket socket, String ip) {
        this.socket = socket;
        this.ip = ip;
    }

    public boolean isAuthenticated() {
        return guildId != null && serverId != null;
    }

    public String guildId() { return guildId; }
    public String serverId() { return serverId; }
    public String serverName() { return serverName; }
    public String software() { return software; }
    public String platform() { return platform; }
    public String pluginVersion() { return pluginVersion; }
    public String integrations() { return integrations; }
    public DataObject lastStatus() { return lastStatus; }
    /** Hat das Plugin LuckPerms auf diesem Server erkannt? */
    public boolean hasLuckPerms() { return integrations != null && integrations.contains("LuckPerms"); }
    public long lastStatusAt() { return lastStatusAt; }
    public long openedAt() { return openedAt; }

    /** Höchstens {@code perSecond} Nachrichten pro Sekunde. */
    synchronized boolean allowMessage(int perSecond) {
        long second = System.currentTimeMillis() / 1000;
        if (second != rateWindow) {
            rateWindow = second;
            rateCount = 0;
        }
        return ++rateCount <= perSecond;
    }

    /** Schickt eine Nachricht an das Plugin (wird ignoriert, wenn die Verbindung schon zu ist). */
    public void send(DataObject message) {
        if (socket.isOpen()) {
            try {
                socket.send(message.toString());
            } catch (Exception e) {
                System.err.println("[Connect] Senden an " + serverName + " fehlgeschlagen: " + e.getMessage());
            }
        }
    }

    /**
     * Schickt eine Anfrage an das Plugin und wartet (ohne zu blockieren) auf die Antwort.
     * Die Zukunft schlägt fehl bei Zeitüberschreitung, Fehlerantwort ("error") oder getrennter Verbindung.
     */
    public CompletableFuture<DataObject> request(String op, DataObject args, long timeoutSeconds) {
        long id = nextRequestId.getAndIncrement();
        CompletableFuture<DataObject> future = new CompletableFuture<>();
        pending.put(id, future);
        future.orTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .whenComplete((ok, err) -> pending.remove(id));
        if (!socket.isOpen()) {
            future.completeExceptionally(new IllegalStateException("Server " + serverName + " ist nicht verbunden"));
            return future;
        }
        send(DataObject.empty().put("t", "req").put("id", id).put("op", op)
                .put("args", args == null ? DataObject.empty() : args));
        return future;
    }

    /** Antwort des Plugins ({"t":"res","id":…,"ok":true,"data":{…}} oder "ok":false,"error":"…"). */
    void onResponse(DataObject res) {
        CompletableFuture<DataObject> future = pending.remove(res.getLong("id", -1));
        if (future == null) return; // zu spät oder unbekannt
        if (res.getBoolean("ok", false)) {
            future.complete(res.optObject("data").orElse(DataObject.empty()));
        } else {
            future.completeExceptionally(new PluginException(res.getString("error", "unknown"),
                    res.getString("message", "Fehler im Plugin")));
        }
    }

    /** Alle offenen Anfragen abbrechen (Verbindung getrennt). */
    void failAll() {
        for (CompletableFuture<DataObject> future : pending.values()) {
            future.completeExceptionally(new IllegalStateException("Verbindung zu " + serverName + " getrennt"));
        }
        pending.clear();
    }

    /** Fehlerantwort des Plugins, z. B. code "no_luckperms". */
    public static final class PluginException extends RuntimeException {
        public final String code;
        PluginException(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    void close(int code, String reason) {
        try {
            socket.close(code, reason);
        } catch (Exception ignored) { }
    }
}