package Linking;

import Connect.Rewards;
import Datenbanken.SQ_LITE_Database;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.events.guild.member.update.GuildMemberUpdateBoostTimeEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;

import java.util.Optional;

/**
 * Server-Boost in Discord → Ereignis an die Minecraft-Server (boost-start / boost-end).
 * Was ingame passiert (z. B. LuckPerms-Gruppe "booster"), steht in der config.yml des Plugins.
 * Nur für verknüpfte Mitglieder – wer erst später /link macht, bekommt boost-start beim Verknüpfen (LinkSystem).
 */
public class BoostListener extends ListenerAdapter {

    @Override
    public void onGuildMemberUpdateBoostTime(GuildMemberUpdateBoostTimeEvent event) {
        boolean started = event.getOldTimeBoosted() == null && event.getNewTimeBoosted() != null;
        boolean ended = event.getOldTimeBoosted() != null && event.getNewTimeBoosted() == null;
        if (!started && !ended) return;

        Guild guild = event.getGuild();
        Member member = event.getMember();
        Optional<SQ_LITE_Database.Link> link = SQ_LITE_Database.getLinkByDiscord(guild.getId(), member.getId());
        if (link.isEmpty()) return; // nicht verknüpft → kein Minecraft-Account bekannt

        Rewards.fire(guild, started ? Rewards.BOOST_START : Rewards.BOOST_END,
                link.get().mcName(), link.get().uuid(), member.getUser().getName());
    }
}