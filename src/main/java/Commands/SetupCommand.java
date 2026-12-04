package Commands;

import Config.BotConfig;
import Config.Lang;
import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Datenbanken.GuildSettings.Type;
import Logs.BotLog;
import Logs.OwnerAlert;
import applications.PanelManager;
import applications.MinecraftSetup;
import applications.PanelSetup;
import applications.RemoveWizard;
import applications.SetupCheck;
import applications.SetupWizard;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.entities.channel.middleman.StandardGuildChannel;
import net.dv8tion.jda.api.entities.channel.unions.GuildChannelUnion;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.EntitySelectInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * /setup – Einstellungen des Bots pro Server festlegen (gespeichert in der Datenbank, siehe GuildSettings).
 * Ausführen dürfen ihn der Bot-Besitzer (BotConfig.OWNER_ID), der Eigentümer des Discord-Servers und
 * Mitglieder mit der Owner-Rolle (vorher vom Server-Eigentümer im Assistenten unter ⚙️ Grundlagen hinterlegt).
 * In Discord ist er nur für Administratoren sichtbar. Damit der Bot-Besitzer ihn auch ohne Admin-Rechte sieht,
 * trägt der Server-Eigentümer ihn einmal unter Server-Einstellungen -> Integrationen -> Bot -> /setup ein.
 *
 *  /setup start        Einrichtungs-Assistent nach Funktionen, mit "⚡ Empfohlen einrichten" (applications/SetupWizard.java)
 *  /setup check        prüft die Einrichtung und behebt Probleme per Button (applications/SetupCheck.java)
 *  /setup anzeigen     alle Einstellungen anzeigen
 *  /setup sprache      Sprache für Mitglieder: Deutsch oder Englisch (Config/Lang.java)
 *  /setup entfernen    Entfernen-Assistent: auswählen, bestätigen, zurücksetzen (applications/RemoveWizard.java)
 *  /setup panel ...    Ticket-Kategorien, Bewerbungsfragen, Rollen im Rollen-Panel, Farben (applications/PanelSetup.java)
 *
 * Kanäle, Rollen und Texte stellt man im Assistenten ein (früher /setup kanal, rolle-add, linked-rolle usw.).
 */
public class SetupCommand {

    private static final int COLOR = 0x5865F2;
    private static final String NOT_SET = "— nicht gesetzt";

    public static SlashCommandData data() {
        return Commands.slash("setup", "Einstellungen des Bots für diesen Server")
                .setContexts(InteractionContextType.GUILD)
                // DISABLED = nur für Administratoren sichtbar; ausführen dürfen ihn nur Bot-Besitzer und Server-Eigentümer
                .setDefaultPermissions(DefaultMemberPermissions.DISABLED)
                .addSubcommands(
                        new SubcommandData("start", "Einrichtungs-Assistent: alles nach Funktionen einstellen"),
                        new SubcommandData("check", "Prüft die Einrichtung und behebt Probleme"),
                        new SubcommandData("anzeigen", "Zeigt alle Einstellungen dieses Servers"),
                        new SubcommandData("sprache", "Sprache für Mitglieder (Tickets, Bewerbungen, Willkommen)")
                                .addOptions(new OptionData(OptionType.STRING, "sprache", "Deutsch oder Englisch", true)
                                        .addChoice("🇩🇪 Deutsch", "de")
                                        .addChoice("🇬🇧 English", "en")),
                        new SubcommandData("entfernen", "Assistent: Einstellungen auswählen und zurücksetzen")
                )
                // /setup panel ... (siehe PanelSetup.java)
                .addSubcommandGroups(PanelSetup.group());
    }

    public static void execute(SlashCommandInteractionEvent event) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null) {
            event.reply("❌ Dieser Befehl geht nur auf einem Server.").setEphemeral(true).queue();
            return;
        }
        if (!canUse(member)) {
            event.reply("❌ Nur der Server-Eigentümer, der Bot-Besitzer und die Owner-Rolle können den Bot einrichten.")
                    .setEphemeral(true).queue();
            return;
        }
        boolean fullAccess = isFullAccess(member);

        String sub = event.getSubcommandName();
        if (sub == null) return;

        try {
            // /setup panel ...
            if ("panel".equals(event.getSubcommandGroup())) {
                PanelSetup.execute(event, guild, member);
                return;
            }

            switch (sub) {
                case "start" -> SetupWizard.start(event, guild, member);
                case "check" -> SetupCheck.reply(event, guild);
                case "anzeigen" -> show(event, guild);
                case "sprache" -> setLanguage(event, guild, member);
                case "entfernen" -> RemoveWizard.start(event, guild, member);
                default -> event.reply("❌ Unbekannter Unterbefehl.").setEphemeral(true).queue();
            }
        } catch (Exception e) {
            System.err.println("[Setup] Fehler: " + e.getMessage());
            e.printStackTrace();
            OwnerAlert.exception("Fehler bei " + event.getCommandString(), e, guild);
            event.reply("❌ Fehler beim Speichern: " + e.getMessage()).setEphemeral(true).queue();
        }
    }

    // ------------------------------------------------------------------ /setup anzeigen
    private static void show(SlashCommandInteractionEvent event, Guild guild) {
        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("⚙️ Einstellungen für " + guild.getName())
                .setColor(COLOR)
                .setFooter("Ändern mit /setup start · Probleme finden mit /setup check · Entfernen mit /setup entfernen");

        // Projekt und Minecraft (Passwörter werden nie angezeigt)
        embed.addField("Projektname", MinecraftSetup.projectSummary(guild) + "\n*/setup start*", true);
        embed.addField("Sprache für Mitglieder", (Lang.isEnglish(guild.getId()) ? "🇬🇧 English" : "🇩🇪 Deutsch")
                + "\n*/setup sprache*", true);
        embed.addField("Minecraft-Server", MinecraftSetup.minecraftSummary(guild) + "\n*/setup start*", true);
        embed.addField("RCON", MinecraftSetup.rconSummary(guild) + "\n*/setup start*", true);
        embed.addField("LuckPerms-Datenbank", MinecraftSetup.luckPermsSummary(guild) + "\n*/setup start*", true);
        embed.addField("Rang-Zuordnung (LuckPerms → Discord)",
                MinecraftSetup.ranksSummary(guild) + "\n*/setup start → Ränge*", false);

        // Kanäle und Rollen
        for (Key key : Key.values()) {
            if (key.type() == Type.INTERNAL || key.type() == Type.TEXT || key.type() == Type.SECRET) continue;
            embed.addField(key.label(), format(guild, key) + "\n*" + key.usage() + "*", false);
        }

        event.replyEmbeds(embed.build()).setEphemeral(true).queue();
    }

    /** Voller Zugriff: Bot-Besitzer (BotConfig.OWNER_ID) und der Eigentümer dieses Discord-Servers. */
    public static boolean isFullAccess(Member member) {
        return BotConfig.isOwner(member.getId()) || member.isOwner();
    }

    /** Darf /setup benutzen: voller Zugriff oder die Owner-Rolle (vorher im Assistenten unter ⚙️ Grundlagen hinterlegt). */
    public static boolean canUse(Member member) {
        return isFullAccess(member) || hasOwnerRole(member);
    }

    // Hat das Mitglied die hinterlegte Owner-Rolle?
    private static boolean hasOwnerRole(Member member) {
        String ownerRoleId = GuildSettings.get(member.getGuild().getId(), Key.OWNER_ROLE);
        if (ownerRoleId == null) return false;
        return member.getRoles().stream().anyMatch(role -> role.getId().equals(ownerRoleId));
    }

    // ------------------------------------------------------------------ Listener (in MainBot.java registrieren!)

    /** Verarbeitet Buttons, Menüs und Formulare des Assistenten (/setup start) und von /setup panel text. */
    public static class Listener extends ListenerAdapter {

        @Override
        public void onStringSelectInteraction(StringSelectInteractionEvent event) {
            if (event.getComponentId().startsWith(SetupWizard.MENU_PREFIX)) {
                SetupWizard.onSelect(event);
            } else if (event.getComponentId().startsWith(RemoveWizard.MENU_PREFIX)) {
                RemoveWizard.onSelect(event);
            }
        }

        @Override
        public void onEntitySelectInteraction(EntitySelectInteractionEvent event) {
            if (event.getComponentId().startsWith(SetupWizard.MENU_PREFIX)) {
                SetupWizard.onEntitySelect(event);
            }
        }

        @Override
        public void onButtonInteraction(ButtonInteractionEvent event) {
            if (event.getComponentId().startsWith(SetupWizard.BUTTON_PREFIX)) {
                SetupWizard.onButton(event);
            } else if (event.getComponentId().startsWith(RemoveWizard.BUTTON_PREFIX)) {
                RemoveWizard.onButton(event);
            } else if (event.getComponentId().startsWith(SetupCheck.BUTTON_PREFIX)) {
                SetupCheck.onButton(event);
            }
        }

        @Override
        public void onModalInteraction(ModalInteractionEvent event) {
            if (event.getModalId().startsWith(PanelSetup.MODAL_PREFIX)) {
                PanelSetup.onModal(event);
            } else if (event.getModalId().startsWith(SetupWizard.MODAL_PREFIX)) {
                SetupWizard.onModal(event);
            }
        }
    }

    // ------------------------------------------------------------------ /setup sprache
    private static void setLanguage(SlashCommandInteractionEvent event, Guild guild, Member member) {
        String language = event.getOption("sprache").getAsString();
        Lang.set(guild.getId(), language);
        PanelManager.ensureAll(guild.getJDA()); // Panels mit Standardtexten in der neuen Sprache aktualisieren
        boolean en = Lang.isEnglish(guild.getId());
        event.reply(en
                        ? "✅ Members now see **English** (tickets, applications, welcome, default panel texts)."
                        : "✅ Mitglieder sehen jetzt **Deutsch** (Tickets, Bewerbungen, Willkommen, Standard-Panel-Texte).")
                .setEphemeral(true).queue();
        BotLog.log(guild, "⚙️ Einstellung geändert",
                member.getAsMention() + " hat die Sprache auf **" + (en ? "Englisch" : "Deutsch") + "** gestellt.", BotLog.GRAY);
    }

    // ------------------------------------------------------------------ Anzeige eines Werts
    private static String format(Guild guild, Key key) {
        String guildId = guild.getId();

        switch (key.type()) {
            case TEXT_CHANNEL, ANY_CHANNEL -> {
                if (GuildSettings.get(guildId, key) == null) return NOT_SET;
                GuildChannel channel = GuildSettings.getChannel(guild, key);
                return channel == null ? "⚠️ Kanal wurde gelöscht" : channel.getAsMention();
            }
            case CATEGORY -> {
                if (GuildSettings.get(guildId, key) == null) return NOT_SET;
                Category category = GuildSettings.getCategory(guild, key);
                return category == null ? "⚠️ Kategorie wurde gelöscht" : "📁 **" + category.getName() + "**";
            }
            case ROLE -> {
                if (GuildSettings.get(guildId, key) == null) return NOT_SET;
                Role role = GuildSettings.getRole(guild, key);
                return role == null ? "⚠️ Rolle wurde gelöscht" : role.getAsMention();
            }
            case ROLE_LIST -> {
                Set<String> ids = GuildSettings.getList(guildId, key);
                if (ids.isEmpty()) return NOT_SET;
                List<String> shown = new ArrayList<>();
                for (String id : ids) {
                    Role role = guild.getRoleById(id);
                    shown.add(role == null ? "⚠️ gelöschte Rolle" : role.getAsMention());
                }
                return String.join(", ", shown);
            }
            default -> {
                return NOT_SET;
            }
        }
    }
}