package in.fellaguy.StructureExplorer.fabric.client;

import com.mojang.authlib.GameProfile;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.SkullBlockEntity;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

// Draws player faces. Online players use the tab list skin; offline players are looked up
// by name through the same profile cache player-head blocks use (async, default skin until loaded).
public final class PlayerHeads {
    private PlayerHeads() {}

    private static final Map<UUID, ResourceLocation> skins = new ConcurrentHashMap<>();
    private static final Set<UUID> requested = ConcurrentHashMap.newKeySet();

    public static boolean isOnline(UUID uuid) {
        ClientPacketListener connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.getPlayerInfo(uuid) != null;
    }

    public static ResourceLocation skin(UUID uuid, String name) {
        Minecraft mc = Minecraft.getInstance();
        ClientPacketListener connection = mc.getConnection();
        if (connection != null) {
            PlayerInfo info = connection.getPlayerInfo(uuid);
            if (info != null) return info.getSkinLocation();
        }
        ResourceLocation cached = skins.get(uuid);
        if (cached != null) return cached;
        if (name != null && !name.isEmpty() && requested.add(uuid)) {
            SkullBlockEntity.updateGameprofile(new GameProfile(uuid, name), filled ->
                mc.execute(() -> skins.put(uuid, mc.getSkinManager().getInsecureSkinLocation(filled))));
        }
        return DefaultPlayerSkin.getDefaultSkin(uuid);
    }

    public static void draw(GuiGraphics graphics, UUID uuid, String name, int x, int y, int size) {
        PlayerFaceRenderer.draw(graphics, skin(uuid, name), x, y, size);
    }
}
