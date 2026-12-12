package in.fellaguy.StructureExplorer.fabric.client;

import in.fellaguy.StructureExplorer.network.ExplorerSnapshot;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot.Discovery;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot.InstanceData;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot.InstanceGroup;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot.PlayerEntry;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot.StructureEntry;
import net.minecraft.resources.ResourceLocation;

import java.util.*;

// Client-side indexes built once from a snapshot, so the screen can filter/sort cheaply every frame.
final class ExplorerData {
    record RecentEvent(UUID player, int structure, long time) {}

    final ExplorerSnapshot snapshot;
    final List<StructureEntry> structures;
    final List<PlayerEntry> players;
    final Map<UUID, PlayerEntry> playersById = new HashMap<>();
    final Map<ResourceLocation, Integer> structureIndex = new HashMap<>();
    // player -> (structure index -> discovery)
    final Map<UUID, Map<Integer, Discovery>> discoveries = new HashMap<>();
    // structure index -> discoverers, earliest first (unknown dates last)
    final List<List<UUID>> discoverers = new ArrayList<>();
    final List<String> namespaces;
    final Map<String, Integer> registryCountByNamespace = new HashMap<>();
    final int registryCount;
    final List<RecentEvent> recent = new ArrayList<>();
    final Map<Integer, List<InstanceData>> viewerInstances = new HashMap<>();
    // lowercase "display name + id" for searching
    final List<String> searchKeys = new ArrayList<>();
    final Map<UUID, Integer> firstDiscoveries = new HashMap<>();

    ExplorerData(ExplorerSnapshot snapshot) {
        this.snapshot = snapshot;
        this.structures = snapshot.structures();
        this.players = snapshot.players();

        Set<String> ns = new TreeSet<>();
        int regCount = 0;
        for (int i = 0; i < structures.size(); i++) {
            StructureEntry s = structures.get(i);
            structureIndex.put(s.id(), i);
            discoverers.add(new ArrayList<>());
            searchKeys.add((s.name().getString() + " " + s.id()).toLowerCase(Locale.ROOT));
            ns.add(s.id().getNamespace());
            if (s.inRegistry()) {
                regCount++;
                registryCountByNamespace.merge(s.id().getNamespace(), 1, Integer::sum);
            }
        }
        this.registryCount = regCount;

        List<String> nsList = new ArrayList<>(ns);
        if (nsList.remove("minecraft")) nsList.add(0, "minecraft");
        this.namespaces = List.copyOf(nsList);

        for (PlayerEntry p : players) {
            playersById.put(p.uuid(), p);
            Map<Integer, Discovery> map = new HashMap<>();
            for (Discovery d : p.discoveries()) {
                map.put(d.structure(), d);
                discoverers.get(d.structure()).add(p.uuid());
                if (d.firstFound() > 0) recent.add(new RecentEvent(p.uuid(), d.structure(), d.firstFound()));
            }
            discoveries.put(p.uuid(), map);
        }

        for (int i = 0; i < discoverers.size(); i++) {
            int structure = i;
            discoverers.get(i).sort(Comparator
                .comparingLong((UUID u) -> {
                    long t = discovery(u, structure).firstFound();
                    return t < 0 ? Long.MAX_VALUE : t;
                })
                .thenComparing(u -> playersById.get(u).name(), String.CASE_INSENSITIVE_ORDER));
            List<UUID> list = discoverers.get(i);
            if (!list.isEmpty() && discovery(list.get(0), structure).firstFound() >= 0) {
                firstDiscoveries.merge(list.get(0), 1, Integer::sum);
            }
        }

        recent.sort(Comparator.comparingLong(RecentEvent::time).reversed());

        for (InstanceGroup g : snapshot.viewerInstances()) {
            viewerInstances.put(g.structure(), g.instances());
        }
    }

    UUID viewer() {
        return snapshot.viewer();
    }

    boolean isOp() {
        return snapshot.viewerIsOp();
    }

    String name(UUID uuid) {
        PlayerEntry p = playersById.get(uuid);
        return p != null ? p.name() : uuid.toString();
    }

    Map<Integer, Discovery> discoveriesOf(UUID uuid) {
        return discoveries.getOrDefault(uuid, Map.of());
    }

    Discovery discovery(UUID uuid, int structure) {
        return discoveriesOf(uuid).get(structure);
    }

    // Number of structures the player found, optionally limited to one namespace (null = all)
    int countFor(UUID uuid, String namespace) {
        if (namespace == null) return discoveriesOf(uuid).size();
        int n = 0;
        for (int idx : discoveriesOf(uuid).keySet()) {
            if (structures.get(idx).id().getNamespace().equals(namespace)) n++;
        }
        return n;
    }

    int totalFor(String namespace) {
        if (namespace == null) return registryCount;
        return registryCountByNamespace.getOrDefault(namespace, 0);
    }

    // Players sorted by discovery count (desc), then name
    List<PlayerEntry> leaderboard(String namespace) {
        List<PlayerEntry> list = new ArrayList<>(players);
        list.sort(Comparator.comparingInt((PlayerEntry p) -> countFor(p.uuid(), namespace)).reversed()
            .thenComparing(PlayerEntry::name, String.CASE_INSENSITIVE_ORDER));
        return list;
    }

    // 1-based rank with ties sharing a rank; 0 if the player has no discoveries
    int rank(UUID uuid, String namespace) {
        int mine = countFor(uuid, namespace);
        if (mine == 0) return 0;
        int better = 0;
        for (PlayerEntry p : players) {
            if (countFor(p.uuid(), namespace) > mine) better++;
        }
        return better + 1;
    }

    long lastActivity(UUID uuid) {
        long last = -1;
        for (Discovery d : discoveriesOf(uuid).values()) last = Math.max(last, d.firstFound());
        return last;
    }
}
