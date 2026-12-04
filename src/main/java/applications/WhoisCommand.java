package Commands;

import Config.BotConfig;
import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Datenbanken.LuckPermsDatabase;
import Datenbanken.SQ_LITE_Database;
import Datenbanken.SQ_LITE_Database.Link;
import Linking.RoleSync;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * /whois – zeigt, wer zu wem gehört (nur Team):
 *  /whois nutzer:@Max          Discord -> Minecraft-Name, UUID, LuckPerms-Gruppen
 *  /whois minecraft:Steve      Minecraft-Name -> Discord-Account
 * Benutzt die Verknüpfungen aus der Datenbank dieses Servers (/link) und die LuckPerms-Datenbank aus /setup.
 */
public class WhoisCommand {

    private WhoisCommand() {}

    private static final int COLOR = 0x5865F2;

    public static SlashCommandData data() {
        return Commands.slash("whois", "Zeigt den verknüpften Minecraft- bzw. Discord-Account (Team)")
                .setContexts(InteractionContextType.GUILD)
                .addOption(OptionType.USER, "nutzer", "Discord-Nutzer", false)
                .addOption(OptionType.STRING, "minecraft", "Minecraft-Name", false);
    }

    public static void execute(SlashCommandInteractionEvent event) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null) return;

        boolean staff = BotConfig.isOwner(member.getId())
                || member.hasPermission(Permission.MANAGE_SERVER)
                || GuildSettings.hasAnyRole(member, Key.TEAM_ROLES);
        if (!staff) {
            event.reply("❌ Dieser Befehl ist nur für das Team.").setEphemeral(true).queue();
            return;
        }

        OptionMapping userOption = event.getOption("nutzer");
        OptionMapping mcOption = event.getOption("minecraft");
        if (userOption == null && mcOption == null) {
            event.reply("ℹ️ Gib entweder `nutzer` oder `minecraft` an.").setEphemeral(true).queue();
            return;
        }

        event.deferReply(true).queue();
        String gid = guild.getId();

        CompletableFuture.runAsync(() -> {
            try {
                Optional<Link> link;
                String searched;
                if (userOption != null) {
                    User user = userOption.getAsUser();
                    searched = user.getAsMention();
                    link = SQ_LITE_Database.getLinkByDiscord(gid, user.getId());
                } else {
                    String name = mcOption.getAsString().trim();
                    searched = "**" + name + "**";
                    link = SQ_LITE_Database.getAllLinks(gid).stream()
                            .filter(l -> l.mcName() != null && l.mcName().equalsIgnoreCase(name))
                            .findFirst();
                    // Name geändert? Über LuckPerms die UUID suchen
                    if (link.isEmpty() && LuckPermsDatabase.isConfigured(gid)) {
                        try {
                            String uuid = LuckPermsDatabase.findUuid(gid, name);
                            if (uuid != null) link = SQ_LITE_Database.getLinkByUuid(gid, uuid);
                        } catch (Exception ignored) { }
                    }
                }

                if (link.isEmpty()) {
                    event.getHook().editOriginal("ℹ️ " + searched + " ist auf diesem Server nicht verknüpft.").queue();
                    return;
                }

                Link l = link.get();
                EmbedBuilder embed = new EmbedBuilder()
                        .setTitle("🔗 " + l.mcName())
                        .setColor(COLOR)
                        .setThumbnail("https://mc-heads.net/avatar/" + l.uuid())
                        .addField("Discord", "<@" + l.discordId() + ">", true)
                        .addField("Minecraft", l.mcName(), true)
                        .addField("UUID", "`" + l.uuid() + "`", false);

                // LuckPerms-Gruppen und die passenden Discord-Rollen
                boolean viaPlugin = !LuckPermsDatabase.isConfigured(gid) && Connect.ConnectHub.hasLuckPerms(gid);
                if (LuckPermsDatabase.isConfigured(gid) || viaPlugin) {
                    try {
                        Set<String> groups = viaPlugin
                                ? Connect.ConnectHub.playerGroups(gid, List.of(l.uuid())).getOrDefault(l.uuid().toLowerCase(), Set.of())
                                : LuckPermsDatabase.getGroups(gid, l.uuid());
                        Map<String, String> mapping = RoleSync.rankMapping(gid);
                        // Nur die Discord-Rollen zeigen; Gruppen ohne Rolle nur als Name, wenn es gar keine Rolle gibt
                        List<String> roles = new ArrayList<>();
                        List<String> plain = new ArrayList<>();
                        for (String group : groups) {
                            String roleId = mapping.get(group);
                            Role role = roleId == null ? null : guild.getRoleById(roleId);
                            if (role != null) roles.add(role.getAsMention());
                            else plain.add("`" + group + "`");
                        }
                        String value = !roles.isEmpty() ? String.join(" ", roles)
                                : !plain.isEmpty() ? String.join(" ", plain) : "—";
                        embed.addField("Rank", value, false);
                    } catch (Exception e) {
                        embed.addField("Rank", "⚠️ nicht erreichbar: " + e.getMessage(), false);
                    }
                }

                event.getHook().editOriginalEmbeds(embed.build()).queue();
            } catch (Exception e) {
                event.getHook().editOriginal("❌ Fehler: " + e.getMessage()).queue();
            }
        });
    }
}