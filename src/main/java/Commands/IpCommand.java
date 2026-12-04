package Commands;

import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.commands.build.CommandData;
import net.dv8tion.jda.api.interactions.commands.build.Commands;

/**
 * /ip – zeigt die Adresse des Minecraft-Servers (Java und optional Bedrock).
 * Projektname, Adresse und Bedrock-Port werden pro Discord-Server mit /setup start festgelegt.
 */
public class IpCommand {

    private static final int COLOR = 0x2ECC71;

    public static CommandData data() {
        return Commands.slash("ip", "Zeigt die IP des Minecraft-Servers");
    }

    public static void execute(SlashCommandInteractionEvent event) {
        Guild guild = event.getGuild();
        if (guild == null) {
            event.reply("❌ Nur auf einem Server möglich.").setEphemeral(true).queue();
            return;
        }

        String address = GuildSettings.get(guild.getId(), Key.MC_ADDRESS);
        if (address == null || address.isBlank()) {
            event.reply("ℹ️ Für diesen Server ist noch keine Adresse hinterlegt (`/setup start`).")
                    .setEphemeral(true).queue();
            return;
        }

        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("🎮 " + GuildSettings.projectName(guild) + " – Server-IP")
                .setColor(COLOR)
                .addField("Java Edition", "`" + address + "`", false);

        String bedrockPort = GuildSettings.get(guild.getId(), Key.MC_BEDROCK_PORT);
        if (bedrockPort != null && !bedrockPort.isBlank()) {
            // Bedrock braucht die Adresse ohne Java-Port
            String host = address.contains(":") ? address.substring(0, address.indexOf(':')) : address;
            embed.addField("Bedrock Edition", "Adresse: `" + host + "`\nPort: `" + bedrockPort + "`", false);
        }

        event.replyEmbeds(embed.build()).queue();
    }
}