package Linking;

import Config.Lang;
import Rcon_Zugriff.RconClient;
import Datenbanken.*;
import Logs.BotLog;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Befehle /link, /verify und /unlink.
 * Ablauf: /link Name -> Code kommt ingame per tellraw -> /verify Code -> Verknüpfung wird gespeichert.
 * Der Code geht über das Plugin NEON-Connect an den Spieler (klickbar, UUID kommt direkt vom Server –
 * funktioniert auch für Bedrock). Ohne Plugin wie früher per RCON an den Minecraft-Server DIESES Discord-Servers.
 * Verknüpfungen gelten nur für den Discord-Server, auf dem /link benutzt wurde (eigene Datenbank pro Server).
 * Verknüpfen und Aufheben werden im Log-Kanal protokolliert.
 */
public class LinkSystem extends ListenerAdapter {

    // Java-Namen: 3-16 Zeichen, Bedrock (Floodgate) mit Punkt davor
    private static final Pattern NAME = Pattern.compile("^\\.?[A-Za-z0-9_]{3,16}$");
    private static final Pattern UUID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern MOJANG_ID = Pattern.compile("\"id\"\\s*:\\s*\"([0-9a-fA-F]{32})\"");
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final long CODE_VALID_MS = 5 * 60 * 1000;
    private static final int MAX_ATTEMPTS = 5;

    private static class Pending {
        final String mcName;
        final String code;
        final long expiresAt;
        final String uuid; // vom Plugin bekannt, sonst null (dann über LuckPerms/Mojang suchen)
        int attempts = 0;

        Pending(String mcName, String code, long expiresAt, String uuid) {
            this.mcName = mcName;
            this.code = code;
            this.expiresAt = expiresAt;
            this.uuid = uuid;
        }
    }

    // Offene Codes, Schlüssel = "<Server-ID>:<Discord-ID>" (pro Server getrennt)
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();

    private static String pendingKey(String guildId, String discordId) {
        return guildId + ":" + discordId;
    }
    private final SecureRandom random = new SecureRandom();
    private final RoleSync roleSync;

    public LinkSystem(RoleSync roleSync) {
        this.roleSync = roleSync;
    }

    /** Die Befehle, die in MainBot.java registriert werden müssen. */
    public static List<SlashCommandData> commands() {
        return List.of(
                Commands.slash("link", "Verknüpft deinen Minecraft-Account mit Discord")
                        .addOption(OptionType.STRING, "name", "Dein Minecraft-Name", true),
                Commands.slash("verify", "Bestätigt die Verknüpfung mit dem Code aus Minecraft")
                        .addOption(OptionType.STRING, "code", "Der Code aus dem Spiel", true),
                Commands.slash("unlink", "Hebt die Verknüpfung mit deinem Minecraft-Account auf")
        );
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        String name = event.getName();
        if (!name.equals("link") && !name.equals("verify") && !name.equals("unlink")) return;

        // Verknüpfungen gelten pro Discord-Server (eigene Datenbank, eigener Minecraft-Server)
        if (event.getGuild() == null) {
            event.reply("❌ Nur auf einem Server möglich.").setEphemeral(true).queue();
            return;
        }

        switch (name) {
            case "link" -> handleLink(event);
            case "verify" -> handleVerify(event);
            case "unlink" -> handleUnlink(event);
            default -> { }
        }
    }

    // ------------------------------------------------------------------ /link
    private void handleLink(SlashCommandInteractionEvent event) {
        String name = event.getOption("name").getAsString().trim();
        String discordId = event.getUser().getId();
        String guildId = event.getGuild().getId();

        if (!NAME.matcher(name).matches()) {
            event.reply(Lang.t(guildId, "❌ Das ist kein gültiger Minecraft-Name.", "❌ That is not a valid Minecraft name.")).setEphemeral(true).queue();
            return;
        }
        Optional<SQ_LITE_Database.Link> existing = SQ_LITE_Database.getLinkByDiscord(guildId, discordId);
        if (existing.isPresent()) {
            event.reply(Lang.t(guildId,
                            "ℹ️ Du bist schon mit **" + existing.get().mcName() + "** verknüpft. Nutze zuerst `/unlink`, wenn du das ändern willst.",
                            "ℹ️ You are already linked to **" + existing.get().mcName() + "**. Use `/unlink` first if you want to change it."))
                    .setEphemeral(true).queue();
            return;
        }

        // Projektname ohne Zeichen, die das JSON kaputt machen würden
        String project = GuildSettings.projectName(event.getGuild()).replace("\\", "").replace("\"", "");

        event.deferReply(true).queue();

        CompletableFuture.runAsync(() -> {
            String code = String.format("%06d", random.nextInt(1_000_000));

            // Mit Plugin: Code direkt an den Spieler, egal auf welchem Server im Netzwerk er gerade ist
            if (Connect.ConnectHub.hasServers(guildId)) {
                var found = Connect.ConnectHub.sendLinkCode(guildId, name, code, project);
                if (found == null) {
                    event.getHook().editOriginal(Lang.t(guildId,
                            "❌ **" + name + "** ist gerade nicht online. Geh auf den Server und versuch es nochmal.",
                            "❌ **" + name + "** is not online right now. Join the server and try again.")).queue();
                    return;
                }
                String exactName = found.getString("name", name);
                pending.put(pendingKey(guildId, discordId), new Pending(exactName, code,
                        System.currentTimeMillis() + CODE_VALID_MS, found.getString("uuid", null)));
                event.getHook().editOriginal(Lang.t(guildId,
                        "📨 Ich habe dir ingame einen Code geschickt (anklicken zum Kopieren).\nGib ihn hier mit `/verify` ein. Er ist **5 Minuten** gültig.",
                        "📨 I sent you a code in-game (click it to copy).\nEnter it here with `/verify`. It is valid for **5 minutes**.")).queue();
                return;
            }

            String json = "{\"text\":\"[" + project + "] " + Lang.t(guildId, "Dein Discord-Code: ", "Your Discord code: ") + "\",\"color\":\"gold\",\"extra\":"
                    + "[{\"text\":\"" + code + "\",\"color\":\"green\",\"bold\":true}]}";
            try {
                String response = RconClient.execute(guildId, "tellraw " + name + " " + json).toLowerCase();
                if (response.contains("no player was found") || response.contains("kein spieler")) {
                    event.getHook().editOriginal(Lang.t(guildId,
                            "❌ **" + name + "** ist gerade nicht online. Geh auf den Server und versuch es nochmal.",
                            "❌ **" + name + "** is not online right now. Join the server and try again.")).queue();
                    return;
                }
                pending.put(pendingKey(guildId, discordId), new Pending(name, code, System.currentTimeMillis() + CODE_VALID_MS, null));
                event.getHook().editOriginal(Lang.t(guildId,
                        "📨 Ich habe dir ingame einen Code geschickt.\nGib ihn hier mit `/verify` ein. Er ist **5 Minuten** gültig.",
                        "📨 I sent you a code in-game.\nEnter it here with `/verify`. It is valid for **5 minutes**.")).queue();
            } catch (IOException e) {
                System.err.println("[LinkSystem] RCON-Fehler: " + e.getMessage());
                event.getHook().editOriginal(Lang.t(guildId, "❌ Der Minecraft-Server ist gerade nicht erreichbar.",
                                "❌ The Minecraft server is not reachable right now.") + "\n-# " + e.getMessage())
                        .queue();
            }
        });
    }

    // ---------------------------------------------------------------- /verify
    private void handleVerify(SlashCommandInteractionEvent event) {
        String discordId = event.getUser().getId();
        String guildId = event.getGuild().getId();
        String key = pendingKey(guildId, discordId);
        String input = event.getOption("code").getAsString().trim();
        Pending p = pending.get(key);

        if (p == null || System.currentTimeMillis() > p.expiresAt) {
            pending.remove(key);
            event.reply(Lang.t(guildId, "❌ Kein gültiger Code offen. Starte mit `/link` neu.",
                    "❌ No valid code pending. Start again with `/link`.")).setEphemeral(true).queue();
            return;
        }
        if (!p.code.equals(input)) {
            p.attempts++;
            if (p.attempts >= MAX_ATTEMPTS) {
                pending.remove(key);
                event.reply(Lang.t(guildId, "❌ Zu viele falsche Versuche. Starte mit `/link` neu.",
                        "❌ Too many wrong attempts. Start again with `/link`.")).setEphemeral(true).queue();
            } else {
                event.reply(Lang.t(guildId, "❌ Falscher Code. Noch " + (MAX_ATTEMPTS - p.attempts) + " Versuche.",
                                "❌ Wrong code. " + (MAX_ATTEMPTS - p.attempts) + " attempts left."))
                        .setEphemeral(true).queue();
            }
            return;
        }

        event.deferReply(true).queue();

        CompletableFuture.runAsync(() -> {
            try {
                String uuid = p.uuid != null ? p.uuid : findUuid(guildId, p.mcName);
                if (uuid == null) {
                    event.getHook().editOriginal(Lang.t(guildId, "❌ Konnte die UUID von **" + p.mcName + "** nicht finden.",
                            "❌ Could not find the UUID of **" + p.mcName + "**.")).queue();
                    return;
                }

                Optional<SQ_LITE_Database.Link> other = SQ_LITE_Database.getLinkByUuid(guildId, uuid);
                if (other.isPresent() && !other.get().discordId().equals(discordId)) {
                    pending.remove(key);
                    event.getHook().editOriginal(Lang.t(guildId,
                            "❌ Dieser Minecraft-Account ist schon mit einem anderen Discord-Account verknüpft.",
                            "❌ This Minecraft account is already linked to another Discord account.")).queue();
                    return;
                }

                SQ_LITE_Database.saveLink(guildId, discordId, uuid, p.mcName);
                pending.remove(key);
                roleSync.syncUser(event.getGuild(), discordId, uuid);

                // Ereignisse an die Minecraft-Server (was passiert, steht in der config.yml des Plugins)
                Connect.Rewards.fire(event.getGuild(), Connect.Rewards.LINK, p.mcName, uuid, event.getUser().getName());
                if (event.getMember() != null && event.getMember().isBoosting()) {
                    Connect.Rewards.fire(event.getGuild(), Connect.Rewards.BOOST_START, p.mcName, uuid, event.getUser().getName());
                }

                event.getHook().editOriginal(Lang.t(guildId,
                        "✅ Verknüpft mit **" + p.mcName + "**! Deine Rollen werden jetzt automatisch vergeben.",
                        "✅ Linked to **" + p.mcName + "**! Your roles will now be assigned automatically.")).queue();

                BotLog.log(event.getGuild(), "🔗 Account verknüpft",
                        event.getUser().getAsMention() + " ↔ **" + p.mcName + "**", BotLog.GREEN);
            } catch (IOException e) {
                System.err.println("[LinkSystem] RCON-Fehler: " + e.getMessage());
                event.getHook().editOriginal(Lang.t(guildId, "❌ Der Minecraft-Server ist gerade nicht erreichbar.",
                        "❌ The Minecraft server is not reachable right now.")).queue();
            }
        });
    }

    /**
     * Sucht die UUID eines Spielers:
     * 1. in der LuckPerms-Datenbank dieses Discord-Servers (funktioniert auch für Bedrock-Spieler)
     * 2. falls dort nicht gefunden: über die Mojang-API (nur Java-Spieler)
     */
    private String findUuid(String guildId, String mcName) throws IOException {
        try {
            String uuid = LuckPermsDatabase.findUuid(guildId, mcName);
            System.out.println("[LinkSystem] UUID aus LuckPerms-Datenbank für " + mcName + ": " + uuid);
            if (uuid != null) return uuid;
        } catch (Exception e) {
            System.err.println("[LinkSystem] LuckPerms-Datenbank nicht erreichbar: " + e.getMessage());
        }

        if (mcName.startsWith(".")) {
            return null; // Bedrock-Spieler gibt es nicht bei Mojang
        }
        try {
            HttpResponse<String> response = HTTP.send(
                    HttpRequest.newBuilder(URI.create("https://api.mojang.com/users/profiles/minecraft/" + mcName))
                            .timeout(Duration.ofSeconds(5)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            System.out.println("[LinkSystem] Mojang-API (" + response.statusCode() + "): " + response.body());
            Matcher id = MOJANG_ID.matcher(response.body());
            if (response.statusCode() == 200 && id.find()) {
                String raw = id.group(1).toLowerCase();
                return raw.substring(0, 8) + "-" + raw.substring(8, 12) + "-" + raw.substring(12, 16) + "-"
                        + raw.substring(16, 20) + "-" + raw.substring(20);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return null;
    }

    // ---------------------------------------------------------------- /unlink
    private void handleUnlink(SlashCommandInteractionEvent event) {
        String discordId = event.getUser().getId();
        String guildId = event.getGuild().getId();
        Optional<SQ_LITE_Database.Link> link = SQ_LITE_Database.getLinkByDiscord(guildId, discordId);

        if (SQ_LITE_Database.removeLink(guildId, discordId)) {
            roleSync.removeSyncedRoles(event.getGuild(), discordId);
            link.ifPresent(l -> {
                Connect.Rewards.fire(event.getGuild(), Connect.Rewards.UNLINK, l.mcName(), l.uuid(), event.getUser().getName());
                if (event.getMember() != null && event.getMember().isBoosting()) {
                    Connect.Rewards.fire(event.getGuild(), Connect.Rewards.BOOST_END, l.mcName(), l.uuid(), event.getUser().getName());
                }
            });
            event.reply(Lang.t(guildId, "✅ Verknüpfung aufgehoben. Deine Rang-Rollen wurden entfernt.",
                    "✅ Unlinked. Your rank roles have been removed.")).setEphemeral(true).queue();

            String mcName = link.map(SQ_LITE_Database.Link::mcName).orElse("?");
            BotLog.log(event.getGuild(), "✂️ Verknüpfung aufgehoben",
                    event.getUser().getAsMention() + " ↔ **" + mcName + "**", BotLog.GRAY);
        } else {
            event.reply(Lang.t(guildId, "ℹ️ Du bist mit keinem Minecraft-Account verknüpft.",
                    "ℹ️ You are not linked to any Minecraft account.")).setEphemeral(true).queue();
        }
    }
}