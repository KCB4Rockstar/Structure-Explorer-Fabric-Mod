package in.fellaguy.StructureExplorer.fabric.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.*;
import java.nio.file.Path;

// Client-only settings, stored in config/structure_explorer/client.json
public class ClientConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    // true: /explorer commands open the GUI. false: they print to chat like they do without the mod.
    public boolean openGuiForCommands = true;

    private static ClientConfig instance = new ClientConfig();

    public static ClientConfig get() {
        return instance;
    }

    private static File file() {
        Path dir = FabricLoader.getInstance().getConfigDir().resolve("structure_explorer");
        dir.toFile().mkdirs();
        return dir.resolve("client.json").toFile();
    }

    public static void load() {
        File file = file();
        if (file.exists()) {
            try (Reader reader = new FileReader(file)) {
                ClientConfig loaded = GSON.fromJson(reader, ClientConfig.class);
                if (loaded != null) instance = loaded;
            } catch (Exception e) {
                instance = new ClientConfig();
            }
        }
        save();
    }

    public static void save() {
        try (Writer writer = new FileWriter(file())) {
            GSON.toJson(instance, writer);
        } catch (IOException ignored) {}
    }
}
