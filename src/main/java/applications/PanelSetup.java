package applications;

import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Datenbanken.PanelConfig;
import Datenbanken.PanelConfig.Question;
import Datenbanken.PanelConfig.RoleEntry;
import Datenbanken.PanelConfig.TicketTopic;
import Logs.BotLog;
import Commands.RolePanelCommand;
import Commands.SetupCommand;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData;
import net.dv8tion.jda.api.interactions.commands.build.SubcommandGroupData;
import net.dv8tion.jda.api.interactions.modals.ModalMapping;
import net.dv8tion.jda.api.modals.Modal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * /setup panel ... – Panels genauer einstellen (gespeichert in der Datenbank, siehe PanelConfig).
 * Nach jeder Änderung wird das Panel im Kanal sofort aktualisiert.
 *
 *  /setup panel anzeigen panel           zeigt Texte, Farbe und Listen eines Panels
 *  /setup panel text panel               Formular: Titel, Beschreibung, Button-Text usw.
 *  /setup panel farbe panel farbe        Farbe als Hex, z. B. #E74C3C
 *  /setup panel zuruecksetzen panel      Texte und Farbe auf Standard zurücksetzen
 *  /setup panel kategorie-add / -remove  Ticket: Auswahl "Worum geht es?"
 *  /setup panel frage-add / -remove      Bewerbung: Fragen (höchstens 5)
 *  /setup panel rolle-add / -remove      Rollen-Panel: Emoji + Rolle + Beschreibung
 */
public class PanelSetup {

    private PanelSetup() {}

    public static final String MODAL_PREFIX = "setup_paneltext:";

    // Felder im Text-Formular je Panel
    private record Field(String key, String label, TextInputStyle style, int maxLength, boolean required) { }

    private static final Map<String, List<Field>> TEXT_FIELDS = Map.of(
            PanelConfig.TICKET, List.of(
                    new Field("title", "Titel", TextInputStyle.SHORT, 256, true),
                    new Field("description", "Beschreibung", TextInputStyle.PARAGRAPH, 4000, true),
                    new Field("button", "Button-Text", TextInputStyle.SHORT, 80, true)),
            PanelConfig.APPLICATION, List.of(
                    new Field("title", "Titel", TextInputStyle.SHORT, 256, true),
                    new Field("intro", "Einleitung", TextInputStyle.PARAGRAPH, 4000, true),
                    new Field("roles", "Verfügbare Rollen (leer = ausblenden)", TextInputStyle.PARAGRAPH, 1024, false),
                    new Field("guidelines", "Guidelines (leer = ausblenden)", TextInputStyle.PARAGRAPH, 1024, false),
                    new Field("button", "Button-Text", TextInputStyle.SHORT, 80, true)),
            PanelConfig.ROLES, List.of(
                    new Field("title", "Titel", TextInputStyle.SHORT, 256, true),
                    new Field("description", "Beschreibung (über der Rollenliste)", TextInputStyle.PARAGRAPH, 2000, true))
    );

    // ------------------------------------------------------------------ Befehlsdefinition

    public static SubcommandGroupData group() {
        return new SubcommandGroupData("panel", "Panels genauer einstellen")
                .addSubcommands(
                        new SubcommandData("anzeigen", "Zeigt Texte, Farbe und Listen eines Panels")
                                .addOptions(panelOption()),
                        new SubcommandData("text", "Titel, Beschreibung und Button-Text eines Panels ändern")
                                .addOptions(panelOption()),
                        new SubcommandData("farbe", "Farbe eines Panels ändern")
                                .addOptions(panelOption(),
                                        new OptionData(OptionType.STRING, "farbe", "Hex-Farbe, z. B. #E74C3C", true)
                                                .setMaxLength(7)),
                        new SubcommandData("zuruecksetzen", "Texte und Farbe eines Panels auf Standard zurücksetzen")
                                .addOptions(panelOption()),
                        new SubcommandData("kategorie-add", "Ticket: Auswahl „Worum geht es?“ hinzufügen")
                                .addOptions(
                                        new OptionData(OptionType.STRING, "emoji", "Emoji, z. B. ❓", true).setMaxLength(64),
                                        new OptionData(OptionType.STRING, "name", "Name, z. B. Allgemeine Frage", true).setMaxLength(100),
                                        new OptionData(OptionType.STRING, "beschreibung", "Kurze Beschreibung (optional)", false).setMaxLength(100)),
                        new SubcommandData("kategorie-remove", "Ticket: Auswahl entfernen (Nummer aus /setup panel anzeigen)")
                                .addOptions(numberOption()),
                        new SubcommandData("frage-add", "Bewerbung: Frage hinzufügen (höchstens 5)")
                                .addOptions(
                                        new OptionData(OptionType.STRING, "frage", "Die Frage (max. 45 Zeichen)", true).setMaxLength(45),
                                        new OptionData(OptionType.BOOLEAN, "lang", "Großes Textfeld für lange Antworten?", false),
                                        new OptionData(OptionType.STRING, "platzhalter", "Grauer Beispieltext im Feld (optional)", false).setMaxLength(100),
                                        new OptionData(OptionType.INTEGER, "mindestlaenge", "Mindestanzahl Zeichen (optional)", false)
                                                .setRequiredRange(0, 1000)),
                        new SubcommandData("frage-remove", "Bewerbung: Frage entfernen (Nummer aus /setup panel anzeigen)")
                                .addOptions(numberOption()),
                        new SubcommandData("rolle-add", "Rollen-Panel: Rolle hinzufügen")
                                .addOptions(
                                        new OptionData(OptionType.STRING, "emoji", "Emoji für die Reaktion, z. B. ⛏️", true).setMaxLength(64),
                                        new OptionData(OptionType.ROLE, "rolle", "Die Rolle", true),
                                        new OptionData(OptionType.STRING, "beschreibung", "Kurze Beschreibung (optional)", false).setMaxLength(100)),
                        new SubcommandData("rolle-remove", "Rollen-Panel: Rolle entfernen")
                                .addOptions(new OptionData(OptionType.ROLE, "rolle", "Die Rolle", true))
                );
    }

    private static OptionData panelOption() {
        return new OptionData(OptionType.STRING, "panel", "Welches Panel?", true)
                .addChoice("Ticket", PanelConfig.TICKET)
                .addChoice("Bewerbung", PanelConfig.APPLICATION)
                .addChoice("Rollen", PanelConfig.ROLES);
    }

    private static OptionData numberOption() {
        return new OptionData(OptionType.INTEGER, "nummer", "Nummer aus /setup panel anzeigen", true)
                .setRequiredRange(1, 25);
    }

    // ------------------------------------------------------------------ Ausführen

    public static void execute(SlashCommandInteractionEvent event, Guild guild, Member member) {
        String sub = event.getSubcommandName();
        if (sub == null) return;

        switch (sub) {
            case "anzeigen" -> show(event, guild, option(event, "panel"));
            case "text" -> openTextForm(event, guild, option(event, "panel"));
            case "farbe" -> setColor(event, guild, member, option(event, "panel"), option(event, "farbe"));
            case "zuruecksetzen" -> resetTexts(event, guild, member, option(event, "panel"));
            case "kategorie-add" -> addTopic(event, guild, member);
            case "kategorie-remove" -> removeTopic(event, guild, member);
            case "frage-add" -> addQuestion(event, guild, member);
            case "frage-remove" -> removeQuestion(event, guild, member);
            case "rolle-add" -> addRole(event, guild, member);
            case "rolle-remove" -> removeRole(event, guild, member);
            default -> reply(event, "❌ Unbekannter Unterbefehl.");
        }
    }

    // ------------------------------------------------------------------ anzeigen

    private static void show(SlashCommandInteractionEvent event, Guild guild, String panelId) {
        PanelManager.Panel panel = PanelManager.Panel.byId(panelId);
        if (panel == null) {
            reply(event, "❌ Unbekanntes Panel.");
            return;
        }
        String gid = guild.getId();

        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("🧩 " + panel.label())
                .setColor(PanelConfig.color(gid, panelId))
                .setFooter("Ändern mit /setup panel text, farbe, kategorie-add, frage-add, rolle-add ...");

        // Kanal
        Key channelKey = switch (panel) {
            case TICKET -> Key.TICKET_PANEL_CHANNEL;
            case APPLICATION -> Key.APPLICATION_PANEL_CHANNEL;
            case ROLES -> Key.ROLE_PANEL_CHANNEL;
        };
        GuildMessageChannel channel = GuildSettings.getMessageChannel(guild, channelKey);
        embed.addField("Kanal", channel == null ? "— nicht gesetzt (`/setup start`)"
                : channel.getAsMention(), false);
        embed.addField("Farbe", String.format("#%06X", PanelConfig.color(gid, panelId)), true);

        // Texte
        for (Field field : TEXT_FIELDS.get(panelId)) {
            String value = PanelConfig.text(gid, panelId, field.key());
            embed.addField(field.label(), shorten(value.isBlank() ? "—" : value, 1000), false);
        }

        // Listen
        switch (panel) {
            case TICKET -> embed.addField("Kategorien „Worum geht es?“", listTopics(gid), false);
            case APPLICATION -> embed.addField("Fragen", listQuestions(gid), false);
            case ROLES -> embed.addField("Rollen", listRoles(guild), false);
        }

        event.replyEmbeds(embed.build()).setEphemeral(true).queue();
    }

    // ------------------------------------------------------------------ text (Formular)

    private static void openTextForm(SlashCommandInteractionEvent event, Guild guild, String panelId) {
        List<Field> fields = TEXT_FIELDS.get(panelId);
        PanelManager.Panel panel = PanelManager.Panel.byId(panelId);
        if (fields == null || panel == null) {
            reply(event, "❌ Unbekanntes Panel.");
            return;
        }

        List<Label> labels = new ArrayList<>();
        for (Field field : fields) {
            TextInput.Builder input = TextInput.create(field.key(), field.style())
                    .setMaxLength(field.maxLength())
                    .setRequired(field.required());

            String current = PanelConfig.text(guild.getId(), panelId, field.key());
            if (!current.isBlank()) {
                input.setValue(shorten(current, field.maxLength()));
            }
            labels.add(Label.of(field.label(), input.build()));
        }

        Modal modal = Modal.create(MODAL_PREFIX + panelId, panel.label() + " bearbeiten")
                .addComponents(labels.toArray(new Label[0]))
                .build();

        event.replyModal(modal).queue();
    }

    /** Formular aus /setup panel text wurde abgeschickt. */
    public static void onModal(ModalInteractionEvent event) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null) return;

        if (!SetupCommand.canUse(member)) {
            event.reply("❌ Du darfst den Bot nicht einrichten.").setEphemeral(true).queue();
            return;
        }

        String panelId = event.getModalId().substring(MODAL_PREFIX.length());
        List<Field> fields = TEXT_FIELDS.get(panelId);
        PanelManager.Panel panel = PanelManager.Panel.byId(panelId);
        if (fields == null || panel == null) {
            event.reply("❌ Unbekanntes Panel.").setEphemeral(true).queue();
            return;
        }

        for (Field field : fields) {
            ModalMapping value = event.getValue(field.key());
            PanelConfig.setText(guild.getId(), panelId, field.key(), value == null ? "" : value.getAsString().trim());
        }

        PanelManager.ensure(guild, panel);
        event.reply("✅ Texte vom **" + panel.label() + "** gespeichert. Das Panel wird aktualisiert.")
                .setEphemeral(true).queue();
        BotLog.log(guild, "🧩 Panel geändert",
                member.getAsMention() + " hat die Texte vom **" + panel.label() + "** geändert.", BotLog.GRAY);
    }

    // ------------------------------------------------------------------ farbe / zuruecksetzen

    private static void setColor(SlashCommandInteractionEvent event, Guild guild, Member member,
                                 String panelId, String input) {
        PanelManager.Panel panel = PanelManager.Panel.byId(panelId);
        String hex = input == null ? "" : input.trim().replace("#", "");
        if (panel == null || !hex.matches("[0-9A-Fa-f]{6}")) {
            reply(event, "❌ Bitte eine Hex-Farbe angeben, z. B. `#E74C3C` (Rot) oder `#2ECC71` (Grün).");
            return;
        }

        PanelConfig.setColor(guild.getId(), panelId, hex.toUpperCase());
        PanelManager.ensure(guild, panel);

        reply(event, "✅ Farbe vom **" + panel.label() + "** ist jetzt `#" + hex.toUpperCase() + "`.");
        BotLog.log(guild, "🧩 Panel geändert",
                member.getAsMention() + " hat die Farbe vom **" + panel.label() + "** auf `#" + hex.toUpperCase()
                        + "` gesetzt.", BotLog.GRAY);
    }

    private static void resetTexts(SlashCommandInteractionEvent event, Guild guild, Member member, String panelId) {
        PanelManager.Panel panel = PanelManager.Panel.byId(panelId);
        if (panel == null) {
            reply(event, "❌ Unbekanntes Panel.");
            return;
        }

        PanelConfig.resetTexts(guild.getId(), panelId);
        PanelManager.ensure(guild, panel);

        reply(event, "✅ Texte und Farbe vom **" + panel.label() + "** sind wieder auf Standard.");
        BotLog.log(guild, "🧩 Panel geändert",
                member.getAsMention() + " hat das **" + panel.label() + "** auf Standard zurückgesetzt.", BotLog.GRAY);
    }

    // ------------------------------------------------------------------ Ticket-Kategorien

    private static void addTopic(SlashCommandInteractionEvent event, Guild guild, Member member) {
        String gid = guild.getId();
        List<TicketTopic> topics = new ArrayList<>(PanelConfig.topics(gid));
        if (topics.size() >= PanelConfig.MAX_TOPICS) {
            reply(event, "❌ Discord erlaubt höchstens " + PanelConfig.MAX_TOPICS + " Kategorien.");
            return;
        }

        String emoji = option(event, "emoji").trim();
        String name = option(event, "name").trim();
        String description = optionOrEmpty(event, "beschreibung");
        if (emoji.contains(" ")) {
            reply(event, "❌ Bitte genau **ein** Emoji angeben.");
            return;
        }

        // eindeutiger interner Wert für das Auswahlmenü
        String value = "t" + Long.toString(System.currentTimeMillis(), 36);
        topics.add(new TicketTopic(value, emoji, name, description));
        PanelConfig.setTopics(gid, topics);

        reply(event, "✅ Kategorie **" + emoji + " " + name + "** hinzugefügt.\n\n" + listTopics(gid));
        BotLog.log(guild, "🧩 Panel geändert",
                member.getAsMention() + " hat die Ticket-Kategorie **" + emoji + " " + name + "** hinzugefügt.", BotLog.GRAY);
    }

    private static void removeTopic(SlashCommandInteractionEvent event, Guild guild, Member member) {
        String gid = guild.getId();
        List<TicketTopic> topics = new ArrayList<>(PanelConfig.topics(gid));
        int index = event.getOption("nummer").getAsInt() - 1;
        if (index < 0 || index >= topics.size()) {
            reply(event, "❌ Es gibt keine Kategorie mit dieser Nummer.\n\n" + listTopics(gid));
            return;
        }

        TicketTopic removed = topics.remove(index);
        PanelConfig.setTopics(gid, topics);

        reply(event, "✅ Kategorie **" + removed.emoji() + " " + removed.label() + "** entfernt.\n\n" + listTopics(gid));
        BotLog.log(guild, "🧩 Panel geändert",
                member.getAsMention() + " hat die Ticket-Kategorie **" + removed.label() + "** entfernt.", BotLog.GRAY);
    }

    // ------------------------------------------------------------------ Bewerbungsfragen

    private static void addQuestion(SlashCommandInteractionEvent event, Guild guild, Member member) {
        String gid = guild.getId();
        List<Question> questions = new ArrayList<>(PanelConfig.questions(gid));
        if (questions.size() >= PanelConfig.MAX_QUESTIONS) {
            reply(event, "❌ Höchstens " + PanelConfig.MAX_QUESTIONS
                    + " Fragen (3 Seiten à 5 – Discord erlaubt 5 Felder pro Formular). Entferne zuerst eine Frage mit `/setup panel frage-remove`.");
            return;
        }

        String label = option(event, "frage").trim();
        OptionMapping longOpt = event.getOption("lang");
        boolean longAnswer = longOpt != null && longOpt.getAsBoolean();
        String placeholder = optionOrEmpty(event, "platzhalter");
        OptionMapping minOpt = event.getOption("mindestlaenge");
        int minLength = minOpt == null ? 0 : minOpt.getAsInt();

        int maxLength = longAnswer ? 1000 : 200;
        if (minLength > maxLength) {
            reply(event, "❌ Die Mindestlänge darf höchstens " + maxLength + " sein"
                    + (longAnswer ? "." : " (bei kurzen Antworten). Setze `lang` auf True für mehr."));
            return;
        }

        questions.add(new Question(label, placeholder, longAnswer, minLength));
        PanelConfig.setQuestions(gid, questions);

        reply(event, "✅ Frage hinzugefügt.\n\n" + listQuestions(gid));
        BotLog.log(guild, "🧩 Panel geändert",
                member.getAsMention() + " hat die Bewerbungsfrage **" + label + "** hinzugefügt.", BotLog.GRAY);
    }

    private static void removeQuestion(SlashCommandInteractionEvent event, Guild guild, Member member) {
        String gid = guild.getId();
        List<Question> questions = new ArrayList<>(PanelConfig.questions(gid));
        int index = event.getOption("nummer").getAsInt() - 1;
        if (index < 0 || index >= questions.size()) {
            reply(event, "❌ Es gibt keine Frage mit dieser Nummer.\n\n" + listQuestions(gid));
            return;
        }

        Question removed = questions.remove(index);
        PanelConfig.setQuestions(gid, questions);

        reply(event, "✅ Frage **" + removed.label() + "** entfernt.\n\n" + listQuestions(gid));
        BotLog.log(guild, "🧩 Panel geändert",
                member.getAsMention() + " hat die Bewerbungsfrage **" + removed.label() + "** entfernt.", BotLog.GRAY);
    }

    // ------------------------------------------------------------------ Rollen im Rollen-Panel

    private static void addRole(SlashCommandInteractionEvent event, Guild guild, Member member) {
        String gid = guild.getId();
        // Einträge, deren Rolle es nicht mehr gibt, gleich mit aufräumen
        List<RoleEntry> entries = new ArrayList<>();
        for (RoleEntry e : PanelConfig.roleEntries(gid)) {
            if (findRole(guild, e.roleId()) != null) entries.add(e);
        }

        String emoji = option(event, "emoji").trim();
        Role role = event.getOption("rolle").getAsRole();
        String description = optionOrEmpty(event, "beschreibung");

        if (emoji.contains(" ")) {
            reply(event, "❌ Bitte genau **ein** Emoji angeben.");
            return;
        }
        if (role.isPublicRole() || role.isManaged()) {
            reply(event, "❌ Diese Rolle kann nicht vergeben werden.");
            return;
        }
        if (entries.size() >= PanelConfig.MAX_ROLES) {
            reply(event, "❌ Discord erlaubt höchstens " + PanelConfig.MAX_ROLES + " Reaktionen pro Nachricht.");
            return;
        }
        for (RoleEntry e : entries) {
            if (e.roleId().equals(role.getId())) {
                reply(event, "ℹ️ " + role.getAsMention() + " ist schon im Rollen-Panel. "
                        + "Zum Ändern erst mit `/setup panel rolle-remove` entfernen.");
                return;
            }
            if (RolePanelCommand.normalize(e.emoji()).equals(RolePanelCommand.normalize(emoji))) {
                reply(event, "❌ Das Emoji " + emoji + " wird schon für eine andere Rolle benutzt.");
                return;
            }
        }

        entries.add(new RoleEntry(emoji, role.getId(), description));
        PanelConfig.setRoleEntries(gid, entries);
        PanelManager.ensure(guild, PanelManager.Panel.ROLES);

        String hint = "";
        if (!guild.getSelfMember().canInteract(role)) {
            hint += "\n⚠️ Meine Rolle steht unter " + role.getAsMention() + ", so kann ich sie nicht vergeben. "
                    + "Zieh meine Rolle in den Server-Einstellungen nach oben.";
        }
        if (GuildSettings.getMessageChannel(guild, Key.ROLE_PANEL_CHANNEL) == null) {
            hint += "\nℹ️ Es ist noch kein Rollen-Panel-Kanal festgelegt (`/setup start` → 🎭 Rollen-Panel).";
        }

        reply(event, "✅ " + emoji + " " + role.getAsMention() + " zum Rollen-Panel hinzugefügt." + hint
                + "\n\n" + listRoles(guild));
        BotLog.log(guild, "🧩 Panel geändert",
                member.getAsMention() + " hat " + emoji + " " + role.getAsMention() + " zum Rollen-Panel hinzugefügt.",
                BotLog.GRAY);
    }

    private static void removeRole(SlashCommandInteractionEvent event, Guild guild, Member member) {
        String gid = guild.getId();
        Role role = event.getOption("rolle").getAsRole();

        List<RoleEntry> entries = new ArrayList<>(PanelConfig.roleEntries(gid));
        RoleEntry removed = null;
        for (RoleEntry e : entries) {
            if (e.roleId().equals(role.getId())) {
                removed = e;
                break;
            }
        }
        if (removed == null) {
            reply(event, "ℹ️ " + role.getAsMention() + " ist nicht im Rollen-Panel.\n\n" + listRoles(guild));
            return;
        }

        entries.remove(removed);
        PanelConfig.setRoleEntries(gid, entries);

        // Reaktion des Bots unter dem Panel entfernen
        GuildMessageChannel channel = GuildSettings.getMessageChannel(guild, Key.ROLE_PANEL_CHANNEL);
        String messageId = GuildSettings.get(gid, Key.ROLE_PANEL_MESSAGE);
        if (channel != null && messageId != null) {
            channel.removeReactionById(messageId, Emoji.fromFormatted(removed.emoji())).queue(null, error -> { });
        }
        PanelManager.ensure(guild, PanelManager.Panel.ROLES);

        reply(event, "✅ " + role.getAsMention() + " aus dem Rollen-Panel entfernt.\n\n" + listRoles(guild));
        BotLog.log(guild, "🧩 Panel geändert",
                member.getAsMention() + " hat " + role.getAsMention() + " aus dem Rollen-Panel entfernt.", BotLog.GRAY);
    }

    // ------------------------------------------------------------------ Listen als Text

    private static String listTopics(String gid) {
        List<TicketTopic> topics = PanelConfig.topics(gid);
        if (topics.isEmpty()) return "*Keine Kategorien – das Formular fragt dann nur nach der Beschreibung.*";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < topics.size(); i++) {
            TicketTopic t = topics.get(i);
            sb.append("`").append(i + 1).append(".` ").append(t.emoji()).append(" **").append(t.label()).append("**");
            if (!t.description().isBlank()) sb.append(" – ").append(t.description());
            sb.append("\n");
        }
        return shorten(sb.toString(), 1000);
    }

    private static String listQuestions(String gid) {
        List<Question> questions = PanelConfig.questions(gid);
        if (questions.isEmpty()) return "*Keine Fragen – Bewerbungen sind dann nicht möglich.*";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < questions.size(); i++) {
            Question q = questions.get(i);
            sb.append("`").append(i + 1).append(".` **").append(q.label()).append("**")
                    .append(q.longAnswer() ? " (lang" : " (kurz")
                    .append(q.minLength() > 0 ? ", min. " + q.minLength() + " Zeichen)" : ")")
                    .append("\n");
        }
        return shorten(sb.toString(), 1000);
    }

    private static String listRoles(Guild guild) {
        List<RoleEntry> entries = PanelConfig.roleEntries(guild.getId());
        StringBuilder sb = new StringBuilder();
        for (RoleEntry e : entries) {
            Role role = findRole(guild, e.roleId());
            if (role == null) continue;
            sb.append(e.emoji()).append(" ").append(role.getAsMention());
            if (!e.description().isBlank()) sb.append(" – ").append(e.description());
            sb.append("\n");
        }
        return sb.isEmpty() ? "*Keine Rollen – hinzufügen mit `/setup panel rolle-add`.*" : shorten(sb.toString(), 1000);
    }

    // ------------------------------------------------------------------ Hilfsmethoden

    private static String option(SlashCommandInteractionEvent event, String name) {
        OptionMapping option = event.getOption(name);
        return option == null ? "" : option.getAsString();
    }

    private static String optionOrEmpty(SlashCommandInteractionEvent event, String name) {
        return option(event, name).trim();
    }

    private static Role findRole(Guild guild, String roleId) {
        try {
            return guild.getRoleById(roleId);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String shorten(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }

    private static void reply(SlashCommandInteractionEvent event, String text) {
        event.reply(shorten(text, 2000)).setEphemeral(true).queue();
    }
}