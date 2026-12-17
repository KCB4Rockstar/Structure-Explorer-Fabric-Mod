package in.fellaguy.StructureExplorer.network;

import in.fellaguy.StructureExplorer.StructureExplorer;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot.InstanceData;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

// 1.20.1 has no CustomPacketPayload, so each packet is a channel ID plus write/read methods
public final class ExplorerPayloads {
    private ExplorerPayloads() {}

    private static ResourceLocation id(String path) {
        return new ResourceLocation(StructureExplorer.MODID, path);
    }

    // S2C: open (or refresh) the explorer GUI with a full data snapshot
    public record OpenScreen(ExplorerSnapshot snapshot, GuiTarget target) {
        public static final ResourceLocation ID = id("open_screen");

        public void write(FriendlyByteBuf buf) {
            snapshot.write(buf);
            target.write(buf);
        }

        public static OpenScreen read(FriendlyByteBuf buf) {
            return new OpenScreen(ExplorerSnapshot.read(buf), GuiTarget.read(buf));
        }
    }

    // S2C: instances of one structure for one player (reply to RequestInstances)
    public record Instances(UUID player, ResourceLocation structure, List<InstanceData> instances) {
        public static final ResourceLocation ID = id("instances");

        public void write(FriendlyByteBuf buf) {
            buf.writeUUID(player);
            buf.writeResourceLocation(structure);
            buf.writeVarInt(instances.size());
            for (InstanceData i : instances) i.write(buf);
        }

        public static Instances read(FriendlyByteBuf buf) {
            UUID player = buf.readUUID();
            ResourceLocation structure = buf.readResourceLocation();
            int n = buf.readVarInt();
            List<InstanceData> list = new ArrayList<>(n);
            for (int i = 0; i < n; i++) list.add(InstanceData.read(buf));
            return new Instances(player, structure, list);
        }
    }

    // S2C: structures the player is currently inside (same check as /explorer here), sent before each snapshot
    public record Location(List<ResourceLocation> structures) {
        public static final ResourceLocation ID = id("location");

        public void write(FriendlyByteBuf buf) {
            buf.writeVarInt(structures.size());
            for (ResourceLocation s : structures) buf.writeResourceLocation(s);
        }

        public static Location read(FriendlyByteBuf buf) {
            int n = buf.readVarInt();
            List<ResourceLocation> list = new ArrayList<>(n);
            for (int i = 0; i < n; i++) list.add(buf.readResourceLocation());
            return new Location(list);
        }
    }

    // C2S: client asks for a snapshot (keybind, refresh button)
    public record RequestScreen(GuiTarget target) {
        public static final ResourceLocation ID = id("request_screen");

        public void write(FriendlyByteBuf buf) {
            target.write(buf);
        }

        public static RequestScreen read(FriendlyByteBuf buf) {
            return new RequestScreen(GuiTarget.read(buf));
        }
    }

    // C2S: client asks for a player's instances of a structure (OP, or the player themselves)
    public record RequestInstances(UUID player, ResourceLocation structure) {
        public static final ResourceLocation ID = id("request_instances");

        public void write(FriendlyByteBuf buf) {
            buf.writeUUID(player);
            buf.writeResourceLocation(structure);
        }

        public static RequestInstances read(FriendlyByteBuf buf) {
            return new RequestInstances(buf.readUUID(), buf.readResourceLocation());
        }
    }

    // C2S: client asks the server to post one of a player's instances in chat
    public record ShareInstance(UUID player, ResourceLocation structure, BlockPos pos) {
        public static final ResourceLocation ID = id("share_instance");

        public void write(FriendlyByteBuf buf) {
            buf.writeUUID(player);
            buf.writeResourceLocation(structure);
            buf.writeBlockPos(pos);
        }

        public static ShareInstance read(FriendlyByteBuf buf) {
            return new ShareInstance(buf.readUUID(), buf.readResourceLocation(), buf.readBlockPos());
        }
    }

    // C2S: client preferences, sent on join and whenever they change
    public record ClientPrefs(boolean openGuiForCommands) {
        public static final ResourceLocation ID = id("client_prefs");

        public void write(FriendlyByteBuf buf) {
            buf.writeBoolean(openGuiForCommands);
        }

        public static ClientPrefs read(FriendlyByteBuf buf) {
            return new ClientPrefs(buf.readBoolean());
        }
    }
}
