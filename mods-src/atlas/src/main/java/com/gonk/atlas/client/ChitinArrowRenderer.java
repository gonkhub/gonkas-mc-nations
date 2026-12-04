package com.gonk.atlas.client;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.content.ChitinArrow;

import net.minecraft.client.renderer.entity.ArrowRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;

// A chitin arrow in flight and stuck in things (#71).
public class ChitinArrowRenderer extends ArrowRenderer<ChitinArrow> {
    private static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath(Atlas.MODID,
            "textures/entity/projectiles/chitin_arrow.png");

    public ChitinArrowRenderer(EntityRendererProvider.Context context) {
        super(context);
    }

    @Override
    public ResourceLocation getTextureLocation(ChitinArrow arrow) {
        return TEXTURE;
    }
}
