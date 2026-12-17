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
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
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
    private static final int MAX_SNAPSHOT_BYTES = 16 * 1024 * 1024;

    private static final Set<UUID> guiPlayers = new HashSet<>();
    private static final Map<UUID, Integer> lastRequestTick = new HashMap<>();
    private static final Map<UUID, Integer> lastShareTick = new HashMap<>();

    public static void init() {
        // Snapshots can exceed the normal 1 MiB packet limit on big servers; Fabric splits large payloads
        PayloadTypeRegistry.clientboundPlay().registerLarge(OpenScreen.TYPE, OpenScreen.CODEC, MAX_SNAPSHOT_BYTES);
        PayloadTypeRegistry.clientboundPlay().register(Instances.TYPE, Instances.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Location.TYPE, Location.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(RequestScreen.TYPE, RequestScreen.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(RequestInstances.TYPE, RequestInstances.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(ShareInstance.TYPE, ShareInstance.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(ClientPrefs.TYPE, ClientPrefs.CODEC);

        ServerPlayNetworking.registerGlobalReceiver(ClientPrefs.TYPE, (payload, context) -> {
            UUID uuid = context.player().getUUID();
            if (payload.openGuiForCommands()) guiPlayers.add(uuid);
            else guiPlayers.remove(uuid);
        });

        ServerPlayNetworking.registerGlobalReceiver(RequestScreen.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            int now = context.server().getTickCount();
            Integer last = lastRequestTick.get(player.getUUID());
            if (last != null && now - last < REQUEST_COOLDOWN_TICKS) return;
            lastRequestTick.put(player.getUUID(), now);
            sendScreen(player, payload.target());
        });

        ServerPlayNetworking.registerGlobalReceiver(RequestInstances.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            // Same rule as /explorer playerinstances: OPs, or everyone if the server config allows it
            if (!player.getUUID().equals(payload.player()) && !ExplorerGui.canViewOthersInstances(player)) return;
            PlayerStructureData data = PlayerStructureData.get(context.server());
            ServerPlayNetworking.send(player, new Instances(
                payload.player(),
                payload.structure(),
                ExplorerGui.toInstanceData(data.getInstances(payload.player(), payload.structure()))
            ));
        });

        ServerPlayNetworking.registerGlobalReceiver(ShareInstance.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            var server = context.server();
            // Only instances the player could see in the GUI, and only ones that are really recorded
            if (!player.getUUID().equals(payload.player()) && !ExplorerGui.canViewOthersInstances(player)) return;
            if (!PlayerStructureData.get(server).hasInstance(payload.player(), payload.structure(), payload.pos())) return;
            int now = server.getTickCount();
            Integer last = lastShareTick.get(player.getUUID());
            if (last != null && now - last < SHARE_COOLDOWN_TICKS) return;
            lastShareTick.put(player.getUUID(), now);
            ExplorerGui.broadcastShare(server, player, payload.player(), payload.structure(), payload.pos());
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            guiPlayers.remove(handler.player.getUUID());
            lastRequestTick.remove(handler.player.getUUID());
            lastShareTick.remove(handler.player.getUUID());
        });

        ExplorerGui.setOpener((player, target) -> {
            if (!guiPlayers.contains(player.getUUID())) return false;
            if (!ServerPlayNetworking.canSend(player, OpenScreen.TYPE)) return false;
            sendScreen(player, target);
            return true;
        });
    }

    private static void sendScreen(ServerPlayer player, GuiTarget target) {
        if (!ServerPlayNetworking.canSend(player, OpenScreen.TYPE)) return;
        // Older clients don't know this packet; only send it to clients that registered it
        if (ServerPlayNetworking.canSend(player, Location.TYPE)) {
            ServerPlayNetworking.send(player, new Location(ExplorerGui.structuresAt(player)));
        }
        ServerPlayNetworking.send(player, new OpenScreen(
            ExplorerGui.buildSnapshot(player.level().getServer(), player), target));
    }
}
