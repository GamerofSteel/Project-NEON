package Linking;

import Connect.ConnectHub;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.requests.restaction.order.RoleOrderAction;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Rang-Rollen wie in Minecraft aussehen lassen:
 *  - Farbe aus dem LuckPerms-Präfix (oder meta "discord-color")
 *  - in der Mitgliederliste getrennt anzeigen (hoist)
 *  - Reihenfolge nach LuckPerms-Gewicht: höchster Rang oben
 * Die Rang-Zuordnung wird dabei auch nach Gewicht sortiert – damit weiß RoleSync, welcher Rang der höchste ist.
 *
 * Läuft automatisch, wenn sich ein Minecraft-Server mit Plugin verbindet, und beim Abschließen der Ränge im Assistenten.
 * Braucht das Plugin NEON-Connect (ab 0.2.1) mit LuckPerms. Rollen über der Bot-Rolle werden nicht angefasst.
 */
public final class RankStyle {

    private RankStyle() { }

    /** @return Ergebniszeilen (leer, wenn es nichts zu tun gab) */
    public static synchronized List<String> apply(Guild guild) {
        List<String> results = new ArrayList<>();
        String gid = guild.getId();
        Map<String, ConnectHub.GroupInfo> info = ConnectHub.luckPermsGroupInfo(gid);
        if (info.isEmpty()) return results; // kein Plugin/LuckPerms verbunden

        // 1. Zuordnung nach Gewicht sortieren (höchster zuerst)
        List<String> byWeight = new ArrayList<>(info.keySet());
        // Gleiches Gewicht (z. B. nie gesetzt): "default" immer ganz unten, sonst alphabetisch
        byWeight.sort(Comparator.comparingInt((String g) -> info.get(g).weight()).reversed()
                .thenComparing(g -> g.equals("default"))
                .thenComparing(g -> g));
        RoleSync.sortRanks(gid, byWeight);

        // 2. Rollen in Gewichts-Reihenfolge einsammeln (nur die, die der Bot bearbeiten darf)
        Map<String, String> mapping = RoleSync.rankMapping(gid);
        List<Role> rolesHighestFirst = new ArrayList<>();
        for (Map.Entry<String, String> entry : mapping.entrySet()) {
            Role role = guild.getRoleById(entry.getValue());
            if (role == null) continue;
            if (!guild.getSelfMember().canInteract(role)) {
                results.add("⚠️ " + role.getAsMention() + " steht über meiner Rolle – Farbe/Reihenfolge nicht änderbar");
                continue;
            }
            if (!rolesHighestFirst.contains(role)) rolesHighestFirst.add(role);

            // 3. Farbe + getrennt anzeigen
            ConnectHub.GroupInfo group = info.get(entry.getKey());
            Integer color = group == null ? null : group.color();
            boolean colorChange = color != null && role.getColorRaw() != color;
            if (colorChange || !role.isHoisted()) {
                // Nacheinander (complete) statt gleichzeitig – sonst stören sich Bearbeiten und Sortieren
                try {
                    var manager = role.getManager().setHoisted(true);
                    if (colorChange) manager = manager.setColor(color);
                    manager.reason("Rang-Rollen wie in Minecraft").complete();
                    if (colorChange) results.add("🎨 " + role.getAsMention() + " → `#" + String.format("%06X", color) + "`");
                } catch (Exception e) {
                    // Zur Eingrenzung: geht es ohne Farbe? Dann liegt es an der Farbe, nicht an den Rechten
                    String reason = e.getMessage();
                    boolean hoistOnly = false;
                    if (colorChange) {
                        try {
                            role.getManager().setHoisted(true).complete();
                            hoistOnly = true;
                        } catch (Exception ignored) { }
                    }
                    System.err.println("[RankStyle] " + role.getName() + ": " + reason
                            + (hoistOnly ? " (nur die Farbe ging nicht, getrennt anzeigen klappt)" : ""));
                    results.add("⚠️ " + role.getAsMention() + ": " + (hoistOnly
                            ? "Farbe konnte nicht gesetzt werden (" + reason + ")"
                            : "nicht bearbeitbar (" + reason + ") – braucht das Recht **Rollen verwalten** und meine Rolle darüber"));
                }
            }
        }

        // 4. Reihenfolge: die Rang-Rollen tauschen untereinander die Plätze, höchster Rang auf den obersten Platz
        if (rolesHighestFirst.size() > 1) {
            RoleOrderAction order = guild.modifyRolePositions(false); // Index 0 = oberste Rolle
            List<Role> current = new ArrayList<>(order.getCurrentOrder());
            List<Integer> slots = new ArrayList<>();
            for (int i = 0; i < current.size(); i++) {
                if (rolesHighestFirst.contains(current.get(i))) slots.add(i);
            }
            boolean changed = false;
            for (int k = 0; k < slots.size(); k++) {
                int slot = slots.get(k);
                Role wanted = rolesHighestFirst.get(k);
                Role there = current.get(slot);
                if (there.equals(wanted)) continue;
                int from = current.indexOf(wanted);
                order.selectPosition(slot).swapPosition(from);
                current.set(from, there);
                current.set(slot, wanted);
                changed = true;
            }
            if (changed) {
                order.queue(
                        ok -> System.out.println("[RankStyle] " + guild.getName() + ": Rang-Rollen sortiert"),
                        err -> System.err.println("[RankStyle] Sortieren fehlgeschlagen: " + err.getMessage()));
                results.add("↕️ Rang-Rollen nach Gewicht sortiert (höchster oben)");
            }
        }
        if (!results.isEmpty()) System.out.println("[RankStyle] " + guild.getName() + ": " + results.size() + " Änderung(en)");
        return results;
    }
}