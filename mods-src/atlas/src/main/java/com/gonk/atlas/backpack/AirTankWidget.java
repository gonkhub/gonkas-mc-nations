package com.gonk.atlas.backpack;

import com.tiviacz.travelersbackpack.client.screens.BackpackScreen;
import com.tiviacz.travelersbackpack.client.screens.widgets.WidgetBase;
import com.tiviacz.travelersbackpack.inventory.upgrades.Point;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

// The oxygen meter beside the backpack screen (#71), in the upgrade's place among the side
// widgets: a framed gauge, full blue when the tank is full, with the seconds left on hover.
public class AirTankWidget extends WidgetBase<BackpackScreen> {
    // Called from client setup only.
    public static void install() {
        AirTankUpgrade.WIDGET = AirTankWidget::new;
    }

    static final int WIDTH = AirTankUpgrade.WIDTH;
    static final int HEIGHT = AirTankUpgrade.HEIGHT;

    public AirTankWidget(BackpackScreen screen, Point pos) {
        super(screen, pos, WIDTH, HEIGHT);
    }

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partial) {
        final int x = pos.x();
        final int y = pos.y();
        gg.fill(x, y, x + WIDTH, y + HEIGHT, 0xFF2B3440);
        gg.fill(x + 1, y + 1, x + WIDTH - 1, y + HEIGHT - 1, 0xFF0E1620);
        final float share = ClientAir.share();
        final int inner = HEIGHT - 4;
        final int filled = Math.round(inner * share);
        gg.fill(x + 2, y + 2 + inner - filled, x + WIDTH - 2, y + HEIGHT - 2, 0xFF3FA9E0);
        // Tick marks every quarter.
        for (int q = 1; q < 4; q++) {
            final int ty = y + 2 + inner * q / 4;
            gg.fill(x + WIDTH - 6, ty, x + WIDTH - 2, ty + 1, 0x80FFFFFF);
        }
    }

    @Override
    public void renderTooltip(GuiGraphics gg, int mouseX, int mouseY) {
        if (isMouseOver(mouseX, mouseY)) {
            gg.renderTooltip(Minecraft.getInstance().font,
                    Component.translatable("screen.atlas.air_tank", ClientAir.seconds()), mouseX, mouseY);
        }
    }

    @Override
    public boolean isMouseOver(double mouseX, double mouseY) {
        return mouseX >= pos.x() && mouseX < pos.x() + WIDTH && mouseY >= pos.y() && mouseY < pos.y() + HEIGHT;
    }
}
