package Commands;

import Logs.BotLog;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * /clear <anzahl>: Löscht die letzten X Nachrichten im aktuellen Kanal.
 *
 * Hinweis: Discord erlaubt das Massenlöschen nur für Nachrichten,
 * die jünger als 14 Tage sind.
 * Die Bestätigung ist nur für den Nutzer sichtbar und löscht sich nach 10 Sekunden selbst.
 * Jedes /clear wird im Log-Kanal protokolliert.
 */
public class ClearCommand {

    public static SlashCommandData data() {
        return Commands.slash("clear", "Löscht die letzten X Nachrichten in diesem Kanal")
                .addOptions(new OptionData(OptionType.INTEGER, "anzahl", "Anzahl der Nachrichten (1-100)", true)
                        .setRequiredRange(1, 100))
                .setContexts(InteractionContextType.GUILD)
                .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.MESSAGE_MANAGE));
    }

    public static void execute(SlashCommandInteractionEvent event) {
        int anzahl = event.getOption("anzahl").getAsInt();

        // Antwort nur für den Nutzer sichtbar, damit kein neuer Müll im Kanal entsteht
        event.deferReply(true).queue();

        event.getChannel().getIterableHistory().takeAsync(anzahl).thenAccept(messages -> {
            int geloescht = messages.size();
            var futures = event.getChannel().purgeMessages(messages);

            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                    .whenComplete((ok, error) -> {
                        String text;
                        if (error != null) {
                            error.printStackTrace();
                            text = "⚠️ Nicht alle Nachrichten konnten gelöscht werden (siehe Konsole).";
                        } else {
                            text = "🗑️ " + geloescht + " Nachrichten gelöscht.";
                        }
                        event.getHook().editOriginal(text)
                                .queue(m -> event.getHook().deleteOriginal().queueAfter(10, TimeUnit.SECONDS));

                        BotLog.log(event.getGuild(), "🗑️ Nachrichten gelöscht (/clear)",
                                event.getUser().getAsMention() + " hat " + geloescht + " Nachrichten in "
                                        + event.getChannel().getAsMention() + " gelöscht.", BotLog.RED);
                    });
        });
    }
}