package Logs;

import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.events.GenericEvent;
import net.dv8tion.jda.api.events.guild.GenericGuildEvent;
import net.dv8tion.jda.api.events.interaction.GenericInteractionCreateEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.GenericComponentInteractionCreateEvent;
import net.dv8tion.jda.api.events.message.GenericMessageEvent;
import net.dv8tion.jda.api.hooks.EventListener;
import net.dv8tion.jda.api.hooks.InterfacedEventManager;

/**
 * Verteilt die Discord-Events an die Listener (wie der normale Event-Manager von JDA) –
 * fängt aber jeden Fehler in einem Listener ab und schickt ihn per DM an den Bot-Besitzer (OwnerAlert),
 * mit Server, Befehl/Button und Nutzer, damit man sofort sieht, wo es geknallt hat.
 *
 * Eingebunden in MainBot mit JDABuilder.setEventManager(new AlertingEventManager()).
 */
public class AlertingEventManager extends InterfacedEventManager {

    @Override
    public void handle(GenericEvent event) {
        for (Object listener : getRegisteredListeners()) {
            try {
                ((EventListener) listener).onEvent(event);
            } catch (Throwable error) {
                String where = listener.getClass().getSimpleName() + " bei " + describe(event);
                System.err.println("[Fehler] in " + where + ":");
                error.printStackTrace();
                OwnerAlert.exception("Fehler in " + where, error, guildOf(event));
            }
        }
    }

    // Kurze Beschreibung, was gerade passiert ist (Befehl, Button ...)
    private static String describe(GenericEvent event) {
        if (event instanceof SlashCommandInteractionEvent slash) {
            return "`" + slash.getCommandString() + "` von " + slash.getUser().getName();
        }
        if (event instanceof GenericComponentInteractionCreateEvent component) {
            return "Button/Menü `" + component.getComponentId() + "` von " + component.getUser().getName();
        }
        if (event instanceof GenericInteractionCreateEvent interaction) {
            return event.getClass().getSimpleName() + " von " + interaction.getUser().getName();
        }
        return event.getClass().getSimpleName();
    }

    private static Guild guildOf(GenericEvent event) {
        if (event instanceof GenericInteractionCreateEvent interaction) return interaction.getGuild();
        if (event instanceof GenericGuildEvent guildEvent) return guildEvent.getGuild();
        if (event instanceof GenericMessageEvent message && message.isFromGuild()) return message.getGuild();
        return null;
    }
}