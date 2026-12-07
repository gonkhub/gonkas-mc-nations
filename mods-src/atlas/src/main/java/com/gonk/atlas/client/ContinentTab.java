package com.gonk.atlas.client;

import java.util.ArrayList;
import java.util.List;

import com.gonk.atlas.ClientAtlas;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.net.AtlasNetwork;
import com.gonk.atlas.net.RegionInfo;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

// The continent card (#18, reworked in #42): what a click on a continent opens when the map is
// zoomed out far enough to show continents rather than regions.
//
//   header     continent name (editable by its discoverer), who discovered it, a close box
//   stats      size, regions explored, enemy levels, colonies and citizens, players there now,
//              deaths (click for who), the deadliest foe, Mob Champions slain - asked from the
//              server each time the card opens
//   regions    one line each: name, then what kind of land it is, its preset and its traits.
//              Resources are on the region cards, one zoom away; the continent card no longer
//              lists them.
//
// The card scales itself down when the screen is too small to hold it, so it never runs off the
// bottom or the sides.
final class ContinentTab {
    private static final int PAD = 5;
    private static final int CLOSE = 9;
    static final int SIDE = 28;
    private static boolean showDeaths;

    private record Row(String name, String summary) {
    }

    private record Stat(String text, int colour, boolean deaths) {
    }

    private ContinentTab() {
    }

    static void toggleDeaths() {
        showDeaths = !showDeaths;
    }

    // null until the continent's first region info has arrived (asked for on the way).
    static RegionTab.Bounds render(GuiGraphics gg, Font font, AtlasGeometry.Plate plate, int ax, int ay, int w, int h,
            int mouseX, int mouseY) {
        final RegionInfo first = ClientAtlas.info(plate.i(), plate.j(), 0);
        if (first == null) {
            return null;
        }
        final List<Row> rows = new ArrayList<>();
        for (int r = 0; r < plate.regionCount(); r++) {
            final RegionInfo info = ClientAtlas.info(plate.i(), plate.j(), r);
            if (info == null) {
                rows.add(new Row("...", ""));
                continue;
            }
            String summary = info.preset().isEmpty() ? info.kind()
                    : info.kind() + ", " + info.preset() + " (" + info.tier() + ")";
            if (!info.traits().isEmpty()) {
                summary += " - " + String.join(", ", info.traits());
            }
            rows.add(new Row(info.name(), summary));
        }
        final AtlasNetwork.Stats st = ClientAtlas.stats(plate.i(), plate.j());
        final List<Stat> stats = new ArrayList<>(stats(st));
        if (!first.frontier().isEmpty()) {
            stats.add(0, new Stat("Frontier: " + first.frontier(), 0xFFF2D27A, false));
        }

        final String title = first.continent();
        final boolean mine = NameEdit.mine(first, true);
        final String finderText = NameEdit.finderText(first.continentFinder(), mine);
        int contentW = Math.max(font.width(title) + CLOSE + 20, font.width(finderText));
        for (Stat s : stats) {
            contentW = Math.max(contentW, font.width(s.text));
        }
        for (Row row : rows) {
            contentW = Math.max(contentW, Math.max(font.width(row.name), font.width(row.summary) + 8));
        }
        contentW = Math.max(contentW, 180);
        final int cw = contentW + PAD * 2;
        final int ch = 4 + 11 + 11 + 4 + stats.size() * 10 + 6 + 11 + rows.size() * 22 + 2;

        // Scale down to fit; never up.
        final float scale = Math.min(1f, Math.min((h - 4f) / ch, (w - 2f * SIDE) / cw));
        final int sw = (int) Math.ceil(cw * scale);
        final int sh = (int) Math.ceil(ch * scale);
        int x = ax + 8;
        int y = ay + 8;
        if (x + sw > w - 2) {
            x = ax - 8 - sw;
        }
        // Clear of Xaero's button columns down both sides, which draw over anything under them.
        x = Math.max(SIDE, Math.min(x, w - sw - SIDE));
        y = Math.max(2, Math.min(y, h - sh - 2));
        final double mx = x + (mouseX - x) / scale;
        final double my = y + (mouseY - y) / scale;

        gg.pose().pushPose();
        gg.pose().translate(x, y, 0);
        gg.pose().scale(scale, scale, 1);
        gg.pose().translate(-x, -y, 0);

        gg.fill(x, y, x + cw, y + ch, 0xF0141414);
        gg.renderOutline(x, y, cw, ch, 0xFFB89A4A);
        final NameEdit.Target target = new NameEdit.Target(true, plate.i(), plate.j(), 0);
        final RegionTab.Box titleBox = NameEdit.title(gg, font, target, title, mine, x + PAD, y + 4,
                cw - PAD * 2 - CLOSE - 4, (int) mx, (int) my);
        NameEdit.finderLine(gg, font, first.continentFinder(), mine, x + PAD, y + 15, cw - PAD * 2);

        final RegionTab.Box close = new RegionTab.Box(x + cw - CLOSE - 3, y + 3, CLOSE, CLOSE);
        final boolean overClose = close.contains(mx, my);
        gg.fill(close.x(), close.y(), close.x() + CLOSE, close.y() + CLOSE, overClose ? 0xFF8A3030 : 0xFF3A3A3A);
        gg.drawString(font, "x", close.x() + 2, close.y(), 0xFFFFFFFF, false);

        int iy = y + 30;
        RegionTab.Box deathsBox = null;
        for (Stat s : stats) {
            int colour = s.colour;
            if (s.deaths) {
                deathsBox = new RegionTab.Box(x + PAD, iy - 1, font.width(s.text), 10);
                if (deathsBox.contains(mx, my)) {
                    colour = 0xFFFFFFFF;
                }
            }
            gg.drawString(font, s.text, x + PAD, iy, colour, false);
            iy += 10;
        }
        iy += 6;
        gg.drawString(font, "Regions", x + PAD, iy, 0xFFD8C98A, false);
        iy += 11;
        for (Row row : rows) {
            gg.drawString(font, row.name, x + PAD, iy, 0xFFFFFFFF, false);
            gg.drawString(font, row.summary, x + PAD + 8, iy + 10, 0xFF9A9A9A, false);
            iy += 22;
        }
        gg.pose().popPose();

        final boolean overDeaths = deathsBox != null && deathsBox.contains(mx, my);
        if (overClose) {
            gg.renderComponentTooltip(font, List.of(Component.literal("Close (Esc)")), mouseX, mouseY);
        } else if (overDeaths) {
            gg.renderComponentTooltip(font, List.of(Component.literal(showDeaths ? "Click to hide" : "Click for who")),
                    mouseX, mouseY);
        } else if (titleBox != null && titleBox.contains(mx, my)) {
            gg.renderComponentTooltip(font, List.of(Component.literal(NameEdit.hint(NameEdit.editing(target)))),
                    mouseX, mouseY);
        }
        return new RegionTab.Bounds(new RegionTab.Box(x, y, sw, sh), toScreen(close, x, y, scale),
                titleBox == null ? null : toScreen(titleBox, x, y, scale),
                deathsBox == null ? null : toScreen(deathsBox, x, y, scale));
    }

    static RegionTab.Box toScreen(RegionTab.Box b, int x, int y, float scale) {
        return new RegionTab.Box(x + (int) ((b.x() - x) * scale), y + (int) ((b.y() - y) * scale),
                Math.max(1, (int) Math.ceil(b.w() * scale)), Math.max(1, (int) Math.ceil(b.h() * scale)));
    }

    private static List<Stat> stats(AtlasNetwork.Stats s) {
        final List<Stat> out = new ArrayList<>();
        final int grey = 0xFFD0D0D0;
        if (s == null) {
            out.add(new Stat("Counting...", grey, false));
            return out;
        }
        out.add(new Stat("Size: " + String.format("%,d", s.width()) + " x " + String.format("%,d", s.depth())
                + " blocks", grey, false));
        out.add(new Stat("Regions explored: " + s.regionsFound() + " of " + s.regionCount(), grey, false));
        if (s.levelMin() >= 0) {
            out.add(new Stat("Enemies: Level " + s.levelMin() + (s.levelMax() > s.levelMin() ? "-" + s.levelMax() : ""),
                    0xFFE0A050, false));
        }
        if (s.colonies() >= 0) {
            out.add(new Stat("Colonies: " + s.colonies() + (s.colonies() > 0 ? " (" + s.citizens() + " citizens)" : ""),
                    grey, false));
        }
        out.add(new Stat("Players here now: " + s.players(), grey, false));
        out.add(new Stat("Deaths: " + s.deaths() + (s.deaths() > 0 ? (showDeaths ? "  [-]" : "  [+]") : ""),
                0xFFE07070, s.deaths() > 0));
        if (showDeaths) {
            for (String line : s.topDeaths()) {
                out.add(new Stat("   " + line, 0xFFB08080, false));
            }
        }
        if (!s.foe().isEmpty()) {
            final ResourceLocation id = ResourceLocation.tryParse(s.foe());
            final String name = id != null && BuiltInRegistries.ENTITY_TYPE.containsKey(id)
                    ? BuiltInRegistries.ENTITY_TYPE.get(id).getDescription().getString() : s.foe();
            out.add(new Stat("Deadliest foe: " + name + " (" + s.foeKills() + ")", grey, false));
        }
        out.add(new Stat("Champions slain: " + s.champions(), grey, false));
        return out;
    }
}
