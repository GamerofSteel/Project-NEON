package applications;

import Commands.RolePanelCommand;
import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Datenbanken.PanelConfig;
import Logs.BotLog;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import net.dv8tion.jda.api.utils.messages.MessageEditData;

/**
 * Schickt die Panels (Tickets, Bewerbungen, Rollen) automatisch in die Kanäle aus /setup.
 * Der Inhalt (Texte, Farben, Rollen ...) kommt aus PanelConfig und wird mit /setup panel ... eingestellt.
 * Nach jeder Änderung ruft SetupCommand ensure(...) auf, damit das Panel sofort aktualisiert wird.
 *
 *  - Beim Start prüft der Bot jedes Panel: Ist die Nachricht noch da, wird sie auf den aktuellen Stand
 *    gebracht (z. B. nach Textänderungen im Code). Wurde sie gelöscht, schickt der Bot sie neu.
 *  - Wird im Assistenten (/setup start) ein Panel-Kanal geändert, löscht der Bot das alte Panel und schickt es in den neuen Kanal.
 *  - Wird der Panel-Kanal mit /setup entfernen zurückgesetzt, löscht der Bot das Panel.
 *
 * Die ID jeder Panel-Nachricht wird in den Server-Einstellungen gespeichert (GuildSettings, Typ INTERNAL).
 */
public class PanelManager {

    private PanelManager() {}

    public enum Panel {
        TICKET(PanelConfig.TICKET, "Ticket-Panel", Key.TICKET_PANEL_CHANNEL, Key.TICKET_PANEL_MESSAGE),
        APPLICATION(PanelConfig.APPLICATION, "Bewerbungs-Panel", Key.APPLICATION_PANEL_CHANNEL, Key.APPLICATION_PANEL_MESSAGE),
        ROLES(PanelConfig.ROLES, "Rollen-Panel", Key.ROLE_PANEL_CHANNEL, Key.ROLE_PANEL_MESSAGE);

        private final String id;
        private final String label;
        private final Key channelKey;
        private final Key messageKey;

        Panel(String id, String label, Key channelKey, Key messageKey) {
            this.id = id;
            this.label = label;
            this.channelKey = channelKey;
            this.messageKey = messageKey;
        }

        /** ID wie in PanelConfig ("ticket", "bewerbung", "rollen"). */
        public String id() { return id; }
        public String label() { return label; }

        /** Das Panel zu einer ID aus PanelConfig, null wenn unbekannt. */
        public static Panel byId(String id) {
            for (Panel panel : values()) {
                if (panel.id.equals(id)) return panel;
            }
            return null;
        }

        /** Das Panel zu einer Kanal-Einstellung, null wenn die Einstellung kein Panel-Kanal ist. */
        public static Panel byChannelKey(Key key) {
            for (Panel panel : values()) {
                if (panel.channelKey == key) return panel;
            }
            return null;
        }
    }

    // ------------------------------------------------------------------ Beim Start

    /** Prüft alle Panels auf allen Servern (einmal nach dem Start aufrufen). */
    public static void ensureAll(JDA jda) {
        for (Guild guild : jda.getGuilds()) {
            for (Panel panel : Panel.values()) {
                try {
                    ensure(guild, panel);
                } catch (Exception e) {
                    System.err.println("[Panels] " + panel.label() + " auf \"" + guild.getName()
                            + "\" fehlgeschlagen: " + e.getMessage());
                }
            }
        }
    }

    /** Sorgt dafür, dass das Panel im eingestellten Kanal steht und aktuell ist. */
    public static void ensure(Guild guild, Panel panel) {
        GuildMessageChannel channel = GuildSettings.getMessageChannel(guild, panel.channelKey);
        if (channel == null) return; // kein Kanal eingestellt

        MessageCreateData data = build(guild, panel);
        if (data == null) return;

        String messageId = GuildSettings.get(guild.getId(), panel.messageKey);
        if (messageId == null) {
            send(guild, channel, panel, data);
            return;
        }

        // Panel-Nachricht vorhanden? -> aktualisieren, sonst neu senden
        channel.retrieveMessageById(messageId).queue(
                message -> message.editMessage(MessageEditData.fromCreateData(data)).queue(
                        edited -> afterSend(panel, edited),
                        error -> System.err.println("[Panels] " + panel.label() + " konnte nicht aktualisiert werden: "
                                + error.getMessage())),
                error -> send(guild, channel, panel, data)
        );
    }

    // ------------------------------------------------------------------ Nach /setup

    /**
     * Wird nach dem Ändern eines Panel-Kanals aufgerufen: löscht das alte Panel (im alten Kanal) und schickt es in den neuen Kanal.
     * @param oldChannelId Kanal vor der Änderung (oder null)
     */
    public static void replace(Guild guild, Panel panel, String oldChannelId) {
        String oldMessageId = GuildSettings.get(guild.getId(), panel.messageKey);
        GuildSettings.remove(guild.getId(), panel.messageKey);

        deleteMessage(guild, oldChannelId, oldMessageId, () -> ensure(guild, panel));
    }

    /** Wird vor /setup entfernen aufgerufen: löscht das Panel aus dem Kanal. */
    public static void remove(Guild guild, Panel panel) {
        String channelId = GuildSettings.get(guild.getId(), panel.channelKey);
        String messageId = GuildSettings.get(guild.getId(), panel.messageKey);
        GuildSettings.remove(guild.getId(), panel.messageKey);

        deleteMessage(guild, channelId, messageId, () -> { });
    }

    // ------------------------------------------------------------------ Debug-Befehle

    /**
     * Für /ticketpanel, /applicationpanel und /rolepanel (nur Bot-Besitzer):
     * schickt das Panel zusätzlich in den aktuellen Kanal, ohne die gespeicherte Panel-Nachricht zu ändern.
     */
    public static void sendHere(SlashCommandInteractionEvent event, Panel panel) {
        Guild guild = event.getGuild();
        if (guild == null) {
            event.reply("❌ Nur auf einem Server möglich.").setEphemeral(true).queue();
            return;
        }

        MessageCreateData data = build(guild, panel);
        if (data == null) {
            event.reply("❌ Das " + panel.label() + " ist leer (siehe Konsole).").setEphemeral(true).queue();
            return;
        }

        event.getChannel().sendMessage(data).queue(
                message -> {
                    afterSend(panel, message);
                    event.reply("✅ " + panel.label() + " wurde hier gesendet (Debug).\n"
                                    + "Automatisch verwaltet wird nur das Panel im Kanal aus `/setup start`.")
                            .setEphemeral(true).queue();
                },
                error -> event.reply("❌ Konnte nicht senden: " + error.getMessage()).setEphemeral(true).queue()
        );
    }

    // ------------------------------------------------------------------ Hilfsmethoden

    // Baut den Inhalt des Panels (null, wenn es nichts zu senden gibt, z. B. keine gültigen Rollen)
    private static MessageCreateData build(Guild guild, Panel panel) {
        return switch (panel) {
            case TICKET -> TicketSystem.panelMessage(guild);
            case APPLICATION -> ApplicationSystem.panelMessage(guild);
            case ROLES -> RolePanelCommand.panelMessage(guild);
        };
    }

    private static void send(Guild guild, GuildMessageChannel channel, Panel panel, MessageCreateData data) {
        channel.sendMessage(data).queue(
                message -> {
                    GuildSettings.set(guild.getId(), panel.messageKey, message.getId());
                    afterSend(panel, message);
                    System.out.println("[Panels] " + panel.label() + " gesendet in #" + channel.getName()
                            + " (" + guild.getName() + ")");
                    BotLog.log(guild, "📌 Panel gesendet",
                            "**" + panel.label() + "** wurde in " + channel.getAsMention() + " gesendet.", BotLog.GRAY);
                },
                error -> System.err.println("[Panels] " + panel.label() + " konnte nicht in #" + channel.getName()
                        + " gesendet werden (Berechtigungen?): " + error.getMessage())
        );
    }

    // Nach dem Senden/Aktualisieren: beim Rollen-Panel die Reaktionen setzen und die Nachricht merken
    private static void afterSend(Panel panel, Message message) {
        if (panel == Panel.ROLES) {
            RolePanelCommand.registerPanel(message.getGuild().getId(), message.getId());
            RolePanelCommand.addReactions(message);
        }
    }

    // Löscht eine Nachricht (falls vorhanden) und führt danach "then" aus – auch wenn das Löschen fehlschlägt
    private static void deleteMessage(Guild guild, String channelId, String messageId, Runnable then) {
        if (channelId == null || messageId == null) {
            then.run();
            return;
        }

        GuildMessageChannel channel;
        try {
            channel = guild.getChannelById(GuildMessageChannel.class, channelId);
        } catch (NumberFormatException e) {
            channel = null;
        }
        if (channel == null) {
            then.run();
            return;
        }

        channel.deleteMessageById(messageId).queue(ok -> then.run(), error -> then.run());
    }
}