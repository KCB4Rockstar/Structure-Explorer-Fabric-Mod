package in.fellaguy.StructureExplorer.network;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

// Everything the client GUI needs, sent in one packet when the GUI opens or refreshes.
// Structures are referenced by their index in `structures` to keep the packet small.
// Coordinates are only included for the viewer's own instances; other players' instances
// are requested on demand (granted to OPs, or to everyone if the server config allows it).
public record ExplorerSnapshot(
    UUID viewer,
    boolean viewerIsOp,
    boolean viewerSeesAllInstances,
    boolean trackInstances,
    boolean monthDayYear,
    List<StructureEntry> structures,
    List<PlayerEntry> players,
    List<InstanceGroup> viewerInstances
) {

    // inRegistry=false for structures that were discovered but whose mod/datapack is no longer loaded
    public record StructureEntry(Identifier id, Component name, boolean inRegistry) {}

    public record PlayerEntry(UUID uuid, String name, boolean online, List<Discovery> discoveries) {}

    // firstFound: epoch millis of the earliest recorded instance, or -1 if unknown
    public record Discovery(int structure, long firstFound, int instanceCount) {}

    // origin may be null (legacy records), timestamp -1 if unknown
    public record InstanceData(BlockPos origin, long timestamp) {
        public void write(RegistryFriendlyByteBuf buf) {
            buf.writeBoolean(origin != null);
            if (origin != null) buf.writeBlockPos(origin);
            buf.writeVarLong(timestamp + 1);
        }

        public static InstanceData read(RegistryFriendlyByteBuf buf) {
            BlockPos origin = buf.readBoolean() ? buf.readBlockPos() : null;
            long ts = buf.readVarLong() - 1;
            return new InstanceData(origin, ts);
        }
    }

    public record InstanceGroup(int structure, List<InstanceData> instances) {}

    public void write(RegistryFriendlyByteBuf buf) {
        buf.writeUUID(viewer);
        buf.writeBoolean(viewerIsOp);
        buf.writeBoolean(viewerSeesAllInstances);
        buf.writeBoolean(trackInstances);
        buf.writeBoolean(monthDayYear);

        buf.writeVarInt(structures.size());
        for (StructureEntry s : structures) {
            buf.writeIdentifier(s.id());
            ComponentSerialization.STREAM_CODEC.encode(buf, s.name());
            buf.writeBoolean(s.inRegistry());
        }

        buf.writeVarInt(players.size());
        for (PlayerEntry p : players) {
            buf.writeUUID(p.uuid());
            buf.writeUtf(p.name(), 64);
            buf.writeBoolean(p.online());
            buf.writeVarInt(p.discoveries().size());
            for (Discovery d : p.discoveries()) {
                buf.writeVarInt(d.structure());
                buf.writeVarLong(d.firstFound() + 1);
                buf.writeVarInt(d.instanceCount());
            }
        }

        buf.writeVarInt(viewerInstances.size());
        for (InstanceGroup g : viewerInstances) {
            buf.writeVarInt(g.structure());
            buf.writeVarInt(g.instances().size());
            for (InstanceData i : g.instances()) i.write(buf);
        }
    }

    public static ExplorerSnapshot read(RegistryFriendlyByteBuf buf) {
        UUID viewer = buf.readUUID();
        boolean isOp = buf.readBoolean();
        boolean seesAll = buf.readBoolean();
        boolean track = buf.readBoolean();
        boolean mdy = buf.readBoolean();

        int sCount = buf.readVarInt();
        List<StructureEntry> structures = new ArrayList<>(sCount);
        for (int i = 0; i < sCount; i++) {
            Identifier id = buf.readIdentifier();
            Component name = ComponentSerialization.STREAM_CODEC.decode(buf);
            boolean inReg = buf.readBoolean();
            structures.add(new StructureEntry(id, name, inReg));
        }

        int pCount = buf.readVarInt();
        List<PlayerEntry> players = new ArrayList<>(pCount);
        for (int i = 0; i < pCount; i++) {
            UUID uuid = buf.readUUID();
            String name = buf.readUtf(64);
            boolean online = buf.readBoolean();
            int dCount = buf.readVarInt();
            List<Discovery> discoveries = new ArrayList<>(dCount);
            for (int j = 0; j < dCount; j++) {
                int structure = buf.readVarInt();
                long first = buf.readVarLong() - 1;
                int count = buf.readVarInt();
                discoveries.add(new Discovery(structure, first, count));
            }
            players.add(new PlayerEntry(uuid, name, online, discoveries));
        }

        int gCount = buf.readVarInt();
        List<InstanceGroup> groups = new ArrayList<>(gCount);
        for (int i = 0; i < gCount; i++) {
            int structure = buf.readVarInt();
            int iCount = buf.readVarInt();
            List<InstanceData> list = new ArrayList<>(iCount);
            for (int j = 0; j < iCount; j++) list.add(InstanceData.read(buf));
            groups.add(new InstanceGroup(structure, list));
        }

        return new ExplorerSnapshot(viewer, isOp, seesAll, track, mdy, structures, players, groups);
    }
}
