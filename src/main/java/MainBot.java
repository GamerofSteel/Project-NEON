import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.events.guild.GuildJoinEvent;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions;
import net.dv8tion.jda.api.interactions.commands.build.CommandData;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.ChunkingFilter;
import net.dv8tion.jda.api.utils.MemberCachePolicy;
import applications.*;
import Commands.*;
import Datenbanken.BackupManager;
import Datenbanken.GuildSettings;
import Datenbanken.SQ_LITE_Database;
import Datenbanken.SecretCrypto;
import Linking.LinkSystem;
import Linking.RoleSync;
import MinecraftChat.DiscordChatBridge;
import Config.BotConfig;
import Config.Hooks;
import Logs.AlertingEventManager;
import Logs.ModLog;
import Logs.OwnerAlert;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Startpunkt des Bots (JDA 6).
 *
 * Der Bot läuft auf beliebig vielen Discord-Servern. Alles, was pro Server unterschiedlich ist
 * (Projektname, Kanäle, Rollen, Minecraft-Adresse, RCON, LuckPerms-Datenbank, Panels), wird mit /setup
 * festgelegt und in der Datenbank gespeichert (Datenbanken/GuildSettings.java) – nicht im Code.
 * Global (für alle Server gleich) sind nur die Werte in Config/BotConfig.java.
 * Die Panels (Tickets, Bewerbungen, Rollen) schickt der Bot automatisch in die Panel-Kanäle aus /setup
 * (applications/PanelManager.java). /setup und die Panel-Befehle darf nur der Bot-Besitzer (BotConfig.OWNER_ID)
 * ausführen; er darf zum Debuggen außerdem alle anderen Befehle benutzen.
 *
 * Hier liegen alle Slash-Commands: Sie werden registriert und an die jeweiligen Systeme weitergeleitet.
 * Die Logik der Systeme liegt in eigenen Ordnern:
 *  - Config/BotConfig.java                  (globale Werte: Bot-Name, Bot-Besitzer, Datenbank-Datei)
 *  - Config/Hooks.java                      (Verbindung von /setup zum StatusManager)
 *  - applications/TicketSystem.java         (Support-Tickets)
 *  - applications/ApplicationSystem.java    (Team-Bewerbungen)
 *  - Linking/LinkSystem.java                (/link, /verify, /unlink: Minecraft-Account mit Discord verknüpfen)
 *  - Linking/RoleSync.java                  (vergibt Discord-Rollen passend zum LuckPerms-Rang)
 *  - Datenbanken/SQ_LITE_Database.java      (eine SQLite-Datei pro Discord-Server, Ordner in BotConfig)
 *  - Datenbanken/SecretCrypto.java          (verschlüsselt Passwörter mit BOT_SECRET_KEY)
 *  - Datenbanken/GuildSettings.java         (Einstellungen pro Server aus /setup)
 *  - Datenbanken/LuckPermsDatabase.java     (liest Ränge aus der LuckPerms-Datenbank)
 *  - Logs/BotLog.java                       (schreibt in den Log-Kanal eines Servers)
 *  - Logs/OwnerAlert.java                   (DM an den Bot-Besitzer bei Fehlern, Start und Beenden)
 *  - Logs/AlertingEventManager.java         (fängt Fehler in allen Listenern ab und meldet sie)
 *  - Datenbanken/BackupManager.java         (tägliches Backup aller Datenbanken, /backup)
 *  - MinecraftChat/DiscordChatBridge.java   (Discord-Chat -> Minecraft-Chat per RCON)
 *  - applications/WelcomeSystem.java        (Willkommensnachricht und Auto-Rollen)
 *  - Logs/ModLog.java                       (gelöschte/bearbeitete Nachrichten, Beitritte, Bans im Moderations-Log)
 *  - applications/Onboarding.java           (Begrüßungs-DM an den Server-Eigentümer mit Sprachauswahl)
 *  - applications/SetupCheck.java           (/setup check: Einrichtung prüfen und Probleme beheben)
 *  - applications/BotProfile.java           (Server-Profil: eigener Name, Profilbild, Banner und Bio pro Server)
 *  - Config/Lang.java                       (Sprache pro Server: Deutsch/Englisch für Mitglieder-Texte)
 *  - Connect/ConnectServer.java             (WebSocket-Server für das Minecraft-Plugin NEON-Connect)
 *  - Connect/ConnectHub.java                (Plugin ↔ Discord: Chat, Ereignisse, Live-Status)
 *  - Connect/McServerStore.java, Pairing.java (gekoppelte Minecraft-Server, Kopplungscodes)
 * Neue einzelne Befehle haben je eine eigene Datei:
 *  - SetupCommand.java                      (/setup, Kanäle und Rollen pro Server festlegen)
 *  - ClearCommand.java                      (/clear)
 *  - ClearAllCommand.java                   (/clearall)
 *  - RestartCommand.java                    (/restart, startet den Minecraft-Server über RCON neu)
 *  - AnnounceCommand.java                   (/announce, Ankündigung als Embed mit optionalem Rollen-Ping)
 *  - IpCommand.java                         (/ip, zeigt die Server-IP)
 *  - WebsiteCommand.java                    (/website, zeigt den Link zur Website)
 *  - WhoisCommand.java                      (/whois, verknüpften Minecraft- bzw. Discord-Account anzeigen)
 *  - RolePanelCommand.java                  (Rollen-Panel, Rollen per Reaktion selbst auswählen)
 *  - applications/PanelManager.java         (schickt/aktualisiert die Panels automatisch, /…panel zum Debuggen)
 * Hilfsklassen:
 *  - StatusManager.java                     (Status-Kanal pro Server: über das Plugin oder per Ping)
 *  - Rcon_Zugriff/RconClient.java           (schickt Befehle per RCON an den Minecraft-Server)
 *
 * Minecraft-Chat -> Discord übernimmt das eigene Paper-Plugin (per Webhook, ohne Bot-Token).
 */
public class MainBot extends ListenerAdapter {

    // Für den Shutdown-Hook (wird erst nach dem Start von Discord gesetzt)
    private static volatile Connect.ConnectServer connectServerRef;

    // Alle Slash-Commands (wird in main gefüllt; auch für Server, auf die der Bot später eingeladen wird)
    private static final List<CommandData> COMMANDS = new ArrayList<>();

    public static void main(String[] args) throws InterruptedException {
        System.out.println(BotConfig.BOT_NAME + " gestartet");

        String token = System.getenv("DISCORD_TOKEN");
        if (token == null || token.isBlank()) {
            System.err.println("Umgebungsvariable DISCORD_TOKEN ist nicht gesetzt.");
            return;
        }

        // Datenordner anlegen (jeder Discord-Server bekommt darin seine eigene Datenbank-Datei)
        SQ_LITE_Database.init();
        if (SecretCrypto.isAvailable()) {
            System.out.println("[Crypto] Passwörter werden verschlüsselt gespeichert.");
        } else {
            System.err.println("[Crypto] ⚠️ BOT_SECRET_KEY fehlt – Passwörter werden UNVERSCHLÜSSELT gespeichert! "
                    + "Auf dem VPS unbedingt setzen (Schlüssel erzeugen: openssl rand -base64 32).");
        }

        // Fehler in Threads, die sonst niemand abfängt, per DM melden
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            error.printStackTrace();
            OwnerAlert.exception("Unbehandelter Fehler im Thread " + thread.getName(), error, null);
        });

        JDA jda = JDABuilder.createDefault(token)
                // Fehler in Listenern (Befehle, Buttons ...) per DM an den Bot-Besitzer melden
                .setEventManager(new AlertingEventManager())
                // Nötig, um den Text von Nachrichten lesen zu können (Discord -> Minecraft-Chat).
                // Muss zusätzlich im Developer Portal unter Bot -> Privileged Gateway Intents aktiviert sein!
                .enableIntents(GatewayIntent.MESSAGE_CONTENT)
                // Nötig für die Reaction Roles (Reaktionen auf Nachrichten mitbekommen)
                .enableIntents(GatewayIntent.GUILD_MESSAGE_REACTIONS)
                // Nötig für Willkommensnachricht, Auto-Rollen und Beitritte/Austritte im Moderations-Log.
                // Muss im Developer Portal unter Bot -> Privileged Gateway Intents -> "Server Members Intent"
                // aktiviert sein, sonst startet der Bot nicht!
                .enableIntents(GatewayIntent.GUILD_MEMBERS, GatewayIntent.GUILD_MODERATION)
                // Alle Mitglieder im Speicher halten: der Rang-Sync muss Discord dann nicht pro Spieler fragen
                // (ca. 1–2 MB pro 1.000 Mitglieder). Beim Start lädt JDA die Mitglieder aller Server einmal.
                .setMemberCachePolicy(MemberCachePolicy.ALL)
                .setChunkingFilter(ChunkingFilter.ALL)
                // JDA soll sich NICHT selbst beim Beenden abschalten: das macht unser Shutdown-Hook in der richtigen
                // Reihenfolge (sonst bricht JDA die Abschieds-DM und offene Anfragen mittendrin ab)
                .setEnableShutdownHook(false)
                .addEventListeners(
                        new MainBot(),
                        new TicketSystem(),
                        new ApplicationSystem(),
                        new DiscordChatBridge(),
                        new RolePanelCommand.ReactionListener(),
                        new SetupCommand.Listener(),
                        new WelcomeSystem(),
                        new ModLog(),
                        new Onboarding(),
                        new BotProfile(),
                        new Linking.BoostListener(),   // Server-Boost → Ereignis an die Minecraft-Server
                        new Connect.McTickets(),       // Tickets aus Minecraft (/report, /support)
                        new Connect.McModeration(),    // Strafen ingame → Mod-Log, /mc ban … aus Discord
                        new Moderation.ChatFilter())   // Beleidigungsfilter (Discord + Minecraft)
                .build()
                .awaitReady();

        // Ab jetzt können Fehler per DM an den Bot-Besitzer gehen
        OwnerAlert.init(jda);

        // Sauber beenden (Strg+C, systemctl stop, Neustart des VPS):
        // DM an den Besitzer, JDA herunterfahren, Backups stoppen, Datenbanken schließen
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("[Bot] Wird beendet ...");
            // Erst die Minecraft-Verbindungen sauber trennen, dann Discord
            Connect.ConnectServer server = connectServerRef;
            if (server != null) {
                try {
                    server.stop(1000);
                } catch (Exception ignored) { }
            }
            OwnerAlert.sendNow("🔴 **" + BotConfig.BOT_NAME + "** wird beendet.");
            jda.shutdown();
            try {
                if (!jda.awaitShutdown(Duration.ofSeconds(10))) jda.shutdownNow();
            } catch (InterruptedException ignored) {
                jda.shutdownNow();
            }
            BackupManager.stop();
            SQ_LITE_Database.closeAll();
            System.out.println("[Bot] Beendet.");
        }, "Shutdown"));

        // Namen des Bots in Discord an BotConfig anpassen
        updateBotName(jda);

        // Hinweis, wenn auf einem Server noch nichts eingerichtet ist
        for (Guild guild : jda.getGuilds()) {
            // Datenbank-Datei nach dem Projektnamen benennen (bzw. dem Servernamen, solange keiner gesetzt ist)
            SQ_LITE_Database.renameForProject(guild.getId(), GuildSettings.projectName(guild));

            if (GuildSettings.get(guild.getId(), GuildSettings.Key.LOG_CHANNEL) == null
                    && GuildSettings.getList(guild.getId(), GuildSettings.Key.TEAM_ROLES).isEmpty()) {
                System.out.println("[Setup] Server \"" + guild.getName()
                        + "\" ist noch nicht eingerichtet. Dort /setup start ausführen.");
            }
        }

        // Server-Profil des Bots (Name, Profilbild, Banner, Bio pro Server) nachziehen, falls sich etwas geändert hat
        BotProfile.applyAll(jda);

        // Panels (Tickets, Bewerbungen, Rollen) in die Kanäle aus /setup schicken bzw. aktualisieren
        PanelManager.ensureAll(jda);

        // Minecraft-Rang -> Discord-Rolle: Verknüpfung und automatischer Abgleich
        RoleSync roleSync = new RoleSync(jda);
        jda.addEventListener(new LinkSystem(roleSync));
        roleSync.start();

        // Alle Slash-Commands des Bots
        List<CommandData> commandList = COMMANDS;
        commandList.add(SetupCommand.data());
        // Debug-Befehle (nur Bot-Besitzer): Panel zusätzlich in den aktuellen Kanal senden.
        // Normal schickt der Bot die Panels automatisch in die Kanäle aus /setup.
        commandList.add(Commands.slash("ticketpanel", "[Debug] Sendet das Ticket-Panel in diesen Kanal")
                .setDefaultPermissions(DefaultMemberPermissions.DISABLED));
        commandList.add(Commands.slash("applicationpanel", "[Debug] Sendet das Bewerbungs-Panel in diesen Kanal")
                .setDefaultPermissions(DefaultMemberPermissions.DISABLED));
        commandList.add(Commands.slash("rolepanel", "[Debug] Sendet das Rollen-Panel in diesen Kanal")
                .setDefaultPermissions(DefaultMemberPermissions.DISABLED));
        commandList.add(ClearCommand.data());
        commandList.add(ClearAllCommand.data());
        commandList.add(RestartCommand.data());
        commandList.add(AnnounceCommand.data());
        commandList.add(IpCommand.data());
        commandList.add(WebsiteCommand.data());
        // Nur Bot-Besitzer: sofort ein Backup aller Server-Datenbanken machen
        commandList.add(Commands.slash("backup", "[Owner] Sofort ein Backup aller Datenbanken machen")
                .setDefaultPermissions(DefaultMemberPermissions.DISABLED));
        commandList.addAll(LinkSystem.commands()); // /link, /verify, /unlink
        commandList.add(TicketSystem.commandData()); // /ticket hinzufuegen | entfernen | schliessen | autoclose
        commandList.add(WhoisCommand.data());        // /whois (Team)
        commandList.add(Connect.McModeration.data()); // /mc ban|kick|mute|unban|unmute (Team)
        commandList.add(Moderation.ChatFilter.data()); // /filter an|aus|status|wort-add|wort-remove

        // Befehle pro Server registrieren: sie erscheinen sofort in Discord (einmal beim Start reicht)
        for (Guild guild : jda.getGuilds()) {
            guild.updateCommands()
                    .addCommands(commandList)
                    .queue(
                            commands -> System.out.println("Befehle auf Server \"" + guild.getName() + "\": "
                                    + commands.stream().map(command -> command.getName()).toList()),
                            error -> error.printStackTrace()
                    );
        }

        // Status-Kanal pro Discord-Server (über das Plugin oder per Ping an die Status-Adresse)
        StatusManager statusManager = new StatusManager(jda);
        statusManager.startAll();
        // Wird die Status-Adresse im Assistenten geändert, sofort mit der Überwachung beginnen
        Hooks.statusAddressChanged = statusManager::watch;

        // Alte globale Befehle entfernen, damit nichts doppelt angezeigt wird
        jda.updateCommands().queue();

        // Tägliches Backup aller Server-Datenbanken
        BackupManager.start();

        // NEON-Connect: Minecraft-Server mit dem Plugin verbinden sich hierher (Connect/ConnectServer.java)
        Connect.ConnectHub.init(jda);
        Connect.ConnectServer connectServer = Connect.ConnectServer.startFromEnv(jda);
        connectServerRef = connectServer; // wird im Shutdown-Hook oben getrennt

        // Inaktive Tickets warnen und automatisch schließen (/ticket autoclose)
        TicketSystem.startAutoClose(jda);

        System.out.println("Bot ist online als " + jda.getSelfUser().getName());
        OwnerAlert.info("🟢 **" + BotConfig.BOT_NAME + "** ist gestartet – " + jda.getGuilds().size() + " Server."
                + (SecretCrypto.isAvailable() ? "" : "\n⚠️ BOT_SECRET_KEY fehlt – Passwörter werden unverschlüsselt gespeichert!"));
    }

    // Setzt den Namen des Bots in Discord auf BotConfig.BOT_NAME (nur wenn er sich unterscheidet)
    private static void updateBotName(JDA jda) {
        if (!BotConfig.SET_DISCORD_NAME) return;

        String current = jda.getSelfUser().getName();
        if (current.equals(BotConfig.BOT_NAME)) return;

        jda.getSelfUser().getManager().setName(BotConfig.BOT_NAME).queue(
                ok -> System.out.println("Bot-Name in Discord geändert: " + current + " -> " + BotConfig.BOT_NAME),
                error -> System.err.println("Bot-Name konnte nicht geändert werden (zu oft geändert? "
                        + "Dann im Developer Portal ändern): " + error.getMessage())
        );
    }

    // Bot wurde auf einen neuen Discord-Server eingeladen: Befehle dort sofort registrieren
    @Override
    public void onGuildJoin(GuildJoinEvent event) {
        Guild guild = event.getGuild();
        guild.updateCommands().addCommands(COMMANDS).queue(
                commands -> System.out.println("Neuer Server \"" + guild.getName()
                        + "\": Befehle registriert. Begrüßungs-DM an den Eigentümer (siehe Onboarding)."),
                error -> error.printStackTrace());
    }

    // Leitet jeden Slash-Command an das passende System weiter
    // (/link, /verify und /unlink verarbeitet LinkSystem selbst als eigener Listener)
    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        switch (event.getName()) {
            case "setup" -> SetupCommand.execute(event);
            case "ticketpanel" -> debugPanel(event, PanelManager.Panel.TICKET);
            case "applicationpanel" -> debugPanel(event, PanelManager.Panel.APPLICATION);
            case "rolepanel" -> debugPanel(event, PanelManager.Panel.ROLES);
            case "clear" -> ClearCommand.execute(event);
            case "clearall" -> ClearAllCommand.execute(event);
            case "restart" -> RestartCommand.execute(event);
            case "announce" -> AnnounceCommand.execute(event);
            case "ip" -> IpCommand.execute(event);
            case "website" -> WebsiteCommand.execute(event);
            case "backup" -> backupNow(event);
            case "whois" -> WhoisCommand.execute(event);
            default -> { }
        }
    }

    // Panel-Debug-Befehle: nur der Bot-Besitzer darf sie ausführen
    // /backup: nur der Bot-Besitzer, läuft im Hintergrund
    private static void backupNow(SlashCommandInteractionEvent event) {
        if (!BotConfig.isOwner(event.getUser().getId())) {
            event.reply("❌ Dieser Befehl ist nur für den Bot-Besitzer.").setEphemeral(true).queue();
            return;
        }
        event.deferReply(true).queue();
        CompletableFuture.runAsync(() -> {
            try {
                BackupManager.Result result = BackupManager.runBackup();
                event.getHook().editOriginal("✅ " + result.files() + " Datenbank(en) gesichert nach `"
                        + result.folder() + "`" + (result.deletedOldBackups() > 0
                        ? "\n🧹 " + result.deletedOldBackups() + " alte(s) Backup(s) gelöscht." : "")).queue();
            } catch (Exception e) {
                event.getHook().editOriginal("❌ Backup fehlgeschlagen: " + e.getMessage()).queue();
                OwnerAlert.exception("Backup fehlgeschlagen (/backup)", e, null);
            }
        });
    }

    private static void debugPanel(SlashCommandInteractionEvent event, PanelManager.Panel panel) {
        if (!BotConfig.isOwner(event.getUser().getId())) {
            event.reply("❌ Dieser Befehl ist nur für den Bot-Besitzer.").setEphemeral(true).queue();
            return;
        }
        PanelManager.sendHere(event, panel);
    }

    // Fängt nur die Buttons von /clearall ab, alle anderen bleiben bei Tickets/Bewerbungen
    // (das Rollen-Panel nutzt Reaktionen, siehe RolePanelCommand.ReactionListener)
    @Override
    public void onButtonInteraction(ButtonInteractionEvent event) {
        if (ClearAllCommand.handlesButton(event.getComponentId())) {
            ClearAllCommand.onButton(event);
        }
    }

    // Fängt nur das Eingabefenster von /announce ab, alle anderen bleiben bei den jeweiligen Systemen
    @Override
    public void onModalInteraction(ModalInteractionEvent event) {
        if (AnnounceCommand.handlesModal(event.getModalId())) {
            AnnounceCommand.onModal(event);
        }
    }
}