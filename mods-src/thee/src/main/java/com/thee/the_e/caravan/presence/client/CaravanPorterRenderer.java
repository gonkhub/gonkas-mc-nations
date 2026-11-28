package com.thee.the_e.caravan.presence.client;

import com.thee.the_e.caravan.presence.CaravanPorter;

import net.minecraft.client.model.VillagerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.client.renderer.entity.layers.CustomHeadLayer;
import net.minecraft.resources.ResourceLocation;

// Draws a caravan porter.
//
// The vanilla VILLAGER layer and texture rather than a model of our own, and rather than a
// Minecolonies citizen model. A citizen model would mean client code that only works when
// Minecolonies is installed, and `thee` must render on a client that has it absent - the
// same rule every other integration here follows. A villager reads instantly as "person who
// trades", which is exactly what this is.
//
// CustomHeadLayer is what puts the crate on its back visible: the porter wears a chest in
// its head slot (CaravanPorter.loadCargoView), and this layer is what draws a block sitting
// in that slot. Without it the porter renders empty-handed and the cargo is invisible.
//
// No ItemInHandLayer: VillagerModel does not implement ArmedModel, so there are no arm poses
// for it to hang an item off. The held stack is set for the server-side pick/name path and
// is simply not drawn, which is why the crate - not the hand - carries the visual weight.
public class CaravanPorterRenderer extends MobRenderer<CaravanPorter, VillagerModel<CaravanPorter>> {
    private static final ResourceLocation TEXTURE =
            ResourceLocation.withDefaultNamespace("textures/entity/villager/villager.png");

    public CaravanPorterRenderer(EntityRendererProvider.Context context) {
        super(context, new VillagerModel<>(context.bakeLayer(ModelLayers.VILLAGER)), 0.5F);
        addLayer(new CustomHeadLayer<>(this, context.getModelSet(), context.getItemInHandRenderer()));
    }

    @Override
    public ResourceLocation getTextureLocation(CaravanPorter entity) {
        return TEXTURE;
    }
}
