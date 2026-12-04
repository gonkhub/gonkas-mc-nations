package com.gonk.atlas.backpack;

import java.util.List;

import com.mojang.datafixers.util.Pair;
import com.tiviacz.travelersbackpack.client.screens.BackpackScreen;
import com.tiviacz.travelersbackpack.client.screens.widgets.WidgetBase;
import com.tiviacz.travelersbackpack.inventory.BackpackWrapper;
import com.tiviacz.travelersbackpack.inventory.UpgradeManager;
import com.tiviacz.travelersbackpack.inventory.menu.BackpackBaseMenu;
import com.tiviacz.travelersbackpack.inventory.upgrades.Point;
import com.tiviacz.travelersbackpack.inventory.upgrades.UpgradeBase;

import net.minecraft.world.inventory.Slot;

// The Air Tank in a backpack's upgrade slot (#71). It holds nothing itself: the air is the
// wearer's (AirTank). Its widget is the oxygen meter beside the backpack screen, made by WIDGET,
// which the client sets at setup: naming the widget class here would make the server load it while
// verifying this class, and with it Minecraft's client-only GUI classes.
public class AirTankUpgrade extends UpgradeBase<AirTankUpgrade> {
    static final int WIDTH = 18;
    static final int HEIGHT = 52;
    public static volatile java.util.function.BiFunction<BackpackScreen, Point, WidgetBase<BackpackScreen>> WIDGET;

    public AirTankUpgrade(UpgradeManager manager, int slot) {
        super(manager, slot, new Point(WIDTH, HEIGHT));
    }

    @Override
    public WidgetBase<BackpackScreen> createWidget(BackpackScreen screen, int x, int y) {
        return WIDGET.apply(screen, new Point(screen.getGuiLeft() + x, screen.getGuiTop() + y));
    }

    @Override
    public boolean hasTab() {
        return false;
    }

    @Override
    public List<Pair<Integer, Integer>> getUpgradeSlotsPosition(int x, int y) {
        return List.of();
    }

    @Override
    public List<? extends Slot> getUpgradeSlots(BackpackBaseMenu menu, BackpackWrapper wrapper, int x, int y) {
        return List.of();
    }
}
