package in.fellaguy.StructureExplorer.fabric.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.item.component.ResolvableProfile;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

// Draws player faces. Online players use the tab list skin; offline players are looked up
// through the same cache player-head blocks use (async, falls back to the default skin).
public final class PlayerHeads {
    private PlayerHeads() {}

    private static final Map<UUID, ResolvableProfile> profiles = new HashMap<>();

    public static boolean isOnline(UUID uuid) {
        ClientPacketListener connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.getPlayerInfo(uuid) != null;
    }

    public static PlayerSkin skin(UUID uuid, String name) {
        Minecraft mc = Minecraft.getInstance();
        ClientPacketListener connection = mc.getConnection();
        if (connection != null) {
            PlayerInfo info = connection.getPlayerInfo(uuid);
            if (info != null) return info.getSkin();
        }
        // Real (online-mode) accounts have version 4 UUIDs and can be looked up by UUID.
        // Offline-mode UUIDs are derived from the name, so look those up by name instead.
        ResolvableProfile profile = profiles.computeIfAbsent(uuid, u ->
            u.version() == 4 || name == null || name.isEmpty()
                ? ResolvableProfile.createUnresolved(u)
                : ResolvableProfile.createUnresolved(name));
        return mc.playerSkinRenderCache().getOrDefault(profile).playerSkin();
    }

    public static void draw(GuiGraphicsExtractor graphics, UUID uuid, String name, int x, int y, int size) {
        PlayerFaceExtractor.extractRenderState(graphics, skin(uuid, name), x, y, size);
    }
}
