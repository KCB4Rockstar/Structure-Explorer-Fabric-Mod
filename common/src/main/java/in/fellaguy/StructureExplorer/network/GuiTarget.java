package in.fellaguy.StructureExplorer.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.Identifier;

import java.util.UUID;

// Which view the client GUI should open on. player/structure are null when not relevant.
// For DISCOVERIES and INSTANCES a null player means "the viewer".
public record GuiTarget(Kind kind, UUID player, Identifier structure) {

    public enum Kind {
        KEEP,          // refresh data, keep whatever view the client is on
        DISCOVERIES,   // a player's discovered structures
        PLAYERS,       // all known players
        STRUCTURES,    // every registered structure
        LEADERBOARD,
        RECENT,        // latest discoveries across the server
        STRUCTURE,     // details of one structure (discoverers)
        INSTANCES      // details of one structure (instances for a player)
    }

    public static GuiTarget of(Kind kind) {
        return new GuiTarget(kind, null, null);
    }

    public static GuiTarget discoveries(UUID player) {
        return new GuiTarget(Kind.DISCOVERIES, player, null);
    }

    public static GuiTarget structure(Identifier structure) {
        return new GuiTarget(Kind.STRUCTURE, null, structure);
    }

    public static GuiTarget instances(UUID player, Identifier structure) {
        return new GuiTarget(Kind.INSTANCES, player, structure);
    }

    public void write(FriendlyByteBuf buf) {
        buf.writeEnum(kind);
        buf.writeBoolean(player != null);
        if (player != null) buf.writeUUID(player);
        buf.writeBoolean(structure != null);
        if (structure != null) buf.writeIdentifier(structure);
    }

    public static GuiTarget read(FriendlyByteBuf buf) {
        Kind kind = buf.readEnum(Kind.class);
        UUID player = buf.readBoolean() ? buf.readUUID() : null;
        Identifier structure = buf.readBoolean() ? buf.readIdentifier() : null;
        return new GuiTarget(kind, player, structure);
    }
}
