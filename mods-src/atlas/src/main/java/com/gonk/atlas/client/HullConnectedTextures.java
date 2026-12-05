package com.gonk.atlas.client;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.content.OceanContent;
import com.simibubi.create.CreateClient;
import com.simibubi.create.content.decoration.encasing.EncasedCTBehaviour;
import com.simibubi.create.foundation.block.connected.AllCTTypes;
import com.simibubi.create.foundation.block.connected.CTModel;
import com.simibubi.create.foundation.block.connected.CTSpriteShiftEntry;
import com.simibubi.create.foundation.block.connected.CTSpriteShifter;
import com.simibubi.create.foundation.block.connected.SimpleCTBehaviour;

import net.minecraft.resources.ResourceLocation;

// Connected textures for the Deep Chitin hull plate and reinforced glass (#78): a wall of them
// reads as one surface instead of a grid of framed squares, like Create's casings and framed glass.
//
// Uses Create's own CT model, so it only runs with Create installed; AtlasClient checks ModList
// before touching this class. The 8x8 "_connected" sheets were generated from the plain textures
// in Create's OMNIDIRECTIONAL layout (frame removed on every connected side). The hull plate is
// also registered as a Create casing, so blocks encased in it (Create Encased's Deep Chitin set)
// join up with plain hull plate around them.
public final class HullConnectedTextures {
    private static CTSpriteShiftEntry hull;
    private static CTSpriteShiftEntry glass;

    private HullConnectedTextures() {
    }

    // Mod construction: before models bake, so Create's model swapper wraps them.
    public static void init() {
        hull = shift("reinforced_hull_plate");
        glass = shift("reinforced_glass");
        CreateClient.MODEL_SWAPPER.getCustomBlockModels().register(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "reinforced_hull_plate"),
                model -> new CTModel(model, new EncasedCTBehaviour(hull)));
        CreateClient.MODEL_SWAPPER.getCustomBlockModels().register(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "reinforced_glass"),
                model -> new CTModel(model, new SimpleCTBehaviour(glass)));
    }

    // Client setup: the blocks exist now. Same call Create makes for its own casings.
    public static void setup() {
        CreateClient.CASING_CONNECTIVITY.makeCasing(OceanContent.REINFORCED_HULL_PLATE.get(), hull);
    }

    public static CTSpriteShiftEntry hullShift() {
        return hull;
    }

    private static CTSpriteShiftEntry shift(String name) {
        ResourceLocation block = ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "block/" + name);
        return CTSpriteShifter.getCT(AllCTTypes.OMNIDIRECTIONAL, block, ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "block/" + name + "_connected"));
    }
}
