package com.thee.the_e.colony.station;

import java.util.ArrayList;
import java.util.List;

import com.ldtteam.blockui.views.BOWindow;
import com.minecolonies.api.colony.buildings.modules.AbstractBuildingModuleView;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;

// Client copy of StationStatsModule's figures. Client-only; see StationModuleView for the guard.
public class StationStatsModuleView extends AbstractBuildingModuleView {

    public record Row(Item item, long sent, long received) {}

    private long earned;
    private long spent;
    private int departed;
    private int arrived;
    private final List<Row> rows = new ArrayList<>();

    @Override
    public void deserialize(final RegistryFriendlyByteBuf buf) {
        earned = buf.readVarLong();
        spent = buf.readVarLong();
        departed = buf.readVarInt();
        arrived = buf.readVarInt();
        rows.clear();
        final int count = buf.readVarInt();
        for (int i = 0; i < count; i++) {
            final ResourceLocation id = buf.readResourceLocation();
            rows.add(new Row(BuiltInRegistries.ITEM.get(id), buf.readVarLong(), buf.readVarLong()));
        }
    }

    public long earned() {
        return earned;
    }

    public long spent() {
        return spent;
    }

    public int departed() {
        return departed;
    }

    public int arrived() {
        return arrived;
    }

    public List<Row> rows() {
        return rows;
    }

    @Override
    public BOWindow getWindow() {
        return new StationStatsWindow(this);
    }

    @Override
    public ResourceLocation getIconResourceLocation() {
        return ResourceLocation.fromNamespaceAndPath("minecolonies", "textures/gui/modules/stats.png");
    }

    @Override
    public Component getDesc() {
        return Component.translatable("com.thee.station.stats");
    }
}
