package Commands;

import Config.BotConfig;
import Logs.BotLog;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * /clearall: Löscht alle Nachrichten im aktuellen Kanal (mit Bestätigung per Button).
 *
 * Nachrichten jünger als 14 Tage werden per Bulk-Delete gelöscht,
 * ältere einzeln (langsamer, wegen der Discord-Rate-Limits).
 * Die Meldungen des Bots sind nur für den Nutzer sichtbar und löschen sich nach 10 Sekunden selbst.
 * Jedes /clearall wird im Log-Kanal protokolliert.
 */
public class ClearAllCommand {

    private static final String CONFIRM = "clearall_confirm";
    private static final String CANCEL = "clearall_cancel";

    public static SlashCommandData data() {
        return Commands.slash("clearall", "Löscht alle Nachrichten in diesem Kanal")
                .setContexts(InteractionContextType.GUILD)
                .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.MESSAGE_MANAGE));
    }

    // Schritt 1: Sicherheitsabfrage (nur für den Nutzer sichtbar)
    public static void execute(SlashCommandInteractionEvent event) {
        event.reply("⚠️ **Wirklich ALLE Nachrichten in diesem Kanal löschen?**\nDas kann nicht rückgängig gemacht werden.")
                .setEphemeral(true)
                .addComponents(ActionRow.of(
                        Button.danger(CONFIRM, "Ja, alles löschen"),
                        Button.secondary(CANCEL, "Abbrechen")))
                .queue();
    }

    // Wird von MainBot aufgerufen, um zu prüfen, ob der Button zu diesem Befehl gehört
    public static boolean handlesButton(String id) {
        return id.equals(CONFIRM) || id.equals(CANCEL);
    }

    // Schritt 2: Button-Klick auswerten
    public static void onButton(ButtonInteractionEvent event) {
        if (event.getComponentId().equals(CANCEL)) {
            event.editMessage("❌ Abgebrochen.").setComponents()
                    .queue(m -> event.getHook().deleteOriginal().queueAfter(10, TimeUnit.SECONDS));
            return;
        }

        if (!BotConfig.isOwner(event.getUser().getId()) && !event.getMember().hasPermission(Permission.MESSAGE_MANAGE)) {
            event.reply("❌ Dafür fehlt dir die Berechtigung.").setEphemeral(true).queue();
            return;
        }

        event.editMessage("⏳ Lösche Nachrichten ...").setComponents().queue();
        clearAll(event.getChannel(), event.getHook(), event.getGuild(), event.getUser().getAsMention());
    }

    private static void clearAll(MessageChannel channel, InteractionHook hook, Guild guild, String who) {
        OffsetDateTime grenze = OffsetDateTime.now().minusDays(14).plusMinutes(5);
        List<Message> neu = new ArrayList<>();
        AtomicInteger alt = new AtomicInteger();

        channel.getIterableHistory().cache(false).forEachAsync(msg -> {
            if (msg.getTimeCreated().isAfter(grenze)) {
                neu.add(msg);               // Bulk-Delete möglich
            } else {
                msg.delete().queue();       // älter als 14 Tage: einzeln löschen
                alt.incrementAndGet();
            }
            return true;                    // weitermachen
        }).thenRun(() -> {
            int geloescht = neu.size() + alt.get();
            var futures = channel.purgeMessages(neu);

            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                    .whenComplete((ok, error) -> {
                        String text;
                        if (error != null) {
                            error.printStackTrace();
                            text = "⚠️ Nicht alle Nachrichten konnten gelöscht werden (siehe Konsole).";
                        } else {
                            text = "🗑️ " + geloescht + " Nachrichten gelöscht.";
                        }
                        hook.editOriginal(text)
                                .queue(m -> hook.deleteOriginal().queueAfter(10, TimeUnit.SECONDS));

                        BotLog.log(guild, "🗑️ Kanal geleert (/clearall)",
                                who + " hat alle Nachrichten in " + channel.getAsMention()
                                        + " gelöscht (" + geloescht + " Nachrichten).", BotLog.RED);
                    });
        });
    }
}