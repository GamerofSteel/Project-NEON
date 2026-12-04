package Connect;

import Logs.OwnerAlert;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;
import org.java_websocket.WebSocket;
import org.java_websocket.framing.CloseFrame;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * WebSocket-Server, mit dem sich das Plugin NEON-Connect verbindet (Protokoll: neon-connect/PROTOCOL.md).
 *
 * Lauscht standardmäßig nur auf 127.0.0.1:8765 – von außen nicht erreichbar.
 *  - Lokal testen: Minecraft-Server auf demselben Rechner, im Plugin bot-url: ws://127.0.0.1:8765
 *  - VPS: Caddy nimmt wss://bot.deine-domain.de/connect an (HTTPS) und leitet an 127.0.0.1:8765 weiter
 * Ändern mit den Umgebungsvariablen NEON_CONNECT_HOST und NEON_CONNECT_PORT.
 *
 * Sicherheit:
 *  - Ohne gültiges "hello" (Kopplungscode oder Token) wird nach 10 Sekunden getrennt.
 *  - Höchstens 20 Nachrichten pro Sekunde und 64 KB pro Nachricht pro Verbindung.
 *  - Höchstens 10 Kopplungsversuche pro Minute pro IP-Adresse.
 *  - Ein Token gilt nur für einen Discord-Server und kann im Assistenten widerrufen werden.
 */
public class ConnectServer extends WebSocketServer {

    public static final int PROTOCOL_VERSION = 1;
    private static final int MAX_MESSAGE_CHARS = 64 * 1024;
    private static final int MAX_PER_SECOND = 20;

    private final JDA jda;
    private final ScheduledExecutorService timers = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Connect-Timer");
        t.setDaemon(true);
        return t;
    });

    public ConnectServer(JDA jda, String host, int port) {
        super(new InetSocketAddress(host, port));
        this.jda = jda;
        setReuseAddr(true);
        setConnectionLostTimeout(60); // WebSocket-Pings: tote Verbindungen nach ~60 s schließen
    }

    /** Startet den Server mit Host/Port aus den Umgebungsvariablen (Standard 127.0.0.1:8765). */
    public static ConnectServer startFromEnv(JDA jda) {
        String host = env("NEON_CONNECT_HOST", "127.0.0.1");
        int port;
        try {
            port = Integer.parseInt(env("NEON_CONNECT_PORT", "8765"));
        } catch (NumberFormatException e) {
            port = 8765;
        }
        ConnectServer server = new ConnectServer(jda, host, port);
        server.start();
        return server;
    }

    @Override
    public void onStart() {
        System.out.println("[Connect] Wartet auf Minecraft-Server auf ws://" + getAddress().getHostString() + ":" + getPort());
    }

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
        String ip = conn.getRemoteSocketAddress() == null ? "?" : conn.getRemoteSocketAddress().getAddress().getHostAddress();
        // Hinter Caddy ist die echte IP im Header X-Forwarded-For
        String forwarded = handshake.getFieldValue("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank() && ("127.0.0.1".equals(ip) || "0:0:0:0:0:0:0:1".equals(ip))) {
            ip = forwarded.split(",")[0].trim();
        }
        McSession session = new McSession(conn, ip);
        conn.setAttachment(session);

        // Anmeldung muss innerhalb von 10 Sekunden kommen
        timers.schedule(() -> {
            if (!session.isAuthenticated() && conn.isOpen()) {
                conn.close(CloseFrame.POLICY_VALIDATION, "Keine Anmeldung");
            }
        }, 10, TimeUnit.SECONDS);
    }

    @Override
    public void onMessage(WebSocket conn, String message) {
        McSession session = conn.getAttachment();
        if (session == null) return;

        if (message.length() > MAX_MESSAGE_CHARS) {
            error(session, "too_large", "Nachricht zu groß");
            return;
        }
        if (!session.allowMessage(MAX_PER_SECOND)) {
            error(session, "rate_limit", "Zu viele Nachrichten");
            return;
        }

        DataObject data;
        try {
            data = DataObject.fromJson(message);
        } catch (Exception e) {
            if (!session.isAuthenticated()) error(session, "bad_hello", "Ungültige Nachricht");
            return;
        }
        String type = data.getString("t", "");

        if (!session.isAuthenticated()) {
            if (type.equals("hello")) {
                handleHello(session, data);
            } else {
                error(session, "bad_hello", "Zuerst anmelden");
            }
            return;
        }

        try {
            switch (type) {
                case "heartbeat" -> {
                    session.send(DataObject.empty().put("t", "heartbeat_ack"));
                    McServerStore.touch(session.guildId, session.serverId);
                }
                case "status" -> ConnectHub.onStatus(session, data);
                case "chat" -> ConnectHub.onChat(session, data);
                case "event" -> ConnectHub.onEvent(session, data);
                case "res" -> session.onResponse(data);
                case "rank" -> ConnectHub.onRank(session, data);
                case "ticket" -> McTickets.onTicket(session, data);
                case "punish" -> McModeration.onPunish(session, data);
                case "flag" -> Moderation.ChatFilter.onMinecraftFlag(session, data);
                default -> { } // unbekannte Typen ignorieren (neuere Plugin-Version)
            }
        } catch (Exception e) {
            System.err.println("[Connect] Fehler bei \"" + type + "\" von " + session.serverName + ": " + e.getMessage());
        }
    }

    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
        McSession session = conn.getAttachment();
        if (session != null) session.failAll();
        if (session != null && session.isAuthenticated()) ConnectHub.unregister(session);
    }

    @Override
    public void onError(WebSocket conn, Exception ex) {
        if (conn == null) {
            // Server selbst (z. B. Port belegt)
            System.err.println("[Connect] Server-Fehler: " + ex.getMessage());
            OwnerAlert.error("NEON-Connect-Server konnte nicht starten", ex.getMessage()
                    + "\nIst der Port belegt? (NEON_CONNECT_PORT)", null);
        } else {
            System.err.println("[Connect] Verbindungsfehler: " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------------ Anmeldung

    private void handleHello(McSession session, DataObject hello) {
        int version = hello.getInt("v", 0);
        if (version < 1) {
            error(session, "version", "Plugin zu alt – bitte aktualisieren");
            return;
        }

        String serverName = McServerStore.cleanName(hello.getString("serverName", "Minecraft"));
        String integrations = integrationsText(hello);
        String pairCode = hello.getString("pair", null);
        String token = hello.getString("token", null);

        String guildId;
        String serverId;
        if (pairCode != null && !pairCode.isBlank()) {
            // Erstes Koppeln mit Code aus Discord
            if (!Pairing.allowAttempt(session.ip)) {
                error(session, "rate_limit", "Zu viele Versuche – warte eine Minute");
                return;
            }
            guildId = Pairing.consume(pairCode);
            Guild guild = guildId == null ? null : jda.getGuildById(guildId);
            if (guild == null) {
                error(session, "bad_code", "Code falsch oder abgelaufen – im Discord neu erzeugen (/setup start → Minecraft)");
                return;
            }
            try {
                String newToken = McServerStore.create(guildId, serverName);
                serverId = newToken.split("\\.")[2];
                session.send(DataObject.empty()
                        .put("t", "paired")
                        .put("token", newToken)
                        .put("serverId", serverId)
                        .put("guild", guild.getName()));
            } catch (Exception e) {
                error(session, "bad_hello", "Koppeln fehlgeschlagen: " + e.getMessage());
                return;
            }
        } else {
            McServerStore.McServer server = McServerStore.verify(token);
            guildId = McServerStore.guildOf(token);
            if (server == null || guildId == null || jda.getGuildById(guildId) == null) {
                error(session, "bad_token", "Schlüssel ungültig oder widerrufen – neu koppeln mit /neon pair <Code>");
                return;
            }
            serverId = server.id();
        }

        session.guildId = guildId;
        session.serverId = serverId;
        session.serverName = serverName;
        session.platform = hello.getString("platform", "?");
        session.software = hello.getString("software", "?");
        session.pluginVersion = hello.getString("pluginVersion", "?");
        session.integrations = integrations;

        McServerStore.updateInfo(guildId, serverId, serverName, session.platform, session.software,
                session.pluginVersion, integrations);

        session.send(DataObject.empty()
                .put("t", "welcome")
                .put("serverId", serverId)
                .put("guild", jda.getGuildById(guildId).getName())
                .put("settings", ConnectHub.settings(guildId)));

        ConnectHub.register(session, pairCode != null && !pairCode.isBlank());
    }

    // "LuckPerms 5.4.150, Vault 1.7.3" aus der Liste im hello
    private static String integrationsText(DataObject hello) {
        List<String> names = new ArrayList<>();
        DataArray list = hello.optArray("integrations").orElse(DataArray.empty());
        for (int i = 0; i < list.length() && i < 40; i++) {
            try {
                DataObject entry = list.getObject(i);
                String name = McServerStore.cleanName(entry.getString("name", "?"));
                String version = entry.getString("version", "");
                names.add(version.isBlank() ? name : name + " " + (version.length() > 20 ? version.substring(0, 20) : version));
            } catch (Exception ignored) { }
        }
        return String.join(", ", names);
    }

    private static void error(McSession session, String code, String message) {
        session.send(DataObject.empty().put("t", "error").put("code", code).put("message", message));
        session.close(CloseFrame.POLICY_VALIDATION, code);
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}