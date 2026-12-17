package in.fellaguy.StructureExplorer.fabric.client;

import com.mojang.blaze3d.platform.InputConstants;
import in.fellaguy.StructureExplorer.StructureExplorer;
import in.fellaguy.StructureExplorer.network.ExplorerPayloads.ClientPrefs;
import in.fellaguy.StructureExplorer.network.ExplorerPayloads.Instances;
import in.fellaguy.StructureExplorer.network.ExplorerPayloads.Location;
import in.fellaguy.StructureExplorer.network.ExplorerPayloads.OpenScreen;
import in.fellaguy.StructureExplorer.network.ExplorerPayloads.RequestInstances;
import in.fellaguy.StructureExplorer.network.ExplorerPayloads.RequestScreen;
import in.fellaguy.StructureExplorer.network.ExplorerPayloads.ShareInstance;
import in.fellaguy.StructureExplorer.network.GuiTarget;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.UUID;

public class ExplorerClient implements ClientModInitializer {
    public static KeyMapping openKey;
    // Structures the player was inside when the GUI data was last sent; null if the server doesn't report it
    private static List<ResourceLocation> location;

    public static List<ResourceLocation> location() {
        return location;
    }

    @Override
    public void onInitializeClient() {
        ClientConfig.load();

        openKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
            "key.structureexplorer.open", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K,
            "key.category." + StructureExplorer.MODID + ".main"));

        // 1.20.1 receivers run on the network thread: read the buffer there, act on the client thread
        ClientPlayNetworking.registerGlobalReceiver(OpenScreen.ID, (client, handler, buf, sender) -> {
            OpenScreen payload = OpenScreen.read(buf);
            client.execute(() -> ExplorerScreen.open(client, payload.snapshot(), payload.target()));
        });

        ClientPlayNetworking.registerGlobalReceiver(Location.ID, (client, handler, buf, sender) -> {
            Location payload = Location.read(buf);
            client.execute(() -> location = payload.structures());
        });

        ClientPlayNetworking.registerGlobalReceiver(Instances.ID, (client, handler, buf, sender) -> {
            Instances payload = Instances.read(buf);
            client.execute(() -> {
                if (client.screen instanceof ExplorerScreen screen) {
                    screen.acceptInstances(payload);
                }
            });
        });

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            location = null;
            sendPrefs();
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openKey.consumeClick()) {
                if (client.player == null) continue;
                if (!ClientPlayNetworking.canSend(RequestScreen.ID)) {
                    client.player.displayClientMessage(Component.literal("Structure Explorer is not installed on this server.")
                        .withStyle(ChatFormatting.RED), true);
                    continue;
                }
                requestScreen(GuiTarget.discoveries(client.player.getUUID()));
            }
        });
    }

    public static void sendPrefs() {
        send(ClientPrefs.ID, buf -> new ClientPrefs(ClientConfig.get().openGuiForCommands).write(buf));
    }

    public static void setOpenGuiForCommands(boolean value) {
        ClientConfig.get().openGuiForCommands = value;
        ClientConfig.save();
        sendPrefs();
    }

    public static void requestScreen(GuiTarget target) {
        send(RequestScreen.ID, buf -> new RequestScreen(target).write(buf));
    }

    public static void requestInstances(UUID player, ResourceLocation structure) {
        send(RequestInstances.ID, buf -> new RequestInstances(player, structure).write(buf));
    }

    // Returns false if the server does not support sharing (older or missing Structure Explorer)
    public static boolean shareInstance(UUID player, ResourceLocation structure, BlockPos pos) {
        if (!ClientPlayNetworking.canSend(ShareInstance.ID)) return false;
        send(ShareInstance.ID, buf -> new ShareInstance(player, structure, pos).write(buf));
        return true;
    }

    private static void send(ResourceLocation channel, java.util.function.Consumer<FriendlyByteBuf> writer) {
        if (!ClientPlayNetworking.canSend(channel)) return;
        FriendlyByteBuf buf = PacketByteBufs.create();
        writer.accept(buf);
        ClientPlayNetworking.send(channel, buf);
    }

    static Minecraft mc() {
        return Minecraft.getInstance();
    }
}
