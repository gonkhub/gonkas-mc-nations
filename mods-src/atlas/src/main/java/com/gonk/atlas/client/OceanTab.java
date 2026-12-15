package com.gonk.atlas.client;

import java.util.List;

import com.gonk.atlas.net.RegionInfo;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

// An ocean's card (#87): what a click at sea pins when the map is zoomed out to continents, as a
// click on land pins the continent's. Its name, who first sailed into it, and - for that player -
// the name as a field to rename it. Up to 1.37.0 there was no such card: a click at sea pinned
// the sea region under the mouse at every zoom, so an ocean's name could be read and never
// clicked, and its discoverer was told to rename it on a card that did not exist.
//
// `info` is any sea region of the ocean: each carries the ocean's name and finder as its
// `continent` (RegionInfoService.sea).
final class OceanTab {
    private static final int PAD = 5;
    private static final int CLOSE = 9;

    private OceanTab() {
    }

    static RegionTab.Bounds render(GuiGraphics gg, Font font, RegionInfo info, int ax, int ay, int w, int h,
            int mouseX, int mouseY) {
        final String title = info.continent();
        final boolean mine = NameEdit.mine(info, true);
        final String finderText = NameEdit.finderText(info.continentFinder(), mine);
        final String here = "Ocean. The sea here is " + info.name();
        final int cw = Math.max(Math.max(font.width(title) + CLOSE + 20, font.width(finderText)),
                Math.max(font.width(here), 150)) + PAD * 2;
        final int ch = 4 + 11 + 11 + 11 + 4;
        int x = ax + 8;
        int y = ay + 8;
        if (x + cw > w - 2) {
            x = ax - 8 - cw;
        }
        // Clear of Xaero's button columns down both sides, as the continent's card keeps.
        x = Math.max(ContinentTab.SIDE, Math.min(x, w - cw - ContinentTab.SIDE));
        y = Math.max(RegionTab.EDGE, Math.min(y, h - ch - RegionTab.EDGE));

        gg.fill(x, y, x + cw, y + ch, RegionTab.BACK);
        gg.renderOutline(x, y, cw, ch, 0xFF4A8AB8);
        final NameEdit.Target target = target(info);
        final RegionTab.Box titleBox = NameEdit.title(gg, font, target, title, mine, x + PAD, y + 4,
                cw - PAD * 2 - CLOSE - 4, mouseX, mouseY);
        NameEdit.finderLine(gg, font, info.continentFinder(), mine, x + PAD, y + 15, cw - PAD * 2);
        gg.drawString(font, here, x + PAD, y + 26, 0xFF9A9A9A, false);

        final RegionTab.Box close = new RegionTab.Box(x + cw - CLOSE - 3, y + 3, CLOSE, CLOSE);
        final boolean overClose = close.contains(mouseX, mouseY);
        gg.fill(close.x(), close.y(), close.x() + CLOSE, close.y() + CLOSE, overClose ? 0xFF8A3030 : 0xFF3A3A3A);
        gg.drawString(font, "x", close.x() + 2, close.y(), 0xFFFFFFFF, false);

        if (overClose) {
            gg.renderComponentTooltip(font, List.of(Component.literal("Close (Esc)")), mouseX, mouseY);
        } else if (titleBox != null && titleBox.contains(mouseX, mouseY)) {
            gg.renderComponentTooltip(font, List.of(Component.literal(NameEdit.hint(NameEdit.editing(target)))),
                    mouseX, mouseY);
        }
        return new RegionTab.Bounds(new RegionTab.Box(x, y, cw, ch), close, titleBox, null);
    }

    // What the name field renames: the ocean the sea cell lies in (AtlasNetwork.rename).
    static NameEdit.Target target(RegionInfo info) {
        return new NameEdit.Target(false, info.i(), info.j(), RegionInfo.OCEAN);
    }
}
