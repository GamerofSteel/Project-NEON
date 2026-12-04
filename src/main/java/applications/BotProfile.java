package applications;

import Config.Lang;
import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Logs.OwnerAlert;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Icon;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.events.guild.update.GuildUpdateBannerEvent;
import net.dv8tion.jda.api.events.guild.update.GuildUpdateIconEvent;
import net.dv8tion.jda.api.events.guild.update.GuildUpdateNameEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.managers.SelfMemberManager;
import net.dv8tion.jda.api.utils.ImageProxy;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Server-Profil des Bots: auf jedem Discord-Server eigener Name, eigenes Profilbild, Banner und Bio.
 * So sieht der Bot auf jedem Server aus wie ein eigener Bot des Projekts – mit nur EINEM Bot-Token.
 *
 * Ist das Server-Profil an (/setup start → ⚙️ Grundlagen → 🖼️ Server-Profil):
 *  - Name (Nickname):  eigener Name aus ✏️ Texte, sonst "<Projektname> Bot" (höchstens 32 Zeichen)
 *  - Profilbild:       das Icon des Discord-Servers
 *  - Banner:           das Banner des Discord-Servers (nur wenn der Server eins hat)
 *  - Bio:              "Bot von <Projekt> · <Website>" (in der Sprache des Servers, höchstens 190 Zeichen)
 * Ändert sich Server-Icon, Banner oder Servername, zieht der Bot automatisch nach.
 * Bild und Banner werden nur hochgeladen, wenn sie sich wirklich geändert haben (Discord begrenzt Änderungen).
 *
 * Nicht pro Server änderbar (bleibt global): DMs, Befehlsliste beim Tippen von "/", der echte Name im Profil.
 */
public class BotProfile extends ListenerAdapter {

    private static final String ENABLED = "profile_sync";          // "1" = an
    private static final String CUSTOM_NAME = "bot_nickname";      // eigener Name, sonst automatisch
    private static final String ICON_HASH = "profile_icon_hash";   // zuletzt übernommenes Server-Icon
    private static final String BANNER_HASH = "profile_banner_hash";

    private static final int MAX_NICK = 32;
    private static final int MAX_BIO = 190;

    // ------------------------------------------------------------------ Einstellungen

    public static boolean isEnabled(String guildId) {
        return "1".equals(GuildSettings.getRaw(guildId, ENABLED));
    }

    /** Eigener Name oder null (= automatisch aus dem Projektnamen). */
    public static String customName(String guildId) {
        String name = GuildSettings.getRaw(guildId, CUSTOM_NAME);
        return name == null || name.isBlank() ? null : name;
    }

    /** Eigener Name; leer/null = automatisch "<Projektname> Bot". */
    public static void setCustomName(String guildId, String name) {
        if (name == null || name.isBlank()) {
            GuildSettings.removeRaw(guildId, CUSTOM_NAME);
        } else {
            GuildSettings.setRaw(guildId, CUSTOM_NAME, shorten(name.trim(), MAX_NICK));
        }
    }

    /** Name, den der Bot auf diesem Server bekommt. */
    public static String nickname(Guild guild) {
        String custom = customName(guild.getId());
        if (custom != null) return custom;
        String auto = GuildSettings.projectName(guild) + " Bot";
        return shorten(auto, MAX_NICK);
    }

    /** Bio, die der Bot auf diesem Server bekommt. */
    public static String bio(Guild guild) {
        String gid = guild.getId();
        String project = GuildSettings.projectName(guild);
        String website = GuildSettings.get(gid, Key.WEBSITE_URL);
        String bio = Lang.t(gid, "🤖 Bot von " + project, "🤖 Bot for " + project)
                + (website == null || website.isBlank() ? "" : " · " + website);
        return shorten(bio, MAX_BIO);
    }

    /**
     * Schaltet das Server-Profil an oder aus und wendet es sofort an.
     * @return Ergebniszeilen für die Zusammenfassung
     */
    public static List<String> setEnabled(Guild guild, boolean enabled) {
        String gid = guild.getId();
        if (enabled) {
            GuildSettings.setRaw(gid, ENABLED, "1");
            return apply(guild, true);
        }
        GuildSettings.removeRaw(gid, ENABLED);
        return reset(guild);
    }

    // ------------------------------------------------------------------ Anwenden

    /**
     * Setzt Name, Profilbild, Banner und Bio auf diesem Server (nur wenn das Server-Profil an ist).
     * @param force Bild und Banner auch dann neu hochladen, wenn sie sich nicht geändert haben
     * @return Ergebniszeilen (leer, wenn nichts zu tun war)
     */
    public static List<String> apply(Guild guild, boolean force) {
        List<String> results = new ArrayList<>();
        String gid = guild.getId();
        if (!isEnabled(gid)) return results;

        Member self = guild.getSelfMember();
        SelfMemberManager manager = selfManager(guild);
        boolean changed = false;

        // Name
        String nick = nickname(guild);
        if (!nick.equals(self.getNickname())) {
            if (self.hasPermission(Permission.NICKNAME_CHANGE)) {
                manager.setNickname(nick);
                changed = true;
                results.add("✅ Bot-Name: **" + nick + "**");
            } else {
                results.add("⚠️ Bot-Name: mir fehlt das Recht „Nickname ändern“");
            }
        }

        // Bio
        manager.setBio(bio(guild));
        changed = true;

        // Profilbild = Server-Icon
        String iconId = guild.getIconId();
        if (force || !Objects.equals(iconId, GuildSettings.getRaw(gid, ICON_HASH))) {
            try {
                manager.setAvatar(iconId == null ? null : download(guild.getIcon()));
                results.add(iconId == null ? "ℹ️ Der Server hat kein Icon – normales Profilbild" : "✅ Profilbild = Server-Icon");
                changed = true;
            } catch (Exception e) {
                results.add("⚠️ Profilbild: " + e.getMessage());
            }
        }

        // Banner = Server-Banner (nur geboostete Server haben eins)
        String bannerId = guild.getBannerId();
        if (force || !Objects.equals(bannerId, GuildSettings.getRaw(gid, BANNER_HASH))) {
            try {
                manager.setBanner(bannerId == null ? null : download(guild.getBanner()));
                if (bannerId != null) results.add("✅ Banner = Server-Banner");
                changed = true;
            } catch (Exception e) {
                results.add("⚠️ Banner: " + e.getMessage());
            }
        }

        if (!changed) return results;
        try {
            manager.complete();
            saveHash(gid, ICON_HASH, iconId);
            saveHash(gid, BANNER_HASH, bannerId);
        } catch (Exception e) {
            results.clear();
            results.add("⚠️ Server-Profil konnte nicht gesetzt werden: " + e.getMessage());
            OwnerAlert.error("Server-Profil des Bots fehlgeschlagen", e.getMessage(), guild);
        }
        return results;
    }

    /** Setzt Name, Bild, Banner und Bio auf diesem Server zurück (dann gilt wieder das globale Profil). */
    public static List<String> reset(Guild guild) {
        List<String> results = new ArrayList<>();
        String gid = guild.getId();
        try {
            SelfMemberManager manager = selfManager(guild).setAvatar(null).setBanner(null).setBio(null);
            if (guild.getSelfMember().getNickname() != null && guild.getSelfMember().hasPermission(Permission.NICKNAME_CHANGE)) {
                manager.setNickname(null);
            }
            manager.complete();
            results.add("✅ Server-Profil des Bots zurückgesetzt (normaler Name und Profilbild)");
        } catch (Exception e) {
            results.add("⚠️ Server-Profil konnte nicht zurückgesetzt werden: " + e.getMessage());
        }
        GuildSettings.removeRaw(gid, ICON_HASH);
        GuildSettings.removeRaw(gid, BANNER_HASH);
        return results;
    }

    /** Beim Start: auf allen Servern mit Server-Profil prüfen, ob sich etwas geändert hat (im Hintergrund). */
    public static void applyAll(JDA jda) {
        CompletableFuture.runAsync(() -> {
            for (Guild guild : jda.getGuilds()) {
                try {
                    apply(guild, false);
                } catch (Exception e) {
                    System.err.println("[Profil] " + guild.getName() + ": " + e.getMessage());
                }
            }
        });
    }

    // ------------------------------------------------------------------ Server-Icon/Banner/Name geändert

    @Override
    public void onGuildUpdateIcon(GuildUpdateIconEvent event) {
        applyLater(event.getGuild());
    }

    @Override
    public void onGuildUpdateBanner(GuildUpdateBannerEvent event) {
        applyLater(event.getGuild());
    }

    @Override
    public void onGuildUpdateName(GuildUpdateNameEvent event) {
        applyLater(event.getGuild()); // Name ohne Projektname = Servername
    }

    private static void applyLater(Guild guild) {
        if (!isEnabled(guild.getId())) return;
        CompletableFuture.runAsync(() -> apply(guild, false));
    }

    // ------------------------------------------------------------------ Hilfsmethoden

    private static SelfMemberManager selfManager(Guild guild) {
        return guild.getSelfMember().getManager();
    }

    private static Icon download(ImageProxy image) throws Exception {
        if (image == null) return null;
        try (InputStream in = image.download(512).get()) {
            return Icon.from(in);
        }
    }

    private static void saveHash(String gid, String setting, String value) {
        if (value == null) GuildSettings.removeRaw(gid, setting);
        else GuildSettings.setRaw(gid, setting, value);
    }

    private static String shorten(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max).trim();
    }
}