package applications;

import Config.Lang;
import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Logs.OwnerAlert;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.events.guild.member.GuildMemberJoinEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Neue Mitglieder: Willkommensnachricht und Auto-Rollen.
 *
 * Einstellungen pro Server:
 *  - /setup start → 👋 Willkommen   Kanal, Auto-Rolle und Text (Platzhalter siehe PLACEHOLDERS)
 *
 * Braucht den "Server Members Intent" (Developer Portal -> Bot -> Privileged Gateway Intents).
 */
public class WelcomeSystem extends ListenerAdapter {

    private static final String TEXT_SETTING = "welcome_text";
    private static final String DEFAULT_TEXT_DE = "👋 Willkommen {user} auf **{server}**!\nDu bist Mitglied Nr. **{count}**.";
    private static final String DEFAULT_TEXT_EN = "👋 Welcome {user} to **{server}**!\nYou are member #**{count}**.";

    /** Standardtext in der Sprache des Servers. */
    public static String defaultText(String guildId) {
        return Lang.isEnglish(guildId) ? DEFAULT_TEXT_EN : DEFAULT_TEXT_DE;
    }
    public static final String PLACEHOLDERS = "`{user}` Erwähnung · `{name}` Name · `{server}` Projektname · "
            + "`{count}` Mitgliederzahl · `\\n` neue Zeile";
    private static final int COLOR = 0x5865F2;

    @Override
    public void onGuildMemberJoin(GuildMemberJoinEvent event) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (member.getUser().isBot()) return;

        // Auto-Rollen
        List<String> failed = new ArrayList<>();
        for (Role role : GuildSettings.getRoles(guild, Key.AUTO_ROLES)) {
            if (!guild.getSelfMember().canInteract(role)) {
                failed.add(role.getName());
                continue;
            }
            guild.addRoleToMember(member, role).reason("Auto-Rolle").queue(null,
                    error -> System.err.println("[Willkommen] Auto-Rolle " + role.getName()
                            + " konnte nicht vergeben werden: " + error.getMessage()));
        }
        if (!failed.isEmpty()) {
            OwnerAlert.error("Auto-Rollen nicht vergeben",
                    "Diese Rollen stehen über der Bot-Rolle: " + String.join(", ", failed), guild);
        }

        // Begrüßung
        GuildMessageChannel channel = GuildSettings.getMessageChannel(guild, Key.WELCOME_CHANNEL);
        if (channel == null) return;
        channel.sendMessage(member.getAsMention())
                .setEmbeds(welcomeEmbed(guild, member))
                .queue(null, error -> System.err.println("[Willkommen] Konnte nicht senden ("
                        + guild.getName() + "): " + error.getMessage()));
    }

    /** Begrüßung für ein Mitglied. */
    public static MessageEmbed welcomeEmbed(Guild guild, Member member) {
        return new EmbedBuilder()
                .setDescription(format(text(guild.getId()), guild, member))
                .setThumbnail(member.getEffectiveAvatarUrl())
                .setColor(COLOR)
                .setTimestamp(Instant.now())
                .build();
    }

    public static String text(String guildId) {
        String raw = GuildSettings.getRaw(guildId, TEXT_SETTING);
        return raw == null || raw.isBlank() ? defaultText(guildId) : raw;
    }

    /** Speichert den Text; null oder "standard" setzt ihn zurück. */
    public static void setText(String guildId, String text) {
        if (text == null || text.isBlank() || text.equalsIgnoreCase("standard")) {
            GuildSettings.removeRaw(guildId, TEXT_SETTING);
        } else {
            GuildSettings.setRaw(guildId, TEXT_SETTING, text);
        }
    }

    private static String format(String text, Guild guild, Member member) {
        return text.replace("\\n", "\n")
                .replace("{user}", member.getAsMention())
                .replace("{name}", member.getEffectiveName())
                .replace("{server}", GuildSettings.projectName(guild))
                .replace("{count}", String.valueOf(guild.getMemberCount()));
    }
}