package Commands;

import Config.BotConfig;
import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Logs.BotLog;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.CommandData;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.modals.Modal;
import net.dv8tion.jda.api.utils.FileUpload;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;

import java.io.IOException;
import java.util.EnumSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * /announce – postet eine Ankündigung als Embed im Ankündigungs-Kanal und pingt optional eine Rolle.
 * Ablauf: Slash-Command (Rolle, Farbe, Bild) -> Eingabefenster (Titel, Nachricht) -> Embed wird gesendet.
 *
 * Einstellungen pro Server (mit /setup):
 *  - Ankündigungs-Kanal: dort werden die Ankündigungen gepostet
 *  - Team-Rollen:        dürfen /announce benutzen (Admins dürfen immer)
 *  - Log-Kanal:          jede Ankündigung wird dort protokolliert
 *
 * Bilder:
 *  - "bild":     Bild direkt hochladen (empfohlen, funktioniert immer). Der Bot lädt es neu hoch
 *                und hängt es fest an die Ankündigung, damit es nicht abläuft.
 *  - "bild_url": direkter Bild-Link (muss direkt auf eine Bilddatei zeigen, z. B. ...png / ...jpg / ...gif)
 *
 * Die Optionen werden bis zum Abschicken des Eingabefensters pro Nutzer im Speicher gehalten.
 */
public class AnnounceCommand {

    private static final String MODAL_ID = "announce";
    private static final String DEFAULT_COLOR = "3498DB";

    // Discord erlaubt für Embed-Bilder URLs bis 2048 Zeichen
    private static final int MAX_IMAGE_URL_LENGTH = 2048;

    private static final String NO_CHANNEL = "❌ Es ist kein Ankündigungs-Kanal festgelegt. "
            + "Ein Admin kann ihn mit `/setup start` → 📢 Ankündigungen festlegen.";

    // Zwischengespeicherte Optionen bis das Eingabefenster abgeschickt wird (Schlüssel = Nutzer-ID)
    private record Pending(String roleId, String color, String imageUrl, Message.Attachment attachment) { }
    private static final Map<String, Pending> PENDING = new ConcurrentHashMap<>();

    public static CommandData data() {
        return Commands.slash("announce", "Eine Ankündigung im Announcement-Kanal posten")
                .addOptions(
                        new OptionData(OptionType.ROLE, "rolle", "Welche Rolle soll gepingt werden? (optional)", false),
                        new OptionData(OptionType.STRING, "farbe", "Farbe des Embeds (optional)", false)
                                .addChoice("Blau", "3498DB")
                                .addChoice("Grün", "2ECC71")
                                .addChoice("Rot", "E74C3C")
                                .addChoice("Gelb", "F1C40F")
                                .addChoice("Lila", "9B59B6")
                                .addChoice("Orange", "E67E22"),
                        new OptionData(OptionType.ATTACHMENT, "bild", "Bild hochladen (optional, empfohlen)", false),
                        new OptionData(OptionType.STRING, "bild_url", "Direkter Bild-Link, z. B. ...png/.jpg/.gif (optional)", false)
                );
    }

    // Schritt 1: Slash-Command -> Optionen merken und Eingabefenster öffnen
    public static void execute(SlashCommandInteractionEvent event) {
        if (event.getGuild() == null || !isAllowed(event.getMember())) {
            event.reply("❌ Du hast keine Berechtigung, Ankündigungen zu machen.").setEphemeral(true).queue();
            return;
        }

        if (getAnnounceChannel(event.getGuild()) == null) {
            event.reply(NO_CHANNEL).setEphemeral(true).queue();
            return;
        }

        OptionMapping roleOpt = event.getOption("rolle");
        String roleId = roleOpt != null ? roleOpt.getAsRole().getId() : null;

        OptionMapping colorOpt = event.getOption("farbe");
        String color = colorOpt != null ? colorOpt.getAsString() : DEFAULT_COLOR;

        // Hochgeladenes Bild
        OptionMapping attachmentOpt = event.getOption("bild");
        Message.Attachment attachment = attachmentOpt != null ? attachmentOpt.getAsAttachment() : null;
        if (attachment != null && !attachment.isImage()) {
            event.reply("❌ Die hochgeladene Datei ist kein Bild.").setEphemeral(true).queue();
            return;
        }

        // Bild-Link
        OptionMapping urlOpt = event.getOption("bild_url");
        String imageUrl = urlOpt != null ? urlOpt.getAsString().trim() : "";
        if (!imageUrl.isEmpty() && !imageUrl.startsWith("http")) {
            event.reply("❌ Die Bild-URL muss mit http(s) beginnen.").setEphemeral(true).queue();
            return;
        }
        if (imageUrl.length() > MAX_IMAGE_URL_LENGTH) {
            event.reply("❌ Die Bild-URL ist zu lang (max. " + MAX_IMAGE_URL_LENGTH + " Zeichen).").setEphemeral(true).queue();
            return;
        }

        // Optionen für diesen Nutzer merken (ein neuer /announce überschreibt einen alten, nicht abgeschickten)
        PENDING.put(event.getUser().getId(), new Pending(roleId, color, imageUrl, attachment));

        TextInput titleInput = TextInput.create("titel", TextInputStyle.SHORT)
                .setPlaceholder("z. B. Neues Update!")
                .setMaxLength(256)
                .setRequired(true)
                .build();

        TextInput textInput = TextInput.create("text", TextInputStyle.PARAGRAPH)
                .setPlaceholder("Was möchtest du ankündigen?")
                .setMaxLength(4000)
                .setRequired(true)
                .build();

        Modal modal = Modal.create(MODAL_ID, "Ankündigung erstellen")
                .addComponents(
                        Label.of("Titel", titleInput),
                        Label.of("Nachricht", textInput)
                )
                .build();

        event.replyModal(modal).queue();
    }

    // Prüft, ob ein Eingabefenster zu /announce gehört
    public static boolean handlesModal(String modalId) {
        return modalId.equals(MODAL_ID);
    }

    // Schritt 2: Eingabefenster abgeschickt -> Ankündigung senden
    public static void onModal(ModalInteractionEvent event) {
        Guild guild = event.getGuild();
        if (guild == null || !isAllowed(event.getMember())) {
            event.reply("❌ Du hast keine Berechtigung, Ankündigungen zu machen.").setEphemeral(true).queue();
            return;
        }

        Pending pending = PENDING.remove(event.getUser().getId());
        if (pending == null) {
            // z. B. wenn der Bot zwischendurch neu gestartet wurde
            event.reply("❌ Die Daten zu deiner Ankündigung sind verloren gegangen. Bitte /announce erneut ausführen.")
                    .setEphemeral(true).queue();
            return;
        }

        GuildMessageChannel channel = getAnnounceChannel(guild);
        if (channel == null) {
            event.reply(NO_CHANNEL).setEphemeral(true).queue();
            return;
        }

        Role role = pending.roleId() == null ? null : guild.getRoleById(pending.roleId());

        String title = event.getValue("titel").getAsString();
        String text = event.getValue("text").getAsString();
        String author = event.getUser().getAsMention();

        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("📢 " + title)
                .setDescription(text)
                .setColor(Integer.parseInt(pending.color(), 16));

        MessageCreateBuilder message = new MessageCreateBuilder();

        if (role == null) {
            // Keine Rolle gewählt -> niemand wird gepingt
            message.setAllowedMentions(EnumSet.noneOf(Message.MentionType.class));
        } else if (role.isPublicRole()) {
            // @everyone ausgewählt
            message.setContent("@everyone");
            message.setAllowedMentions(EnumSet.of(Message.MentionType.EVERYONE));
        } else {
            message.setContent(role.getAsMention());
            message.setAllowedMentions(EnumSet.of(Message.MentionType.ROLE));
            message.mentionRoles(role.getId());
        }

        event.deferReply(true).queue();
        InteractionHook hook = event.getHook();

        // Wird nach erfolgreichem Senden ausgeführt: Eintrag im Log-Kanal
        String pinged = role == null ? "niemand" : (role.isPublicRole() ? "@everyone" : role.getAsMention());
        Runnable log = () -> BotLog.log(guild, "📢 Ankündigung gepostet",
                author + " hat in " + channel.getAsMention() + " gepostet: **" + title + "**\n"
                        + "**Ping:** " + pinged, BotLog.BLUE);

        Message.Attachment attachment = pending.attachment();
        if (attachment != null) {
            // Hochgeladenes Bild komplett herunterladen und fest an die Nachricht hängen
            // Originaler Dateiname, aber nur mit erlaubten Zeichen (sonst findet Discord "attachment://..." nicht)
            String fileName = attachment.getFileName().replaceAll("[^A-Za-z0-9._-]", "_");
            if (!fileName.contains(".")) {
                fileName += ".png";
            }
            String finalFileName = fileName;

            attachment.getProxy().download().thenAccept(stream -> {
                byte[] bytes;
                try (stream) {
                    bytes = stream.readAllBytes();
                } catch (IOException e) {
                    hook.sendMessage("❌ Das Bild konnte nicht gelesen werden: " + e.getMessage()).queue();
                    return;
                }
                embed.setImage("attachment://" + finalFileName);
                message.setEmbeds(embed.build());
                message.addFiles(FileUpload.fromData(bytes, finalFileName));
                send(channel, message, hook, log);
            }).exceptionally(error -> {
                hook.sendMessage("❌ Das Bild konnte nicht geladen werden: " + error.getMessage()).queue();
                return null;
            });
            return;
        }

        if (!pending.imageUrl().isEmpty()) {
            embed.setImage(pending.imageUrl());
        }
        message.setEmbeds(embed.build());
        send(channel, message, hook, log);
    }

    private static void send(GuildMessageChannel channel, MessageCreateBuilder message, InteractionHook hook,
                             Runnable onSuccess) {
        channel.sendMessage(message.build()).queue(
                sent -> {
                    hook.sendMessage("✅ Ankündigung wurde in " + channel.getAsMention() + " gepostet.").queue();
                    onSuccess.run();
                },
                error -> hook.sendMessage("❌ Fehler beim Senden: " + error.getMessage()).queue()
        );
    }

    // Ankündigungs-Kanal aus /setup; null, wenn nicht gesetzt oder gelöscht
    private static GuildMessageChannel getAnnounceChannel(Guild guild) {
        return GuildSettings.getMessageChannel(guild, Key.ANNOUNCE_CHANNEL);
    }

    // Bot-Besitzer, Admins oder Mitglieder mit einer Team-Rolle aus /setup
    private static boolean isAllowed(Member member) {
        if (member == null) return false;
        if (BotConfig.isOwner(member.getId())) return true;
        if (member.hasPermission(Permission.ADMINISTRATOR)) return true;
        return GuildSettings.hasAnyRole(member, Key.TEAM_ROLES);
    }
}