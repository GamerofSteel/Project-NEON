package Commands;

import Datenbanken.PanelConfig;
import Datenbanken.PanelConfig.RoleEntry;
import Datenbanken.SQ_LITE_Database;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.UserSnowflake;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.message.react.GenericMessageReactionEvent;
import net.dv8tion.jda.api.events.message.react.MessageReactionAddEvent;
import net.dv8tion.jda.api.events.message.react.MessageReactionRemoveEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Rollen-Panel (Reaction Roles).
 * Der Bot schickt das Panel automatisch in den Rollen-Panel-Kanal aus /setup (siehe applications/PanelManager.java)
 * und setzt darunter eine Reaktion pro Rolle.
 *  - Reaktion hinzufügen  -> Rolle bekommen
 *  - Reaktion entfernen   -> Rolle wieder abgeben
 *
 * Rollen, Texte und Farbe werden pro Server eingestellt (gespeichert in der Datenbank, siehe PanelConfig):
 *  - /setup panel rolle-add / rolle-remove   Emoji + Rolle + Beschreibung
 *  - /setup panel text panel:Rollen          Titel und Beschreibung
 *  - /setup panel farbe panel:Rollen         Farbe
 *
 * Damit der Bot weiß, welche Nachrichten Rollen-Panels sind, speichert er ihre IDs in der
 * Datenbank des jeweiligen Servers (Tabelle role_panels). So funktionieren die Panels auch nach einem Neustart weiter.
 *
 * Wichtig:
 *  - In MainBot.java muss "new RolePanelCommand.ReactionListener()" als Listener eingetragen sein.
 *  - Die Rolle des Bots muss in den Server-Einstellungen ÜBER den hier vergebenen Rollen stehen,
 *    sonst darf der Bot sie nicht vergeben (auch mit Administrator-Rechten nicht).
 */
public class RolePanelCommand {

    // ------------------------------------------------------------------
    // Panel bauen (wird von PanelManager benutzt)
    // ------------------------------------------------------------------

    /** Inhalt des Rollen-Panels; null, wenn keine einzige Rolle auf diesem Server gefunden wurde. */
    public static MessageCreateData panelMessage(Guild guild) {
        String gid = guild.getId();
        StringBuilder description = new StringBuilder(PanelConfig.text(gid, PanelConfig.ROLES, "description"))
                .append("\n\n");

        int valid = 0;
        for (RoleEntry entry : PanelConfig.roleEntries(gid)) {
            Role role = findRole(guild, entry.roleId());
            if (role == null) continue; // Rolle gibt es auf diesem Server nicht (mehr)
            valid++;
            description.append(entry.emoji()).append(" **").append(role.getName()).append("**\n");
            if (!entry.description().isBlank()) {
                description.append("╰ ").append(entry.description()).append("\n");
            }
            description.append("\n");
        }

        if (valid == 0) {
            System.err.println("[RolePanel] Keine gültige Rolle auf \"" + guild.getName()
                    + "\". Rollen mit /setup panel rolle-add hinzufügen.");
            return null;
        }

        EmbedBuilder embed = new EmbedBuilder()
                .setTitle(PanelConfig.text(gid, PanelConfig.ROLES, "title"))
                .setDescription(description.toString().trim())
                .setColor(PanelConfig.color(gid, PanelConfig.ROLES));

        if (guild.getIconUrl() != null) {
            embed.setThumbnail(guild.getIconUrl());
        }

        return new MessageCreateBuilder().setEmbeds(embed.build()).build();
    }

    /** Setzt unter das Panel eine Reaktion pro gültiger Rolle (vorhandene Reaktionen bleiben einfach). */
    public static void addReactions(Message message) {
        Guild guild = message.getGuild();
        for (RoleEntry entry : PanelConfig.roleEntries(guild.getId())) {
            if (findRole(guild, entry.roleId()) == null) continue;
            message.addReaction(Emoji.fromFormatted(entry.emoji())).queue(null,
                    error -> System.err.println("[RolePanel] Reaktion " + entry.emoji()
                            + " konnte nicht gesetzt werden: " + error.getMessage()));
        }
    }

    // ------------------------------------------------------------------
    // Listener für die Reaktionen (in MainBot.java registrieren!)
    // ------------------------------------------------------------------
    public static class ReactionListener extends ListenerAdapter {

        @Override
        public void onMessageReactionAdd(MessageReactionAddEvent event) {
            handleReaction(event, true);
        }

        @Override
        public void onMessageReactionRemove(MessageReactionRemoveEvent event) {
            handleReaction(event, false);
        }
    }

    // Reaktion hinzugefügt -> Rolle geben, Reaktion entfernt -> Rolle wegnehmen
    private static void handleReaction(GenericMessageReactionEvent event, boolean added) {
        if (!event.isFromGuild()) return;

        // Die eigenen Reaktionen des Bots ignorieren
        if (event.getUserIdLong() == event.getJDA().getSelfUser().getIdLong()) return;

        // Nur Reaktionen auf Rollen-Panels beachten
        if (!isPanel(event.getGuild().getId(), event.getMessageId())) return;

        Guild guild = event.getGuild();
        RoleEntry entry = findEntry(guild, event.getEmoji().getFormatted());
        if (entry == null) return; // Emoji gehört zu keiner Rolle

        Role role = findRole(guild, entry.roleId());
        if (role == null) {
            System.err.println("[RolePanel] Rolle zu " + entry.emoji() + " nicht gefunden. Wurde sie gelöscht?");
            return;
        }

        if (!guild.getSelfMember().canInteract(role)) {
            System.err.println("[RolePanel] Ich darf die Rolle " + role.getName()
                    + " nicht vergeben. Die Bot-Rolle muss darüber stehen.");
            return;
        }

        // UserSnowflake reicht aus, das Mitglied muss nicht im Cache sein
        UserSnowflake user = UserSnowflake.fromId(event.getUserIdLong());

        var action = added
                ? guild.addRoleToMember(user, role)
                : guild.removeRoleFromMember(user, role);

        action.reason("Reaction Roles").queue(null,
                error -> System.err.println("[RolePanel] Rolle " + role.getName() + " konnte nicht "
                        + (added ? "vergeben" : "entfernt") + " werden: " + error.getMessage()));
    }

    // Sucht den Eintrag zu einem Emoji (Unicode-Variationszeichen werden ignoriert, z. B. bei ⛏️)
    private static RoleEntry findEntry(Guild guild, String formattedEmoji) {
        String wanted = normalize(formattedEmoji);
        for (RoleEntry entry : PanelConfig.roleEntries(guild.getId())) {
            if (normalize(entry.emoji()).equals(wanted)) return entry;
        }
        return null;
    }

    /** Vergleichbare Form eines Emojis (ohne Unicode-Variationszeichen). */
    public static String normalize(String emoji) {
        return emoji.replace("️", "").trim();
    }

    // Sucht eine Rolle; gibt null zurück, wenn die ID fehlt oder ungültig ist
    private static Role findRole(Guild guild, String roleId) {
        try {
            return guild.getRoleById(roleId);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Speichern der Panel-Nachrichten (Datenbank des jeweiligen Servers, Tabelle role_panels)
    // ------------------------------------------------------------------

    // Server-ID -> IDs der Rollen-Panel-Nachrichten (beim ersten Zugriff aus der Datenbank geladen)
    private static final Map<String, Set<String>> PANEL_IDS = new ConcurrentHashMap<>();

    private static Set<String> panels(String guildId) {
        return PANEL_IDS.computeIfAbsent(guildId, id -> {
            Set<String> ids = ConcurrentHashMap.newKeySet();
            try (Statement st = SQ_LITE_Database.connection(id).createStatement();
                 ResultSet rs = st.executeQuery("SELECT message_id FROM role_panels")) {
                while (rs.next()) {
                    ids.add(rs.getString(1));
                }
            } catch (SQLException e) {
                System.err.println("[RolePanel] Panels konnten nicht geladen werden: " + e.getMessage());
            }
            return ids;
        });
    }

    private static boolean isPanel(String guildId, String messageId) {
        return panels(guildId).contains(messageId);
    }

    /** Merkt sich eine Nachricht als Rollen-Panel (damit Reaktionen darauf Rollen vergeben). */
    public static synchronized void registerPanel(String guildId, String messageId) {
        if (!panels(guildId).add(messageId)) return; // schon bekannt
        String sql = "INSERT OR IGNORE INTO role_panels (message_id) VALUES (?)";
        try (PreparedStatement ps = SQ_LITE_Database.connection(guildId).prepareStatement(sql)) {
            ps.setString(1, messageId);
            ps.executeUpdate();
        } catch (SQLException e) {
            System.err.println("[RolePanel] Panel konnte nicht gespeichert werden: " + e.getMessage());
        }
    }
}