package applications;

import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Datenbanken.PanelConfig;
import Datenbanken.PanelConfig.Question;
import Logs.BotLog;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.modals.ModalMapping;
import net.dv8tion.jda.api.modals.Modal;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;

import Config.BotConfig;
import Config.Lang;
import Logs.OwnerAlert;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.User;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Team-Bewerbungen.
 *
 * Das Panel zeigt drei Textblöcke (Intro, verfügbare Rollen, Guidelines) und einen Bewerben-Button.
 * Der Bot schickt es automatisch in den Bewerbungs-Panel-Kanal aus /setup (siehe PanelManager.java).
 * Der Button öffnet ein Formular mit den Bewerbungsfragen.
 * Abgeschickte Bewerbungen landen als Nachricht im Bewerbungs-Kanal für das Team.
 *
 * Alles pro Server einstellbar (gespeichert in der Datenbank, siehe PanelConfig):
 *  - /setup panel text panel:Bewerbung   Titel, Intro, Rollen-Text, Guidelines, Button-Text
 *  - /setup panel farbe panel:Bewerbung  Farbe
 *  - /setup panel frage-add / frage-remove   Fragen (höchstens 5)
 *  - /setup start → 📝 Bewerbungen   Panel-Kanal, Eingang (nur Team), Rolle für angenommene Bewerber, Texte
 *
 * Entscheiden: Unter jeder Bewerbung stehen "✅ Annehmen" und "❌ Ablehnen" (nur Team).
 * Ein Klick öffnet ein Formular für eine optionale Nachricht an den Bewerber. Danach bekommt der Bewerber
 * eine DM mit dem Ergebnis, bei "Annehmen" zusätzlich die Rollen aus /setup. Die Bewerbung wird grün bzw. rot
 * markiert, zeigt wer entschieden hat, und die Buttons verschwinden.
 * Die ID des Bewerbers steckt in den Button-IDs ("application_accept:<UserID>").
 */
public class ApplicationSystem extends ListenerAdapter {

    private static final String BUTTON_APPLY = "application_apply";
    private static final String MODAL_APPLY = "application_modal";

    private static final String ACCEPT_PREFIX = "application_accept:";   // + ID des Bewerbers
    private static final String DECLINE_PREFIX = "application_decline:"; // + ID des Bewerbers
    private static final String DECISION_MODAL_PREFIX = "application_decision:"; // + accept|decline:<UserID>
    private static final String INPUT_MESSAGE = "application_message";

    private static final int COLOR_ACCEPTED = 0x2ECC71;
    private static final int COLOR_DECLINED = 0xE74C3C;

    // Inhalt des Bewerbungs-Panels: drei Textblöcke und der Bewerben-Button
    // (wird von PanelManager automatisch in den Bewerbungs-Panel-Kanal geschickt)
    public static MessageCreateData panelMessage(Guild guild) {
        String gid = guild.getId();
        String p = PanelConfig.APPLICATION;

        EmbedBuilder embed = new EmbedBuilder()
                .setTitle(PanelConfig.text(gid, p, "title"))                  // Block 1
                .setDescription(PanelConfig.text(gid, p, "intro"))
                .setColor(PanelConfig.color(gid, p));

        String roles = PanelConfig.text(gid, p, "roles");
        if (!roles.isBlank()) embed.addField(Lang.t(gid, "Gesuchte Rollen", "Available roles"), roles, false);       // Block 2
        String guidelines = PanelConfig.text(gid, p, "guidelines");
        if (!guidelines.isBlank()) embed.addField(Lang.t(gid, "Richtlinien", "Guidelines"), guidelines, false);  // Block 3

        String buttonText = PanelConfig.text(gid, p, "button");
        if (buttonText.isBlank()) buttonText = Lang.t(gid, "Jetzt bewerben", "Apply now");

        return new MessageCreateBuilder()
                .setEmbeds(embed.build())
                .setComponents(ActionRow.of(Button.success(BUTTON_APPLY, buttonText)))
                .build();
    }

    // ------------------------------------------------------------------ Bewerben (mehrere Seiten)

    private static final String NEXT_PREFIX = "application_next:";   // + Seitennummer
    private static final int PER_PAGE = 5;                             // Discord: höchstens 5 Felder pro Formular
    private static final long DRAFT_MINUTES = 30;

    /** Ein Feld im Formular: eine Frage aus /setup panel oder der Minecraft-Name. */
    private record FieldSpec(String id, String label, boolean paragraph, int minLength, String placeholder, boolean minecraft) { }

    /** Angefangene Bewerbung (Antworten der schon ausgefüllten Seiten). */
    private static final class Draft {
        final java.util.Map<String, String> answers = new java.util.LinkedHashMap<>();
        String mcName;
        long expiresAt = System.currentTimeMillis() + java.util.concurrent.TimeUnit.MINUTES.toMillis(DRAFT_MINUTES);
    }

    private static final java.util.Map<String, Draft> DRAFTS = new java.util.concurrent.ConcurrentHashMap<>();

    private static String draftKey(Guild guild, Member member) {
        return guild.getId() + ":" + member.getId();
    }

    /** Alle Felder der Bewerbung – auf Seiten zu je 5 verteilt. */
    private static List<FieldSpec> fields(Guild guild, Member member) {
        List<Question> questions = PanelConfig.questions(guild.getId());
        List<FieldSpec> fields = new ArrayList<>();
        for (int i = 0; i < questions.size() && i < PanelConfig.MAX_QUESTIONS; i++) {
            Question q = questions.get(i);
            fields.add(new FieldSpec("question_" + i, q.label(), q.longAnswer(), q.minLength(), q.placeholder(), false));
        }
        if (needsMinecraftName(guild, member.getId(), questions)) {
            fields.add(new FieldSpec(INPUT_MC_NAME, Lang.t(guild.getId(), "Dein Minecraft-Name", "Your Minecraft name"),
                    false, 3, Lang.t(guild.getId(), "z. B. Steve (Bedrock: .Steve)", "e.g. Steve (Bedrock: .Steve)"), true));
        }
        return fields;
    }

    private static int pageCount(List<FieldSpec> fields) {
        return Math.max(1, (fields.size() + PER_PAGE - 1) / PER_PAGE);
    }

    private static Modal pageModal(Guild guild, List<FieldSpec> fields, int page) {
        int pages = pageCount(fields);
        List<Label> labels = new ArrayList<>();
        for (int i = page * PER_PAGE; i < Math.min(fields.size(), (page + 1) * PER_PAGE); i++) {
            FieldSpec f = fields.get(i);
            TextInput.Builder input = TextInput.create(f.id(), f.paragraph() ? TextInputStyle.PARAGRAPH : TextInputStyle.SHORT)
                    .setMaxLength(f.minecraft() ? 17 : f.paragraph() ? 1000 : 200);
            if (f.placeholder() != null && !f.placeholder().isBlank()) input.setPlaceholder(f.placeholder());
            if (f.minLength() > 0) input.setMinLength(f.minLength());
            labels.add(Label.of(f.label(), input.build()));
        }
        String title = Lang.t(guild.getId(), "Bewerbung", "Team Application") + (pages > 1 ? " (" + (page + 1) + "/" + pages + ")" : "");
        return Modal.create(MODAL_APPLY + ":" + page, title).addComponents(labels.toArray(new Label[0])).build();
    }

    // Klick auf den Bewerben-Button (Seite 1) bzw. auf "Weiter" (Seite 2, 3 …)
    @Override
    public void onButtonInteraction(ButtonInteractionEvent event) {
        String id = event.getComponentId();
        if (id.startsWith(ACCEPT_PREFIX) || id.startsWith(DECLINE_PREFIX)) {
            openDecisionForm(event);
            return;
        }
        boolean start = id.equals(BUTTON_APPLY);
        if (!start && !id.startsWith(NEXT_PREFIX)) return;
        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null) return;

        List<FieldSpec> fields = fields(guild, member);
        if (fields.isEmpty() || PanelConfig.questions(guild.getId()).isEmpty()) {
            event.reply(Lang.t(guild.getId(), "Bewerbungen sind gerade nicht eingerichtet. Bitte wende dich an das Team.",
                            "Applications are currently not set up. Please contact the team."))
                    .setEphemeral(true).queue();
            return;
        }

        int page = 0;
        if (start) {
            DRAFTS.put(draftKey(guild, member), new Draft()); // neu anfangen
        } else {
            Draft draft = DRAFTS.get(draftKey(guild, member));
            if (draft == null || draft.expiresAt < System.currentTimeMillis()) {
                DRAFTS.remove(draftKey(guild, member));
                event.reply(Lang.t(guild.getId(), "⌛ Deine angefangene Bewerbung ist abgelaufen (30 Minuten). Bitte fang neu an.",
                        "⌛ Your started application has expired (30 minutes). Please start again.")).setEphemeral(true).queue();
                return;
            }
            try {
                page = Integer.parseInt(id.substring(NEXT_PREFIX.length()));
            } catch (NumberFormatException e) {
                return;
            }
            if (page >= pageCount(fields)) page = pageCount(fields) - 1;
        }
        event.replyModal(pageModal(guild, fields, page)).queue();
    }

    // Eine Seite wurde abgeschickt: merken, dann nächste Seite anbieten – oder die Bewerbung ans Team schicken
    @Override
    public void onModalInteraction(ModalInteractionEvent event) {
        if (event.getModalId().startsWith(DECISION_MODAL_PREFIX)) {
            decide(event);
            return;
        }
        if (!event.getModalId().startsWith(MODAL_APPLY + ":")) return;

        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null) return;
        String gid = guild.getId();

        Draft draft = DRAFTS.get(draftKey(guild, member));
        if (draft == null || draft.expiresAt < System.currentTimeMillis()) {
            DRAFTS.remove(draftKey(guild, member));
            event.reply(Lang.t(gid, "⌛ Deine Bewerbung ist abgelaufen (30 Minuten). Bitte fang neu an.",
                    "⌛ Your application has expired (30 minutes). Please start again.")).setEphemeral(true).queue();
            return;
        }

        int page;
        try {
            page = Integer.parseInt(event.getModalId().substring(MODAL_APPLY.length() + 1));
        } catch (NumberFormatException e) {
            return;
        }
        List<FieldSpec> fields = fields(guild, member);
        int pages = pageCount(fields);

        // Antworten dieser Seite übernehmen
        for (int i = page * PER_PAGE; i < Math.min(fields.size(), (page + 1) * PER_PAGE); i++) {
            FieldSpec f = fields.get(i);
            ModalMapping value = event.getValue(f.id());
            String answer = value == null ? "" : value.getAsString().trim();
            if (f.minecraft()) {
                if (!MC_NAME.matcher(answer).matches()) {
                    event.reply(Lang.t(gid, "❌ **" + answer + "** ist kein gültiger Minecraft-Name (3–16 Zeichen: Buchstaben, Zahlen, _).",
                                    "❌ **" + answer + "** is not a valid Minecraft name (3–16 characters: letters, numbers, _).")
                                    + "\n" + Lang.t(gid, "Klick auf **Weiter**, um die Seite nochmal auszufüllen.",
                                    "Click **Next** to fill in the page again."))
                            .setEphemeral(true)
                            .setComponents(ActionRow.of(Button.primary(NEXT_PREFIX + page,
                                    Lang.t(gid, "↩ Seite " + (page + 1) + " nochmal", "↩ Page " + (page + 1) + " again"))))
                            .queue();
                    return;
                }
                draft.mcName = answer;
            } else {
                draft.answers.put(f.id(), answer);
            }
        }

        // Noch Seiten übrig? → Weiter-Knopf (Discord kann nach einem Formular nicht direkt das nächste öffnen)
        if (page + 1 < pages) {
            event.reply(Lang.t(gid, "✅ Seite " + (page + 1) + " von " + pages + " gespeichert.",
                            "✅ Page " + (page + 1) + " of " + pages + " saved."))
                    .setEphemeral(true)
                    .setComponents(ActionRow.of(Button.primary(NEXT_PREFIX + (page + 1),
                            Lang.t(gid, "➡ Weiter zu Seite " + (page + 2), "➡ Continue to page " + (page + 2)))))
                    .queue();
            return;
        }
        DRAFTS.remove(draftKey(guild, member));
        submit(event, guild, member, draft);
    }

    // Fertige Bewerbung an den Team-Kanal schicken
    private void submit(ModalInteractionEvent event, Guild guild, Member member, Draft draft) {
        String gid = guild.getId();
        GuildMessageChannel applicationChannel = GuildSettings.getMessageChannel(guild, Key.APPLICATION_CHANNEL);
        if (applicationChannel == null) {
            event.reply(Lang.t(gid, "Bewerbungen sind gerade nicht eingerichtet. Bitte wende dich an das Team.",
                            "Applications are currently not set up. Please contact the team."))
                    .setEphemeral(true).queue();
            return;
        }
        event.deferReply(true).queue();

        String linkedName = Datenbanken.SQ_LITE_Database.getLinkByDiscord(gid, member.getId())
                .map(Datenbanken.SQ_LITE_Database.Link::mcName).orElse(null);

        EmbedBuilder embed = new EmbedBuilder()
                .setTitle(Lang.t(gid, "Neue Bewerbung", "New team application"))
                .setThumbnail(member.getUser().getEffectiveAvatarUrl())
                .addField(Lang.t(gid, "Bewerber", "Applicant"), member.getAsMention() + " (" + member.getUser().getName() + ")", false)
                .setColor(PanelConfig.color(gid, PanelConfig.APPLICATION))
                .setTimestamp(Instant.now());

        // Discord erlaubt höchstens 6000 Zeichen pro Embed → bei vielen langen Antworten jede Antwort kürzen
        List<Question> questions = PanelConfig.questions(gid);
        int count = Math.min(questions.size(), PanelConfig.MAX_QUESTIONS);
        int perAnswer = Math.min(1024, Math.max(150, 4800 / Math.max(1, count)));
        for (int i = 0; i < count; i++) {
            String answer = draft.answers.getOrDefault("question_" + i, "");
            if (answer.isBlank()) answer = "-";
            if (answer.length() > perAnswer) answer = answer.substring(0, perAnswer - 1) + "…";
            String label = questions.get(i).label();
            embed.addField(label.length() > 256 ? label.substring(0, 256) : label, answer, false);
        }
        // Minecraft-Account (wird beim Annehmen an den Server gemeldet, z. B. für die Whitelist)
        if (draft.mcName != null) {
            embed.addField("Minecraft-Name", draft.mcName, false);
        } else if (linkedName != null) {
            embed.addField("Minecraft (verknüpft)", linkedName, false);
        }

        applicationChannel.sendMessageEmbeds(embed.build())
                .setComponents(ActionRow.of(
                        Button.success(ACCEPT_PREFIX + member.getId(), "✅ Annehmen"),
                        Button.danger(DECLINE_PREFIX + member.getId(), "❌ Ablehnen")))
                .queue(
                        success -> {
                            event.getHook()
                                    .editOriginal(Lang.t(gid, "Danke! Deine Bewerbung wurde abgeschickt.",
                                            "Thank you! Your application has been submitted."))
                                    .queue();
                            BotLog.log(guild, "📝 Neue Bewerbung",
                                    member.getAsMention() + " hat sich beworben (siehe " + applicationChannel.getAsMention() + ").",
                                    BotLog.BLUE);
                        },
                        error -> event.getHook()
                                .editOriginal(Lang.t(gid, "Deine Bewerbung konnte nicht abgeschickt werden. Bitte wende dich an das Team.",
                                        "Your application could not be submitted. Please contact the team."))
                                .queue()
                );
    }

    // ------------------------------------------------------------------ Annehmen / Ablehnen

    // Klick auf Annehmen/Ablehnen: Formular für eine optionale Nachricht an den Bewerber
    private void openDecisionForm(ButtonInteractionEvent event) {
        Member member = event.getMember();
        if (member == null) return;
        if (!isStaff(member)) {
            event.reply("❌ Nur das Team kann über Bewerbungen entscheiden.").setEphemeral(true).queue();
            return;
        }

        String id = event.getComponentId();
        boolean accept = id.startsWith(ACCEPT_PREFIX);
        String applicantId = id.substring(accept ? ACCEPT_PREFIX.length() : DECLINE_PREFIX.length());

        TextInput message = TextInput.create(INPUT_MESSAGE, TextInputStyle.PARAGRAPH)
                .setPlaceholder(accept
                        ? "z. B. Willkommen im Team! Melde dich bei ..."
                        : "z. B. Leider passt es gerade nicht, weil ...")
                .setMaxLength(1000)
                .setRequired(false)
                .build();

        Modal modal = Modal.create(DECISION_MODAL_PREFIX + (accept ? "accept:" : "decline:") + applicantId,
                        accept ? "Bewerbung annehmen" : "Bewerbung ablehnen")
                .addComponents(Label.of("Nachricht an den Bewerber (optional)", message))
                .build();
        event.replyModal(modal).queue();
    }

    // Formular abgeschickt: DM, Rollen, Bewerbung markieren, Log
    private void decide(ModalInteractionEvent event) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null) return;
        if (!isStaff(member)) {
            event.reply("❌ Nur das Team kann über Bewerbungen entscheiden.").setEphemeral(true).queue();
            return;
        }

        String rest = event.getModalId().substring(DECISION_MODAL_PREFIX.length());
        boolean accept = rest.startsWith("accept:");
        String applicantId = rest.substring(rest.indexOf(':') + 1);
        ModalMapping value = event.getValue(INPUT_MESSAGE);
        String note = value == null ? "" : value.getAsString().trim();
        String project = GuildSettings.projectName(guild);

        Message message = event.getMessage();
        if (message == null) {
            event.reply("❌ Die Bewerbung wurde nicht gefunden.").setEphemeral(true).queue();
            return;
        }

        // Bewerbung markieren: Farbe, Entscheidung, Buttons weg
        MessageEmbed old = message.getEmbeds().isEmpty() ? null : message.getEmbeds().get(0);
        EmbedBuilder updated = old == null ? new EmbedBuilder() : new EmbedBuilder(old);
        updated.setColor(accept ? COLOR_ACCEPTED : COLOR_DECLINED)
                .setTitle(accept ? "✅ Bewerbung angenommen" : "❌ Bewerbung abgelehnt")
                .addField("Entschieden von", member.getAsMention()
                        + (note.isEmpty() ? "" : "\n**Nachricht:** " + note), false);
        event.editMessageEmbeds(updated.build()).setComponents().queue();

        // Rollen bei Annahme
        List<String> given = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        if (accept) {
            List<Role> roles = GuildSettings.getRoles(guild, Key.ACCEPTED_ROLES);
            for (Role role : roles) {
                if (!guild.getSelfMember().canInteract(role)) {
                    failed.add(role.getName());
                    continue;
                }
                guild.addRoleToMember(net.dv8tion.jda.api.entities.UserSnowflake.fromId(applicantId), role)
                        .reason("Bewerbung angenommen von " + member.getUser().getName())
                        .queue(null, error -> System.err.println("[Bewerbung] Rolle " + role.getName()
                                + " konnte nicht vergeben werden: " + error.getMessage()));
                given.add(role.getAsMention());
            }
        }

        // DM an den Bewerber (in der Sprache des Servers)
        String gid = guild.getId();
        String dm = accept
                ? Lang.t(gid, "✅ Deine Bewerbung auf **" + project + "** wurde **angenommen**!",
                "✅ Your application on **" + project + "** has been **accepted**!")
                : Lang.t(gid, "❌ Deine Bewerbung auf **" + project + "** wurde **abgelehnt**.",
                "❌ Your application on **" + project + "** has been **declined**.");
        if (!note.isEmpty()) dm += Lang.t(gid, "\n\n**Nachricht vom Team:**\n", "\n\n**Message from the team:**\n") + note;
        String dmText = dm;
        guild.getJDA().retrieveUserById(applicantId)
                .flatMap(User::openPrivateChannel)
                .flatMap(channel -> channel.sendMessage(dmText))
                .queue(
                        ok -> { },
                        error -> event.getHook().sendMessage("⚠️ Die DM an <@" + applicantId
                                + "> konnte nicht zugestellt werden (DMs geschlossen?).").setEphemeral(true).queue());

        if (!failed.isEmpty()) {
            event.getHook().sendMessage("⚠️ Diese Rollen stehen über der Bot-Rolle und wurden nicht vergeben: "
                    + String.join(", ", failed)).setEphemeral(true).queue();
            OwnerAlert.error("Bewerbung: Rollen nicht vergeben",
                    "Rollen über der Bot-Rolle: " + String.join(", ", failed), guild);
        }

        // Minecraft: Name aus einer Bewerbungsfrage ("Minecraft-Name" o. Ä.) oder vom verknüpften Account
        String mcName = null;
        if (accept) {
            String[] mc = minecraftAccount(guild, old, applicantId);
            if (mc != null) {
                mcName = mc[0];
                Connect.Rewards.fire(guild, Connect.Rewards.APPLICATION, mc[0], mc[1], null);
            }
        }

        BotLog.log(guild, accept ? "✅ Bewerbung angenommen" : "❌ Bewerbung abgelehnt",
                member.getAsMention() + " hat die Bewerbung von <@" + applicantId + "> "
                        + (accept ? "angenommen" : "abgelehnt") + "."
                        + (given.isEmpty() ? "" : "\n**Rollen:** " + String.join(", ", given))
                        + (note.isEmpty() ? "" : "\n**Nachricht:** " + note)
                        + (!accept ? "" : mcName != null ? "\n**Minecraft:** " + mcName + " (an den Server gemeldet)"
                        : "\n-# Kein Minecraft-Account bekannt – nicht verknüpft und keine Frage nach dem Minecraft-Namen."),
                accept ? BotLog.GREEN : BotLog.RED);
    }

    private static final String INPUT_MC_NAME = "minecraft_name";

    /** Minecraft-Name im Formular nötig? Nur mit gekoppeltem Server, ohne Verknüpfung und ohne eigene Frage danach. */
    private static boolean needsMinecraftName(Guild guild, String userId, List<Question> questions) {
        if (Connect.McServerStore.list(guild.getId()).isEmpty()) return false;
        if (Datenbanken.SQ_LITE_Database.getLinkByDiscord(guild.getId(), userId).isPresent()) return false;
        for (Question q : questions) {
            String label = q.label().toLowerCase(java.util.Locale.ROOT);
            if (label.contains("minecraft") || label.contains("ingame") || label.contains("spielername")) return false;
        }
        return true;
    }

    private static final java.util.regex.Pattern MC_NAME = java.util.regex.Pattern.compile("^\\.?[A-Za-z0-9_]{3,16}$");

    /**
     * Minecraft-Account des Bewerbers: zuerst die Antwort auf eine Frage mit "Minecraft", "Ingame", "MC" oder
     * "Spielername" im Titel, sonst der verknüpfte Account. @return {Name, UUID oder null} oder null
     */
    private static String[] minecraftAccount(Guild guild, MessageEmbed application, String applicantId) {
        if (application != null) {
            for (MessageEmbed.Field field : application.getFields()) {
                String label = field.getName() == null ? "" : field.getName().toLowerCase(java.util.Locale.ROOT);
                String value = field.getValue() == null ? "" : field.getValue().trim();
                boolean asksName = label.contains("minecraft") || label.contains("ingame") || label.contains("spielername")
                        || label.contains("mc-name") || label.contains("mc name") || label.contains("username");
                if (asksName && MC_NAME.matcher(value).matches()) return new String[]{value, null};
            }
        }
        return Datenbanken.SQ_LITE_Database.getLinkByDiscord(guild.getId(), applicantId)
                .map(l -> new String[]{l.mcName(), l.uuid()}).orElse(null);
    }

    // Team: Bot-Besitzer, eine der Team-Rollen aus /setup oder Berechtigung "Server verwalten"
    private static boolean isStaff(Member member) {
        return BotConfig.isOwner(member.getId())
                || member.hasPermission(Permission.MANAGE_SERVER)
                || GuildSettings.hasAnyRole(member, Key.TEAM_ROLES);
    }
}