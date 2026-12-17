package in.fellaguy.StructureExplorer.fabric.network;

import in.fellaguy.StructureExplorer.PlayerStructureData;
import in.fellaguy.StructureExplorer.network.ExplorerGui;
import in.fellaguy.StructureExplorer.network.ExplorerPayloads.ClientPrefs;
import in.fellaguy.StructureExplorer.network.ExplorerPayloads.Instances;
import in.fellaguy.StructureExplorer.network.ExplorerPayloads.Location;
import in.fellaguy.StructureExplorer.network.ExplorerPayloads.OpenScreen;
import in.fellaguy.StructureExplorer.network.ExplorerPayloads.RequestInstances;
import in.fellaguy.StructureExplorer.network.ExplorerPayloads.RequestScreen;
import in.fellaguy.StructureExplorer.network.ExplorerPayloads.ShareInstance;
import in.fellaguy.StructureExplorer.network.GuiTarget;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

// Server side of the client GUI. Clients that have the mod send ClientPrefs on join;
// only those players get the GUI instead of chat output.
public final class ExplorerNetworking {
    private ExplorerNetworking() {}

    // Minimum ticks between snapshot requests from one player (snapshots can be large)
    private static final int REQUEST_COOLDOWN_TICKS = 10;
    // Minimum ticks between shared instance messages from one player
    private static final int SHARE_COOLDOWN_TICKS = 60;
    // 1.20.1 custom payload packets are capped at 1 MiB and cannot be split
    private static final int MAX_PAYLOAD_BYTES = 1048576;

    private static final Set<UUID> guiPlayers = new HashSet<>();
    private static final Map<UUID, Integer> lastRequestTick = new HashMap<>();
    private static final Map<UUID, Integer> lastShareTick = new HashMap<>();

    public static void init() {
        // 1.20.1 receivers run on the network thread: read the buffer there, act on the server thread
        ServerPlayNetworking.registerGlobalReceiver(ClientPrefs.ID, (server, player, handler, buf, sender) -> {
            ClientPrefs payload = ClientPrefs.read(buf);
            server.execute(() -> {
                if (payload.openGuiForCommands()) guiPlayers.add(player.getUUID());
                else guiPlayers.remove(player.getUUID());
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(RequestScreen.ID, (server, player, handler, buf, sender) -> {
            RequestScreen payload = RequestScreen.read(buf);
            server.execute(() -> {
                int now = server.getTickCount();
                Integer last = lastRequestTick.get(player.getUUID());
                if (last != null && now - last < REQUEST_COOLDOWN_TICKS) return;
                lastRequestTick.put(player.getUUID(), now);
                if (!sendScreen(player, payload.target())) {
                    player.sendSystemMessage(Component.literal(
                        "Too much data for the Structure Explorer GUI on this server, use the /explorer commands instead")
                        .withStyle(ChatFormatting.RED), true);
                }
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(RequestInstances.ID, (server, player, handler, buf, sender) -> {
            RequestInstances payload = RequestInstances.read(buf);
            server.execute(() -> {
                // Same rule as /explorer playerinstances: OPs, or everyone if the server config allows it
                if (!player.getUUID().equals(payload.player()) && !ExplorerGui.canViewOthersInstances(player)) return;
                PlayerStructureData data = PlayerStructureData.get(server);
                Instances reply = new Instances(
                    payload.player(),
                    payload.structure(),
                    ExplorerGui.toInstanceData(data.getInstances(payload.player(), payload.structure()))
                );
                FriendlyByteBuf out = PacketByteBufs.create();
                reply.write(out);
                ServerPlayNetworking.send(player, Instances.ID, out);
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(ShareInstance.ID, (server, player, handler, buf, sender) -> {
            ShareInstance payload = ShareInstance.read(buf);
            server.execute(() -> {
                // Only instances the player could see in the GUI, and only ones that are really recorded
                if (!player.getUUID().equals(payload.player()) && !ExplorerGui.canViewOthersInstances(player)) return;
                if (!PlayerStructureData.get(server).hasInstance(payload.player(), payload.structure(), payload.pos())) return;
                int now = server.getTickCount();
                Integer last = lastShareTick.get(player.getUUID());
                if (last != null && now - last < SHARE_COOLDOWN_TICKS) return;
                lastShareTick.put(player.getUUID(), now);
                ExplorerGui.broadcastShare(server, player, payload.player(), payload.structure(), payload.pos());
            });
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            guiPlayers.remove(handler.player.getUUID());
            lastRequestTick.remove(handler.player.getUUID());
            lastShareTick.remove(handler.player.getUUID());
        });

        ExplorerGui.setOpener((player, target) -> {
            if (!guiPlayers.contains(player.getUUID())) return false;
            // Falls back to chat output if the snapshot is too big to send
            return sendScreen(player, target);
        });
    }

    private static boolean sendScreen(ServerPlayer player, GuiTarget target) {
        if (!ServerPlayNetworking.canSend(player, OpenScreen.ID)) return false;
        OpenScreen payload = new OpenScreen(ExplorerGui.buildSnapshot(player.getServer(), player), target);
        FriendlyByteBuf out = PacketByteBufs.create();
        payload.write(out);
        if (out.readableBytes() > MAX_PAYLOAD_BYTES) {
            out.release();
            return false;
        }
        // Older clients don't know this packet; only send it to clients that registered it
        if (ServerPlayNetworking.canSend(player, Location.ID)) {
            FriendlyByteBuf loc = PacketByteBufs.create();
            new Location(ExplorerGui.structuresAt(player)).write(loc);
            ServerPlayNetworking.send(player, Location.ID, loc);
        }
        ServerPlayNetworking.send(player, OpenScreen.ID, out);
        return true;
    }
}
