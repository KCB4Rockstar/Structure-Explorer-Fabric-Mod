package in.fellaguy.StructureExplorer.network;

import in.fellaguy.StructureExplorer.PlayerNameCache;
import in.fellaguy.StructureExplorer.PlayerStructureData;
import in.fellaguy.StructureExplorer.PlayerStructureData.StructureInstance;
import in.fellaguy.StructureExplorer.StructureExplorer;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot.Discovery;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot.InstanceData;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot.InstanceGroup;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot.PlayerEntry;
import in.fellaguy.StructureExplorer.network.ExplorerSnapshot.StructureEntry;
import in.fellaguy.StructureExplorer.translations.StructureTranslations;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;

import java.util.*;
import java.util.function.BiPredicate;

// Bridge between the (loader-independent) commands and the loader's networking.
// The loader sets the opener; commands call tryOpen() and fall back to chat if it returns false.
public final class ExplorerGui {
    private ExplorerGui() {}

    private static BiPredicate<ServerPlayer, GuiTarget> opener = (player, target) -> false;

    public static void setOpener(BiPredicate<ServerPlayer, GuiTarget> newOpener) {
        opener = newOpener;
    }

    // Returns true if the GUI was opened for the command source (so no chat output is needed)
    public static boolean tryOpen(CommandSourceStack source, GuiTarget target) {
        ServerPlayer player = source.getPlayer();
        if (player == null) return false;
        return opener.test(player, target);
    }

    // Structures whose bounds contain the player. Used by /explorer here and the GUI's location banner.
    public static List<Identifier> structuresAt(ServerPlayer player) {
        Registry<Structure> registry = player.level().getServer().registryAccess().lookupOrThrow(Registries.STRUCTURE);
        List<Identifier> out = new ArrayList<>();
        ChunkPos chunkPos = ChunkPos.containing(player.blockPosition());
        List<StructureStart> starts = player.level()
            .structureManager()
            .startsForStructure(chunkPos.x(), chunkPos.z(), s -> true);
        for (StructureStart start : starts) {
            if (!start.getBoundingBox().isInside(player.blockPosition())) continue;
            Identifier key = registry.getKey(start.getStructure());
            if (key != null && !out.contains(key)) out.add(key);
        }
        return out;
    }

    public static boolean isOp(ServerPlayer player) {
        return Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)).test(player.createCommandSourceStack());
    }

    // OPs always; non-OPs only when nonOpsCanViewOthersInstances is enabled in the server config
    public static boolean canViewOthersInstances(ServerPlayer player) {
        return StructureExplorer.nonOpsCanViewOthersInstances || isOp(player);
    }

    // Sends "<sharer> shared [<owner>'s] <structure> at [x, y, z]" to everyone. The coordinates are
    // click-to-teleport for OPs and click-to-copy for everyone else.
    public static void broadcastShare(MinecraftServer server, ServerPlayer sharer, UUID owner, Identifier structure, BlockPos pos) {
        Component forOps = shareMessage(server, sharer, owner, structure, pos, true);
        Component forOthers = shareMessage(server, sharer, owner, structure, pos, false);
        server.sendSystemMessage(forOps);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            p.sendSystemMessage(isOp(p) ? forOps : forOthers);
        }
    }

    private static Component shareMessage(MinecraftServer server, ServerPlayer sharer, UUID owner, Identifier structure, BlockPos pos, boolean teleport) {
        MutableComponent msg = Component.empty()
            .append(sharer.getDisplayName())
            .append(Component.literal(" shared ").withStyle(ChatFormatting.GRAY));
        if (!owner.equals(sharer.getUUID())) {
            String ownerName = PlayerNameCache.get(server).resolveName(owner);
            msg.append(Component.literal(ownerName + "'s ").withStyle(ChatFormatting.AQUA));
        }
        msg.append(StructureTranslations.resolve(structure).withStyle(style -> style
                .withHoverEvent(new HoverEvent.ShowText(Component.literal(structure.toString())))))
            .append(Component.literal(" at ").withStyle(ChatFormatting.GRAY))
            .append(coordinates(pos, teleport));
        return msg;
    }

    // Styled like the coordinates in vanilla /locate. teleport=true: click suggests a /tp command,
    // otherwise click copies "x y z" to the clipboard.
    public static MutableComponent coordinates(BlockPos pos, boolean teleport) {
        String xyz = pos.getX() + " " + pos.getY() + " " + pos.getZ();
        ClickEvent click = teleport ? new ClickEvent.SuggestCommand("/tp @s " + xyz) : new ClickEvent.CopyToClipboard(xyz);
        Component hover = Component.translatable(teleport ? "chat.coordinates.tooltip" : "chat.copy.click");
        return ComponentUtils.wrapInSquareBrackets(Component.translatable("chat.coordinates", pos.getX(), pos.getY(), pos.getZ()))
            .withStyle(style -> style
                .withColor(ChatFormatting.GREEN)
                .withClickEvent(click)
                .withHoverEvent(new HoverEvent.ShowText(hover)));
    }

    public static List<InstanceData> toInstanceData(List<StructureInstance> instances) {
        List<InstanceData> out = new ArrayList<>(instances.size());
        for (StructureInstance i : instances) {
            out.add(new InstanceData(i.origin, i.timestamp != null ? i.timestamp.toEpochMilli() : -1));
        }
        return out;
    }

    public static ExplorerSnapshot buildSnapshot(MinecraftServer server, ServerPlayer viewer) {
        PlayerStructureData data = PlayerStructureData.get(server);
        PlayerNameCache names = PlayerNameCache.get(server);

        // Every registered structure first (sorted), then any discovered ones no longer registered
        List<Identifier> registered = new ArrayList<>(
            server.registryAccess().lookupOrThrow(Registries.STRUCTURE).keySet());
        registered.sort(Comparator.comparing(Identifier::toString));

        List<StructureEntry> structures = new ArrayList<>();
        Map<Identifier, Integer> index = new HashMap<>();
        for (Identifier id : registered) {
            index.put(id, structures.size());
            structures.add(new StructureEntry(id, StructureTranslations.resolve(id), true));
        }

        // All known players: anyone in the name cache plus anyone with discovery data
        Set<UUID> uuids = new LinkedHashSet<>(names.getAllUUIDs());
        uuids.addAll(data.getAllPlayers());

        List<PlayerEntry> players = new ArrayList<>();
        for (UUID uuid : uuids) {
            ServerPlayer online = server.getPlayerList().getPlayer(uuid);
            String name = online != null ? online.getScoreboardName() : names.resolveName(uuid);

            List<Discovery> discoveries = new ArrayList<>();
            for (Identifier id : data.getStructuresForPlayer(uuid)) {
                Integer idx = index.get(id);
                if (idx == null) {
                    idx = structures.size();
                    index.put(id, idx);
                    structures.add(new StructureEntry(id, StructureTranslations.resolve(id), false));
                }
                List<StructureInstance> instances = data.getInstances(uuid, id);
                long first = -1;
                for (StructureInstance inst : instances) {
                    if (inst.timestamp == null) continue;
                    long t = inst.timestamp.toEpochMilli();
                    if (first < 0 || t < first) first = t;
                }
                discoveries.add(new Discovery(idx, first, instances.size()));
            }
            players.add(new PlayerEntry(uuid, name, online != null, discoveries));
        }

        // The viewer's own instances (with coordinates)
        List<InstanceGroup> viewerInstances = new ArrayList<>();
        for (Identifier id : data.getStructuresForPlayer(viewer.getUUID())) {
            List<StructureInstance> instances = data.getInstances(viewer.getUUID(), id);
            if (instances.isEmpty()) continue;
            viewerInstances.add(new InstanceGroup(index.get(id), toInstanceData(instances)));
        }

        return new ExplorerSnapshot(
            viewer.getUUID(),
            isOp(viewer),
            canViewOthersInstances(viewer),
            StructureExplorer.trackInstances,
            StructureExplorer.useMonthDayYear,
            structures,
            players,
            viewerInstances
        );
    }
}
