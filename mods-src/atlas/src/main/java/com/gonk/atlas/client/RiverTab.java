package com.gonk.atlas.client;

import java.util.List;

import com.gonk.atlas.ClientAtlas;
import com.gonk.atlas.net.AtlasNetwork;
import com.gonk.atlas.net.RegionInfo;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

// A river's card (1.38.0, #100): what a click on a river's name on the map pins. Its name, what
// it is, and - for the player who discovered its continent - the name as a field to rename it.
// Up to 1.37.0 a river's name was only ever the generated one, and a click on it opened the
// region under it.
//
// Rivers are not discovered one by one, so the continent's discoverer is the one who names them;
// the card reads that off the continent's own info.
final class RiverTab {
    private static final int PAD = 5;
    private static final int CLOSE = 9;

    private RiverTab() {
    }

    // null until the continent's river names have arrived.
    static RegionTab.Bounds render(GuiGraphics gg, Font font, int i, int j, int index, int ax, int ay, int w, int h,
            int mouseX, int mouseY) {
        final List<AtlasNetwork.RiverName> names = ClientAtlas.rivers(i, j);
        if (index < 0 || index >= names.size()) {
            return null;
        }
        final AtlasNetwork.RiverName river = names.get(index);
        final RegionInfo land = ClientAtlas.info(i, j, 0);
        final boolean mine = land != null && NameEdit.mine(land, true);
        final String finder = land == null ? "" : land.continentFinder();
        final String kind = river.kind() == 0 ? "River" : river.kind() == 1 ? "Tributary" : "Inland sea";
        final String where = land == null ? kind : kind + " of " + land.continent();
        final String finderText = NameEdit.finderText(finder, mine);
        final int cw = Math.max(Math.max(font.width(river.name()) + CLOSE + 20, font.width(finderText)),
                Math.max(font.width(where), 150)) + PAD * 2;
        final int ch = 4 + 11 + 11 + 11 + 4;
        int x = ax + 8;
        int y = ay + 8;
        if (x + cw > w - 2) {
            x = ax - 8 - cw;
        }
        x = Math.max(ContinentTab.SIDE, Math.min(x, w - cw - ContinentTab.SIDE));
        y = Math.max(RegionTab.EDGE, Math.min(y, h - ch - RegionTab.EDGE));

        gg.fill(x, y, x + cw, y + ch, RegionTab.BACK);
        gg.renderOutline(x, y, cw, ch, 0xFF4AA8B8);
        final NameEdit.Target target = target(i, j, index);
        final RegionTab.Box titleBox = NameEdit.title(gg, font, target, river.name(), mine, x + PAD, y + 4,
                cw - PAD * 2 - CLOSE - 4, mouseX, mouseY);
        NameEdit.finderLine(gg, font, finder, mine, x + PAD, y + 15, cw - PAD * 2);
        gg.drawString(font, where, x + PAD, y + 26, 0xFF9A9A9A, false);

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

    static NameEdit.Target target(int i, int j, int index) {
        return new NameEdit.Target(false, i, j, RegionInfo.RIVER + index);
    }
}
