package com.thee.the_e.colony;

import java.nio.file.Path;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

// /theeblueprint — convert a Create (or vanilla) structure .nbt into a Structurize .blueprint.
//
// Operator-only, and deliberately a command rather than a build step: the conversion needs a
// live block registry to turn palette NBT into BlockStates, which only exists with a server
// running. It is also the natural shape for the workflow it serves — design a structure with
// Create, Schematicannon it into the world or just export it, then convert.
//
// Reads from  <gameDir>/schematics/<name>.nbt
// Writes to   <gameDir>/blueprints/thee/<out>.blueprint
//
// Those two directories are fixed rather than arguments on purpose. A command that takes an
// arbitrary filesystem path and writes to another is a file-write primitive handed to anyone
// with operator level 2, and nothing about this feature needs that.
public final class BlueprintCommand {

    private BlueprintCommand() {
    }

    public static void register(RegisterCommandsEvent event) {
        register(event.getDispatcher());
    }

    private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("theeblueprint")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("import")
                        .then(Commands.argument("schematic", StringArgumentType.string())
                                .then(Commands.argument("out", StringArgumentType.string())
                                        .executes(ctx -> run(ctx, null))
                                        // The anchor is what makes the result usable as a hut:
                                        // Minecolonies finds a building's origin from its
                                        // primary block, so the hut block's position inside the
                                        // schematic has to be named explicitly.
                                        .then(Commands.argument("anchor", BlockPosArgument.blockPos())
                                                .executes(ctx -> run(ctx,
                                                        BlockPosArgument.getLoadedBlockPos(ctx, "anchor"))))))));
    }

    private static int run(CommandContext<CommandSourceStack> ctx, BlockPos anchorWorldPos) {
        CommandSourceStack source = ctx.getSource();
        String schematic = StringArgumentType.getString(ctx, "schematic");
        String out = StringArgumentType.getString(ctx, "out");

        if (!safeName(schematic) || !safeName(out)) {
            source.sendFailure(Component.literal(
                    "Names may contain letters, digits, '-' and '_' only - no paths."));
            return 0;
        }

        Path gameDir = source.getServer().getServerDirectory();
        Path src = gameDir.resolve("schematics").resolve(schematic + ".nbt");
        Path dst = gameDir.resolve("blueprints").resolve("thee").resolve(out + ".blueprint");

        // The anchor argument is a world position, but a blueprint's primary offset is relative
        // to the structure's own corner. Without knowing where the schematic was captured we
        // cannot convert one to the other, so the command treats the coordinates as the
        // already-relative offset and says so.
        BlockPos anchor = anchorWorldPos;

        ColonyIntegration.ImportOutcome outcome =
                ColonyIntegration.importSchematic(source.getServer(), src, dst, anchor, out);

        if (!outcome.ok()) {
            source.sendFailure(Component.literal("Import failed: " + outcome.message()));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(
                "Wrote blueprints/thee/" + out + ".blueprint - " + outcome.message()
                        + (anchor == null
                                ? " - NO ANCHOR SET, so this is decorative only, not a hut."
                                : " - anchor at " + anchor.toShortString() + " (relative to the structure corner)")),
                true);
        return 1;
    }

    // Rejects anything that could escape the two fixed directories. Checked rather than
    // sanitised: silently rewriting a name the operator typed is how a command ends up writing
    // somewhere nobody expected.
    private static boolean safeName(String name) {
        if (name.isEmpty() || name.length() > 64) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }
}
