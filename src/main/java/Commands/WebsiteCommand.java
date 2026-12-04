package Commands;

import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.commands.build.CommandData;
import net.dv8tion.jda.api.interactions.commands.build.Commands;

/**
 * /website – zeigt den Link zur Website des Projekts (mit Button zum Öffnen).
 * Projektname und Link werden pro Discord-Server mit /setup start festgelegt.
 */
public class WebsiteCommand {

    private static final int COLOR = 0x3498DB;

    public static CommandData data() {
        return Commands.slash("website", "Zeigt den Link zu unserer Website");
    }

    public static void execute(SlashCommandInteractionEvent event) {
        Guild guild = event.getGuild();
        if (guild == null) {
            event.reply("❌ Nur auf einem Server möglich.").setEphemeral(true).queue();
            return;
        }

        String url = GuildSettings.get(guild.getId(), Key.WEBSITE_URL);
        if (url == null || url.isBlank()) {
            event.reply("ℹ️ Für diesen Server ist noch keine Website hinterlegt (`/setup start`).")
                    .setEphemeral(true).queue();
            return;
        }

        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("🌐 " + GuildSettings.projectName(guild) + " – Website")
                .setDescription(url)
                .setColor(COLOR);

        event.replyEmbeds(embed.build())
                .setComponents(ActionRow.of(Button.link(url, "Website öffnen")))
                .queue();
    }
}