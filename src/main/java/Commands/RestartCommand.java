package Commands;

import Config.BotConfig;
import Config.Lang;
import Connect.ConnectHub;
import Connect.McSession;
import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Logs.BotLog;
import Rcon_Zugriff.RconClient;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.utils.data.DataObject;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * /restart [server] [sekunden] – startet den Minecraft-Server dieses Discord-Servers neu.
 * Mit Plugin NEON-Connect: Countdown ingame mit Bossbar, Chat und Titel, dann Stopp (bei mehreren Servern wählbar).
 * Ohne Plugin: wie früher über RCON (Zugang aus /setup start → ⛏️ Minecraft).
 * Nutzen dürfen ihn der Bot-Besitzer, Admins und Mitglieder mit einer Neustart-Rolle (/setup rolle-add).
 * Jeder Neustart wird im Log-Kanal protokolliert.
 */
public class RestartCommand {

    private static final int COUNTDOWN_SECONDS = 10;

    public static SlashCommandData data() {
        return Commands.slash("restart", "Startet den Minecraft-Server neu")
                .addOptions(
                        new OptionData(OptionType.STRING, "server", "Welcher Server (nur nötig, wenn mehrere verbunden sind)", false),
                        new OptionData(OptionType.INTEGER, "sekunden", "Countdown in Sekunden (Standard 10, nur mit Plugin)", false)
                                .setRequiredRange(5, 600));
    }

    public static void execute(SlashCommandInteractionEvent event) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null || !isAllowed(member)) {
            event.reply("❌ Du hast keine Berechtigung, den Server neu zu starten.")
                    .setEphemeral(true).queue();
            return;
        }

        // Mit Plugin: kein RCON nötig
        if (ConnectHub.hasServers(guild.getId())) {
            restartViaPlugin(event, guild, member);
            return;
        }

        RconClient.Settings rconSettings;
        try {
            rconSettings = RconClient.settings(guild.getId());
        } catch (IOException e) {
            event.reply("⚠️ " + e.getMessage()).setEphemeral(true).queue();
            return;
        }

        event.deferReply().queue();

        BotLog.log(guild, "🔄 Server-Neustart",
                member.getAsMention() + " hat einen Neustart des Minecraft-Servers ausgelöst.", BotLog.ORANGE);

        // Läuft im Hintergrund, damit der Bot während des Countdowns nicht blockiert
        CompletableFuture.runAsync(() -> {
            try (RconClient rcon = new RconClient(rconSettings)) {
                event.getHook().sendMessage("🔄 Neustart ausgelöst von " + member.getAsMention()
                        + " – der Server startet in " + COUNTDOWN_SECONDS + " Sekunden neu.").queue();

                rcon.command("say Der Server startet in " + COUNTDOWN_SECONDS + " Sekunden neu!");
                Thread.sleep((COUNTDOWN_SECONDS - 3) * 1000L);
                for (int i = 3; i >= 1; i--) {
                    rcon.command("say Neustart in " + i + "...");
                    Thread.sleep(1000);
                }

                try {
                    rcon.command("stop");
                } catch (IOException ignored) {
                    // normal: der Server schließt die Verbindung beim Herunterfahren
                }

                event.getHook().sendMessage("✅ Server wurde gestoppt und fährt neu hoch.").queue();

            } catch (IOException e) {
                event.getHook().sendMessage("⚠️ RCON-Fehler (" + rconSettings.host() + ":" + rconSettings.port() + "): "
                        + e.getMessage()).queue();
                BotLog.log(guild, "⚠️ Neustart fehlgeschlagen", "RCON-Fehler: " + e.getMessage(), BotLog.RED);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    // ------------------------------------------------------------------ Über das Plugin

    private static void restartViaPlugin(SlashCommandInteractionEvent event, Guild guild, Member member) {
        String gid = guild.getId();
        Collection<McSession> sessions = ConnectHub.sessions(gid);
        OptionMapping serverOption = event.getOption("server");
        OptionMapping secondsOption = event.getOption("sekunden");
        int seconds = secondsOption == null ? COUNTDOWN_SECONDS : secondsOption.getAsInt();

        List<String> names = new ArrayList<>();
        for (McSession s : sessions) names.add("`" + s.serverName() + "`");

        McSession target;
        if (serverOption != null) {
            target = ConnectHub.sessionByName(gid, serverOption.getAsString());
            if (target == null) {
                event.reply(Lang.t(gid, "❌ Kein verbundener Server mit diesem Namen. Verbunden: ",
                        "❌ No connected server with that name. Connected: ") + String.join(", ", names)).setEphemeral(true).queue();
                return;
            }
        } else if (sessions.size() == 1) {
            target = sessions.iterator().next();
        } else {
            event.reply(Lang.t(gid, "ℹ️ Mehrere Server verbunden – welcher? `/restart server:<Name>`\nVerbunden: ",
                            "ℹ️ Several servers connected – which one? `/restart server:<name>`\nConnected: ") + String.join(", ", names))
                    .setEphemeral(true).queue();
            return;
        }

        event.deferReply().queue();
        DataObject args = DataObject.empty()
                .put("seconds", seconds)
                .put("by", member.getEffectiveName())
                .put("lang", Lang.isEnglish(gid) ? "en" : "de");

        target.request("restart", args, 10).whenComplete((data, error) -> {
            if (error != null) {
                Throwable cause = error.getCause() != null ? error.getCause() : error;
                event.getHook().sendMessage("⚠️ " + Lang.t(gid, "Neustart von **" + target.serverName() + "** fehlgeschlagen: ",
                        "Restart of **" + target.serverName() + "** failed: ") + cause.getMessage()).queue();
                BotLog.log(guild, "⚠️ Neustart fehlgeschlagen", "**" + target.serverName() + "**: " + cause.getMessage(), BotLog.RED);
                return;
            }
            int online = data.getInt("online", 0);
            event.getHook().sendMessage("🔄 " + Lang.t(gid,
                            "**" + target.serverName() + "** startet in **" + seconds + " Sekunden** neu – ausgelöst von " + member.getAsMention()
                                    + ".\n-# " + online + " Spieler sehen den Countdown ingame. Danach fährt der Server über deinen Hoster bzw. das Startskript wieder hoch.",
                            "**" + target.serverName() + "** restarts in **" + seconds + " seconds** – triggered by " + member.getAsMention()
                                    + ".\n-# " + online + " players see the countdown in-game. Your host or start script brings the server back up afterwards."))
                    .queue();
            BotLog.log(guild, "🔄 Server-Neustart", member.getAsMention() + " hat **" + target.serverName()
                    + "** neu gestartet (Countdown " + seconds + " s, über das Plugin).", BotLog.ORANGE);
        });
    }

    // Bot-Besitzer, Admins oder Mitglieder mit einer Neustart-Rolle aus /setup
    private static boolean isAllowed(Member member) {
        return BotConfig.isOwner(member.getId())
                || member.hasPermission(Permission.ADMINISTRATOR)
                || GuildSettings.hasAnyRole(member, Key.RESTART_ROLES);
    }
}