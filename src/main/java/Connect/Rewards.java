package Connect;

import Datenbanken.GuildSettings;
import Logs.BotLog;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;

import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Ereignisse aus Discord an die Minecraft-Server melden – was dort passiert, legt der Server-Owner in der
 * config.yml des Plugins fest (rewards: …), z. B. "eco give {player} 500" oder "lp user {player} parent add booster".
 * NEON-Connect bleibt so eine Schnittstelle: Geld, Ränge und Whitelist machen die Plugins, die der Server sowieso hat.
 *
 * Ereignisse: link, unlink, boost-start, boost-end, application-accepted
 *
 * Ist ein gekoppelter Server gerade offline, wird das Ereignis für GENAU diesen Server gemerkt
 * und beim nächsten Verbinden nachgeliefert (höchstens 30 Tage, höchstens 200 pro Server).
 */
public final class Rewards {

    public static final String LINK = "link";
    public static final String UNLINK = "unlink";
    public static final String BOOST_START = "boost-start";
    public static final String BOOST_END = "boost-end";
    public static final String APPLICATION = "application-accepted";

    private static final Pattern NAME = Pattern.compile("^\\.?[A-Za-z0-9_]{3,16}$");
    private static final long MAX_AGE_MS = TimeUnit.DAYS.toMillis(30);
    private static final int MAX_PENDING = 200;

    private Rewards() { }

    /**
     * Meldet ein Ereignis an alle gekoppelten Minecraft-Server dieses Discord-Servers.
     * @param player Minecraft-Name (Pflicht), uuid darf null sein, discordName nur zur Anzeige in Befehlen
     */
    public static void fire(Guild guild, String kind, String player, String uuid, String discordName) {
        if (player == null || !NAME.matcher(player).matches()) {
            System.err.println("[Rewards] " + kind + ": kein gültiger Minecraft-Name (" + player + ") – übersprungen");
            return;
        }
        String gid = guild.getId();
        DataObject event = DataObject.empty()
                .put("kind", kind)
                .put("player", player)
                .put("uuid", uuid == null ? "" : uuid.toLowerCase(Locale.ROOT))
                .put("discord", discordName == null ? "" : discordName)
                .put("at", System.currentTimeMillis());

        for (McServerStore.McServer server : McServerStore.list(gid)) {
            McSession session = null;
            for (McSession s : ConnectHub.sessions(gid)) {
                if (s.serverId().equals(server.id())) session = s;
            }
            if (session == null) {
                queue(gid, server.id(), event); // offline → später nachliefern
            } else {
                send(guild, session, event);
            }
        }
    }

    /** Beim Verbinden eines Servers: gemerkte Ereignisse nachliefern (aus ConnectHub.register). */
    static void deliverPending(Guild guild, McSession session) {
        String key = key(session.serverId());
        String raw = GuildSettings.getRaw(guild.getId(), key);
        if (raw == null || raw.isBlank()) return;
        GuildSettings.removeRaw(guild.getId(), key);
        try {
            DataArray pending = DataArray.fromJson(raw);
            long now = System.currentTimeMillis();
            for (int i = 0; i < pending.length(); i++) {
                DataObject event = pending.getObject(i);
                if (now - event.getLong("at", now) > MAX_AGE_MS) continue; // zu alt
                send(guild, session, event);
            }
        } catch (Exception e) {
            System.err.println("[Rewards] Gemerkte Ereignisse unlesbar: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------

    private static void send(Guild guild, McSession session, DataObject event) {
        session.request("reward", event, 15).whenComplete((data, error) -> {
            String kind = event.getString("kind", "?");
            String player = event.getString("player", "?");
            if (error != null) {
                Throwable cause = error.getCause() != null ? error.getCause() : error;
                if (cause instanceof McSession.PluginException pe && "unknown_op".equals(pe.code)) {
                    // Altes Plugin: Ereignis aufheben und nach dem Plugin-Update nachliefern
                    System.err.println("[Rewards] " + session.serverName() + ": Plugin zu alt für Belohnungen (ab 0.2.4) – "
                            + kind + " für " + player + " wird nach dem Update nachgeholt");
                }
                queue(guild.getId(), session.serverId(), event); // Verbindung weg? später nochmal
                return;
            }
            int ran = data.getInt("ran", 0);
            if (ran > 0) {
                BotLog.log(guild, "🎁 " + label(kind), "**" + player + "** auf **" + session.serverName() + "**: "
                        + ran + " Befehl(e) ausgeführt", BotLog.GREEN);
            }
        });
    }

    private static synchronized void queue(String guildId, String serverId, DataObject event) {
        String key = key(serverId);
        DataArray pending;
        try {
            String raw = GuildSettings.getRaw(guildId, key);
            pending = raw == null || raw.isBlank() ? DataArray.empty() : DataArray.fromJson(raw);
        } catch (Exception e) {
            pending = DataArray.empty();
        }
        if (pending.length() >= MAX_PENDING) pending.remove(0); // älteste fliegt raus
        pending.add(event);
        GuildSettings.setRaw(guildId, key, pending.toString());
    }

    private static String key(String serverId) {
        return "connect.pending_rewards." + serverId;
    }

    private static String label(String kind) {
        return switch (kind) {
            case LINK -> "Belohnung fürs Verknüpfen";
            case UNLINK -> "Verknüpfung aufgehoben";
            case BOOST_START -> "Server-Boost gestartet";
            case BOOST_END -> "Server-Boost beendet";
            case APPLICATION -> "Bewerbung angenommen";
            default -> kind;
        };
    }
}