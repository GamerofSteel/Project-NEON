package applications;

import Commands.SetupCommand;
import Config.Hooks;
import Connect.ConnectHub;
import Connect.McServerStore;
import Connect.Pairing;
import Datenbanken.GuildSettings;
import Datenbanken.GuildSettings.Key;
import Datenbanken.LuckPermsDatabase;
import Datenbanken.PanelConfig;
import Linking.RankStyle;
import Linking.RoleSync;
import Logs.BotLog;
import Logs.OwnerAlert;
import Rcon_Zugriff.RconClient;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.components.selections.EntitySelectMenu;
import net.dv8tion.jda.api.components.selections.SelectOption;
import net.dv8tion.jda.api.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.IMentionable;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;
import net.dv8tion.jda.api.entities.channel.middleman.StandardGuildChannel;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.EntitySelectInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.interactions.callbacks.IMessageEditCallback;
import net.dv8tion.jda.api.modals.Modal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * /setup start – Einrichtungs-Assistent, aufgebaut nach FUNKTIONEN statt nach Technik.
 *
 * Übersicht
 *   Jede Funktion (Grundlagen, Tickets, Bewerbungen, Willkommen, Moderation, Ankündigungen, Rollen-Panel,
 *   Minecraft) hat eine Zeile mit Status: ✅ eingerichtet · ⚠️ fehlt noch etwas (mit Angabe was) · ⬜ aus · 📝 vorgemerkt.
 *   "⚡ Empfohlen einrichten" fragt nur nach Projektname (und optional Minecraft-Server) und richtet alles Übliche
 *   in einem Schritt ein – vorhandene Kanäle/Rollen mit passendem Namen werden dabei wiederverwendet.
 *
 * Funktionskarte (Auswahl in der Übersicht)
 *   - Für jeden Kanal / jede Rolle ein Auswahlfeld: vorhandenen Kanal bzw. vorhandene Rolle benutzen
 *     (passende werden beim ersten Öffnen nach dem Namen vorgeschlagen).
 *   - "✨ Fehlendes neu anlegen": was nicht zugeordnet ist, legt der Bot bei "Fertig" mit passenden Rechten an.
 *   - "✏️ Texte": Panel-Texte, Willkommensnachricht, Auto-Schließen der Tickets, Projektname, Bot-Name.
 *   - Grundlagen: "🖼️ Server-Profil" – Bot übernimmt Name, Icon und Banner des Servers (applications/BotProfile.java).
 *   - Minecraft: Server & RCON und LuckPerms werden direkt nach dem Ausfüllen getestet; Ränge → Discord-Rollen.
 *
 * Alles wird nur VORGEMERKT. Erst "✅ Fertig – speichern" ändert etwas und zeigt eine Zusammenfassung.
 * Der Entwurf liegt nur im Speicher (pro Server und Nutzer) – nach einem Neustart des Bots ist er weg.
 */
public class SetupWizard {

    private SetupWizard() {}

    public static final String BUTTON_PREFIX = "wiz:";
    public static final String MODAL_PREFIX = "wiz_modal_";
    public static final String MENU_PREFIX = "wiz_menu_";

    private static final String B_HOME = BUTTON_PREFIX + "home";
    private static final String B_RECOMMENDED = BUTTON_PREFIX + "recommended";
    private static final String B_CHECK = BUTTON_PREFIX + "check";
    private static final String B_FINISH = BUTTON_PREFIX + "finish";
    private static final String B_CANCEL = BUTTON_PREFIX + "cancel";
    private static final String B_REOPEN = BUTTON_PREFIX + "reopen";
    private static final String B_FEATURE = BUTTON_PREFIX + "feature:";   // + Funktions-ID
    private static final String B_CREATE = BUTTON_PREFIX + "create:";     // + Funktions-ID
    private static final String B_TEXTS = BUTTON_PREFIX + "texts:";       // + Funktions-ID
    private static final String B_MC_SERVER = BUTTON_PREFIX + "mcserver";
    private static final String B_LUCKPERMS = BUTTON_PREFIX + "luckperms";
    private static final String B_RANKS = BUTTON_PREFIX + "ranks";
    private static final String B_PROFILE = BUTTON_PREFIX + "profile";
    private static final String B_PLUGIN = BUTTON_PREFIX + "plugin";
    private static final String B_PAIR = BUTTON_PREFIX + "pair";
    private static final String B_LIVE_CREATE = BUTTON_PREFIX + "livecreate";
    private static final String B_ADDRESS = BUTTON_PREFIX + "address";
    private static final String MENU_LIVE_STATUS = MENU_PREFIX + "livestatus";
    private static final String MENU_REMOVE_SERVER = MENU_PREFIX + "rmserver";

    private static final String MENU_FEATURE = MENU_PREFIX + "feature";
    private static final String MENU_SLOT = MENU_PREFIX + "slot:";         // + Slot-ID
    private static final String MENU_RANKS = MENU_PREFIX + "ranks";

    private static final String M_RECOMMENDED = MODAL_PREFIX + "recommended";
    private static final String M_TEXTS = MODAL_PREFIX + "texts:";        // + Funktions-ID
    private static final String M_MINECRAFT = MODAL_PREFIX + "minecraft";
    private static final String M_LUCKPERMS = MODAL_PREFIX + "luckperms";
    private static final String M_ADDRESS = MODAL_PREFIX + "address";

    private static final int COLOR = 0x5865F2;

    // ------------------------------------------------------------------ Kanäle/Rollen einer Funktion

    private enum Kind { ROLE, TEXT, CATEGORY, ANY_CHANNEL }

    /**
     * Ein Kanal bzw. eine Rolle, die einer Einstellung zugeordnet werden kann.
     * keywords = Namen, nach denen der Bot passende vorhandene Kanäle/Rollen vorschlägt.
     */
    private enum Slot {
        TEAM_ROLE("team_role", "👥", "Team-Rolle", Kind.ROLE, Key.TEAM_ROLES,
                "team", "staff", "teammitglied", "teammitglieder"),
        OWNER_ROLE("owner_role", "👑", "Owner-Rolle (darf /setup)", Kind.ROLE, Key.OWNER_ROLE, "bot-owner"),
        LOG("log", "📜", "Log-Kanal (Bot-Aktionen)", Kind.TEXT, Key.LOG_CHANNEL, "logs", "log", "bot-logs"),
        TICKET_PANEL("ticket_panel", "🎫", "Ticket-Panel-Kanal", Kind.TEXT, Key.TICKET_PANEL_CHANNEL,
                "tickets", "ticket", "support"),
        TICKET_CATEGORY("ticket_category", "📁", "Ticket-Kategorie", Kind.CATEGORY, Key.TICKET_CATEGORY,
                "tickets", "ticket", "support"),
        APP_PANEL("app_panel", "📝", "Bewerbungs-Panel-Kanal", Kind.TEXT, Key.APPLICATION_PANEL_CHANNEL,
                "bewerben", "apply", "bewerbung"),
        APP_INBOX("app_inbox", "📨", "Eingang der Bewerbungen (Team)", Kind.TEXT, Key.APPLICATION_CHANNEL,
                "bewerbungen", "applications"),
        ACCEPTED_ROLE("accepted_role", "✅", "Rolle für angenommene Bewerber", Kind.ROLE, Key.ACCEPTED_ROLES,
                "supporter", "helfer"),
        WELCOME("welcome", "👋", "Willkommens-Kanal", Kind.TEXT, Key.WELCOME_CHANNEL,
                "willkommen", "welcome", "begrüßung", "begruessung", "join"),
        AUTO_ROLE("auto_role", "🙋", "Auto-Rolle (neue Mitglieder)", Kind.ROLE, Key.AUTO_ROLES,
                "mitglied", "member", "spieler", "community"),
        MOD_LOG("mod_log", "🛡️", "Moderations-Log-Kanal", Kind.TEXT, Key.MOD_LOG_CHANNEL,
                "mod-log", "modlog", "modlogs", "moderation", "audit-log"),
        ANNOUNCE("announce", "📢", "Ankündigungs-Kanal", Kind.TEXT, Key.ANNOUNCE_CHANNEL,
                "ankündigungen", "ankuendigungen", "announcements", "news", "updates"),
        ROLE_PANEL("role_panel", "🎭", "Rollen-Panel-Kanal", Kind.TEXT, Key.ROLE_PANEL_CHANNEL,
                "rollen", "roles", "self-roles", "reaction-roles", "rollenvergabe"),
        STATUS("status", "🟢", "Server-Status-Kanal", Kind.ANY_CHANNEL, Key.STATUS_CHANNEL, "status", "online", "offline"),
        MC_CHAT("mc_chat", "💬", "Minecraft-Chat-Kanal", Kind.TEXT, Key.MC_CHAT_CHANNEL,
                "minecraft-chat", "mc-chat", "ingame-chat", "ingame"),
        LINKED_ROLE("linked_role", "🔗", "Linked-Rolle (verknüpfte Spieler)", Kind.ROLE, Key.LINKED_ROLE,
                "verknüpft", "verknuepft", "linked", "verifiziert", "verified"),
        RESTART_ROLE("restart_role", "🔄", "Neustart-Rolle (/restart)", Kind.ROLE, Key.RESTART_ROLES,
                "server-neustart", "neustart", "restart");

        final String id;
        final String emoji;
        final String label;
        final Kind kind;
        final Key key;
        final List<String> keywords;

        Slot(String id, String emoji, String label, Kind kind, Key key, String... keywords) {
            this.id = id;
            this.emoji = emoji;
            this.label = label;
            this.kind = kind;
            this.key = key;
            this.keywords = List.of(keywords);
        }

        static Slot byId(String id) {
            for (Slot slot : values()) if (slot.id.equals(id)) return slot;
            return null;
        }
    }

    /** Ein Textfeld im "✏️ Texte"-Formular einer Funktion. */
    private record TextField(String key, String label, boolean paragraph, int max, String placeholder) {}

    // ------------------------------------------------------------------ Funktionen

    private enum Feature {
        BASICS("basics", "⚙️", "Grundlagen", "Projektname, Team-Rolle und Log-Kanal – brauchen fast alle Funktionen",
                List.of(Slot.TEAM_ROLE, Slot.OWNER_ROLE, Slot.LOG),
                List.of(Slot.TEAM_ROLE, Slot.LOG),
                List.of(ServerSetup.Item.TEAM_ROLE, ServerSetup.Item.LOG),
                List.of(new TextField("project", "Name deines Projekts", false, 90, "z. B. Project NEON"),
                        new TextField("website", "Website (leer = keine)", false, 200, "https://..."),
                        new TextField("botname", "Bot-Name auf diesem Server", false, 32, "leer = <Projektname> Bot"))),
        TICKETS("tickets", "🎫", "Tickets", "Support-Tickets mit Panel, Übernehmen, Transkript und Auto-Schließen",
                List.of(Slot.TICKET_PANEL, Slot.TICKET_CATEGORY),
                List.of(Slot.TICKET_PANEL),
                List.of(ServerSetup.Item.TICKETS),
                List.of(new TextField("panel.ticket.title", "Panel-Titel", false, 100, null),
                        new TextField("panel.ticket.description", "Panel-Text", true, 2000, null),
                        new TextField("panel.ticket.button", "Button-Text", false, 80, null),
                        new TextField("autoclose", "Auto-Schließen nach Tagen (0 = nie)", false, 2, "7"))),
        APPLICATIONS("applications", "📝", "Bewerbungen", "Bewerbungs-Panel, Eingang fürs Team, Annehmen/Ablehnen per Button",
                List.of(Slot.APP_PANEL, Slot.APP_INBOX, Slot.ACCEPTED_ROLE),
                List.of(Slot.APP_PANEL, Slot.APP_INBOX),
                List.of(ServerSetup.Item.APPLICATIONS),
                List.of(new TextField("panel.bewerbung.title", "Panel-Titel", false, 100, null),
                        new TextField("panel.bewerbung.intro", "Einleitung", true, 2000, null),
                        new TextField("panel.bewerbung.roles", "Gesuchte Rollen", true, 1000, null),
                        new TextField("panel.bewerbung.guidelines", "Richtlinien", true, 1000, null),
                        new TextField("panel.bewerbung.button", "Button-Text", false, 80, null))),
        WELCOME("welcome", "👋", "Willkommen", "Begrüßung neuer Mitglieder und Auto-Rolle",
                List.of(Slot.WELCOME, Slot.AUTO_ROLE),
                List.of(Slot.WELCOME),
                List.of(ServerSetup.Item.WELCOME, ServerSetup.Item.AUTO_ROLE),
                List.of(new TextField("welcome", "Willkommensnachricht", true, 1000,
                        "leer = Standard · {user} {name} {server} {count}"))),
        MODERATION("moderation", "🛡️", "Moderation", "Gelöschte/bearbeitete Nachrichten, Beitritte, Bans und Timeouts",
                List.of(Slot.MOD_LOG),
                List.of(Slot.MOD_LOG),
                List.of(ServerSetup.Item.MOD_LOG),
                List.of()),
        ANNOUNCE("announce", "📢", "Ankündigungen", "Kanal für /announce",
                List.of(Slot.ANNOUNCE),
                List.of(Slot.ANNOUNCE),
                List.of(ServerSetup.Item.ANNOUNCE),
                List.of()),
        ROLES("roles", "🎭", "Rollen-Panel", "Rollen per Reaktion selbst auswählen",
                List.of(Slot.ROLE_PANEL),
                List.of(Slot.ROLE_PANEL),
                List.of(ServerSetup.Item.ROLE_PANEL),
                List.of(new TextField("panel.rollen.title", "Panel-Titel", false, 100, null),
                        new TextField("panel.rollen.description", "Panel-Text", true, 2000, null))),
        MINECRAFT("minecraft", "⛏️", "Minecraft", "Plugin, Server-Status, Chat, Account-Verknüpfung und Rang-Sync",
                List.of(Slot.STATUS, Slot.MC_CHAT, Slot.LINKED_ROLE, Slot.RESTART_ROLE),
                List.of(Slot.STATUS),
                List.of(ServerSetup.Item.STATUS, ServerSetup.Item.MC_CHAT, ServerSetup.Item.LINKED_ROLE,
                        ServerSetup.Item.RESTART_ROLE),
                List.of());

        final String id;
        final String emoji;
        final String label;
        final String description;
        final List<Slot> slots;
        final List<Slot> required;
        final List<ServerSetup.Item> items;
        final List<TextField> texts;

        Feature(String id, String emoji, String label, String description, List<Slot> slots, List<Slot> required,
                List<ServerSetup.Item> items, List<TextField> texts) {
            this.id = id;
            this.emoji = emoji;
            this.label = label;
            this.description = description;
            this.slots = slots;
            this.required = required;
            this.items = items;
            this.texts = texts;
        }

        static Feature byId(String id) {
            for (Feature f : values()) if (f.id.equals(id)) return f;
            return null;
        }

        static Feature of(Slot slot) {
            for (Feature f : values()) if (f.slots.contains(slot)) return f;
            return null;
        }
    }

    // Was "⚡ Empfohlen einrichten" anlegt (Minecraft nur, wenn eine Server-IP angegeben wurde)
    private static final List<Feature> RECOMMENDED = List.of(Feature.BASICS, Feature.TICKETS, Feature.APPLICATIONS,
            Feature.WELCOME, Feature.MODERATION, Feature.ANNOUNCE);

    // ------------------------------------------------------------------ Entwurf

    /** Vorgemerkte Änderungen eines Nutzers – werden erst bei "Fertig" angewendet. */
    private static final class Draft {
        final Map<String, String> assignments = new LinkedHashMap<>(); // Slot-ID -> ID eines VORHANDENEN Kanals/einer Rolle
        final Set<Feature> create = EnumSet.noneOf(Feature.class);    // "Fehlendes neu anlegen"
        final Map<String, String> texts = new LinkedHashMap<>();       // TextField.key -> neuer Wert
        final Set<Feature> suggested = EnumSet.noneOf(Feature.class);  // Vorschläge schon gemacht
        Map<String, String> minecraft;       // null = nicht ausgefüllt
        Map<String, String> luckPerms;       // null = nicht ausgefüllt
        Boolean profile;                     // Server-Profil des Bots an/aus, null = nicht geändert
        List<String> rankGroups;             // null = Ränge nicht geöffnet
        Map<String, ConnectHub.GroupInfo> rankInfo = new HashMap<>(); // Farbe/Gewicht/Anzeigename aus Minecraft
        final Set<String> rankSelected = new LinkedHashSet<>();
        String note;                         // Hinweis/Fehler der letzten Aktion

        boolean hasChanges() {
            return !assignments.isEmpty() || !create.isEmpty() || !texts.isEmpty() || profile != null
                    || minecraft != null || luckPerms != null || rankGroups != null;
        }

        boolean planned(Feature f) {
            if (create.contains(f)) return true;
            for (Slot slot : f.slots) if (assignments.containsKey(slot.id)) return true;
            for (TextField field : f.texts) if (texts.containsKey(field.key())) return true;
            if (f == Feature.BASICS && profile != null) return true;
            return f == Feature.MINECRAFT && (minecraft != null || luckPerms != null || rankGroups != null);
        }
    }

    private static final Map<String, Draft> DRAFTS = new ConcurrentHashMap<>();

    private static Draft draft(Guild guild, Member member) {
        return DRAFTS.computeIfAbsent(guild.getId() + ":" + member.getId(), k -> new Draft());
    }

    private static List<Slot> visibleSlots(Feature f, Member member) {
        boolean full = SetupCommand.isFullAccess(member);
        return f.slots.stream().filter(s -> s != Slot.OWNER_ROLE || full).toList();
    }

    // ------------------------------------------------------------------ Start

    public static void start(SlashCommandInteractionEvent event, Guild guild, Member member) {
        Draft d = new Draft(); // jedes /setup start beginnt mit einem leeren Entwurf
        DRAFTS.put(guild.getId() + ":" + member.getId(), d);
        event.replyEmbeds(mainEmbed(guild, member, d))
                .setComponents(mainRows(guild, member, d))
                .setEphemeral(true)
                .queue();
    }

    // ------------------------------------------------------------------ Übersicht

    private static MessageEmbed mainEmbed(Guild guild, Member member, Draft d) {
        String project = d.texts.containsKey("project") ? d.texts.get("project") : GuildSettings.projectName(guild);
        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("🧙 Einrichtung – " + project)
                .setColor(COLOR)
                .setDescription("**Neu hier?** Klicke **⚡ Empfohlen einrichten** – dann ist alles Übliche in einem Schritt fertig.\n"
                        + "Oder wähle unten eine Funktion, um sie genau einzustellen. **Noch wird nichts geändert** – "
                        + "erst **✅ Fertig** speichert.\n"
                        + "-# ✅ eingerichtet · ⚠️ fehlt noch etwas · ⬜ aus · 📝 vorgemerkt")
                .setFooter("Probleme finden: 🩺 Prüfen · Etwas entfernen: /setup entfernen");

        for (Feature f : Feature.values()) {
            embed.addField(f.emoji + " " + f.label, featureStatus(guild, member, d, f) + "\n-# " + f.description, false);
        }
        if (d.note != null && !d.note.isBlank()) {
            embed.addField("Hinweis", MinecraftSetup.shorten(d.note, 1000), false);
        }
        return embed.build();
    }

    private static List<ActionRow> mainRows(Guild guild, Member member, Draft d) {
        StringSelectMenu.Builder menu = StringSelectMenu.create(MENU_FEATURE)
                .setPlaceholder("Funktion einstellen …");
        for (Feature f : Feature.values()) {
            menu.addOptions(SelectOption.of(f.label, f.id)
                    .withEmoji(Emoji.fromUnicode(f.emoji))
                    .withDescription(MinecraftSetup.shorten(plain(featureStatus(guild, member, d, f)), 100)));
        }

        Button finish = Button.success(B_FINISH, "✅ Fertig – speichern");
        if (!d.hasChanges()) finish = finish.asDisabled();

        return List.of(
                ActionRow.of(menu.build()),
                ActionRow.of(Button.primary(B_RECOMMENDED, "⚡ Empfohlen einrichten"),
                        Button.secondary(B_CHECK, "🩺 Prüfen")),
                ActionRow.of(finish, Button.danger(B_CANCEL, "Abbrechen")));
    }

    private static void showMain(IMessageEditCallback event, Guild guild, Member member, Draft d) {
        event.editMessageEmbeds(mainEmbed(guild, member, d)).setComponents(mainRows(guild, member, d)).queue();
    }

    // Status einer Funktion für Übersicht und Auswahlmenü
    private static String featureStatus(Guild guild, Member member, Draft d, Feature f) {
        if (d.planned(f)) {
            return "📝 vorgemerkt" + (d.create.contains(f) ? " – Fehlendes wird angelegt" : "");
        }
        String gid = guild.getId();
        List<String> missing = new ArrayList<>();
        int set = 0;
        for (Slot slot : f.required) {
            if (savedId(guild, slot) != null) set++;
            else missing.add(slot.label);
        }

        switch (f) {
            case ROLES -> {
                if (set > 0 && PanelConfig.roleEntries(gid).stream().noneMatch(e -> guild.getRoleById(e.roleId()) != null)) {
                    missing.add("Rollen im Panel (/setup panel rolle-add)");
                }
            }
            case MINECRAFT -> {
                boolean plugin = !McServerStore.list(gid).isEmpty();
                if (plugin) {
                    // Mit Plugin: weder Server-IP noch RCON nötig – nur melden, wenn gerade keiner verbunden ist
                    set++;
                    if (!ConnectHub.hasServers(gid)) missing.add("Plugin gerade nicht verbunden");
                } else {
                    boolean server = GuildSettings.get(gid, Key.MC_STATUS_ADDRESS) != null;
                    boolean rcon = GuildSettings.get(gid, Key.RCON_PASSWORD) != null;
                    if (server) set++;
                    else missing.add("Plugin koppeln oder Server-IP");
                    if (!rcon && server) missing.add("RCON-Passwort (oder Plugin koppeln)");
                }
            }
            default -> { }
        }

        if (set == 0) return "⬜ aus";
        if (missing.isEmpty()) return "✅ eingerichtet";
        return "⚠️ fehlt: " + String.join(", ", missing);
    }

    // Markdown/Emoji-Präfix für Auswahlmenü-Beschreibungen entfernen
    private static String plain(String text) {
        return text.replace("**", "").replace("`", "");
    }

    // ------------------------------------------------------------------ Funktionskarte

    private static void showFeature(IMessageEditCallback event, Guild guild, Member member, Draft d, Feature f) {
        if (!d.suggested.contains(f)) {
            d.suggested.add(f);
            List<String> found = suggest(guild, member, d, f);
            if (!found.isEmpty()) d.note = "💡 Vorhandene vorgeschlagen (bitte prüfen):\n" + String.join("\n", found);
        }
        event.editMessageEmbeds(featureEmbed(guild, member, d, f)).setComponents(featureRows(guild, member, d, f)).queue();
    }

    private static MessageEmbed featureEmbed(Guild guild, Member member, Draft d, Feature f) {
        String gid = guild.getId();
        EmbedBuilder embed = new EmbedBuilder()
                .setTitle(f.emoji + " " + f.label)
                .setColor(COLOR)
                .setDescription(f.description + "\n\n"
                        + "• In den Feldern unten **vorhandene** Kanäle/Rollen auswählen (Feld leeren = nicht zuordnen).\n"
                        + "• **✨ Fehlendes neu anlegen**: alles, was leer ist, lege ich bei **Fertig** an – mit passenden Rechten.");

        for (Slot slot : visibleSlots(f, member)) {
            String state = describeSlot(guild, d, slot);
            if (d.create.contains(f) && !d.assignments.containsKey(slot.id) && savedId(guild, slot) == null
                    && willCreate(f, slot)) {
                state = "✨ wird bei **Fertig** neu angelegt";
            }
            embed.addField(slot.emoji + " " + slot.label + (f.required.contains(slot) ? "" : " *(optional)*"), state, false);
        }

        // Zusätzliche Infos je Funktion
        switch (f) {
            case BASICS -> {
                embed.addField("🏷️ Projekt",
                        textValue(guild, d, "project", true) + (textValue(guild, d, "website", false).isEmpty() ? ""
                                : " · " + textValue(guild, d, "website", false)) + "\n-# ändern mit ✏️ Texte", false);
                boolean on = d.profile != null ? d.profile : BotProfile.isEnabled(gid);
                String botName = d.texts.containsKey("botname")
                        ? (d.texts.get("botname").isEmpty() ? "automatisch" : d.texts.get("botname"))
                        : (BotProfile.customName(gid) != null ? BotProfile.customName(gid) : "automatisch");
                embed.addField("🖼️ Server-Profil des Bots" + (d.profile != null ? " 📝" : ""), on
                        ? "**an** – Name: " + botName + " · Profilbild & Banner vom Server · Bio mit Projekt\n"
                        + "-# So sehe ich auf diesem Server aus wie ein eigener Bot. DMs und die Befehlsliste bleiben global."
                        : "**aus** – ich benutze meinen normalen Namen und mein normales Profilbild", false);
            }
            case TICKETS -> {
                String days = textValue(guild, d, "autoclose", false);
                embed.addField("⏰ Auto-Schließen", (d.texts.containsKey("autoclose") ? "📝 " : "")
                        + ("0".equals(days) ? "aus" : "nach " + days + " Tag(en) ohne Antwort"), false);
                embed.addField("📋 Kategorien im Formular", PanelConfig.topics(gid).size()
                        + " · ändern mit `/setup panel kategorie-add/-remove`", false);
            }
            case APPLICATIONS -> embed.addField("❓ Fragen im Formular", PanelConfig.questions(gid).size()
                    + " von " + PanelConfig.MAX_QUESTIONS + " · ändern mit `/setup panel frage-add/-remove`", false);
            case WELCOME -> embed.addField("💬 Willkommensnachricht" + (d.texts.containsKey("welcome") ? " 📝" : ""),
                    MinecraftSetup.shorten(textValue(guild, d, "welcome", true), 500), false);
            case ROLES -> embed.addField("🎭 Rollen im Panel", PanelConfig.roleEntries(gid).stream()
                    .filter(e -> guild.getRoleById(e.roleId()) != null).count()
                    + " · hinzufügen mit `/setup panel rolle-add`", false);
            case MINECRAFT -> {
                List<McServerStore.McServer> paired = McServerStore.list(gid);
                long up = paired.stream().filter(sv -> ConnectHub.isConnected(gid, sv.id())).count();
                embed.addField("🔌 Plugin NEON-Connect", paired.isEmpty()
                        ? "⬜ noch kein Server gekoppelt – **🔌 Server verbinden**"
                        : "✅ " + paired.size() + " Server gekoppelt, " + up + " gerade verbunden", false);
                boolean plugin = !paired.isEmpty();
                boolean lpViaPlugin = !LuckPermsDatabase.isConfigured(gid) && ConnectHub.hasLuckPerms(gid);
                if (plugin) {
                    // Mit Plugin braucht es kein RCON – nur die Adresse für Spieler ist interessant
                    String address = GuildSettings.get(gid, Key.MC_ADDRESS);
                    embed.addField("🌐 Adresse für Spieler", (address == null ? "⬜ nicht gesetzt" : "`" + address + "`")
                            + "\n-# ändern unter **🔌 Server verbinden** → 🌐 Adresse · RCON ist mit dem Plugin nicht nötig", false);
                } else {
                    embed.addField("🖥️ Server & RCON", d.minecraft != null
                            ? "📝 `" + d.minecraft.get("ip") + "` (wird bei Fertig gespeichert)"
                            : MinecraftSetup.minecraftSummary(guild) + "\n" + MinecraftSetup.rconSummary(guild), false);
                }
                embed.addField("🗄️ LuckPerms", lpViaPlugin && d.luckPerms == null
                        ? "✅ über das Plugin – keine Datenbank nötig\n-# Rang-Änderungen kommen sofort"
                        : d.luckPerms != null ? "📝 `" + d.luckPerms.get("host") + "`"
                        : plugin && !LuckPermsDatabase.isConfigured(gid)
                        ? "⬜ auf dem Minecraft-Server nicht gefunden\n-# LuckPerms installieren, dann läuft es übers Plugin"
                        : lpViaPlugin
                        ? "✅ über das Plugin – keine Datenbank nötig\n-# Rang-Änderungen kommen sofort"
                        : MinecraftSetup.luckPermsSummary(guild), true);
                embed.addField("🎖️ Ränge → Rollen", d.rankGroups != null
                        ? "📝 " + d.rankSelected.size() + " Gruppe(n) ausgewählt"
                        : MinecraftSetup.ranksSummary(guild), true);
            }
            default -> { }
        }

        if (d.note != null && !d.note.isBlank()) embed.addField("Hinweis", MinecraftSetup.shorten(d.note, 1000), false);
        return embed.build();
    }

    // Wird dieser Slot von "Fehlendes neu anlegen" angelegt? (Owner-Rolle und Bewerber-Rolle nicht)
    private static boolean willCreate(Feature f, Slot slot) {
        return slot != Slot.OWNER_ROLE && slot != Slot.ACCEPTED_ROLE;
    }

    private static List<ActionRow> featureRows(Guild guild, Member member, Draft d, Feature f) {
        List<ActionRow> rows = new ArrayList<>();
        for (Slot slot : visibleSlots(f, member)) {
            EntitySelectMenu.Builder menu = EntitySelectMenu.create(MENU_SLOT + slot.id,
                            slot.kind == Kind.ROLE ? EntitySelectMenu.SelectTarget.ROLE : EntitySelectMenu.SelectTarget.CHANNEL)
                    .setPlaceholder(MinecraftSetup.shorten(slot.emoji + " " + slot.label + " – vorhandene auswählen", 100))
                    .setRequiredRange(0, 1);
            switch (slot.kind) {
                case TEXT -> menu.setChannelTypes(ChannelType.TEXT, ChannelType.NEWS);
                case CATEGORY -> menu.setChannelTypes(ChannelType.CATEGORY);
                case ANY_CHANNEL -> menu.setChannelTypes(ChannelType.VOICE, ChannelType.TEXT, ChannelType.STAGE);
                default -> { }
            }
            String current = d.assignments.containsKey(slot.id) ? d.assignments.get(slot.id) : savedId(guild, slot);
            if (current != null) {
                menu.setDefaultValues(slot.kind == Kind.ROLE
                        ? EntitySelectMenu.DefaultValue.role(current)
                        : EntitySelectMenu.DefaultValue.channel(current));
            }
            rows.add(ActionRow.of(menu.build()));
        }

        List<Button> buttons = new ArrayList<>();
        boolean missing = visibleSlots(f, member).stream()
                .anyMatch(s -> willCreate(f, s) && !d.assignments.containsKey(s.id) && savedId(guild, s) == null);
        Button create = d.create.contains(f)
                ? Button.primary(B_CREATE + f.id, "✨ Wird angelegt ✓")
                : Button.secondary(B_CREATE + f.id, "✨ Fehlendes neu anlegen");
        buttons.add(missing || d.create.contains(f) ? create : create.asDisabled());

        if (!f.texts.isEmpty()) buttons.add(Button.secondary(B_TEXTS + f.id, "✏️ Texte"));
        if (f == Feature.BASICS) {
            boolean on = d.profile != null ? d.profile : BotProfile.isEnabled(guild.getId());
            buttons.add(on ? Button.primary(B_PROFILE, "🖼️ Server-Profil: AN") : Button.secondary(B_PROFILE, "🖼️ Server-Profil: AUS"));
        }
        if (f == Feature.MINECRAFT) {
            buttons.add(Button.primary(B_PLUGIN, "🔌 Server verbinden"));
            boolean lpViaPlugin = !LuckPermsDatabase.isConfigured(guild.getId()) && ConnectHub.hasLuckPerms(guild.getId());
            if (!lpViaPlugin) buttons.add(Button.secondary(B_LUCKPERMS, "🗄️ LuckPerms"));
            buttons.add(Button.secondary(B_RANKS, "🎖️ Ränge"));
        }
        buttons.add(Button.success(B_HOME, "⬅ Übersicht"));
        if (buttons.size() > 5) {
            rows.add(ActionRow.of(buttons.subList(0, 5)));
            rows.add(ActionRow.of(buttons.subList(5, buttons.size())));
        } else {
            rows.add(ActionRow.of(buttons));
        }
        return rows;
    }

    private static String describeSlot(Guild guild, Draft d, Slot slot) {
        String draftId = d.assignments.get(slot.id);
        if (draftId != null) return "📝 → " + mention(guild, slot, draftId);
        String saved = savedId(guild, slot);
        if (saved != null) return "✅ " + mention(guild, slot, saved);
        return "⬜ nicht eingestellt";
    }

    // ------------------------------------------------------------------ Buttons

    public static void onButton(ButtonInteractionEvent event) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null) return;
        if (!SetupCommand.canUse(member)) {
            event.reply("❌ Du darfst den Bot nicht einrichten.").setEphemeral(true).queue();
            return;
        }

        Draft d = draft(guild, member);
        d.note = null;
        String id = event.getComponentId();

        if (id.startsWith(B_FEATURE)) {
            Feature f = Feature.byId(id.substring(B_FEATURE.length()));
            if (f != null) showFeature(event, guild, member, d, f);
            return;
        }
        if (id.startsWith(B_CREATE)) {
            Feature f = Feature.byId(id.substring(B_CREATE.length()));
            if (f == null) return;
            if (!d.create.remove(f)) d.create.add(f);
            showFeature(event, guild, member, d, f);
            return;
        }
        if (id.startsWith(B_TEXTS)) {
            Feature f = Feature.byId(id.substring(B_TEXTS.length()));
            if (f != null && !f.texts.isEmpty()) event.replyModal(textsModal(guild, d, f)).queue();
            return;
        }

        switch (id) {
            case B_HOME -> showMain(event, guild, member, d);
            case B_RECOMMENDED -> event.replyModal(recommendedModal(guild, d)).queue();
            case B_CHECK -> SetupCheck.reply(event, guild);
            case B_MC_SERVER -> event.replyModal(minecraftModal(guild.getId(), d)).queue();
            case B_LUCKPERMS -> event.replyModal(luckPermsModal(guild.getId(), d)).queue();
            case B_RANKS -> openRanks(event, guild, member, d);
            case B_PLUGIN -> showPlugin(event, guild, d);
            case B_PAIR -> {
                String code = Pairing.create(guild.getId());
                d.note = "🔑 Neuer Code: **" + code + "** – gilt 10 Minuten und nur einmal.";
                BotLog.log(guild, "🔑 Kopplungscode erzeugt", member.getAsMention()
                        + " hat einen Code zum Verbinden eines Minecraft-Servers erzeugt.", BotLog.GRAY);
                showPlugin(event, guild, d);
            }
            case B_ADDRESS -> event.replyModal(addressModal(guild.getId())).queue();
            case B_LIVE_CREATE -> {
                event.deferEdit().queue();
                CompletableFuture.runAsync(() -> {
                    try {
                        var channel = ServerSetup.createLiveStatusChannel(guild);
                        d.note = "📊 Live-Status-Kanal angelegt: " + channel.getAsMention();
                        ConnectHub.updateStatus(guild.getId(), true);
                    } catch (Exception e) {
                        d.note = "❌ Kanal konnte nicht angelegt werden: " + e.getMessage()
                                + " – fehlt dem Bot das Recht **Kanäle verwalten**?";
                    }
                    event.getHook().editOriginalEmbeds(pluginEmbed(guild, d)).setComponents(pluginRows(guild)).queue();
                });
            }
            case B_PROFILE -> {
                boolean now = d.profile != null ? d.profile : BotProfile.isEnabled(guild.getId());
                d.profile = !now == BotProfile.isEnabled(guild.getId()) ? null : !now; // zurück auf gespeichert = keine Änderung
                showFeature(event, guild, member, d, Feature.BASICS);
            }
            case B_REOPEN -> {
                Draft fresh = new Draft();
                DRAFTS.put(guild.getId() + ":" + member.getId(), fresh);
                showMain(event, guild, member, fresh);
            }
            case B_FINISH -> finish(event, guild, member, d);
            case B_CANCEL -> {
                DRAFTS.remove(guild.getId() + ":" + member.getId());
                event.editMessage("❌ Abgebrochen – es wurde nichts geändert. Neu starten mit `/setup start`.")
                        .setEmbeds().setComponents().queue();
            }
            default -> { }
        }
    }

    // ------------------------------------------------------------------ Auswahlmenüs

    public static void onSelect(StringSelectInteractionEvent event) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null) return;
        if (!SetupCommand.canUse(member)) {
            event.reply("❌ Du darfst den Bot nicht einrichten.").setEphemeral(true).queue();
            return;
        }
        Draft d = draft(guild, member);
        d.note = null;

        if (event.getComponentId().equals(MENU_FEATURE)) {
            Feature f = event.getValues().isEmpty() ? null : Feature.byId(event.getValues().get(0));
            if (f == null) {
                showMain(event, guild, member, d);
            } else {
                showFeature(event, guild, member, d, f);
            }
        } else if (event.getComponentId().equals(MENU_REMOVE_SERVER)) {
            String serverId = event.getValues().isEmpty() ? null : event.getValues().get(0);
            if (serverId != null) {
                String name = McServerStore.list(guild.getId()).stream().filter(sv -> sv.id().equals(serverId))
                        .map(McServerStore.McServer::name).findFirst().orElse(serverId);
                if (McServerStore.remove(guild.getId(), serverId)) {
                    ConnectHub.disconnect(guild.getId(), serverId);
                    d.note = "🗑️ **" + name + "** entfernt – sein Schlüssel gilt nicht mehr. Zum erneuten Verbinden neuen Code erzeugen.";
                    BotLog.log(guild, "🔌 Minecraft-Server entfernt", member.getAsMention() + " hat **" + name
                            + "** entfernt (Schlüssel widerrufen).", BotLog.ORANGE);
                }
            }
            event.editMessageEmbeds(pluginEmbed(guild, d)).setComponents(pluginRows(guild)).queue();
        } else if (event.getComponentId().equals(MENU_RANKS)) {
            d.rankSelected.clear();
            d.rankSelected.addAll(event.getValues());
            event.editComponents(ranksRows(guild, d)).queue();
        }
    }

    /** Vorhandenen Kanal / vorhandene Rolle in einer Funktionskarte gewählt. */
    public static void onEntitySelect(EntitySelectInteractionEvent event) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null) return;
        if (!SetupCommand.canUse(member)) {
            event.reply("❌ Du darfst den Bot nicht einrichten.").setEphemeral(true).queue();
            return;
        }
        Draft d = draft(guild, member);
        d.note = null;

        if (event.getComponentId().equals(MENU_LIVE_STATUS)) {
            String gid = guild.getId();
            String old = GuildSettings.get(gid, Key.MC_LIVE_STATUS_CHANNEL);
            if (event.getValues().isEmpty()) {
                GuildSettings.remove(gid, Key.MC_LIVE_STATUS_CHANNEL);
            } else {
                GuildSettings.set(gid, Key.MC_LIVE_STATUS_CHANNEL, event.getValues().get(0).getId());
            }
            String now = GuildSettings.get(gid, Key.MC_LIVE_STATUS_CHANNEL);
            if (now != null && !now.equals(old)) {
                GuildSettings.remove(gid, Key.MC_LIVE_STATUS_MESSAGE); // neue Nachricht im neuen Kanal
                CompletableFuture.runAsync(() -> ConnectHub.updateStatus(gid, true));
                d.note = "✅ Live-Status kommt jetzt in <#" + now + ">.";
            }
            event.editMessageEmbeds(pluginEmbed(guild, d)).setComponents(pluginRows(guild)).queue();
            return;
        }

        Slot slot = Slot.byId(event.getComponentId().substring(MENU_SLOT.length()));
        Feature f = slot == null ? null : Feature.of(slot);
        if (f == null || (slot == Slot.OWNER_ROLE && !SetupCommand.isFullAccess(member))) {
            event.deferEdit().queue();
            return;
        }

        List<IMentionable> values = event.getValues();
        if (values.isEmpty()) {
            d.assignments.remove(slot.id);
        } else {
            IMentionable chosen = values.get(0);
            if (chosen instanceof Role role && (role.isPublicRole() || role.isManaged())) {
                d.note = "❌ " + role.getName() + " kann nicht benutzt werden.";
            } else if (!chosen.getId().equals(savedId(guild, slot))) {
                d.assignments.put(slot.id, chosen.getId());
            } else {
                d.assignments.remove(slot.id); // ist schon so eingestellt
            }
        }
        event.editMessageEmbeds(featureEmbed(guild, member, d, f)).setComponents(featureRows(guild, member, d, f)).queue();
    }

    // ------------------------------------------------------------------ Vorschläge nach Namen

    // Schlägt für noch nicht eingestellte Slots einer Funktion passende vorhandene Kanäle/Rollen vor
    private static List<String> suggest(Guild guild, Member member, Draft d, Feature f) {
        List<String> suggested = new ArrayList<>();
        for (Slot slot : visibleSlots(f, member)) {
            if (slot == Slot.OWNER_ROLE) continue;
            if (d.assignments.containsKey(slot.id) || savedId(guild, slot) != null) continue;
            String found = findByKeywords(guild, slot);
            if (found != null && !alreadyUsed(guild, d, slot, found)) {
                d.assignments.put(slot.id, found);
                suggested.add(slot.emoji + " " + slot.label + " → " + mention(guild, slot, found));
            }
        }
        return suggested;
    }

    // Derselbe Kanal soll nicht für zwei Dinge vorgeschlagen werden (z. B. #tickets als Panel UND Kategorie geht,
    // aber nicht #bewerbungen als Panel und Eingang)
    private static boolean alreadyUsed(Guild guild, Draft d, Slot slot, String id) {
        for (Slot other : Slot.values()) {
            if (other == slot || other.kind != slot.kind) continue;
            if (id.equals(d.assignments.get(other.id)) || id.equals(savedId(guild, other))) return true;
        }
        return false;
    }

    private static String findByKeywords(Guild guild, Slot slot) {
        List<? extends IMentionable> candidates = switch (slot.kind) {
            case ROLE -> guild.getRoles().stream().filter(r -> !r.isPublicRole() && !r.isManaged()).toList();
            case TEXT -> {
                List<GuildChannel> list = new ArrayList<>(guild.getTextChannels());
                list.addAll(guild.getNewsChannels());
                yield list;
            }
            case CATEGORY -> guild.getCategories();
            case ANY_CHANNEL -> {
                List<GuildChannel> list = new ArrayList<>(guild.getVoiceChannels());
                list.addAll(guild.getTextChannels());
                yield list;
            }
        };
        for (String keyword : slot.keywords) {
            for (IMentionable candidate : candidates) {
                String name = candidate instanceof Role role ? role.getName() : ((GuildChannel) candidate).getName();
                if (matches(name, keyword)) return candidate.getId();
            }
        }
        return null;
    }

    // "📜│bot-logs" passt zu "logs", "changelog" aber nicht zu "log"
    private static boolean matches(String name, String keyword) {
        String norm = name.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9äöüß]+", "-")
                .replaceAll("^-+|-+$", "");
        if (keyword.contains("-")) return norm.contains(keyword);
        return Arrays.asList(norm.split("-")).contains(keyword);
    }

    // Gespeicherte ID eines Slots, nur wenn es den Kanal/die Rolle noch gibt (bei Rollen-Listen die erste)
    private static String savedId(Guild guild, Slot slot) {
        if (slot.key.type() == GuildSettings.Type.ROLE_LIST) {
            return GuildSettings.getRoles(guild, slot.key).stream().findFirst().map(Role::getId).orElse(null);
        }
        String id = GuildSettings.get(guild.getId(), slot.key);
        if (id == null) return null;
        boolean exists = slot.kind == Kind.ROLE ? guild.getRoleById(id) != null : guild.getGuildChannelById(id) != null;
        return exists ? id : null;
    }

    private static String mention(Guild guild, Slot slot, String id) {
        if (slot.kind == Kind.ROLE) {
            Role role = guild.getRoleById(id);
            return role == null ? "⚠️ gelöschte Rolle" : role.getAsMention();
        }
        GuildChannel channel = guild.getGuildChannelById(id);
        if (channel == null) return "⚠️ gelöschter Kanal";
        return slot.kind == Kind.CATEGORY ? "📁 **" + channel.getName() + "**" : channel.getAsMention();
    }

    // ------------------------------------------------------------------ Texte

    // Aktueller Wert eines Textfelds (Entwurf, sonst gespeichert/Standard)
    private static String textValue(Guild guild, Draft d, String key, boolean forDisplay) {
        if (d.texts.containsKey(key)) return d.texts.get(key);
        return currentText(guild, key, forDisplay);
    }

    private static String currentText(Guild guild, String key, boolean forDisplay) {
        String gid = guild.getId();
        switch (key) {
            case "project" -> {
                String name = GuildSettings.get(gid, Key.PROJECT_NAME);
                return name != null ? name : (forDisplay ? guild.getName() + " (Servername)" : "");
            }
            case "website" -> {
                String url = GuildSettings.get(gid, Key.WEBSITE_URL);
                return url == null ? "" : url;
            }
            case "autoclose" -> {
                return String.valueOf(TicketSystem.autoCloseDays(gid));
            }
            case "botname" -> {
                String name = BotProfile.customName(gid);
                return name == null ? "" : name;
            }
            case "welcome" -> {
                return WelcomeSystem.text(gid).replace("\\n", "\n");
            }
            default -> {
                if (key.startsWith("panel.")) {
                    String[] parts = key.split("\\.", 3);
                    return parts.length == 3 ? PanelConfig.text(gid, parts[1], parts[2]) : "";
                }
                return "";
            }
        }
    }

    private static Modal textsModal(Guild guild, Draft d, Feature f) {
        List<Label> fields = new ArrayList<>();
        for (TextField field : f.texts) {
            TextInput.Builder input = TextInput.create(field.key(), field.paragraph() ? TextInputStyle.PARAGRAPH : TextInputStyle.SHORT)
                    .setRequired(false)
                    .setMaxLength(field.max());
            if (field.placeholder() != null) input.setPlaceholder(field.placeholder());
            String value = textValue(guild, d, field.key(), false);
            if (value != null && !value.isBlank()) {
                input.setValue(value.length() > field.max() ? value.substring(0, field.max()) : value);
            }
            fields.add(Label.of(field.label(), input.build()));
        }
        return Modal.create(M_TEXTS + f.id, f.label + " – Texte")
                .addComponents(fields.toArray(new Label[0]))
                .build();
    }

    // Übernimmt die Werte aus dem Texte-Formular in den Entwurf (nur geänderte). Gibt einen Hinweis zurück.
    private static String readTexts(ModalInteractionEvent event, Guild guild, Draft d, Feature f) {
        List<String> problems = new ArrayList<>();
        for (TextField field : f.texts) {
            String value = MinecraftSetup.formValue(event, field.key());
            String current = currentText(guild, field.key(), false);

            switch (field.key()) {
                case "project" -> {
                    if (value.isEmpty()) {
                        d.texts.remove("project");
                        continue;
                    }
                }
                case "website" -> {
                    if (!value.isEmpty() && !value.startsWith("http://") && !value.startsWith("https://")) {
                        value = "https://" + value;
                    }
                }
                case "autoclose" -> {
                    if (value.isEmpty()) value = "0";
                    try {
                        int days = Integer.parseInt(value);
                        if (days < 0 || days > 60) throw new NumberFormatException();
                        value = String.valueOf(days);
                    } catch (NumberFormatException e) {
                        problems.add("Auto-Schließen: bitte eine Zahl von 0 bis 60");
                        continue;
                    }
                }
                case "welcome" -> {
                    // leer oder Standardtext = Standard benutzen
                    String standard = WelcomeSystem.defaultText(guild.getId()).replace("\\n", "\n");
                    if (value.equals(standard)) value = "";
                    if (value.isEmpty() && GuildSettings.getRaw(guild.getId(), "welcome_text") == null) {
                        d.texts.remove("welcome");
                        continue;
                    }
                }
                default -> { }
            }

            if (value.equals(current)) {
                d.texts.remove(field.key());
            } else {
                d.texts.put(field.key(), value);
            }
        }
        return problems.isEmpty() ? "📝 Texte vorgemerkt." : "⚠️ " + String.join(" · ", problems) + " – der Rest ist vorgemerkt.";
    }

    // ------------------------------------------------------------------ Formulare

    private static Modal recommendedModal(Guild guild, Draft d) {
        String gid = guild.getId();
        String project = d.texts.containsKey("project") ? d.texts.get("project") : GuildSettings.get(gid, Key.PROJECT_NAME);
        TextInput.Builder nameInput = TextInput.create("project", TextInputStyle.SHORT)
                .setRequired(true)
                .setMaxLength(90)
                .setPlaceholder("z. B. Project NEON");
        if (project != null && !project.isBlank()) nameInput.setValue(project);
        TextInput name = nameInput.build();
        boolean hasPassword = GuildSettings.get(gid, Key.RCON_PASSWORD) != null;
        return Modal.create(M_RECOMMENDED, "⚡ Empfohlen einrichten")
                .addComponents(
                        Label.of("Name deines Projekts", name),
                        MinecraftSetup.formField("Website (optional)", "website", 200,
                                GuildSettings.get(gid, Key.WEBSITE_URL), "https://..."),
                        MinecraftSetup.formField("Minecraft-Server-IP:Port (optional)", "ip", 100,
                                GuildSettings.get(gid, Key.MC_STATUS_ADDRESS), "leer = ohne Minecraft"),
                        MinecraftSetup.formField("RCON-Port (optional)", "rconport", 5,
                                GuildSettings.get(gid, Key.RCON_PORT), "z. B. 25575"),
                        MinecraftSetup.formField(hasPassword ? "RCON-Passwort (leer = unverändert)" : "RCON-Passwort (optional)",
                                "rconpw", 200, null, hasPassword ? "•••••• (gespeichert)" : "rcon.password"))
                .build();
    }

    private static Modal minecraftModal(String gid, Draft d) {
        Map<String, String> v = d.minecraft != null ? d.minecraft : Map.of();
        boolean hasPassword = GuildSettings.get(gid, Key.RCON_PASSWORD) != null;
        List<Label> fields = List.of(
                MinecraftSetup.formField("Server-IP:Port (für Status & RCON)", "ip", 100,
                        v.getOrDefault("ip", GuildSettings.get(gid, Key.MC_STATUS_ADDRESS)), "z. B. 15.204.212.228:25565"),
                MinecraftSetup.formField("Adresse für Spieler (leer = wie oben)", "address", 100,
                        v.getOrDefault("address", GuildSettings.get(gid, Key.MC_ADDRESS)), "z. B. play.meinserver.de"),
                MinecraftSetup.formField("RCON-Port (rcon.port)", "rconport", 5,
                        v.getOrDefault("rconport", GuildSettings.get(gid, Key.RCON_PORT)), "z. B. 25575"),
                MinecraftSetup.formField(hasPassword ? "RCON-Passwort (leer = unverändert)" : "RCON-Passwort",
                        "rconpw", 200, null, hasPassword ? "•••••• (gespeichert)" : "rcon.password"),
                MinecraftSetup.formField("Bedrock-Port (leer = kein Bedrock)", "bedrock", 5,
                        v.getOrDefault("bedrock", GuildSettings.get(gid, Key.MC_BEDROCK_PORT)), "z. B. 19132"));
        return Modal.create(M_MINECRAFT, "Minecraft-Server & RCON")
                .addComponents(fields.toArray(new Label[0]))
                .build();
    }

    /** Adresse für Spieler (/ip, Live-Status) – mit Plugin braucht es dafür kein RCON. */
    private static Modal addressModal(String gid) {
        return Modal.create(M_ADDRESS, "🌐 Adresse für Spieler")
                .addComponents(
                        MinecraftSetup.formField("Adresse (leer = entfernen)", "address", 100,
                                GuildSettings.get(gid, Key.MC_ADDRESS), "z. B. play.meinserver.de"),
                        MinecraftSetup.formField("Bedrock-Port (leer = kein Bedrock)", "bedrock", 5,
                                GuildSettings.get(gid, Key.MC_BEDROCK_PORT), "z. B. 19132"))
                .build();
    }

    private static Modal luckPermsModal(String gid, Draft d) {
        Map<String, String> v = d.luckPerms != null ? d.luckPerms : Map.of();

        // Host vorausfüllen: Entwurf, gespeicherter Wert, sonst die IP des Minecraft-Servers mit Port 3306
        String hostPort = v.get("host");
        if (hostPort == null) {
            String host = GuildSettings.get(gid, Key.LP_DB_HOST);
            String port = GuildSettings.get(gid, Key.LP_DB_PORT);
            if (host != null) {
                hostPort = port == null ? host : host + ":" + port;
            } else {
                String mcHost = d.minecraft != null ? hostOf(d.minecraft.get("ip")) : GuildSettings.get(gid, Key.RCON_HOST);
                hostPort = mcHost == null ? null : mcHost + ":3306";
            }
        }
        boolean hasPassword = GuildSettings.get(gid, Key.LP_DB_PASSWORD) != null;

        List<Label> fields = List.of(
                MinecraftSetup.formField("Host:Port (MySQL/MariaDB)", "host", 120, hostPort, "z. B. 15.204.212.228:3306"),
                MinecraftSetup.formField("Datenbank (\"database\" in der config.yml)", "name", 100,
                        v.getOrDefault("name", GuildSettings.get(gid, Key.LP_DB_NAME)), "z. B. luckperms"),
                MinecraftSetup.formField("Benutzer", "user", 100,
                        v.getOrDefault("user", GuildSettings.get(gid, Key.LP_DB_USER)), "am besten nur mit Leserechten"),
                MinecraftSetup.formField(hasPassword ? "Passwort (leer = unverändert)" : "Passwort", "password", 200,
                        null, hasPassword ? "•••••• (gespeichert)" : "Passwort des Benutzers"),
                MinecraftSetup.formField("Tabellen-Präfix (leer = luckperms_)", "prefix", 50,
                        v.getOrDefault("prefix", GuildSettings.get(gid, Key.LP_TABLE_PREFIX)), "luckperms_"));
        return Modal.create(M_LUCKPERMS, "LuckPerms-Datenbank")
                .addComponents(fields.toArray(new Label[0]))
                .build();
    }

    public static void onModal(ModalInteractionEvent event) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null) return;
        if (!SetupCommand.canUse(member)) {
            event.reply("❌ Du darfst den Bot nicht einrichten.").setEphemeral(true).queue();
            return;
        }
        Draft d = draft(guild, member);
        String id = event.getModalId();

        if (id.startsWith(M_TEXTS)) {
            Feature f = Feature.byId(id.substring(M_TEXTS.length()));
            if (f == null) return;
            d.note = readTexts(event, guild, d, f);
            event.editMessageEmbeds(featureEmbed(guild, member, d, f)).setComponents(featureRows(guild, member, d, f)).queue();
            return;
        }

        switch (id) {
            case M_RECOMMENDED -> recommended(event, guild, member, d);
            case M_MINECRAFT -> {
                Map<String, String> v = values(event, "ip", "address", "rconport", "rconpw", "bedrock");
                String error = MinecraftSetup.validateMinecraft(v);
                if (error != null) {
                    d.note = "❌ " + error;
                    showFeatureEdit(event, guild, member, d, Feature.MINECRAFT);
                    return;
                }
                d.minecraft = v;
                // Sofort testen, damit Fehler direkt auffallen (nicht erst bei Fertig)
                event.deferEdit().queue();
                CompletableFuture.runAsync(() -> {
                    d.note = "📝 Minecraft-Server vorgemerkt.\n" + testRconDraft(guild.getId(), v);
                    event.getHook().editOriginalEmbeds(featureEmbed(guild, member, d, Feature.MINECRAFT))
                            .setComponents(featureRows(guild, member, d, Feature.MINECRAFT)).queue();
                });
            }
            case M_ADDRESS -> {
                String gid = guild.getId();
                Map<String, String> v = values(event, "address", "bedrock");
                String address = v.getOrDefault("address", "").trim();
                String bedrock = v.getOrDefault("bedrock", "").trim();
                if (address.contains(" ") || address.contains("://") || address.length() > 100) {
                    d.note = "❌ Bitte nur die Adresse eintragen, z. B. `play.meinserver.de` oder `123.45.67.89:25565` (ohne http:// und Leerzeichen).";
                } else if (!bedrock.isEmpty() && !bedrock.matches("\\d{1,5}")) {
                    d.note = "❌ Der Bedrock-Port muss eine Zahl sein, z. B. `19132`.";
                } else {
                    if (address.isEmpty()) GuildSettings.remove(gid, Key.MC_ADDRESS);
                    else GuildSettings.set(gid, Key.MC_ADDRESS, address);
                    if (bedrock.isEmpty()) GuildSettings.remove(gid, Key.MC_BEDROCK_PORT);
                    else GuildSettings.set(gid, Key.MC_BEDROCK_PORT, bedrock);
                    d.note = address.isEmpty() ? "🌐 Adresse entfernt." : "✅ Adresse gespeichert: `" + address + "` – steht jetzt bei `/ip` und im Live-Status.";
                    BotLog.log(guild, "🌐 Server-Adresse geändert", member.getAsMention() + ": "
                            + (address.isEmpty() ? "entfernt" : "`" + address + "`")
                            + (bedrock.isEmpty() ? "" : " · Bedrock-Port `" + bedrock + "`"), BotLog.GRAY);
                    CompletableFuture.runAsync(() -> ConnectHub.updateStatus(gid, true));
                }
                event.editMessageEmbeds(pluginEmbed(guild, d)).setComponents(pluginRows(guild)).queue();
            }
            case M_LUCKPERMS -> {
                Map<String, String> v = values(event, "host", "name", "user", "password", "prefix");
                String error = MinecraftSetup.validateLuckPerms(v);
                if (error != null) {
                    d.note = "❌ " + error;
                    showFeatureEdit(event, guild, member, d, Feature.MINECRAFT);
                    return;
                }
                d.luckPerms = v;
                d.rankGroups = null; // Gruppen neu lesen
                d.rankSelected.clear();
                event.deferEdit().queue();
                CompletableFuture.runAsync(() -> {
                    try {
                        List<String> groups = LuckPermsDatabase.listGroups(MinecraftSetup.luckPermsSettings(guild.getId(), v));
                        d.note = "✅ LuckPerms-Verbindung klappt – " + groups.size() + " Gruppe(n) gefunden.\n"
                                + "Weiter mit **🎖️ Ränge**, um Gruppen Discord-Rollen zu geben.";
                    } catch (Exception e) {
                        if (ConnectHub.hasLuckPerms(guild.getId())) {
                            // Mit Plugin ist die Datenbank unnötig – kaputte Werte NICHT speichern (sie würden das Plugin ausbremsen)
                            d.luckPerms = null;
                            d.note = "ℹ️ Datenbank nicht erreichbar (" + e.getMessage() + ") – **brauchst du aber nicht**: "
                                    + "LuckPerms läuft über das Plugin. Die Werte wurden verworfen, weiter mit **🎖️ Ränge**.";
                        } else {
                            d.note = "⚠️ LuckPerms-Test fehlgeschlagen: " + e.getMessage() + "\n" + MinecraftSetup.LUCKPERMS_HINT
                                    + "\n-# Die Werte sind trotzdem vorgemerkt.";
                        }
                    }
                    event.getHook().editOriginalEmbeds(featureEmbed(guild, member, d, Feature.MINECRAFT))
                            .setComponents(featureRows(guild, member, d, Feature.MINECRAFT)).queue();
                });
            }
            default -> { }
        }
    }

    private static void showFeatureEdit(ModalInteractionEvent event, Guild guild, Member member, Draft d, Feature f) {
        event.editMessageEmbeds(featureEmbed(guild, member, d, f)).setComponents(featureRows(guild, member, d, f)).queue();
    }

    // RCON mit den Werten aus dem Formular testen (leeres Passwort = gespeichertes)
    private static String testRconDraft(String gid, Map<String, String> v) {
        String host = hostOf(v.getOrDefault("ip", ""));
        String portText = v.getOrDefault("rconport", "");
        if (portText.isEmpty()) portText = GuildSettings.get(gid, Key.RCON_PORT);
        String password = v.getOrDefault("rconpw", "");
        if (password.isEmpty()) password = GuildSettings.get(gid, Key.RCON_PASSWORD);
        if ("-".equals(password)) password = null;

        if (password == null || portText == null || portText.isEmpty()) {
            return "ℹ️ Ohne RCON-Port und -Passwort kein RCON – `/restart`, `/link` und der Chat brauchen es.";
        }
        try (RconClient rcon = new RconClient(host, Integer.parseInt(portText), password)) {
            String answer = rcon.command("list");
            return "✅ RCON funktioniert.\n-# Antwort: " + MinecraftSetup.shorten(answer.isBlank() ? "(leer)" : answer, 200);
        } catch (Exception e) {
            return "⚠️ RCON-Test fehlgeschlagen: " + e.getMessage()
                    + "\n-# In der server.properties `enable-rcon=true`, `rcon.port` und `rcon.password` prüfen "
                    + "und den RCON-Port beim Hoster freigeben. Die Werte sind trotzdem vorgemerkt.";
        }
    }

    // ------------------------------------------------------------------ ⚡ Empfohlen einrichten

    private static void recommended(ModalInteractionEvent event, Guild guild, Member member, Draft d) {
        String project = MinecraftSetup.formValue(event, "project");
        String website = MinecraftSetup.formValue(event, "website");
        String ip = MinecraftSetup.formValue(event, "ip");

        if (!project.isEmpty() && !project.equals(GuildSettings.get(guild.getId(), Key.PROJECT_NAME))) {
            d.texts.put("project", project);
        }
        if (!website.isEmpty()) {
            if (!website.startsWith("http://") && !website.startsWith("https://")) website = "https://" + website;
            if (!website.equals(GuildSettings.get(guild.getId(), Key.WEBSITE_URL))) d.texts.put("website", website);
        }

        List<Feature> features = new ArrayList<>(RECOMMENDED);
        if (!ip.isEmpty()) {
            Map<String, String> v = new HashMap<>();
            v.put("ip", ip);
            v.put("address", GuildSettings.get(guild.getId(), Key.MC_ADDRESS) == null ? "" : GuildSettings.get(guild.getId(), Key.MC_ADDRESS));
            v.put("rconport", MinecraftSetup.formValue(event, "rconport"));
            v.put("rconpw", MinecraftSetup.formValue(event, "rconpw"));
            v.put("bedrock", GuildSettings.get(guild.getId(), Key.MC_BEDROCK_PORT) == null ? "" : GuildSettings.get(guild.getId(), Key.MC_BEDROCK_PORT));
            String error = MinecraftSetup.validateMinecraft(v);
            if (error != null) {
                d.note = "❌ " + error + " – nichts eingerichtet, bitte nochmal **⚡ Empfohlen einrichten**.";
                showMain(event, guild, member, d);
                return;
            }
            d.minecraft = v;
            features.add(Feature.MINECRAFT);
        }

        // Server-Profil (Name, Profilbild, Banner, Bio) gleich mit einschalten
        if (!BotProfile.isEnabled(guild.getId())) d.profile = true;

        // Vorhandene Kanäle/Rollen mit passendem Namen wiederverwenden, den Rest anlegen
        for (Feature f : features) {
            if (!d.suggested.contains(f)) {
                d.suggested.add(f);
                suggest(guild, member, d, f);
            }
            d.create.add(f);
        }
        finish(event, guild, member, d);
    }

    // ------------------------------------------------------------------ Plugin NEON-Connect: Server verbinden

    private static void showPlugin(IMessageEditCallback event, Guild guild, Draft d) {
        event.editMessageEmbeds(pluginEmbed(guild, d)).setComponents(pluginRows(guild)).queue();
    }

    private static MessageEmbed pluginEmbed(Guild guild, Draft d) {
        String gid = guild.getId();
        String url = System.getenv("NEON_CONNECT_PUBLIC_URL");
        if (url == null || url.isBlank()) url = "ws://127.0.0.1:8765";

        EmbedBuilder embed = new EmbedBuilder()
                .setTitle("🔌 Minecraft-Server verbinden")
                .setColor(COLOR)
                .setDescription("**Mit Plugin (empfohlen):** Chat in Echtzeit, Live-Status, Beitritte und Tode – "
                        + "ohne RCON-Passwort und ohne offenen Port.\n"
                        + "1. **NEON-Connect.jar** in den `plugins`-Ordner legen und den Server neu starten.\n"
                        + "2. In `plugins/NEON-Connect/config.yml` bei `bot-url` eintragen: `" + url + "`\n"
                        + "3. Ingame oder in der Konsole eingeben: `/neon pair <Code>`\n"
                        + "-# Ohne Plugin geht es weiter über RCON (eingeschränkt).");

        String code = Pairing.openCode(gid);
        embed.addField("🔑 Kopplungscode", code == null
                ? "Noch keiner – **🔑 Code erzeugen**"
                : "```/neon pair " + code + "```gilt noch " + Pairing.minutesLeft(gid) + " Min. und nur einmal", false);

        List<McServerStore.McServer> servers = McServerStore.list(gid);
        if (servers.isEmpty()) {
            embed.addField("Gekoppelte Server", "⬜ noch keiner", false);
        } else {
            List<String> lines = new ArrayList<>();
            for (McServerStore.McServer sv : servers) {
                boolean up = ConnectHub.isConnected(gid, sv.id());
                lines.add((up ? "🟢 " : "🔴 ") + "**" + sv.name() + "**"
                        + (sv.software() != null ? " · " + sv.software() : "")
                        + (sv.pluginVersion() != null ? " · Plugin " + sv.pluginVersion() : "")
                        + (sv.integrations() != null && !sv.integrations().isBlank()
                        ? "\n-# " + MinecraftSetup.shorten(sv.integrations(), 180) : ""));
            }
            embed.addField("Gekoppelte Server", MinecraftSetup.shorten(String.join("\n", lines), 1000), false);
        }

        String address = GuildSettings.get(gid, Key.MC_ADDRESS);
        String bedrockPort = GuildSettings.get(gid, Key.MC_BEDROCK_PORT);
        embed.addField("🌐 Adresse für Spieler", (address == null ? "⬜ nicht gesetzt – **🌐 Adresse**" : "✅ `" + address + "`"
                + (bedrockPort == null ? "" : " · Bedrock-Port `" + bedrockPort + "`"))
                + "\n-# Den Namen, unter dem Spieler joinen, kann das Plugin nicht selbst erkennen. Steht bei `/ip` und im Live-Status.", false);

        String live = GuildSettings.get(gid, Key.MC_LIVE_STATUS_CHANNEL);
        embed.addField("📊 Live-Status-Kanal", (live == null ? "⬜ nicht gesetzt" : "✅ <#" + live + ">")
                + "\n-# Eine Nachricht mit Spielern und Servern, die sich selbst aktualisiert. Wird beim ersten Koppeln automatisch angelegt – oder hier auswählen bzw. **📊 Status-Kanal anlegen**.", false);
        if (d.note != null && !d.note.isBlank()) embed.addField("Hinweis", MinecraftSetup.shorten(d.note, 1000), false);
        return embed.build();
    }

    private static List<ActionRow> pluginRows(Guild guild) {
        String gid = guild.getId();
        List<ActionRow> rows = new ArrayList<>();

        EntitySelectMenu.Builder live = EntitySelectMenu.create(MENU_LIVE_STATUS, EntitySelectMenu.SelectTarget.CHANNEL)
                .setChannelTypes(ChannelType.TEXT, ChannelType.NEWS)
                .setPlaceholder("📊 Live-Status-Kanal auswählen")
                .setRequiredRange(0, 1);
        String current = GuildSettings.get(gid, Key.MC_LIVE_STATUS_CHANNEL);
        if (current != null) live.setDefaultValues(EntitySelectMenu.DefaultValue.channel(current));
        rows.add(ActionRow.of(live.build()));

        List<McServerStore.McServer> servers = McServerStore.list(gid);
        if (!servers.isEmpty()) {
            StringSelectMenu.Builder remove = StringSelectMenu.create(MENU_REMOVE_SERVER)
                    .setPlaceholder("🗑️ Server entfernen (Schlüssel widerrufen) …");
            for (McServerStore.McServer sv : servers.subList(0, Math.min(25, servers.size()))) {
                remove.addOptions(SelectOption.of(sv.name(), sv.id())
                        .withDescription(MinecraftSetup.shorten(sv.software() == null ? "noch nie verbunden" : sv.software(), 100)));
            }
            rows.add(ActionRow.of(remove.build()));
        }

        List<Button> buttons = new ArrayList<>();
        buttons.add(Button.primary(B_PAIR, "🔑 Code erzeugen"));
        buttons.add(Button.secondary(B_ADDRESS, "🌐 Adresse"));
        if (current == null) buttons.add(Button.success(B_LIVE_CREATE, "📊 Status-Kanal anlegen"));
        buttons.add(Button.secondary(B_PLUGIN, "🔄 Aktualisieren"));
        buttons.add(Button.success(B_FEATURE + Feature.MINECRAFT.id, "⬅ Zurück"));
        rows.add(ActionRow.of(buttons));
        rows.add(ActionRow.of(Button.secondary(B_MC_SERVER, "🖥️ Ohne Plugin (RCON)")));
        return rows;
    }

    // ------------------------------------------------------------------ Ränge

    private static void openRanks(ButtonInteractionEvent event, Guild guild, Member member, Draft d) {
        String gid = guild.getId();

        // Quelle der Gruppen: LuckPerms-Datenbank (Entwurf oder gespeichert) – sonst das Plugin
        LuckPermsDatabase.Settings settings = null;
        if (d.luckPerms != null && !LuckPermsDatabase.isConfigured(gid) && ConnectHub.hasLuckPerms(gid)) {
            d.luckPerms = null; // Datenbank-Entwurf ist unnötig, das Plugin liefert die Gruppen
        }
        try {
            settings = d.luckPerms != null ? MinecraftSetup.luckPermsSettings(gid, d.luckPerms)
                    : LuckPermsDatabase.settings(gid);
        } catch (Exception e) {
            if (!ConnectHub.hasLuckPerms(gid)) {
                d.note = "ℹ️ Der Bot braucht LuckPerms, um die Gruppen zu lesen:\n"
                        + "• **🔌 Server verbinden** – Plugin koppeln, LuckPerms wird automatisch erkannt (empfohlen)\n"
                        + "• oder **🗄️ LuckPerms** – Zugang zur LuckPerms-Datenbank (MySQL/MariaDB)";
                showFeature(event, guild, member, d, Feature.MINECRAFT);
                return;
            }
        }
        LuckPermsDatabase.Settings dbSettings = settings;

        event.deferEdit().queue();
        CompletableFuture.runAsync(() -> {
            List<String> groups;
            try {
                groups = dbSettings != null ? LuckPermsDatabase.listGroups(dbSettings) : ConnectHub.luckPermsGroups(gid);
                if (groups == null) throw new IllegalStateException("Kein verbundener Server mit LuckPerms");
                // Farben, Gewichte und Anzeigenamen kommen vom Plugin (auch wenn die Gruppen aus der Datenbank stammen)
                d.rankInfo = ConnectHub.luckPermsGroupInfo(gid);
            } catch (Exception e) {
                d.note = "⚠️ Gruppen konnten nicht gelesen werden: " + e.getMessage()
                        + (dbSettings != null ? "\n" + MinecraftSetup.LUCKPERMS_HINT : "");
                event.getHook().editOriginalEmbeds(featureEmbed(guild, member, d, Feature.MINECRAFT))
                        .setComponents(featureRows(guild, member, d, Feature.MINECRAFT)).queue();
                return;
            }
            if (groups.size() > 25) groups = groups.subList(0, 25); // Grenze von Discord

            if (d.rankGroups == null) {
                // Vorauswahl: schon zugeordnete Gruppen – oder alle, wenn noch nichts zugeordnet ist
                Map<String, String> mapping = RoleSync.rankMapping(gid);
                for (String group : groups) {
                    String roleId = mapping.get(group);
                    if (roleId != null && guild.getRoleById(roleId) != null) d.rankSelected.add(group);
                }
                if (d.rankSelected.isEmpty()) d.rankSelected.addAll(groups);
            }
            d.rankGroups = new ArrayList<>(groups);

            event.getHook().editOriginalEmbeds(ranksEmbed(groups.isEmpty()))
                    .setComponents(ranksRows(guild, d)).queue();
        });
    }

    private static MessageEmbed ranksEmbed(boolean empty) {
        return new EmbedBuilder()
                .setTitle("🎖️ Ränge → Discord-Rollen")
                .setColor(COLOR)
                .setDescription(empty ? "In LuckPerms gibt es keine Gruppen."
                        : "Wähle aus, welche LuckPerms-Gruppen eine Discord-Rolle bekommen sollen.\n\n"
                        + "• Gibt es schon eine Rolle mit dem Namen, wird sie benutzt, sonst lege ich eine an.\n"
                        + "• Schon zugeordnete Gruppen sind vorausgewählt – abwählen entfernt die Zuordnung.\n"
                        + "• Angewendet wird erst bei **Fertig**.")
                .build();
    }

    private static List<ActionRow> ranksRows(Guild guild, Draft d) {
        Button back = Button.secondary(B_FEATURE + Feature.MINECRAFT.id, "⬅ Zurück zu Minecraft");
        if (d.rankGroups == null || d.rankGroups.isEmpty()) return List.of(ActionRow.of(back));

        Map<String, String> mapping = RoleSync.rankMapping(guild.getId());
        StringSelectMenu.Builder menu = StringSelectMenu.create(MENU_RANKS)
                .setPlaceholder("Gruppen auswählen")
                .setRequiredRange(0, d.rankGroups.size());
        for (String group : d.rankGroups) {
            Role mapped = mapping.containsKey(group) ? guild.getRoleById(mapping.get(group)) : null;
            Role sameName = findRoleByName(guild, group);
            String description = mapped != null ? "zugeordnet → " + mapped.getName()
                    : sameName != null ? "vorhandene Rolle „" + sameName.getName() + "“"
                    : "neue Rolle „" + roleName(group) + "“";
            menu.addOptions(SelectOption.of(group, group)
                    .withDescription(MinecraftSetup.shorten(description, 100))
                    .withDefault(d.rankSelected.contains(group)));
        }
        return List.of(ActionRow.of(menu.build()), ActionRow.of(back));
    }

    // ------------------------------------------------------------------ Fertig: alles anwenden

    private static void finish(IMessageEditCallback event, Guild guild, Member member, Draft d) {
        DRAFTS.remove(guild.getId() + ":" + member.getId());
        event.editMessage("⏳ Ich richte jetzt alles ein ...").setEmbeds().setComponents().queue();

        CompletableFuture.runAsync(() -> {
            List<String> results = new ArrayList<>();
            String gid = guild.getId();
            Set<PanelManager.Panel> changedPanels = EnumSet.noneOf(PanelManager.Panel.class);
            try {
                // 1. Texte (vor dem Anlegen, damit neue Panels gleich die richtigen Texte haben)
                results.addAll(applyTexts(guild, member, d, changedPanels));

                // 2. Vorhandene Kanäle/Rollen zuordnen (vor dem Anlegen, damit nichts doppelt entsteht)
                if (!d.assignments.isEmpty()) results.addAll(applyAssignments(guild, member, d));

                // 3. Fehlendes neu anlegen (schon Eingerichtetes wird übersprungen)
                if (!d.create.isEmpty()) {
                    boolean full = SetupCommand.isFullAccess(member);
                    List<ServerSetup.Item> items = new ArrayList<>();
                    for (ServerSetup.Item item : ServerSetup.Item.values()) {
                        boolean wanted = d.create.stream().anyMatch(f -> f.items.contains(item));
                        if (!wanted) continue;
                        if (item == ServerSetup.Item.OWNER_ROLE && !full) continue;
                        if (ServerSetup.isDone(guild, item)) continue;
                        items.add(item);
                    }
                    results.addAll(ServerSetup.create(guild, items));
                }

                // 4. Minecraft + RCON-Test
                if (d.minecraft != null) {
                    boolean statusChanged = MinecraftSetup.saveMinecraft(guild, member, d.minecraft);
                    if (statusChanged) Hooks.statusAddressChanged.accept(guild);
                    results.add("✅ Minecraft-Server `" + GuildSettings.get(gid, Key.MC_STATUS_ADDRESS) + "` gespeichert.");
                    boolean plugin = !McServerStore.list(gid).isEmpty();
                    if (GuildSettings.get(gid, Key.RCON_PASSWORD) != null) {
                        results.add(MinecraftSetup.testRcon(gid));
                    } else if (plugin) {
                        results.add("🔌 Chat, Live-Status und Ereignisse laufen über das Plugin NEON-Connect – dafür braucht es kein RCON."
                                + "\n-# /restart und /link nutzen vorerst noch RCON (kommt mit Stufe 2 ins Plugin).");
                    } else {
                        results.add("ℹ️ Kein RCON-Passwort – für Chat, /restart und /link am besten das Plugin NEON-Connect koppeln"
                                + " (⛏️ Minecraft → 🔌 Server verbinden).");
                    }
                }

                // 5. LuckPerms + Test
                if (d.luckPerms != null) {
                    MinecraftSetup.saveLuckPerms(guild, member, d.luckPerms);
                    results.add(MinecraftSetup.testLuckPerms(gid));
                }

                // 6. Ränge
                if (d.rankGroups != null) results.addAll(applyRanks(guild, d));

                // 7. Server-Profil des Bots (nach Projektname/Website, damit Name und Bio stimmen)
                if (d.profile != null) {
                    results.addAll(BotProfile.setEnabled(guild, d.profile));
                } else if (BotProfile.isEnabled(gid) && (d.texts.containsKey("project") || d.texts.containsKey("website")
                        || d.texts.containsKey("botname"))) {
                    results.addAll(BotProfile.apply(guild, false));
                }

                // 8. Panels mit geänderten Texten aktualisieren
                for (PanelManager.Panel panel : changedPanels) PanelManager.ensure(guild, panel);
            } catch (Exception e) {
                results.add("❌ Unerwarteter Fehler: " + e.getMessage());
                OwnerAlert.exception("Fehler bei /setup start (Fertig)", e, guild);
            }

            if (results.isEmpty()) results.add("ℹ️ Es war nichts vorgemerkt.");

            MessageEmbed summary = new EmbedBuilder()
                    .setTitle("✅ Einrichtung abgeschlossen – " + GuildSettings.projectName(guild))
                    .setColor(0x2ECC71)
                    .setDescription(MinecraftSetup.shorten(String.join("\n", results), 4000))
                    .setFooter("Alles prüfen: 🩺 Prüfen · Alles ansehen: /setup anzeigen")
                    .build();
            event.getHook().editOriginal("").setEmbeds(summary)
                    .setComponents(ActionRow.of(
                            Button.secondary(B_REOPEN, "🧙 Assistent erneut öffnen"),
                            Button.secondary(B_CHECK, "🩺 Prüfen")))
                    .queue();

            BotLog.log(guild, "🧙 Einrichtung abgeschlossen",
                    member.getAsMention() + " hat `/setup start` abgeschlossen:\n"
                            + MinecraftSetup.shorten(String.join("\n", results), 3500), BotLog.GRAY);
        });
    }

    private static List<String> applyTexts(Guild guild, Member member, Draft d, Set<PanelManager.Panel> changedPanels) {
        List<String> results = new ArrayList<>();
        String gid = guild.getId();
        List<String> panelFields = new ArrayList<>();

        for (Map.Entry<String, String> e : d.texts.entrySet()) {
            String key = e.getKey();
            String value = e.getValue();
            switch (key) {
                case "project" -> results.add("✅ Projektname **" + value + "**."
                        + MinecraftSetup.applyProjectName(guild, member, value));
                case "website" -> {
                    MinecraftSetup.save(gid, Key.WEBSITE_URL, value);
                    results.add(value.isEmpty() ? "✅ Website entfernt." : "✅ Website: " + value);
                }
                case "autoclose" -> {
                    int days = Integer.parseInt(value);
                    TicketSystem.setAutoCloseDays(gid, days);
                    results.add(days == 0 ? "✅ Tickets werden nicht automatisch geschlossen."
                            : "✅ Tickets ohne Antwort werden nach " + days + " Tag(en) geschlossen.");
                }
                case "botname" -> {
                    BotProfile.setCustomName(gid, value);
                    results.add(value.isEmpty() ? "✅ Bot-Name: automatisch (" + BotProfile.nickname(guild) + ")"
                            : "✅ Bot-Name: " + value);
                }
                case "welcome" -> {
                    WelcomeSystem.setText(gid, value.isEmpty() ? null : value);
                    results.add(value.isEmpty() ? "✅ Willkommensnachricht auf Standard gesetzt."
                            : "✅ Willkommensnachricht gespeichert.");
                }
                default -> {
                    if (!key.startsWith("panel.")) continue;
                    String[] parts = key.split("\\.", 3);
                    if (parts.length != 3) continue;
                    if (value.isEmpty()) {
                        GuildSettings.removeRaw(gid, key); // Standardtext
                    } else {
                        PanelConfig.setText(gid, parts[1], parts[2], value);
                    }
                    PanelManager.Panel panel = PanelManager.Panel.byId(parts[1]);
                    if (panel != null && changedPanels.add(panel)) panelFields.add(panel.label());
                }
            }
        }
        if (!panelFields.isEmpty()) results.add("✅ Texte geändert: " + String.join(", ", panelFields));
        return results;
    }

    // Wendet die Zuordnungen an (bei Fertig, VOR dem Anlegen)
    private static List<String> applyAssignments(Guild guild, Member member, Draft d) {
        List<String> results = new ArrayList<>();
        String gid = guild.getId();
        for (Map.Entry<String, String> entry : d.assignments.entrySet()) {
            Slot slot = Slot.byId(entry.getKey());
            if (slot == null || (slot == Slot.OWNER_ROLE && !SetupCommand.isFullAccess(member))) continue;
            String id = entry.getValue();
            try {
                if (slot.key.type() == GuildSettings.Type.ROLE_LIST) {
                    GuildSettings.addToList(gid, slot.key, id);
                } else {
                    String old = GuildSettings.get(gid, slot.key);
                    GuildSettings.set(gid, slot.key, id);

                    // Panel-Kanal: Panel dorthin schicken (altes wird gelöscht)
                    PanelManager.Panel panel = PanelManager.Panel.byChannelKey(slot.key);
                    if (panel != null) PanelManager.replace(guild, panel, old);

                    // Status-Kanal immer ganz oben (ohne Kategorie)
                    if (slot == Slot.STATUS && guild.getGuildChannelById(id) instanceof StandardGuildChannel standard) {
                        standard.getManager().setParent(null).setPosition(0).queue(null, err -> { });
                    }
                }
                results.add("🔗 " + slot.emoji + " " + slot.label + " → " + mention(guild, slot, id));
            } catch (Exception e) {
                results.add("❌ " + slot.label + ": " + e.getMessage());
            }
        }
        return results;
    }

    // Legt für die ausgewählten Gruppen Rollen an bzw. benutzt vorhandene; abgewählte Zuordnungen werden entfernt
    private static List<String> applyRanks(Guild guild, Draft d) {
        String gid = guild.getId();
        List<String> results = new ArrayList<>();
        Map<String, String> mapping = RoleSync.rankMapping(gid);

        // Höchster Rang zuerst anlegen: neue Rollen landen unten, so steht der höchste Rang oben
        List<String> ordered = new ArrayList<>(d.rankGroups);
        ordered.sort((a, b) -> Integer.compare(weight(d, b), weight(d, a)));

        for (String group : ordered) {
            Role mapped = mapping.containsKey(group) ? guild.getRoleById(mapping.get(group)) : null;
            if (!d.rankSelected.contains(group)) {
                if (mapping.containsKey(group)) {
                    RoleSync.removeRank(gid, group);
                    results.add("➖ `" + group + "`: Zuordnung entfernt");
                }
                continue;
            }
            ConnectHub.GroupInfo info = d.rankInfo.get(group);
            Integer color = info == null ? null : info.color();
            String name = info != null && info.display() != null ? cleanRoleName(info.display()) : roleName(group);

            try {
                Role role = mapped != null ? mapped : findRoleByName(guild, group);
                boolean created = false;
                if (role == null) {
                    // reason() erst ganz am Ende: danach ist es keine RoleAction mehr (kein setColor)
                    var action = guild.createRole().setName(name)
                            .setHoisted(true); // Mitglieder in der Liste nach Rang gruppieren
                    if (color != null) action = action.setColor(color);
                    role = action.reason("/setup start – Ränge").complete();
                    created = true;
                } else if (guild.getSelfMember().canInteract(role)) {
                    // Bestehende Rang-Rolle: gruppieren und Farbe aus Minecraft übernehmen
                    var manager = role.getManager().setHoisted(true);
                    if (color != null) manager = manager.setColor(color);
                    manager.reason("/setup start – Ränge").complete();
                }
                if (mapped == null) RoleSync.setRank(gid, group, role.getId());
                String colorNote = color != null ? " 🎨 `#" + String.format("%06X", color) + "`" : "";
                if (created) results.add("✅ `" + group + "` → " + role.getAsMention() + " (neu angelegt)" + colorNote);
                else if (mapped == null) results.add("✅ `" + group + "` → " + role.getAsMention() + colorNote);
                else if (color != null) results.add("🎨 " + role.getAsMention() + ": Farbe aus Minecraft" + colorNote);
            } catch (Exception e) {
                results.add("❌ `" + group + "`: " + e.getMessage());
            }
        }
        // Farben, getrennt anzeigen und Reihenfolge nach LuckPerms-Gewicht (auch für schon bestehende Rang-Rollen)
        try {
            results.addAll(RankStyle.apply(guild));
        } catch (Exception e) {
            results.add("⚠️ Farben/Reihenfolge nicht angepasst: " + e.getMessage());
        }
        if (!results.isEmpty()) {
            results.add("ℹ️ " + (RoleSync.highestOnly(gid) ? "Jeder bekommt nur die Rolle seines **höchsten** Rangs (default → vip: Default-Rolle fällt weg). " : "")
                    + "Rang-Rollen werden getrennt in der Mitgliederliste angezeigt. Vergeben werden sie "
                    + (ConnectHub.hasLuckPerms(gid) ? "sofort bei jeder Rang-Änderung" : "innerhalb von 5 Minuten")
                    + " (meine Rolle muss über ihnen stehen).");
        }
        return results;
    }

    private static int weight(Draft d, String group) {
        ConnectHub.GroupInfo info = d.rankInfo.get(group);
        return info == null ? 0 : info.weight();
    }

    /** Anzeigename aus LuckPerms ohne Farbcodes und Tags, höchstens 100 Zeichen. */
    private static String cleanRoleName(String display) {
        String clean = display.replaceAll("[&§]#[0-9a-fA-F]{6}", "").replaceAll("[&§][0-9a-fk-orA-FK-ORxX]", "").replaceAll("<[^>]*>", "")
                .replaceAll("\\{#[0-9a-fA-F]{6}}", "").trim();
        if (clean.isEmpty()) clean = display;
        return clean.length() > 100 ? clean.substring(0, 100) : clean;
    }

    // ------------------------------------------------------------------ Hilfsmethoden

    private static Map<String, String> values(ModalInteractionEvent event, String... ids) {
        Map<String, String> v = new HashMap<>();
        for (String id : ids) v.put(id, MinecraftSetup.formValue(event, id));
        return v;
    }

    private static String hostOf(String ip) {
        if (ip == null) return null;
        int colon = ip.lastIndexOf(':');
        return colon > 0 ? ip.substring(0, colon) : ip;
    }

    // Rolle mit gleichem Namen wie die Gruppe (auch "domestic_cat" = "Domestic Cat")
    private static Role findRoleByName(Guild guild, String group) {
        String plain = group.replace('_', ' ').toLowerCase(Locale.ROOT);
        for (Role role : guild.getRoles()) {
            String name = role.getName().toLowerCase(Locale.ROOT);
            if (name.equals(group) || name.equals(plain)) return role;
        }
        return null;
    }

    // Lesbarer Rollenname aus dem Gruppennamen: "domestic_cat" -> "Domestic Cat"
    private static String roleName(String group) {
        StringBuilder sb = new StringBuilder();
        for (String part : group.replace('-', '_').split("_")) {
            if (part.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        String name = sb.isEmpty() ? group : sb.toString();
        return name.length() > 100 ? name.substring(0, 100) : name;
    }
}