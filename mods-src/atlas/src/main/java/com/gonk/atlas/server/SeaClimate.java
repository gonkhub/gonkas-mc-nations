package com.gonk.atlas.server;

import com.gonk.atlas.geo.AtlasGeometry;

import net.minecraft.core.QuartPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Climate;

// A sea's temperature band (#58), 0 frozen .. 4 warm: the overworld's own temperature noise at the
// sea's anchor point (open water of its own), cut where vanilla cuts frozen / cold / ocean / lukewarm / warm ocean. -1 until
// the overworld exists.
public final class SeaClimate {
    private static final float[] CUTS = {-0.45f, -0.15f, 0.2f, 0.55f};

    private SeaClimate() {
    }

    public static int band(MinecraftServer server, AtlasGeometry g, int i, int j) {
        final ServerLevel level = server.overworld();
        if (level == null) {
            return -1;
        }
        final double[] at = g.seaAnchor(i, j);
        final int x = (int) at[0];
        final int z = (int) at[1];
        final Climate.TargetPoint p = com.gonk.atlas.world.RiverWater.aside(() -> level.getChunkSource()
                .randomState().sampler()
                .sample(QuartPos.fromBlock(x), QuartPos.fromBlock(level.getSeaLevel()), QuartPos.fromBlock(z)));
        final float t = Climate.unquantizeCoord(p.temperature());
        int band = 0;
        while (band < CUTS.length && t >= CUTS[band]) {
            band++;
        }
        return band;
    }
}
