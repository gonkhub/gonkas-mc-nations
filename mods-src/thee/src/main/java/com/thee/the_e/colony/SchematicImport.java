package com.thee.the_e.colony;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.jetbrains.annotations.Nullable;

import com.ldtteam.structurize.blueprints.v1.Blueprint;
import com.ldtteam.structurize.blueprints.v1.BlueprintUtil;

import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

// Converts a Create schematic into a Structurize blueprint.
//
// This exists because the first answer I gave was wrong. Structurize ships no importer, and I
// let that stand in for "it cannot be done" — which does not follow. Both formats are open and
// both APIs are public, so the conversion is ordinary work:
//
//   Create schematic  = VANILLA structure NBT. Verified by reading one: keys `size`, `palette`,
//                       `blocks`, each block being `{pos:[x,y,z], state:int, nbt:{...}?}`.
//                       Gzipped.
//   Blueprint         = has a fully public data constructor:
//                       Blueprint(short x, short y, short z, short paletteSize,
//                                 List<BlockState> palette, short[][][] structure,
//                                 CompoundTag[] tileEntities, List<String> requiredMods,
//                                 HolderLookup.Provider)
//                       plus setCachePrimaryOffset(BlockPos) for the anchor and
//                       BlueprintUtil.writeToStream(OutputStream, Blueprint).
//
// So the only real content of a conversion is re-indexing: a structure template stores a sparse
// LIST of positioned blocks, a blueprint stores a dense short[][][] of palette indices. The
// palette carries over almost unchanged, because both store block states as the same
// `{Name, Properties}` NBT that NbtUtils.readBlockState parses.
//
// Reached only through ColonyIntegration's guard, like everything else in this package that
// touches another mod's classes.
//
// ONE ASSUMPTION STILL TO VERIFY IN GAME: the dense array is written as
// `structure[y][z][x]`, which is Structurize's own convention. If a converted blueprint renders
// transposed, that index order is the first and almost certainly only thing to change.
final class SchematicImport {

    // Air is palette index 0 by construction, so every cell a sparse structure template never
    // mentions reads as air rather than as whatever happened to be first in the file's palette.
    private static final short AIR_INDEX = 0;

    private SchematicImport() {
    }

    record Result(boolean ok, String message, @Nullable Path written) {
        static Result fail(String message) {
            return new Result(false, message, null);
        }
    }

    // Converts `source` (a .nbt structure file) to `target` (a .blueprint file).
    //
    // `anchor` is the position within the schematic that becomes the blueprint's primary block
    // offset — for a Minecolonies hut that must be where the hut block sits, because that is how
    // Minecolonies locates the building's origin. Passing null centres it on the footprint,
    // which is right for decorative structures and wrong for huts.
    static Result convert(MinecraftServer server, Path source, Path target, @Nullable BlockPos anchor,
            String blueprintName) {
        if (!Files.isRegularFile(source)) {
            return Result.fail("no such schematic: " + source.getFileName());
        }

        final CompoundTag root;
        try {
            // readCompressed handles the gzip that both Create and vanilla use. unlimitedHeap
            // because these are operator-supplied local files, not network input.
            root = NbtIo.readCompressed(source, NbtAccounter.unlimitedHeap());
        } catch (Exception e) {
            return Result.fail("could not read " + source.getFileName() + ": " + e.getMessage());
        }

        ListTag sizeTag = root.getList("size", Tag.TAG_INT);
        if (sizeTag.size() != 3) {
            return Result.fail("not a structure template: missing or malformed `size`");
        }
        int sizeX = sizeTag.getInt(0);
        int sizeY = sizeTag.getInt(1);
        int sizeZ = sizeTag.getInt(2);
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) {
            return Result.fail("degenerate size " + sizeX + "x" + sizeY + "x" + sizeZ);
        }
        if (sizeX > Short.MAX_VALUE || sizeY > Short.MAX_VALUE || sizeZ > Short.MAX_VALUE) {
            return Result.fail("structure too large for a blueprint: " + sizeX + "x" + sizeY + "x" + sizeZ);
        }

        HolderGetter<Block> blocks = server.registryAccess().lookupOrThrow(Registries.BLOCK);

        // Palette. Air is forced into slot 0 so unmentioned cells are air; the file's own
        // entries follow, keeping their original order so `state` indices can be mapped by
        // a fixed offset rather than a lookup table.
        ListTag paletteTag = root.getList("palette", Tag.TAG_COMPOUND);
        if (paletteTag.isEmpty()) {
            return Result.fail("not a structure template: empty `palette`");
        }
        List<BlockState> palette = new ArrayList<>();
        palette.add(net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
        for (int i = 0; i < paletteTag.size(); i++) {
            palette.add(NbtUtils.readBlockState(blocks, paletteTag.getCompound(i)));
        }

        short[][][] structure = new short[sizeY][sizeZ][sizeX];
        for (short[][] layer : structure) {
            for (short[] row : layer) {
                java.util.Arrays.fill(row, AIR_INDEX);
            }
        }

        List<CompoundTag> tileEntities = new ArrayList<>();
        ListTag blockList = root.getList("blocks", Tag.TAG_COMPOUND);
        int placed = 0;
        int outOfBounds = 0;
        for (int i = 0; i < blockList.size(); i++) {
            CompoundTag entry = blockList.getCompound(i);
            ListTag pos = entry.getList("pos", Tag.TAG_INT);
            if (pos.size() != 3) {
                continue;
            }
            int x = pos.getInt(0);
            int y = pos.getInt(1);
            int z = pos.getInt(2);
            if (x < 0 || y < 0 || z < 0 || x >= sizeX || y >= sizeY || z >= sizeZ) {
                // A template whose blocks fall outside its own declared size is corrupt, but
                // skipping the strays beats refusing the whole import; the count is reported.
                outOfBounds++;
                continue;
            }
            int stateIndex = entry.getInt("state");
            if (stateIndex < 0 || stateIndex >= paletteTag.size()) {
                outOfBounds++;
                continue;
            }
            structure[y][z][x] = (short) (stateIndex + 1); // +1 for the forced air slot
            placed++;

            if (entry.contains("nbt", Tag.TAG_COMPOUND)) {
                // Block entity data. Structurize expects the position baked into the tag, the
                // same way vanilla BlockEntity NBT carries x/y/z, so the loader can match a tag
                // to its cell without a parallel index.
                CompoundTag be = entry.getCompound("nbt").copy();
                be.putInt("x", x);
                be.putInt("y", y);
                be.putInt("z", z);
                tileEntities.add(be);
            }
        }

        if (placed == 0) {
            return Result.fail("no placeable blocks found in `blocks`");
        }

        Blueprint blueprint = new Blueprint((short) sizeX, (short) sizeY, (short) sizeZ,
                (short) palette.size(), palette, structure,
                tileEntities.toArray(new CompoundTag[0]), List.of(theE.MODID),
                server.registryAccess());
        blueprint.setFileName(blueprintName);
        if (anchor != null) {
            blueprint.setCachePrimaryOffset(anchor);
        }

        try {
            Files.createDirectories(target.getParent());
            try (OutputStream out = Files.newOutputStream(target)) {
                BlueprintUtil.writeToStream(out, blueprint);
            }
        } catch (Exception e) {
            return Result.fail("could not write " + target.getFileName() + ": " + e.getMessage());
        }

        String note = outOfBounds > 0 ? " (" + outOfBounds + " stray block(s) skipped)" : "";
        theE.LOGGER.info("[{}] converted {} -> {} : {}x{}x{}, {} blocks, {} palette entries, {} block entities{}",
                theE.MODID, source.getFileName(), target.getFileName(), sizeX, sizeY, sizeZ,
                placed, palette.size(), tileEntities.size(), note);
        return new Result(true, String.format("%dx%dx%d, %d blocks, %d block entities%s",
                sizeX, sizeY, sizeZ, placed, tileEntities.size(), note), target);
    }
}
