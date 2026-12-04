package Config;

import net.dv8tion.jda.api.entities.Guild;

import java.util.function.Consumer;

/**
 * Verbindungen zu Klassen, die nicht in einem Paket liegen (z. B. StatusManager im obersten Ordner).
 * Klassen in Paketen können solche Klassen nicht direkt aufrufen, daher setzt MainBot hier beim Start die Aktionen.
 */
public final class Hooks {

    private Hooks() {}

    /** Wird aufgerufen, wenn sich die Status-Adresse eines Servers ändert (/setup minecraft). */
    public static volatile Consumer<Guild> statusAddressChanged = guild -> { };
}