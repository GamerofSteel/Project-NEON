import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Prüft regelmäßig, ob der Minecraft-Server erreichbar ist (TCP, Java-Port).
 *
 * - onStatusChange wird beim Start und bei jedem Wechsel zwischen online/offline aufgerufen
 *   (true = online, false = offline), z. B. um einen Discord-Kanal umzubenennen.
 * - onServerStart wird nach jedem Hochfahren des Servers mit kurzer Verzögerung ausgeführt,
 *   z. B. um die Slash-Commands erneut zu registrieren.
 *
 * Läuft in einem eigenen Thread und blockiert den Bot nicht.
 * Alle Meldungen erscheinen in der Konsole des Bots.
 */
public class ServerWatcher {

    private static final int CHECK_INTERVAL_SECONDS = 5;
    // Wartezeit nach dem Hochfahren, damit Plugins (z. B. DiscordSRV) mit ihrer Anmeldung fertig sind
    private static final int DELAY_AFTER_START_SECONDS = 60;
    // So viele Fehlversuche in Folge, bevor der Server als offline gilt (verhindert Flackern bei kurzen Aussetzern)
    private static final int FAILS_BEFORE_OFFLINE = 2;

    private final String host;
    private final int port;
    private final Consumer<Boolean> onStatusChange;
    private final Runnable onServerStart;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

    private boolean online;
    private int fails = 0;

    public ServerWatcher(String host, int port, Consumer<Boolean> onStatusChange, Runnable onServerStart) {
        this.host = host;
        this.port = port;
        this.onStatusChange = onStatusChange;
        this.onServerStart = onServerStart;
    }

    public void start() {
        online = isReachable();
        System.out.println("[ServerWatcher] Überwache " + host + ":" + port
                + " - aktueller Status: " + (online ? "ONLINE" : "OFFLINE"));

        notifyStatus();
        scheduler.scheduleWithFixedDelay(this::check, CHECK_INTERVAL_SECONDS, CHECK_INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    public void stop() {
        scheduler.shutdownNow();
    }

    private void check() {
        try {
            if (isReachable()) {
                fails = 0;
                if (!online) {
                    online = true;
                    System.out.println("[ServerWatcher] " + host + ":" + port + " ist jetzt ONLINE");
                    notifyStatus();

                    System.out.println("[ServerWatcher] Commands werden in " + DELAY_AFTER_START_SECONDS + " Sekunden neu registriert.");
                    scheduler.schedule(this::runStartAction, DELAY_AFTER_START_SECONDS, TimeUnit.SECONDS);
                }
            } else {
                fails++;
                if (online && fails >= FAILS_BEFORE_OFFLINE) {
                    online = false;
                    System.out.println("[ServerWatcher] " + host + ":" + port + " ist jetzt OFFLINE");
                    notifyStatus();
                }
            }
        } catch (Exception e) {
            // Ein Fehler darf die Überwachung nicht beenden
            e.printStackTrace();
        }
    }

    private void notifyStatus() {
        try {
            onStatusChange.accept(online);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void runStartAction() {
        try {
            onServerStart.run();
            System.out.println("[ServerWatcher] Commands neu registriert.");
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private boolean isReachable() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 1000);
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}