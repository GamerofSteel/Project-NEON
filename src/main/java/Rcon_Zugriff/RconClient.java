package Rcon_Zugriff;

import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Minimaler RCON-Client, um Befehle direkt an den Minecraft-Server zu schicken.
 *
 * Jeder Discord-Server hat seinen eigenen Minecraft-Server: Host, Port und Passwort werden pro Server
 * mit /setup start festgelegt (gespeichert in GuildSettings).
 * Ist dort nichts eingetragen, werden die Umgebungsvariablen RCON_HOST, RCON_PORT und RCON_PASSWORD benutzt.
 */
public class RconClient implements AutoCloseable {

    private static final int TYPE_LOGIN = 3;
    private static final int TYPE_COMMAND = 2;

    /** RCON-Zugangsdaten eines Discord-Servers. */
    public record Settings(String host, int port, String password) { }

    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private int nextId = 1;

    public RconClient(String host, int port, String password) throws IOException {
        socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), 5000);
        socket.setSoTimeout(5000);
        in = new DataInputStream(socket.getInputStream());
        out = socket.getOutputStream();

        int id = send(TYPE_LOGIN, password);
        Packet response = read();
        if (response.id() == -1 || response.id() != id) {
            close();
            throw new IOException("RCON-Login fehlgeschlagen (Passwort falsch?)");
        }
    }

    public RconClient(Settings settings) throws IOException {
        this(settings.host(), settings.port(), settings.password());
    }

    /**
     * RCON-Zugangsdaten eines Discord-Servers (aus /setup start, sonst aus den Umgebungsvariablen).
     * @throws IOException wenn nichts eingerichtet ist (mit verständlicher Meldung)
     */
    public static Settings settings(String guildId) throws IOException {
        String host = firstNonBlank(GuildSettings.get(guildId, Key.RCON_HOST), env("RCON_HOST"));
        String port = firstNonBlank(GuildSettings.get(guildId, Key.RCON_PORT), env("RCON_PORT"));
        String password = firstNonBlank(GuildSettings.get(guildId, Key.RCON_PASSWORD), env("RCON_PASSWORD"));

        if (host == null || port == null || password == null) {
            throw new IOException("RCON ist auf diesem Server nicht eingerichtet (/setup start).");
        }
        try {
            return new Settings(host, Integer.parseInt(port), password);
        } catch (NumberFormatException e) {
            throw new IOException("RCON-Port ist keine gültige Zahl: \"" + port + "\"");
        }
    }

    /**
     * Baut eine Verbindung zum Minecraft-Server dieses Discord-Servers auf, führt einen Befehl aus
     * und schließt sie wieder.
     */
    public static String execute(String guildId, String cmd) throws IOException {
        try (RconClient rcon = new RconClient(settings(guildId))) {
            return rcon.command(cmd);
        }
    }

    /** Führt einen Befehl aus und gibt die Antwort zurück. */
    public String command(String cmd) throws IOException {
        send(TYPE_COMMAND, cmd);
        return read().body();
    }

    private int send(int type, String payload) throws IOException {
        int id = nextId++;
        byte[] body = payload.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(14 + body.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(10 + body.length); // Länge: id + type + body + 2 Nullbytes
        buf.putInt(id);
        buf.putInt(type);
        buf.put(body);
        buf.put((byte) 0);
        buf.put((byte) 0);
        out.write(buf.array());
        out.flush();
        return id;
    }

    private Packet read() throws IOException {
        byte[] lenBytes = new byte[4];
        in.readFully(lenBytes);
        int length = ByteBuffer.wrap(lenBytes).order(ByteOrder.LITTLE_ENDIAN).getInt();
        byte[] data = new byte[length];
        in.readFully(data);
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int id = buf.getInt();
        int type = buf.getInt();
        String body = new String(data, 8, Math.max(0, length - 10), StandardCharsets.UTF_8);
        return new Packet(id, type, body);
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }

    private record Packet(int id, int type, String body) {}

    // ------------------------------------------------------------------ Hilfsmethoden

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a.trim();
        if (b != null && !b.isBlank()) return b.trim();
        return null;
    }

    /** Liest eine Umgebungsvariable tolerant (Leerzeichen und Groß-/Kleinschreibung im Namen egal). */
    private static String env(String name) {
        for (Map.Entry<String, String> entry : System.getenv().entrySet()) {
            if (entry.getKey().trim().equalsIgnoreCase(name)) {
                String value = entry.getValue().trim();
                return value.isEmpty() ? null : value;
            }
        }
        return null;
    }
}