package applications;

import Config.BotConfig;
import Config.Lang;
import Logs.OwnerAlert;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.guild.GuildJoinEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;

/**
 * Begrüßung, wenn der Bot auf einen neuen Discord-Server eingeladen wird.
 *
 * Der Server-Eigentümer bekommt eine DM (auf Englisch) mit der Frage, ob der Bot auf seinem Server Deutsch oder
 * Englisch sprechen soll. Nach der Auswahl wird die Sprache gespeichert (Config/Lang.java) und die Nachricht
 * erklärt in der gewählten Sprache die nächsten Schritte (/setup start → ⚡ Empfohlen einrichten).
 * Sind DMs geschlossen, geht dieselbe Nachricht in den System-Kanal des Servers.
 *
 * Button-IDs: "onb:de:<ServerID>" / "onb:en:<ServerID>" (funktionieren auch in DMs, wo es keinen Server gibt).
 */
public class Onboarding extends ListenerAdapter {

    private static final String PREFIX = "onb:";
    private static final int COLOR = 0x5865F2;

    @Override
    public void onGuildJoin(GuildJoinEvent event) {
        Guild guild = event.getGuild();
        MessageEmbed embed = new EmbedBuilder()
                .setTitle("👋 Thanks for adding " + BotConfig.BOT_NAME + "!")
                .setColor(COLOR)
                .setDescription("I was just added to **" + guild.getName() + "**.\n\n"
                        + "Which language should I use on your server?\n"
                        + "-# This is the language your members will see in tickets, applications and welcome messages.")
                .build();
        ActionRow buttons = ActionRow.of(
                Button.primary(PREFIX + "de:" + guild.getId(), "🇩🇪 Deutsch"),
                Button.primary(PREFIX + "en:" + guild.getId(), "🇬🇧 English"));

        guild.retrieveOwner().queue(owner -> owner.getUser().openPrivateChannel()
                        .flatMap(dm -> dm.sendMessageEmbeds(embed).setComponents(buttons))
                        .queue(null, error -> sendToSystemChannel(guild, embed, buttons)),
                error -> sendToSystemChannel(guild, embed, buttons));
    }

    // DMs geschlossen: in den System-Kanal des Servers (falls der Bot dort schreiben darf)
    private static void sendToSystemChannel(Guild guild, MessageEmbed embed, ActionRow buttons) {
        TextChannel channel = guild.getSystemChannel();
        if (channel == null || !channel.canTalk()) {
            OwnerAlert.info("Begrüßung für **" + guild.getName() + "** konnte nicht zugestellt werden (DMs zu, kein System-Kanal).");
            return;
        }
        channel.sendMessageEmbeds(embed).setComponents(buttons).queue();
    }

    @Override
    public void onButtonInteraction(ButtonInteractionEvent event) {
        String id = event.getComponentId();
        if (!id.startsWith(PREFIX)) return;

        String[] parts = id.split(":", 3);
        if (parts.length != 3) return;
        String language = parts[1];
        Guild guild = event.getJDA().getGuildById(parts[2]);
        if (guild == null) {
            event.reply("❌ I'm not on that server anymore.").setEphemeral(true).queue();
            return;
        }

        // Nur Server-Eigentümer oder Bot-Besitzer dürfen die Sprache wählen
        String userId = event.getUser().getId();
        boolean allowed = userId.equals(guild.getOwnerId()) || BotConfig.isOwner(userId);
        if (!allowed) {
            event.reply("❌ Only the server owner can choose the language.").setEphemeral(true).queue();
            return;
        }

        Lang.set(guild.getId(), language);
        boolean en = "en".equals(language);
        MessageEmbed next = new EmbedBuilder()
                .setTitle(en ? "✅ Language: English" : "✅ Sprache: Deutsch")
                .setColor(0x2ECC71)
                .setDescription(en
                        ? "**Next steps on " + guild.getName() + ":**\n"
                        + "1. Type `/setup start` on your server (only visible to admins).\n"
                        + "2. Click **⚡ Empfohlen einrichten** (recommended setup), enter your project name – done.\n"
                        + "3. Use **🩺 Prüfen** (check) to see if everything works.\n\n"
                        + "-# Note: the setup menus are in German for now. You can change the language later with `/setup sprache`."
                        : "**So geht's weiter auf " + guild.getName() + ":**\n"
                        + "1. Gib auf deinem Server `/setup start` ein (nur für Admins sichtbar).\n"
                        + "2. Klicke **⚡ Empfohlen einrichten**, gib den Projektnamen ein – fertig.\n"
                        + "3. Mit **🩺 Prüfen** siehst du, ob alles funktioniert.\n\n"
                        + "-# Die Sprache kannst du später mit `/setup sprache` ändern.")
                .build();
        event.editMessageEmbeds(next).setComponents().queue();
    }
}