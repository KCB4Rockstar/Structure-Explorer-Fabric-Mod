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
import net.minecraft.network.chat.Component;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.UUID;

public class ExplorerClient implements ClientModInitializer {
    public static KeyMapping openKey;
    // Structures the player was inside when the GUI data was last sent; null if the server doesn't report it
    private static List<Identifier> location;

    public static List<Identifier> location() {
        return location;
    }

    @Override
    public void onInitializeClient() {
        ClientConfig.load();

        KeyMapping.Category category = KeyMapping.Category.register(
            Identifier.fromNamespaceAndPath(StructureExplorer.MODID, "main"));
        openKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
            "key.structureexplorer.open", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, category));

        ClientPlayNetworking.registerGlobalReceiver(OpenScreen.TYPE, (payload, context) ->
            ExplorerScreen.open(context.client(), payload.snapshot(), payload.target()));

        ClientPlayNetworking.registerGlobalReceiver(Location.TYPE, (payload, context) -> location = payload.structures());

        ClientPlayNetworking.registerGlobalReceiver(Instances.TYPE, (payload, context) -> {
            if (context.client().screen instanceof ExplorerScreen screen) {
                screen.acceptInstances(payload);
            }
        });

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            location = null;
            sendPrefs();
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openKey.consumeClick()) {
                if (client.player == null) continue;
                if (!ClientPlayNetworking.canSend(RequestScreen.TYPE)) {
                    client.player.displayClientMessage(Component.literal("Structure Explorer is not installed on this server.")
                        .withStyle(ChatFormatting.RED), true);
                    continue;
                }
                requestScreen(GuiTarget.discoveries(client.player.getUUID()));
            }
        });
    }

    public static void sendPrefs() {
        if (ClientPlayNetworking.canSend(ClientPrefs.TYPE)) {
            ClientPlayNetworking.send(new ClientPrefs(ClientConfig.get().openGuiForCommands));
        }
    }

    public static void setOpenGuiForCommands(boolean value) {
        ClientConfig.get().openGuiForCommands = value;
        ClientConfig.save();
        sendPrefs();
    }

    public static void requestScreen(GuiTarget target) {
        if (ClientPlayNetworking.canSend(RequestScreen.TYPE)) {
            ClientPlayNetworking.send(new RequestScreen(target));
        }
    }

    public static void requestInstances(UUID player, Identifier structure) {
        if (ClientPlayNetworking.canSend(RequestInstances.TYPE)) {
            ClientPlayNetworking.send(new RequestInstances(player, structure));
        }
    }

    // Returns false if the server does not support sharing (older or missing Structure Explorer)
    public static boolean shareInstance(UUID player, Identifier structure, BlockPos pos) {
        if (!ClientPlayNetworking.canSend(ShareInstance.TYPE)) return false;
        ClientPlayNetworking.send(new ShareInstance(player, structure, pos));
        return true;
    }

    static Minecraft mc() {
        return Minecraft.getInstance();
    }
}
