package applications;

import Config.BotConfig;
import Config.Lang;
import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Datenbanken.PanelConfig;
import Datenbanken.PanelConfig.TicketTopic;
import Logs.BotLog;
import Logs.OwnerAlert;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.modals.ModalMapping;
import net.dv8tion.jda.api.modals.Modal;
import net.dv8tion.jda.api.requests.restaction.ChannelAction;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.PermissionOverride;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData;
import net.dv8tion.jda.api.utils.FileUpload;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Support-Tickets.
 *
 * Das Panel enthält den Button "Ticket erstellen". Der Bot schickt es automatisch in den
 * Ticket-Panel-Kanal aus /setup (siehe PanelManager.java).
 * Ein Klick öffnet zuerst ein Formular: Kategorie auswählen und das Anliegen beschreiben.
 * Erst nach dem Abschicken wird ein privater Kanal nur für den Nutzer, den Bot und die Team-Rollen erstellt.
 * Kategorie und Beschreibung stehen dann gleich oben im Ticket.
 *
 * Einstellungen pro Server (mit /setup, gespeichert in der Datenbank):
 *  - Ticket-Panel-Kanal: hier steht das Panel mit dem Button "Ticket erstellen"
 *  - Team-Rollen:       sehen alle Tickets, dürfen sie übernehmen und schließen
 *  - Ticket-Kategorie:  Discord-Kategorie, in der die Tickets angelegt werden (optional)
 *  - Log-Kanal:         Erstellen, Übernehmen, Freigeben und Schließen werden dort protokolliert
 *
 * Claim-Funktion:
 *  - Im Ticket gibt es den Button "Ticket übernehmen". Nur das Team (Team-Rollen
 *    oder Mitglieder mit "Kanäle verwalten") kann ein Ticket übernehmen.
 *  - Danach zeigt das Ticket "Übernommen von <Name>" und einen Button "Freigeben".
 *    Freigeben dürfen nur der Bearbeiter selbst oder Mitglieder mit "Kanäle verwalten".
 *  - Wer das Ticket übernommen hat, steht direkt in den Buttons (ID "ticket_unclaim:<UserID>").
 *
 * Schließen:
 *  - Button "Ticket schließen" oder /ticket schliessen [grund]. Vorher wird der komplette Verlauf als
 *    Transkript (.txt) in den Log-Kanal geschickt und dem Ersteller per DM.
 *  - Auto-Schließen: Tickets ohne Nachricht seit X Tagen (Standard 7, /ticket autoclose tage, 0 = aus)
 *    bekommen eine Warnung und werden 24 Stunden danach automatisch geschlossen.
 *
 * Weitere Personen: /ticket hinzufuegen @nutzer und /ticket entfernen @nutzer (Ersteller oder Team).
 */
public class TicketSystem extends ListenerAdapter {

    // Die Auswahl "Worum geht es?" im Formular, Texte und Farbe des Panels kommen aus PanelConfig
    // (einstellbar mit /setup panel kategorie-add / kategorie-remove / text / farbe).

    // Falls auf einem Server alle Kategorien entfernt wurden
    private static final TicketTopic FALLBACK_TOPIC = new TicketTopic("sonstiges", "📩", "Ticket", "");

    private static final String BUTTON_CREATE = "ticket_create";
    private static final String BUTTON_CLOSE = "ticket_close";
    private static final String BUTTON_CLAIM = "ticket_claim";
    private static final String UNCLAIM_PREFIX = "ticket_unclaim:";       // + ID des Bearbeiters
    private static final String CLAIMED_BY_PREFIX = "ticket_claimedby:";  // nur Anzeige (deaktiviert)
    private static final String TOPIC_PREFIX = "ticket:";

    // Höchstens so viele Nachrichten kommen ins Transkript
    private static final int TRANSCRIPT_LIMIT = 5000;

    // Rechte für Ersteller, Team und mit /ticket hinzufuegen hinzugefügte Personen
    private static final EnumSet<Permission> USER_PERMS = EnumSet.of(
            Permission.VIEW_CHANNEL,
            Permission.MESSAGE_SEND,
            Permission.MESSAGE_HISTORY,
            Permission.MESSAGE_ATTACH_FILES);

    private static final String MODAL_CREATE = "ticket_modal";
    private static final String INPUT_TOPIC = "ticket_topic";
    private static final String INPUT_DESCRIPTION = "ticket_description";

    // Inhalt des Ticket-Panels (wird von PanelManager automatisch in den Ticket-Panel-Kanal geschickt)
    public static MessageCreateData panelMessage(Guild guild) {
        String gid = guild.getId();
        MessageEmbed embed = new EmbedBuilder()
                .setTitle(PanelConfig.text(gid, PanelConfig.TICKET, "title"))
                .setDescription(PanelConfig.text(gid, PanelConfig.TICKET, "description"))
                .setColor(PanelConfig.color(gid, PanelConfig.TICKET))
                .build();

        String buttonText = PanelConfig.text(gid, PanelConfig.TICKET, "button");
        if (buttonText.isBlank()) buttonText = Lang.t(gid, "Ticket erstellen", "Open ticket");

        return new MessageCreateBuilder()
                .setEmbeds(embed)
                .setComponents(ActionRow.of(Button.primary(BUTTON_CREATE, buttonText)))
                .build();
    }

    @Override
    public void onButtonInteraction(ButtonInteractionEvent event) {
        String id = event.getComponentId();
        boolean ours = id.equals(BUTTON_CREATE) || id.equals(BUTTON_CLOSE)
                || id.equals(BUTTON_CLAIM) || id.startsWith(UNCLAIM_PREFIX);
        if (!ours) return;

        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null) return;

        if (id.equals(BUTTON_CREATE)) {
            openCreateForm(event, guild, member);
        } else if (id.equals(BUTTON_CLOSE)) {
            closeTicket(event, member);
        } else if (id.equals(BUTTON_CLAIM)) {
            claimTicket(event, member);
        } else {
            unclaimTicket(event, member, id.substring(UNCLAIM_PREFIX.length()));
        }
    }

    @Override
    public void onModalInteraction(ModalInteractionEvent event) {
        if (!event.getModalId().equals(MODAL_CREATE)) return;

        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null) return;

        // Sofort bestätigen, damit Discord nicht nach 3 Sekunden "Etwas ist schiefgelaufen" anzeigt
        event.deferReply(true).queue();

        try {
            createTicket(event, guild, member);
        } catch (Exception e) {
            System.err.println("[TicketSystem] Fehler beim Erstellen des Tickets:");
            e.printStackTrace();
            OwnerAlert.exception("Ticket konnte nicht erstellt werden", e, guild);
            event.getHook().editOriginal(Lang.t(guild.getId(), "❌ Das Ticket konnte nicht erstellt werden: ",
                    "❌ The ticket could not be created: ") + e.getMessage()).queue();
        }
    }

    // ------------------------------------------------------------------ Schritt 1: Formular öffnen
    private void openCreateForm(ButtonInteractionEvent event, Guild guild, Member member) {
        if (hasOpenTicket(guild, member)) {
            event.reply(Lang.t(guild.getId(), "Du hast bereits ein offenes Ticket.", "You already have an open ticket."))
                    .setEphemeral(true).queue();
            return;
        }

        List<TicketTopic> topics = PanelConfig.topics(guild.getId());

        TextInput description = TextInput.create(INPUT_DESCRIPTION, TextInputStyle.PARAGRAPH)
                .setPlaceholder(Lang.t(guild.getId(), "Beschreibe kurz dein Anliegen", "Briefly describe your issue"))
                .setMinLength(5)
                .setMaxLength(1000)
                .setRequired(true)
                .build();

        List<Label> fields = new ArrayList<>();

        // Auswahl "Worum geht es?" nur, wenn es Kategorien gibt
        if (!topics.isEmpty()) {
            StringSelectMenu.Builder topicMenu = StringSelectMenu.create(INPUT_TOPIC)
                    .setPlaceholder(Lang.t(guild.getId(), "Kategorie auswählen", "Choose a category"))
                    .setRequiredRange(1, 1);
            for (TicketTopic topic : topics) {
                String desc = topic.description().isBlank() ? null : topic.description();
                topicMenu.addOption(topic.label(), topic.value(), desc, Emoji.fromFormatted(topic.emoji()));
            }
            fields.add(Label.of(Lang.t(guild.getId(), "Worum geht es?", "What is it about?"), topicMenu.build()));
        }
        fields.add(Label.of(Lang.t(guild.getId(), "Beschreibung", "Description"), description));

        Modal modal = Modal.create(MODAL_CREATE, Lang.t(guild.getId(), "Ticket erstellen", "Open a ticket"))
                .addComponents(fields.toArray(new Label[0]))
                .build();

        event.replyModal(modal).queue();
    }

    // ------------------------------------------------------------------ Schritt 2: Ticket erstellen
    // (die Antwort wurde in onModalInteraction schon mit deferReply bestätigt)
    private void createTicket(ModalInteractionEvent event, Guild guild, Member member) {
        // Nochmal prüfen, falls in der Zwischenzeit schon ein Ticket erstellt wurde
        if (hasOpenTicket(guild, member)) {
            event.getHook().editOriginal(Lang.t(guild.getId(), "Du hast bereits ein offenes Ticket.",
                    "You already have an open ticket.")).queue();
            return;
        }

        TicketTopic topicChoice = selectedTopic(event, guild);
        ModalMapping descriptionValue = event.getValue(INPUT_DESCRIPTION);
        String description = descriptionValue == null ? "-" : descriptionValue.getAsString();

        // Das Topic dient als Markierung: "ticket:<UserID>"
        String topic = TOPIC_PREFIX + member.getId();

        EnumSet<Permission> none = EnumSet.noneOf(Permission.class);
        EnumSet<Permission> userPerms = EnumSet.of(
                Permission.VIEW_CHANNEL,
                Permission.MESSAGE_SEND,
                Permission.MESSAGE_HISTORY,
                Permission.MESSAGE_ATTACH_FILES);
        EnumSet<Permission> botPerms = EnumSet.of(
                Permission.VIEW_CHANNEL,
                Permission.MESSAGE_SEND,
                Permission.MESSAGE_EMBED_LINKS,
                Permission.MESSAGE_HISTORY,
                Permission.MESSAGE_ATTACH_FILES,
                Permission.MANAGE_CHANNEL);

        // Einstellungen aus /setup
        List<Role> teamRoles = GuildSettings.getRoles(guild, Key.TEAM_ROLES);
        Category category = GuildSettings.getCategory(guild, Key.TICKET_CATEGORY);

        ChannelAction<TextChannel> action = guild
                .createTextChannel("ticket-" + member.getUser().getName(), category)
                .setTopic(topic)
                // Alle anderen dürfen den Kanal nicht sehen
                .addPermissionOverride(guild.getPublicRole(), none, EnumSet.of(Permission.VIEW_CHANNEL))
                // Ticket-Ersteller und Bot dürfen ihn sehen
                .addMemberPermissionOverride(member.getIdLong(), userPerms, none)
                .addMemberPermissionOverride(guild.getSelfMember().getIdLong(), botPerms, none);

        for (Role role : teamRoles) {
            action = action.addPermissionOverride(role, userPerms, none);
        }

        action.queue(
                channel -> {
                    StringBuilder ping = new StringBuilder(member.getAsMention());
                    for (Role role : teamRoles) {
                        ping.append(" ").append(role.getAsMention());
                    }

                    MessageEmbed info = new EmbedBuilder()
                            .setTitle(topicChoice.emoji() + " " + topicChoice.label())
                            .setDescription(description)
                            .setAuthor(member.getEffectiveName(), null, member.getEffectiveAvatarUrl())
                            .setColor(PanelConfig.color(guild.getId(), PanelConfig.TICKET))
                            .setTimestamp(Instant.now())
                            .build();

                    channel.sendMessage(ping + Lang.t(guild.getId(), "\nWillkommen im Support! Wir melden uns so schnell wie möglich.",
                                    "\nWelcome to support! We will get back to you as soon as possible."))
                            .setEmbeds(info)
                            .setComponents(unclaimedRow(guild.getId()))
                            .queue();

                    event.getHook().editOriginal(Lang.t(guild.getId(), "Dein Ticket wurde erstellt: ", "Your ticket has been created: ")
                            + channel.getAsMention()).queue();

                    BotLog.log(guild, "🎫 Ticket erstellt",
                            member.getAsMention() + " hat " + channel.getAsMention() + " erstellt.\n"
                                    + "**Kategorie:** " + topicChoice.emoji() + " " + topicChoice.label(),
                            BotLog.GREEN);
                },
                error -> {
                    System.err.println("[TicketSystem] Kanal konnte nicht erstellt werden: " + error.getMessage());
                    OwnerAlert.error("Ticket-Kanal konnte nicht erstellt werden", error.getMessage(), guild);
                    event.getHook()
                            .editOriginal(Lang.t(guild.getId(), "Das Ticket konnte nicht erstellt werden. "
                                            + "Hat der Bot die Berechtigung \"Kanäle verwalten\"?",
                                    "The ticket could not be created. Does the bot have the \"Manage Channels\" permission?"))
                            .queue();
                }
        );
    }

    // ------------------------------------------------------------------ Ticket übernehmen (Claim)
    private void claimTicket(ButtonInteractionEvent event, Member member) {
        TextChannel channel = ticketChannel(event);
        if (channel == null) {
            event.reply(Lang.t(member.getGuild().getId(), "Das ist kein Ticket-Kanal.", "This is not a ticket channel."))
                    .setEphemeral(true).queue();
            return;
        }

        if (!isStaff(member)) {
            event.reply(Lang.t(member.getGuild().getId(), "Nur das Team kann Tickets übernehmen.", "Only the team can claim tickets."))
                    .setEphemeral(true).queue();
            return;
        }

        String ownerId = channel.getTopic().substring(TOPIC_PREFIX.length());

        // Buttons der Nachricht ändern: "Übernommen von ..." + "Freigeben" + "Ticket schließen"
        event.editComponents(claimedRow(member.getGuild().getId(), member.getId(), member.getEffectiveName())).queue();

        channel.sendMessage("🙋 " + ownerDisplay(ownerId) + ", " + member.getAsMention()
                        + Lang.t(channel.getGuild().getId(), " hat dein Ticket übernommen und kümmert sich jetzt um dein Anliegen.",
                        " has claimed your ticket and is now taking care of it."))
                .queue();

        BotLog.log(channel.getGuild(), "🙋 Ticket übernommen",
                member.getAsMention() + " hat " + channel.getAsMention() + " übernommen.", BotLog.BLUE);
    }

    // ------------------------------------------------------------------ Ticket freigeben (Unclaim)
    private void unclaimTicket(ButtonInteractionEvent event, Member member, String claimerId) {
        TextChannel channel = ticketChannel(event);
        if (channel == null) {
            event.reply(Lang.t(member.getGuild().getId(), "Das ist kein Ticket-Kanal.", "This is not a ticket channel."))
                    .setEphemeral(true).queue();
            return;
        }

        boolean isClaimer = member.getId().equals(claimerId);
        boolean isAdmin = BotConfig.isOwner(member.getId()) || member.hasPermission(Permission.MANAGE_CHANNEL);
        if (!isClaimer && !isAdmin) {
            event.reply(Lang.t(member.getGuild().getId(),
                            "Nur <@" + claimerId + "> oder ein Admin kann dieses Ticket freigeben.",
                            "Only <@" + claimerId + "> or an admin can unclaim this ticket."))
                    .setEphemeral(true).queue();
            return;
        }

        // Buttons zurück auf "Ticket übernehmen" + "Ticket schließen"
        event.editComponents(unclaimedRow(member.getGuild().getId())).queue();

        channel.sendMessage("↩️ " + member.getAsMention()
                        + Lang.t(channel.getGuild().getId(), " hat das Ticket freigegeben. Ein anderes Teammitglied kann es jetzt übernehmen.",
                        " has unclaimed the ticket. Another team member can claim it now."))
                .setAllowedMentions(EnumSet.noneOf(Message.MentionType.class)) // niemanden pingen
                .queue();

        BotLog.log(channel.getGuild(), "↩️ Ticket freigegeben",
                member.getAsMention() + " hat " + channel.getAsMention() + " freigegeben.", BotLog.GRAY);
    }

    // ------------------------------------------------------------------ Ticket schließen
    private void closeTicket(ButtonInteractionEvent event, Member member) {
        TextChannel channel = ticketChannel(event);
        if (channel == null) {
            event.reply(Lang.t(member.getGuild().getId(), "Das ist kein Ticket-Kanal.", "This is not a ticket channel."))
                    .setEphemeral(true).queue();
            return;
        }

        String ownerId = channel.getTopic().substring(TOPIC_PREFIX.length());
        boolean isOwner = ownerId.equals(member.getId());
        if (!isOwner && !isStaff(member)) {
            event.reply(Lang.t(member.getGuild().getId(), "Du darfst dieses Ticket nicht schließen.",
                    "You are not allowed to close this ticket.")).setEphemeral(true).queue();
            return;
        }

        event.reply(Lang.t(member.getGuild().getId(), "🔒 Das Ticket wird geschlossen – das Transkript wird gespeichert ...",
                "🔒 The ticket is being closed – saving the transcript ...")).queue();
        closeChannel(channel, member.getAsMention(), null);
    }

    // ------------------------------------------------------------------ Schließen + Transkript

    /**
     * Speichert das Transkript (Log-Kanal + DM an den Ersteller) und löscht danach den Ticket-Kanal.
     * Wird vom Button, von /ticket schließen und vom automatischen Schließen benutzt.
     * @param closedBy Erwähnung oder Text, wer geschlossen hat (z. B. "automatisch")
     * @param reason   optionaler Grund, sonst null
     */
    public static void closeChannel(TextChannel channel, String closedBy, String reason) {
        Guild guild = channel.getGuild();
        String ownerId = channel.getTopic() == null ? "?" : channel.getTopic().substring(TOPIC_PREFIX.length());
        String project = GuildSettings.projectName(guild);

        CompletableFuture.runAsync(() -> {
            byte[] transcript;
            int count;
            try {
                List<Message> messages = new ArrayList<>(channel.getIterableHistory().takeAsync(TRANSCRIPT_LIMIT).get());
                Collections.reverse(messages); // älteste zuerst
                count = messages.size();
                transcript = buildTranscript(channel, messages, closedBy, reason).getBytes(StandardCharsets.UTF_8);
            } catch (Exception e) {
                transcript = null;
                count = 0;
                OwnerAlert.exception("Ticket-Transkript konnte nicht erstellt werden", e, guild);
            }
            String fileName = "transkript-" + channel.getName() + ".txt";

            // Log-Kanal: Eintrag mit Transkript als Datei
            String text = closedBy + " hat **#" + channel.getName() + "** geschlossen.\n"
                    + "**Ersteller:** " + ownerDisplay(ownerId)
                    + (reason != null && !reason.isBlank() ? "\n**Grund:** " + reason : "")
                    + (transcript != null ? "\n**Nachrichten:** " + count : "\n⚠️ Kein Transkript");
            GuildMessageChannel log = GuildSettings.getMessageChannel(guild, Key.LOG_CHANNEL);
            if (log != null) {
                MessageEmbed embed = new EmbedBuilder()
                        .setTitle("🔒 Ticket geschlossen")
                        .setDescription(text)
                        .setColor(BotLog.RED)
                        .setTimestamp(Instant.now())
                        .build();
                var action = log.sendMessageEmbeds(embed).setAllowedMentions(EnumSet.noneOf(Message.MentionType.class));
                if (transcript != null) action = action.addFiles(FileUpload.fromData(transcript, fileName));
                try {
                    action.complete();
                } catch (Exception e) {
                    System.err.println("[TicketSystem] Log-Eintrag fehlgeschlagen: " + e.getMessage());
                }
            }

            // DM an den Ersteller (klappt nicht, wenn er DMs vom Server deaktiviert hat)
            if (ownerId.startsWith("mc:")) {
                Connect.McTickets.onClosed(channel, ownerId, reason); // Spieler ingame Bescheid geben
            } else if (transcript != null && !"?".equals(ownerId)) {
                byte[] data = transcript;
                guild.getJDA().retrieveUserById(ownerId)
                        .flatMap(User::openPrivateChannel)
                        .flatMap(dm -> dm.sendMessage(Lang.t(guild.getId(),
                                        "🔒 Dein Ticket **#" + channel.getName() + "** auf **" + project + "** wurde geschlossen."
                                                + (reason != null && !reason.isBlank() ? "\n**Grund:** " + reason : "")
                                                + "\nHier ist der Verlauf zum Nachlesen.",
                                        "🔒 Your ticket **#" + channel.getName() + "** on **" + project + "** has been closed."
                                                + (reason != null && !reason.isBlank() ? "\n**Reason:** " + reason : "")
                                                + "\nHere is the transcript for your records."))
                                .addFiles(FileUpload.fromData(data, fileName)))
                        .queue(null, error -> { /* DMs geschlossen – egal */ });
            }

            channel.delete().reason("Ticket geschlossen").queueAfter(3, TimeUnit.SECONDS, null,
                    error -> System.err.println("[TicketSystem] Kanal konnte nicht gelöscht werden: " + error.getMessage()));
        });
    }

    private static String buildTranscript(TextChannel channel, List<Message> messages, String closedBy, String reason) {
        DateTimeFormatter time = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.of("Europe/Berlin"));
        String gid = channel.getGuild().getId();
        StringBuilder sb = new StringBuilder();
        sb.append(Lang.t(gid, "Transkript von #", "Transcript of #")).append(channel.getName())
                .append(" (").append(GuildSettings.projectName(channel.getGuild())).append(")\n")
                .append(Lang.t(gid, "Geschlossen: ", "Closed: ")).append(time.format(Instant.now()))
                .append(Lang.t(gid, " von ", " by ")).append(plainName(channel.getGuild(), closedBy)).append('\n');
        if (reason != null && !reason.isBlank()) sb.append(Lang.t(gid, "Grund: ", "Reason: ")).append(reason).append('\n');
        sb.append(Lang.t(gid, "Nachrichten: ", "Messages: ")).append(messages.size()).append('\n')
                .append("============================================================\n\n");

        for (Message m : messages) {
            sb.append('[').append(time.format(m.getTimeCreated().toInstant())).append("] ")
                    .append(m.getAuthor().getName())
                    .append(m.getAuthor().isBot() ? " [BOT]" : "")
                    .append(": ");
            String content = m.getContentDisplay();
            if (!content.isBlank()) sb.append(content);
            for (MessageEmbed embed : m.getEmbeds()) {
                sb.append("\n    [Embed] ");
                if (embed.getTitle() != null) sb.append(embed.getTitle()).append(" – ");
                if (embed.getDescription() != null) sb.append(embed.getDescription().replace("\n", "\n    "));
            }
            for (Message.Attachment a : m.getAttachments()) {
                sb.append("\n    [Datei] ").append(a.getFileName()).append(" ").append(a.getUrl());
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    // "<@123>" -> Benutzername, sonst Text unverändert
    private static String plainName(Guild guild, String mention) {
        if (mention != null && mention.startsWith("<@") && mention.endsWith(">")) {
            Member m = guild.getMemberById(mention.replaceAll("[^0-9]", ""));
            if (m != null) return m.getUser().getName();
        }
        return mention;
    }

    // ------------------------------------------------------------------ /ticket hinzufügen | entfernen | schließen | autoclose

    public static SlashCommandData commandData() {
        return Commands.slash("ticket", "Ticket-Befehle")
                .setContexts(InteractionContextType.GUILD)
                .addSubcommands(
                        new SubcommandData("hinzufuegen", "Fügt jemanden zu diesem Ticket hinzu")
                                .addOption(OptionType.USER, "nutzer", "Wer soll das Ticket sehen?", true),
                        new SubcommandData("entfernen", "Entfernt jemanden aus diesem Ticket")
                                .addOption(OptionType.USER, "nutzer", "Wer soll das Ticket nicht mehr sehen?", true),
                        new SubcommandData("schliessen", "Schließt dieses Ticket (mit Transkript)")
                                .addOption(OptionType.STRING, "grund", "Optionaler Grund", false),
                        new SubcommandData("autoclose", "Tickets ohne Antwort automatisch schließen (Team)")
                                .addOptions(new OptionData(OptionType.INTEGER, "tage",
                                        "Nach wie vielen Tagen ohne Nachricht? 0 = aus", true).setRequiredRange(0, 60)));
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (!event.getName().equals("ticket")) return;
        Guild guild = event.getGuild();
        Member member = event.getMember();
        String sub = event.getSubcommandName();
        if (guild == null || member == null || sub == null) return;

        if (sub.equals("autoclose")) {
            if (!isStaff(member)) {
                event.reply("❌ Nur das Team darf das einstellen.").setEphemeral(true).queue();
                return;
            }
            int days = event.getOption("tage").getAsInt();
            setAutoCloseDays(guild.getId(), days);
            event.reply(days == 0
                    ? "✅ Tickets werden nicht mehr automatisch geschlossen."
                    : "✅ Tickets ohne Nachricht seit **" + days + " Tag(en)** bekommen eine Warnung und werden "
                    + "24 Stunden später automatisch geschlossen.").setEphemeral(true).queue();
            BotLog.log(guild, "⚙️ Ticket-Einstellung", member.getAsMention() + " hat Auto-Schließen auf **"
                    + (days == 0 ? "aus" : days + " Tag(e)") + "** gesetzt.", BotLog.GRAY);
            return;
        }

        if (event.getChannelType() != ChannelType.TEXT) {
            event.reply(Lang.t(guild.getId(), "❌ Das geht nur in einem Ticket-Kanal.", "❌ This only works in a ticket channel."))
                    .setEphemeral(true).queue();
            return;
        }
        TextChannel channel = event.getChannel().asTextChannel();
        String topic = channel.getTopic();
        if (topic == null || !topic.startsWith(TOPIC_PREFIX)) {
            event.reply(Lang.t(guild.getId(), "❌ Das geht nur in einem Ticket-Kanal.", "❌ This only works in a ticket channel."))
                    .setEphemeral(true).queue();
            return;
        }
        String ownerId = topic.substring(TOPIC_PREFIX.length());
        boolean allowed = isStaff(member) || ownerId.equals(member.getId());
        if (!allowed) {
            event.reply(Lang.t(guild.getId(), "❌ Das dürfen nur der Ersteller und das Team.",
                    "❌ Only the ticket creator and the team can do this.")).setEphemeral(true).queue();
            return;
        }

        switch (sub) {
            case "hinzufuegen" -> {
                Member target = event.getOption("nutzer").getAsMember();
                if (target == null) {
                    event.reply(Lang.t(guild.getId(), "❌ Diese Person ist nicht auf dem Server.", "❌ This person is not on the server."))
                            .setEphemeral(true).queue();
                    return;
                }
                channel.upsertPermissionOverride(target).grant(USER_PERMS).queue(
                        ok -> {
                            event.reply(Lang.t(guild.getId(),
                                    "➕ " + target.getAsMention() + " wurde von " + member.getAsMention() + " zum Ticket hinzugefügt.",
                                    "➕ " + target.getAsMention() + " was added to the ticket by " + member.getAsMention() + ".")).queue();
                            BotLog.log(guild, "➕ Ticket: Person hinzugefügt", member.getAsMention() + " hat "
                                    + target.getAsMention() + " zu " + channel.getAsMention() + " hinzugefügt.", BotLog.BLUE);
                        },
                        error -> event.reply("❌ Fehlgeschlagen: " + error.getMessage()).setEphemeral(true).queue());
            }
            case "entfernen" -> {
                Member target = event.getOption("nutzer").getAsMember();
                if (target == null) {
                    event.reply(Lang.t(guild.getId(), "❌ Diese Person ist nicht auf dem Server.", "❌ This person is not on the server."))
                            .setEphemeral(true).queue();
                    return;
                }
                if (target.getId().equals(ownerId)) {
                    event.reply(Lang.t(guild.getId(), "❌ Den Ersteller kann man nicht entfernen – schließe das Ticket stattdessen.",
                                    "❌ You can't remove the ticket creator – close the ticket instead."))
                            .setEphemeral(true).queue();
                    return;
                }
                PermissionOverride override = channel.getPermissionOverride(target);
                if (override == null) {
                    event.reply(Lang.t(guild.getId(),
                                    "ℹ️ " + target.getAsMention() + " wurde nicht extra hinzugefügt (sieht das Ticket ggf. über eine Team-Rolle).",
                                    "ℹ️ " + target.getAsMention() + " was not added separately (may see the ticket through a team role)."))
                            .setEphemeral(true).queue();
                    return;
                }
                override.delete().queue(
                        ok -> {
                            event.reply(Lang.t(guild.getId(), "➖ " + target.getAsMention() + " wurde aus dem Ticket entfernt.",
                                            "➖ " + target.getAsMention() + " was removed from the ticket."))
                                    .setAllowedMentions(EnumSet.noneOf(Message.MentionType.class)).queue();
                            BotLog.log(guild, "➖ Ticket: Person entfernt", member.getAsMention() + " hat "
                                    + target.getAsMention() + " aus " + channel.getAsMention() + " entfernt.", BotLog.GRAY);
                        },
                        error -> event.reply("❌ Fehlgeschlagen: " + error.getMessage()).setEphemeral(true).queue());
            }
            case "schliessen" -> {
                OptionMapping reasonOption = event.getOption("grund");
                String reason = reasonOption == null ? null : reasonOption.getAsString();
                event.reply(Lang.t(member.getGuild().getId(), "🔒 Das Ticket wird geschlossen – das Transkript wird gespeichert ...",
                        "🔒 The ticket is being closed – saving the transcript ...")).queue();
                closeChannel(channel, member.getAsMention(), reason);
            }
            default -> { }
        }
    }

    // ------------------------------------------------------------------ Automatisch schließen

    private static final String AUTOCLOSE_SETTING = "ticket_autoclose_days";
    private static final int AUTOCLOSE_DEFAULT_DAYS = 7;
    private static final String WARNING_MARK = "⏰ ";

    /** Startet die stündliche Prüfung auf inaktive Tickets (in MainBot aufrufen). */
    public static void startAutoClose(JDA jda) {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "TicketAutoClose");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleAtFixedRate(() -> {
            for (Guild guild : jda.getGuilds()) {
                try {
                    checkInactive(guild);
                } catch (Exception e) {
                    System.err.println("[TicketSystem] Auto-Schließen fehlgeschlagen auf " + guild.getName() + ": " + e.getMessage());
                }
            }
        }, 10, 60, TimeUnit.MINUTES);
        System.out.println("[TicketSystem] Auto-Schließen gestartet (Prüfung jede Stunde).");
    }

    /** Tage bis zum automatischen Schließen (0 = aus). */
    public static int autoCloseDays(String guildId) {
        String raw = GuildSettings.getRaw(guildId, AUTOCLOSE_SETTING);
        if (raw == null) return AUTOCLOSE_DEFAULT_DAYS;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return AUTOCLOSE_DEFAULT_DAYS;
        }
    }

    /** Speichert die Tage bis zum automatischen Schließen (0 = aus), auch für den Assistenten. */
    public static void setAutoCloseDays(String guildId, int days) {
        GuildSettings.setRaw(guildId, AUTOCLOSE_SETTING, String.valueOf(Math.max(0, Math.min(60, days))));
    }

    private static void checkInactive(Guild guild) {
        int days = autoCloseDays(guild.getId());
        if (days <= 0) return;
        OffsetDateTime now = OffsetDateTime.now();

        for (TextChannel channel : guild.getTextChannels()) {
            String topic = channel.getTopic();
            if (topic == null || !topic.startsWith(TOPIC_PREFIX)) continue;

            long latestId = channel.getLatestMessageIdLong();
            if (latestId == 0) continue;
            Message latest;
            try {
                latest = channel.retrieveMessageById(latestId).complete();
            } catch (Exception e) {
                continue; // letzte Nachricht wurde gelöscht – beim nächsten Mal wieder
            }
            OffsetDateTime last = latest.getTimeCreated();

            boolean isWarning = latest.getAuthor().getId().equals(guild.getSelfMember().getId())
                    && latest.getContentRaw().startsWith(WARNING_MARK);

            if (isWarning) {
                if (last.plusHours(24).isBefore(now)) {
                    closeChannel(channel, Lang.t(guild.getId(), "automatisch", "automatically"),
                            Lang.t(guild.getId(), "Keine Antwort seit " + days + " Tag(en)", "No reply for " + days + " day(s)"));
                }
            } else if (last.plusDays(days).isBefore(now)) {
                String ownerId = topic.substring(TOPIC_PREFIX.length());
                channel.sendMessage(WARNING_MARK + ownerDisplay(ownerId) + ", " + Lang.t(guild.getId(),
                        "in diesem Ticket wurde seit **" + days + " Tag(en)** nichts geschrieben. Es wird in "
                                + "**24 Stunden automatisch geschlossen**, wenn bis dahin niemand antwortet.",
                        "nothing has been written in this ticket for **" + days + " day(s)**. It will be "
                                + "**closed automatically in 24 hours** unless someone replies.")).queue();
            }
        }
    }

    // ------------------------------------------------------------------ Hilfsmethoden

    /**
     * Ersteller eines Tickets zum Anzeigen. Discord-Tickets: "<@ID>".
     * Tickets aus Minecraft (/report, /support): Topic "ticket:mc:<uuid>:<serverId>:<name>" → "**Name** (Minecraft)".
     */
    public static String ownerDisplay(String ownerPart) {
        if (ownerPart != null && ownerPart.startsWith("mc:")) {
            String[] p = ownerPart.split(":", 4);
            return "**" + (p.length >= 4 ? p[3] : "?") + "** (Minecraft)";
        }
        return "<@" + ownerPart + ">";
    }

    /** Buttons eines neuen Tickets (auch für Tickets aus Minecraft). */
    public static ActionRow ticketButtons(String gid) {
        return unclaimedRow(gid);
    }

    // Hat der Nutzer schon ein offenes Ticket?
    private static boolean hasOpenTicket(Guild guild, Member member) {
        String topic = TOPIC_PREFIX + member.getId();
        return guild.getTextChannels().stream().anyMatch(channel -> topic.equals(channel.getTopic()));
    }

    // Die im Formular gewählte Kategorie (falls nichts passt: der letzte Eintrag bzw. FALLBACK_TOPIC)
    private static TicketTopic selectedTopic(ModalInteractionEvent event, Guild guild) {
        List<TicketTopic> topics = PanelConfig.topics(guild.getId());
        ModalMapping value = event.getValue(INPUT_TOPIC);
        if (value != null && !value.getAsStringList().isEmpty()) {
            String chosen = value.getAsStringList().get(0);
            for (TicketTopic topic : topics) {
                if (topic.value().equals(chosen)) return topic;
            }
        }
        return topics.isEmpty() ? FALLBACK_TOPIC : topics.get(topics.size() - 1);
    }

    // Buttons eines offenen, noch nicht übernommenen Tickets
    private static ActionRow unclaimedRow(String gid) {
        return ActionRow.of(
                Button.success(BUTTON_CLAIM, Lang.t(gid, "🙋 Ticket übernehmen", "🙋 Claim ticket")),
                Button.danger(BUTTON_CLOSE, Lang.t(gid, "Ticket schließen", "Close ticket")));
    }

    // Buttons eines übernommenen Tickets (der Bearbeiter steckt in den Button-IDs)
    private static ActionRow claimedRow(String gid, String claimerId, String claimerName) {
        // Button-Texte dürfen höchstens 80 Zeichen lang sein
        String name = claimerName.length() > 50 ? claimerName.substring(0, 47) + "..." : claimerName;

        return ActionRow.of(
                Button.secondary(CLAIMED_BY_PREFIX + claimerId, Lang.t(gid, "🙋 Übernommen von ", "🙋 Claimed by ") + name).asDisabled(),
                Button.primary(UNCLAIM_PREFIX + claimerId, Lang.t(gid, "Freigeben", "Unclaim")),
                Button.danger(BUTTON_CLOSE, Lang.t(gid, "Ticket schließen", "Close ticket")));
    }

    // Gibt den Ticket-Kanal zurück, in dem der Button geklickt wurde (null, wenn es kein Ticket ist)
    private static TextChannel ticketChannel(ButtonInteractionEvent event) {
        if (event.getChannelType() != ChannelType.TEXT) return null;

        TextChannel channel = event.getChannel().asTextChannel();
        String topic = channel.getTopic();
        if (topic == null || !topic.startsWith(TOPIC_PREFIX)) return null;
        return channel;
    }

    // Team: Bot-Besitzer, eine der Team-Rollen aus /setup oder Berechtigung "Kanäle verwalten"
    private static boolean isStaff(Member member) {
        return BotConfig.isOwner(member.getId())
                || member.hasPermission(Permission.MANAGE_CHANNEL)
                || GuildSettings.hasAnyRole(member, Key.TEAM_ROLES);
    }
}