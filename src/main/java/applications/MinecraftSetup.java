package applications;

import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Datenbanken.LuckPermsDatabase;
import Datenbanken.SQ_LITE_Database;
import Linking.RoleSync;
import Logs.BotLog;
import Rcon_Zugriff.RconClient;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.concrete.Category;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.interactions.modals.ModalMapping;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Hilfsmethoden für Projekt- und Minecraft-Einstellungen eines Discord-Servers (gespeichert in GuildSettings).
 * Benutzt vom Einrichtungs-Assistenten (SetupWizard, /setup start) und von /setup anzeigen.
 *
 * Gespeichert gilt: leerer Wert = Einstellung löschen. Passwörter: leer = unverändert, "-" = löschen.
 */
public class MinecraftSetup {

    private MinecraftSetup() {}

    // ------------------------------------------------------------------ Projektname

    /**
     * Speichert den Projektnamen, benennt Datenbank-Datei und Projekt-Kategorie um und schreibt ins Log.
     * Gibt einen Zusatztext zurück (z. B. "Die Kategorie wurde umbenannt") oder "".
     */
    public static String applyProjectName(Guild guild, Member member, String name) {
        GuildSettings.set(guild.getId(), Key.PROJECT_NAME, name);

        // Datenbank-Datei nach dem Projektnamen benennen (z. B. data/Project-NEON_<ID>.db)
        SQ_LITE_Database.renameForProject(guild.getId(), name);

        // Von /setup start angelegte Projekt-Kategorie umbenennen
        String extra = "";
        Category category = GuildSettings.getCategory(guild, Key.PROJECT_CATEGORY);
        if (category != null) {
            category.getManager().setName(ServerSetup.projectCategoryName(guild)).queue(null,
                    error -> System.err.println("[Setup] Kategorie konnte nicht umbenannt werden: " + error.getMessage()));
            extra = " Kategorie umbenannt in **" + ServerSetup.projectCategoryName(guild) + "**.";
        }

        BotLog.log(guild, "⚙️ Einstellung geändert",
                member.getAsMention() + " hat den Projektnamen auf **" + name + "** gesetzt.", BotLog.GRAY);
        return extra;
    }

    // ------------------------------------------------------------------ Minecraft + RCON

    /**
     * Prüft die Werte aus dem Minecraft-Formular (ip, address, rconport, rconpw, bedrock).
     * Gibt eine Fehlermeldung zurück oder null, wenn alles passt.
     */
    public static String validateMinecraft(Map<String, String> v) {
        String ip = v.getOrDefault("ip", "");
        if (ip.isEmpty()) return "Bitte die Server-IP mit Port angeben, z. B. `15.204.212.228:25565`.";
        int colon = ip.lastIndexOf(':');
        if (colon > 0 && !ip.substring(colon + 1).matches("\\d{1,5}")) return "Der Port hinter dem `:` muss eine Zahl sein.";
        String rconPort = v.getOrDefault("rconport", "");
        if (!rconPort.isEmpty() && !rconPort.matches("\\d{1,5}")) return "Der RCON-Port muss eine Zahl sein, z. B. 25575.";
        String bedrock = v.getOrDefault("bedrock", "");
        if (!bedrock.isEmpty() && !bedrock.matches("\\d{1,5}")) return "Der Bedrock-Port muss eine Zahl sein, z. B. 19132.";
        return null;
    }

    /**
     * Speichert Minecraft-Server und RCON. RCON-Host und Status-Adresse werden aus der IP abgeleitet.
     * @return true, wenn sich die Status-Adresse geändert hat (dann muss die Überwachung neu starten)
     */
    public static boolean saveMinecraft(Guild guild, Member member, Map<String, String> v) {
        String gid = guild.getId();
        String ip = v.getOrDefault("ip", "");
        String host = ip;
        String port = "25565";
        int colon = ip.lastIndexOf(':');
        if (colon > 0) {
            host = ip.substring(0, colon);
            port = ip.substring(colon + 1);
        }
        String status = host + ":" + port;
        String address = v.getOrDefault("address", "");
        if (address.isEmpty()) address = port.equals("25565") ? host : status;

        String oldStatus = GuildSettings.get(gid, Key.MC_STATUS_ADDRESS);

        save(gid, Key.MC_STATUS_ADDRESS, status);
        save(gid, Key.MC_ADDRESS, address);
        save(gid, Key.RCON_HOST, host);
        save(gid, Key.RCON_PORT, v.getOrDefault("rconport", ""));
        savePassword(gid, Key.RCON_PASSWORD, v.getOrDefault("rconpw", ""));
        save(gid, Key.MC_BEDROCK_PORT, v.getOrDefault("bedrock", ""));

        BotLog.log(guild, "⚙️ Einstellung geändert",
                member.getAsMention() + " hat den Minecraft-Server verbunden (`" + status + "`).", BotLog.GRAY);
        return !status.equalsIgnoreCase(oldStatus == null ? "" : oldStatus);
    }

    /** Testet RCON und gibt eine Meldung für Discord zurück (dauert evtl. ein paar Sekunden). */
    public static String testRcon(String gid) {
        try {
            String answer = RconClient.execute(gid, "list");
            return "✅ RCON funktioniert.\n-# Antwort: " + shorten(answer.isBlank() ? "(leer)" : answer, 200);
        } catch (Exception e) {
            return "⚠️ RCON-Test fehlgeschlagen: " + e.getMessage()
                    + "\n-# Tipp: In der server.properties `enable-rcon=true`, `rcon.port` und `rcon.password` prüfen "
                    + "und den RCON-Port beim Hoster freigeben.";
        }
    }

    // ------------------------------------------------------------------ LuckPerms

    /**
     * Prüft die Werte aus dem LuckPerms-Formular (host, name, user, password, prefix).
     * Gibt eine Fehlermeldung zurück oder null, wenn alles passt.
     */
    public static String validateLuckPerms(Map<String, String> v) {
        String hostPort = v.getOrDefault("host", "");
        int colon = hostPort.lastIndexOf(':');
        if (colon > 0 && !hostPort.substring(colon + 1).matches("\\d{1,5}")) {
            return "Der Port hinter dem `:` muss eine Zahl sein, z. B. 3306.";
        }
        if (!v.getOrDefault("prefix", "").matches("[A-Za-z0-9_]*")) {
            return "Das Präfix darf nur Buchstaben, Zahlen und _ enthalten.";
        }
        return null;
    }

    /** Speichert die LuckPerms-Zugangsdaten (Werte vorher mit validateLuckPerms prüfen). */
    public static void saveLuckPerms(Guild guild, Member member, Map<String, String> v) {
        String gid = guild.getId();
        LuckPermsDatabase.Settings s = luckPermsSettings(gid, v);
        save(gid, Key.LP_DB_HOST, s.host());
        save(gid, Key.LP_DB_PORT, v.getOrDefault("host", "").contains(":") ? s.port() : "");
        save(gid, Key.LP_DB_NAME, v.getOrDefault("name", ""));
        save(gid, Key.LP_DB_USER, v.getOrDefault("user", ""));
        savePassword(gid, Key.LP_DB_PASSWORD, v.getOrDefault("password", ""));
        save(gid, Key.LP_TABLE_PREFIX, v.getOrDefault("prefix", ""));
        BotLog.log(guild, "⚙️ Einstellung geändert",
                member.getAsMention() + " hat die **LuckPerms-Datenbank** geändert.", BotLog.GRAY);
    }

    /**
     * Zugangsdaten aus Formular-Werten – noch ohne zu speichern (z. B. um im Assistenten schon die Gruppen zu lesen).
     * Leeres Passwort = das bereits gespeicherte benutzen.
     */
    public static LuckPermsDatabase.Settings luckPermsSettings(String gid, Map<String, String> v) {
        String hostPort = v.getOrDefault("host", "");
        String host = hostPort;
        String port = "3306";
        int colon = hostPort.lastIndexOf(':');
        if (colon > 0) {
            host = hostPort.substring(0, colon);
            port = hostPort.substring(colon + 1);
        }
        String password = v.getOrDefault("password", "");
        if (password.isEmpty()) password = GuildSettings.get(gid, Key.LP_DB_PASSWORD);
        if ("-".equals(password)) password = null;
        String prefix = v.getOrDefault("prefix", "");
        return new LuckPermsDatabase.Settings(host, port, v.getOrDefault("name", ""), v.getOrDefault("user", ""),
                password, prefix.isEmpty() ? "luckperms_" : prefix);
    }

    /** Testet die LuckPerms-Datenbank und gibt eine Meldung für Discord zurück (dauert evtl. ein paar Sekunden). */
    public static String testLuckPerms(String gid) {
        try {
            int players = LuckPermsDatabase.test(gid);
            return "✅ LuckPerms verbunden – " + players + " Spieler in der Datenbank.";
        } catch (Exception e) {
            return "⚠️ LuckPerms-Test fehlgeschlagen: " + e.getMessage() + "\n" + LUCKPERMS_HINT;
        }
    }

    /** Hinweis, falls LuckPerms in einer Datei (H2/SQLite) auf dem Minecraft-Server speichert. */
    public static final String LUCKPERMS_HINT = "-# Tipp: Speichert LuckPerms in H2/SQLite (Datei auf dem MC-Server), "
            + "kann der Bot sie nicht lesen. Dann auf MySQL/MariaDB umstellen: `/lp export daten` → "
            + "`storage-method: mysql` → Neustart → `/lp import daten`.";

    // ------------------------------------------------------------------ Zusammenfassungen für /setup anzeigen

    public static String projectSummary(Guild guild) {
        String name = GuildSettings.get(guild.getId(), Key.PROJECT_NAME);
        return name == null ? "— nicht gesetzt (es wird **" + guild.getName() + "** benutzt)" : "**" + name + "**";
    }

    public static String minecraftSummary(Guild guild) {
        String gid = guild.getId();
        return "Adresse: " + show(GuildSettings.get(gid, Key.MC_ADDRESS))
                + "\nBedrock-Port: " + show(GuildSettings.get(gid, Key.MC_BEDROCK_PORT))
                + "\nStatus-Adresse: " + show(GuildSettings.get(gid, Key.MC_STATUS_ADDRESS))
                + "\nWebsite: " + show(GuildSettings.get(gid, Key.WEBSITE_URL));
    }

    public static String rconSummary(Guild guild) {
        String gid = guild.getId();
        return "Host: " + show(GuildSettings.get(gid, Key.RCON_HOST))
                + "\nPort: " + show(GuildSettings.get(gid, Key.RCON_PORT))
                + "\nPasswort: " + secret(guild, Key.RCON_PASSWORD);
    }

    public static String luckPermsSummary(Guild guild) {
        String gid = guild.getId();
        return "Host: " + show(GuildSettings.get(gid, Key.LP_DB_HOST))
                + (GuildSettings.get(gid, Key.LP_DB_PORT) != null ? ":" + GuildSettings.get(gid, Key.LP_DB_PORT) : "")
                + "\nDatenbank: " + show(GuildSettings.get(gid, Key.LP_DB_NAME))
                + "\nBenutzer: " + show(GuildSettings.get(gid, Key.LP_DB_USER))
                + "\nPasswort: " + secret(guild, Key.LP_DB_PASSWORD)
                + "\nPräfix: " + show(GuildSettings.get(gid, Key.LP_TABLE_PREFIX));
    }

    public static String ranksSummary(Guild guild) {
        Map<String, String> ranks = RoleSync.rankMapping(guild.getId());
        List<String> lines = new ArrayList<>();
        for (Map.Entry<String, String> e : ranks.entrySet()) {
            Role role = guild.getRoleById(e.getValue());
            if (role == null) continue; // Rolle gibt es auf diesem Server nicht
            lines.add("`" + e.getKey() + "` → " + role.getAsMention());
        }
        if (lines.isEmpty()) return "— keine (einrichten mit `/setup start` → Ränge)";
        return shorten(String.join("\n", lines), 1000);
    }

    // ------------------------------------------------------------------ Formular-Hilfen

    /** Ein Formularfeld (immer optional, mit aktuellem Wert vorausgefüllt). */
    public static Label formField(String label, String id, int maxLength, String currentValue, String placeholder) {
        TextInput.Builder input = TextInput.create(id, TextInputStyle.SHORT)
                .setRequired(false)
                .setMaxLength(maxLength);
        if (placeholder != null) input.setPlaceholder(placeholder);
        if (currentValue != null && !currentValue.isBlank()) {
            input.setValue(currentValue.length() > maxLength ? currentValue.substring(0, maxLength) : currentValue);
        }
        return Label.of(label, input.build());
    }

    /** Wert eines Formularfelds (leer, wenn nicht ausgefüllt). */
    public static String formValue(ModalInteractionEvent event, String id) {
        ModalMapping mapping = event.getValue(id);
        return mapping == null ? "" : mapping.getAsString().trim();
    }

    /** Speichert einen Wert (leer = löschen). */
    public static void save(String gid, Key key, String value) {
        if (value == null || value.isBlank()) {
            GuildSettings.remove(gid, key);
        } else {
            GuildSettings.set(gid, key, value.trim());
        }
    }

    /** Speichert ein Passwort (leer = unverändert, "-" = löschen). */
    public static void savePassword(String gid, Key key, String value) {
        if (value == null || value.isEmpty()) return;
        if (value.equals("-")) {
            GuildSettings.remove(gid, key);
        } else {
            GuildSettings.set(gid, key, value);
        }
    }

    // ------------------------------------------------------------------ Anzeige-Hilfen

    private static String show(String value) {
        return value == null || value.isBlank() ? "—" : "`" + value + "`";
    }

    // Passwort nie anzeigen, nur ob es gesetzt und verschlüsselt ist
    private static String secret(Guild guild, Key key) {
        if (GuildSettings.getRaw(guild.getId(), key.key()) == null) return "— nicht gesetzt";
        if (GuildSettings.get(guild.getId(), key) == null) return "⚠️ gesetzt, aber nicht lesbar (falscher BOT_SECRET_KEY?)";
        return GuildSettings.isEncrypted(guild.getId(), key) ? "•••••• gesetzt 🔒 verschlüsselt" : "•••••• gesetzt ⚠️ unverschlüsselt";
    }

    public static String shorten(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }
}