package in.fellaguy.StructureExplorer.network;

import in.fellaguy.StructureExplorer.StructureExplorer;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot.InstanceData;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class ExplorerPayloads {
    private ExplorerPayloads() {}

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> payloadType(String path) {
        return new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath(StructureExplorer.MODID, path));
    }

    // S2C: open (or refresh) the explorer GUI with a full data snapshot
    public record OpenScreen(ExplorerSnapshot snapshot, GuiTarget target) implements CustomPacketPayload {
        public static final Type<OpenScreen> TYPE = payloadType("open_screen");
        public static final StreamCodec<RegistryFriendlyByteBuf, OpenScreen> CODEC =
            StreamCodec.ofMember(OpenScreen::write, OpenScreen::read);

        private void write(RegistryFriendlyByteBuf buf) {
            snapshot.write(buf);
            target.write(buf);
        }

        private static OpenScreen read(RegistryFriendlyByteBuf buf) {
            return new OpenScreen(ExplorerSnapshot.read(buf), GuiTarget.read(buf));
        }

        @Override
        public Type<OpenScreen> type() {
            return TYPE;
        }
    }

    // S2C: instances of one structure for one player (reply to RequestInstances)
    public record Instances(UUID player, Identifier structure, List<InstanceData> instances) implements CustomPacketPayload {
        public static final Type<Instances> TYPE = payloadType("instances");
        public static final StreamCodec<RegistryFriendlyByteBuf, Instances> CODEC =
            StreamCodec.ofMember(Instances::write, Instances::read);

        private void write(RegistryFriendlyByteBuf buf) {
            buf.writeUUID(player);
            buf.writeIdentifier(structure);
            buf.writeVarInt(instances.size());
            for (InstanceData i : instances) i.write(buf);
        }

        private static Instances read(RegistryFriendlyByteBuf buf) {
            UUID player = buf.readUUID();
            Identifier structure = buf.readIdentifier();
            int n = buf.readVarInt();
            List<InstanceData> list = new ArrayList<>(n);
            for (int i = 0; i < n; i++) list.add(InstanceData.read(buf));
            return new Instances(player, structure, list);
        }

        @Override
        public Type<Instances> type() {
            return TYPE;
        }
    }

    // S2C: structures the player is currently inside (same check as /explorer here), sent before each snapshot
    public record Location(List<Identifier> structures) implements CustomPacketPayload {
        public static final Type<Location> TYPE = payloadType("location");
        public static final StreamCodec<RegistryFriendlyByteBuf, Location> CODEC =
            StreamCodec.ofMember((p, buf) -> {
                buf.writeVarInt(p.structures.size());
                for (Identifier s : p.structures) buf.writeIdentifier(s);
            }, buf -> {
                int n = buf.readVarInt();
                List<Identifier> list = new ArrayList<>(n);
                for (int i = 0; i < n; i++) list.add(buf.readIdentifier());
                return new Location(list);
            });

        @Override
        public Type<Location> type() {
            return TYPE;
        }
    }

    // C2S: client asks for a snapshot (keybind, refresh button)
    public record RequestScreen(GuiTarget target) implements CustomPacketPayload {
        public static final Type<RequestScreen> TYPE = payloadType("request_screen");
        public static final StreamCodec<RegistryFriendlyByteBuf, RequestScreen> CODEC =
            StreamCodec.ofMember((p, buf) -> p.target.write(buf), buf -> new RequestScreen(GuiTarget.read(buf)));

        @Override
        public Type<RequestScreen> type() {
            return TYPE;
        }
    }

    // C2S: client asks for a player's instances of a structure (OP, or the player themselves)
    public record RequestInstances(UUID player, Identifier structure) implements CustomPacketPayload {
        public static final Type<RequestInstances> TYPE = payloadType("request_instances");
        public static final StreamCodec<RegistryFriendlyByteBuf, RequestInstances> CODEC =
            StreamCodec.ofMember((p, buf) -> {
                buf.writeUUID(p.player);
                buf.writeIdentifier(p.structure);
            }, buf -> new RequestInstances(buf.readUUID(), buf.readIdentifier()));

        @Override
        public Type<RequestInstances> type() {
            return TYPE;
        }
    }

    // C2S: client asks the server to post one of a player's instances in chat
    public record ShareInstance(UUID player, Identifier structure, BlockPos pos) implements CustomPacketPayload {
        public static final Type<ShareInstance> TYPE = payloadType("share_instance");
        public static final StreamCodec<RegistryFriendlyByteBuf, ShareInstance> CODEC =
            StreamCodec.ofMember((p, buf) -> {
                buf.writeUUID(p.player);
                buf.writeIdentifier(p.structure);
                buf.writeBlockPos(p.pos);
            }, buf -> new ShareInstance(buf.readUUID(), buf.readIdentifier(), buf.readBlockPos()));

        @Override
        public Type<ShareInstance> type() {
            return TYPE;
        }
    }

    // C2S: client preferences, sent on join and whenever they change
    public record ClientPrefs(boolean openGuiForCommands) implements CustomPacketPayload {
        public static final Type<ClientPrefs> TYPE = payloadType("client_prefs");
        public static final StreamCodec<RegistryFriendlyByteBuf, ClientPrefs> CODEC =
            StreamCodec.ofMember((p, buf) -> buf.writeBoolean(p.openGuiForCommands), buf -> new ClientPrefs(buf.readBoolean()));

        @Override
        public Type<ClientPrefs> type() {
            return TYPE;
        }
    }
}
