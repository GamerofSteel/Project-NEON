package Linking;

import Datenbanken.*;
import Logs.OwnerAlert;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Gleicht regelmäßig die LuckPerms-Gruppen mit den Discord-Rollen ab – auf jedem Discord-Server einzeln:
 *  - Die Verknüpfungen kommen aus der Datenbank DIESES Servers (jeder Server hat seine eigene).
 *  - Die Gruppen kommen aus der LuckPerms-Datenbank DIESES Servers (/setup start → ⛏️ Minecraft → LuckPerms)
 *    oder – ohne Datenbank-Zugang – über das Plugin NEON-Connect (LuckPerms auf dem Minecraft-Server).
 *  - Mit dem Plugin kommen Rang-Änderungen zusätzlich SOFORT (applyGroups), der Durchlauf hier ist dann nur die Absicherung.
 *  - Welche Gruppe welche Rolle gibt, steht in der Rang-Zuordnung DIESES Servers (/setup start → ⛏️ Minecraft → Ränge).
 *  - Die "Linked"-Rolle (/setup start → ⛏️ Minecraft) bekommt jeder mit verknüpftem Account.
 * Minecraft bestimmt: Gruppe weg -> Rolle weg, Gruppe da -> Rolle da.
 * Es werden NUR Rollen aus der Rang-Zuordnung und die Linked-Rolle angefasst, alle anderen bleiben unberührt.
 *
 * Optimiert für viele Server und Spieler (siehe Lasttest, src/test/java/LoadTest.java):
 *  - Mitglieder kommen aus dem Cache von JDA (MainBot: MemberCachePolicy.ALL) – KEINE Anfrage an Discord zum Nachschauen.
 *  - LuckPerms: EINE Abfrage pro Server für alle verknüpften Spieler (LuckPermsDatabase.getGroupsBatch).
 *  - An Discord geht nur etwas, wenn sich wirklich etwas ändert – und dann EINE Anfrage pro Mitglied
 *    (modifyMemberRoles), egal wie viele Rollen dazukommen oder wegfallen.
 *  - Es läuft immer nur ein Durchlauf gleichzeitig; dauert einer länger, wird der nächste nicht doppelt gestartet.
 */
public class RoleSync {

    // Wie oft alle verknüpften Spieler abgeglichen werden
    private static final long INTERVAL_MINUTES = 5;

    // Gespeichert als "gruppe=rollenId,gruppe=rollenId" (GuildSettings, frei wählbarer Name)
    private static final String RANKS_SETTING = "rank_mapping";

    /** Ergebnis des letzten Durchlaufs (z. B. für /stats). */
    public record Stats(long finishedAt, long durationMs, int guilds, int links, int changes, int notCached, int errors) {}

    private static volatile Stats lastStats;

    public static Stats lastStats() {
        return lastStats;
    }

    private final JDA jda;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "RoleSync");
        t.setDaemon(true);
        return t;
    });

    public RoleSync(JDA jda) {
        this.jda = jda;
    }

    /** Startet den automatischen Abgleich. */
    public void start() {
        // scheduleWithFixedDelay: der nächste Durchlauf startet erst 5 Minuten NACH dem Ende des letzten
        scheduler.scheduleWithFixedDelay(this::syncAll, 1, INTERVAL_MINUTES, TimeUnit.MINUTES);
        System.out.println("[RoleSync] gestartet (alle " + INTERVAL_MINUTES + " Minuten).");
    }

    // ------------------------------------------------------------------ Regelmäßiger Durchlauf

    // Alle Server nacheinander, jeweils mit den Verknüpfungen aus der Datenbank DIESES Servers
    private void syncAll() {
        long start = System.currentTimeMillis();
        int guilds = 0, links = 0, changes = 0, notCached = 0, errors = 0;

        for (Guild guild : jda.getGuilds()) {
            // Wichtig: Fehler abfangen, sonst stoppt der Timer für immer
            try {
                int[] result = syncGuild(guild);
                if (result == null) continue;
                guilds++;
                links += result[0];
                changes += result[1];
                notCached += result[2];
            } catch (Exception e) {
                errors++;
                System.err.println("[RoleSync] Fehler auf \"" + guild.getName() + "\": " + e.getMessage());
                OwnerAlert.exception("Rollen-Abgleich fehlgeschlagen", e, guild);
            }
        }

        long duration = System.currentTimeMillis() - start;
        lastStats = new Stats(System.currentTimeMillis(), duration, guilds, links, changes, notCached, errors);
        if (changes > 0 || duration > 30_000) {
            System.out.println("[RoleSync] " + guilds + " Server, " + links + " Verknüpfungen, " + changes
                    + " Änderung(en) in " + duration + " ms");
        }
    }

    /**
     * Gleicht alle verknüpften Mitglieder eines Servers ab.
     * @return {Verknüpfungen, Änderungen, nicht im Cache} oder null, wenn es auf dem Server nichts zu tun gibt
     */
    private int[] syncGuild(Guild guild) throws Exception {
        String gid = guild.getId();
        Map<String, String> ranks = rankMapping(gid);
        String linkedRoleId = GuildSettings.get(gid, GuildSettings.Key.LINKED_ROLE);
        if (ranks.isEmpty() && linkedRoleId == null) return null;

        List<SQ_LITE_Database.Link> links = SQ_LITE_Database.getAllLinks(gid);
        if (links.isEmpty()) return null;

        // Gruppen ALLER verknüpften Spieler mit einer Abfrage. Ist LuckPerms nicht erreichbar: Rang-Rollen nicht anfassen.
        Map<String, Set<String>> groups = null;
        if (!ranks.isEmpty()) {
            groups = loadGroups(guild, links.stream().map(SQ_LITE_Database.Link::uuid).toList());
        }

        int changes = 0, notCached = 0;
        for (SQ_LITE_Database.Link link : links) {
            Member member = guild.getMemberById(link.discordId());
            if (member == null) {
                notCached++; // nicht (mehr) auf dem Server
                continue;
            }
            Set<String> managed = managedRoles(ranks, linkedRoleId, groups != null);
            Set<String> wanted = wantedRoles(groups == null ? null : groups.getOrDefault(link.uuid(), Set.of()),
                    ranks, linkedRoleId, highestOnly(gid));
            if (applyRoles(guild, member, wanted, managed)) changes++;
        }
        return new int[]{links.size(), changes, notCached};
    }

    // ------------------------------------------------------------------ Einzelne Mitglieder (/verify, /unlink)

    /** Gleicht einen User auf einem Server ab (z. B. direkt nach /verify). */
    public void syncUser(Guild guild, String discordId, String uuid) {
        try {
            String gid = guild.getId();
            Map<String, String> ranks = rankMapping(gid);
            String linkedRoleId = GuildSettings.get(gid, GuildSettings.Key.LINKED_ROLE);
            if (ranks.isEmpty() && linkedRoleId == null) return;

            Set<String> groups = null;
            if (!ranks.isEmpty()) {
                Map<String, Set<String>> loaded = loadGroups(guild, List.of(uuid));
                if (loaded != null) groups = loaded.getOrDefault(uuid.toLowerCase(Locale.ROOT), loaded.getOrDefault(uuid, Set.of()));
            }
            Set<String> wanted = wantedRoles(groups, ranks, linkedRoleId, highestOnly(gid));
            Set<String> managed = managedRoles(ranks, linkedRoleId, groups != null);
            withMember(guild, discordId, member -> applyRoles(guild, member, wanted, managed));
        } catch (Exception e) {
            System.err.println("[RoleSync] Fehler auf \"" + guild.getName() + "\": " + e.getMessage());
        }
    }

    /**
     * Gruppen der Spieler: zuerst aus der LuckPerms-Datenbank (wenn eingetragen), sonst über das Plugin.
     * @return null, wenn keine Quelle erreichbar ist (dann werden Rang-Rollen NICHT angefasst)
     */
    private static Map<String, Set<String>> loadGroups(Guild guild, List<String> uuids) {
        String gid = guild.getId();
        if (LuckPermsDatabase.isConfigured(gid)) {
            try {
                return LuckPermsDatabase.getGroupsBatch(gid, uuids);
            } catch (Exception e) {
                System.err.println("[RoleSync] " + guild.getName() + ": LuckPerms nicht erreichbar: " + e.getMessage());
                // höchstens einmal pro Stunde je Server (Spamschutz in OwnerAlert)
                OwnerAlert.error("LuckPerms-Datenbank nicht erreichbar", e.getMessage(), guild);
            }
        }
        if (Connect.ConnectHub.hasLuckPerms(gid)) {
            try {
                return Connect.ConnectHub.playerGroups(gid, uuids);
            } catch (Exception e) {
                System.err.println("[RoleSync] " + guild.getName() + ": Gruppen über das Plugin nicht lesbar: " + e.getMessage());
            }
        }
        return null;
    }

    /**
     * Sofort-Abgleich, wenn das Plugin eine Rang-Änderung meldet (LuckPerms-Ereignis).
     * Tut nichts, wenn der Spieler nicht verknüpft ist.
     */
    public static void applyGroups(Guild guild, String uuid, Set<String> groups) {
        String gid = guild.getId();
        Map<String, String> ranks = rankMapping(gid);
        String linkedRoleId = GuildSettings.get(gid, GuildSettings.Key.LINKED_ROLE);
        if (ranks.isEmpty() && linkedRoleId == null) return;

        Optional<SQ_LITE_Database.Link> link = SQ_LITE_Database.getLinkByUuid(gid, uuid);
        if (link.isEmpty()) return;

        Set<String> wanted = wantedRoles(groups, ranks, linkedRoleId, highestOnly(gid));
        Set<String> managed = managedRoles(ranks, linkedRoleId, true);
        withMember(guild, link.get().discordId(), member -> {
            if (applyRoles(guild, member, wanted, managed)) {
                System.out.println("[RoleSync] Live: " + member.getUser().getName() + " → " + groups);
            }
        });
    }

    /** Entfernt alle synchronisierten Rollen inkl. "Linked" auf einem Server (z. B. nach /unlink). */
    public void removeSyncedRoles(Guild guild, String discordId) {
        Set<String> managed = managedRoles(rankMapping(guild.getId()),
                GuildSettings.get(guild.getId(), GuildSettings.Key.LINKED_ROLE), true);
        withMember(guild, discordId, member -> applyRoles(guild, member, Set.of(), managed));
    }

    // Mitglied aus dem Cache, nur falls es dort fehlt per Anfrage
    private static void withMember(Guild guild, String discordId, java.util.function.Consumer<Member> action) {
        Member cached = guild.getMemberById(discordId);
        if (cached != null) {
            action.accept(cached);
            return;
        }
        guild.retrieveMemberById(discordId).queue(action, err -> { /* User ist nicht auf diesem Server */ });
    }

    // ------------------------------------------------------------------ Welche Rollen?

    /**
     * Rollen, die ein Spieler haben soll.
     * @param groups LuckPerms-Gruppen des Spielers, null = LuckPerms nicht verfügbar (dann nur die Linked-Rolle)
     */
    public static Set<String> wantedRoles(Set<String> groups, Map<String, String> ranks, String linkedRoleId) {
        return wantedRoles(groups, ranks, linkedRoleId, false);
    }

    /**
     * @param highestOnly true = nur die Rolle des HÖCHSTEN Rangs (Reihenfolge der Rang-Zuordnung, höchster zuerst).
     *                    Wer von default zu vip aufsteigt, verliert dann die Default-Rolle.
     */
    public static Set<String> wantedRoles(Set<String> groups, Map<String, String> ranks, String linkedRoleId, boolean highestOnly) {
        Set<String> wanted = new HashSet<>();
        if (linkedRoleId != null) wanted.add(linkedRoleId);
        if (groups != null) {
            for (Map.Entry<String, String> rank : ranks.entrySet()) { // höchster Rang zuerst
                if (!groups.contains(rank.getKey())) continue;
                wanted.add(rank.getValue());
                if (highestOnly) break;
            }
        }
        return wanted;
    }

    /** Nur den höchsten Rang als Rolle geben? (Standard: ja; "rank_mode" = "all" für alle Ränge) */
    public static boolean highestOnly(String guildId) {
        return !"all".equals(GuildSettings.getRaw(guildId, "rank_mode"));
    }

    /** Rang-Zuordnung neu sortieren: höchster Rang zuerst (Reihenfolge = Gewicht aus LuckPerms). */
    public static void sortRanks(String guildId, List<String> groupsHighestFirst) {
        Map<String, String> old = rankMapping(guildId);
        Map<String, String> sorted = new LinkedHashMap<>();
        for (String group : groupsHighestFirst) {
            if (old.containsKey(group)) sorted.put(group, old.get(group));
        }
        sorted.putAll(old); // Gruppen ohne Gewicht hinten anhängen (putAll ändert vorhandene Reihenfolge nicht)
        saveRanks(guildId, sorted);
    }

    /**
     * Rollen, die der Sync anfassen darf. Rang-Rollen nur, wenn die Gruppen bekannt sind
     * (sonst würde ein LuckPerms-Ausfall allen die Ränge wegnehmen).
     */
    public static Set<String> managedRoles(Map<String, String> ranks, String linkedRoleId, boolean groupsKnown) {
        Set<String> managed = new HashSet<>();
        if (linkedRoleId != null) managed.add(linkedRoleId);
        if (groupsKnown) managed.addAll(ranks.values());
        return managed;
    }

    /**
     * Gibt bzw. entfernt Rollen – mit EINER Anfrage und nur, wenn sich etwas ändert.
     * @return true, wenn eine Änderung an Discord geschickt wurde
     */
    private static boolean applyRoles(Guild guild, Member member, Set<String> wantedRoles, Set<String> managedRoles) {
        if (managedRoles.isEmpty()) return false;

        List<Role> add = new ArrayList<>();
        List<Role> remove = new ArrayList<>();
        Member self = guild.getSelfMember();
        for (String roleId : managedRoles) {
            Role role = guild.getRoleById(roleId);
            if (role == null || !self.canInteract(role)) continue; // gelöscht oder über der Bot-Rolle (/setup check)

            boolean has = member.getRoles().contains(role);
            boolean should = wantedRoles.contains(roleId);
            if (should && !has) add.add(role);
            else if (!should && has) remove.add(role);
        }
        if (add.isEmpty() && remove.isEmpty()) return false;

        guild.modifyMemberRoles(member, add, remove).reason("Minecraft-Rang-Sync").queue(null,
                err -> System.err.println("[RoleSync] Rollen von " + member.getUser().getName()
                        + " konnten nicht geändert werden: " + err.getMessage()));
        return true;
    }

    // ------------------------------------------------------------------
    // Rang-Zuordnung pro Server (LuckPerms-Gruppe -> Discord-Rolle), gesetzt im Assistenten (⛏️ Minecraft → Ränge)
    // ------------------------------------------------------------------

    /** Rang-Zuordnung eines Servers: LuckPerms-Gruppe (klein) -> Rollen-ID. */
    public static Map<String, String> rankMapping(String guildId) {
        Map<String, String> map = new LinkedHashMap<>();
        String raw = GuildSettings.getRaw(guildId, RANKS_SETTING);
        if (raw == null || raw.isBlank()) return map; // noch nicht eingestellt / bewusst leer
        for (String entry : raw.split(",")) {
            int eq = entry.indexOf('=');
            if (eq > 0) map.put(entry.substring(0, eq), entry.substring(eq + 1));
        }
        return map;
    }

    /** Setzt bzw. ändert die Rolle für eine LuckPerms-Gruppe. */
    public static void setRank(String guildId, String group, String roleId) {
        Map<String, String> map = rankMapping(guildId);
        map.put(normalizeGroup(group), roleId);
        saveRanks(guildId, map);
    }

    /** Entfernt eine LuckPerms-Gruppe aus der Zuordnung. Gibt false zurück, wenn sie nicht drin war. */
    public static boolean removeRank(String guildId, String group) {
        Map<String, String> map = rankMapping(guildId);
        if (map.remove(normalizeGroup(group)) == null) return false;
        saveRanks(guildId, map);
        return true;
    }

    /** Leert die Rang-Zuordnung. */
    public static void clearRanks(String guildId) {
        GuildSettings.setRaw(guildId, RANKS_SETTING, "");
    }

    /** LuckPerms-Gruppennamen sind klein und ohne Leerzeichen. */
    public static String normalizeGroup(String group) {
        return group.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_\\-.]", "");
    }

    private static void saveRanks(String guildId, Map<String, String> map) {
        String raw = map.entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining(","));
        GuildSettings.setRaw(guildId, RANKS_SETTING, raw);
    }
}