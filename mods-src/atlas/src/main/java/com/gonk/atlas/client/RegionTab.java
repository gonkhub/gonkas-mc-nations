package com.gonk.atlas.client;

import java.util.ArrayList;
import java.util.List;

import com.gonk.atlas.effects.EffectInfo;
import com.gonk.atlas.net.RegionInfo;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;

// The pinned region tab: the panel a click on the map leaves where it landed.
//
//   header     region name (editable by its discoverer, #18), continent, who discovered it, a
//              close box
//   lines      enemy levels, traits, hazards and boons (#40-#42); hovering one explains it
//   sections   Specialty (#104), Stone & ores, Plants, Trees, Monsters, Animals - each labelled, each a row (or
//              rows) of icons. Mobs are drawn as themselves (MobPortraits), falling back to the
//              spawn egg, then to a "?" slot. Abundant entries keep the green frame.
//   footer     the legend for that frame
//   tooltip    hovering over any icon names it, and says when it is abundant
//
// Laid out fresh every frame from the RegionInfo; nothing here is cached beyond the frame, so a
// resized window or a late-arriving info just lays out again.
final class RegionTab {
    private static final int PAD = 5;
    private static final int ITEM = 16;
    private static final int ITEM_STRIDE = 19;
    private static final int ITEMS_PER_ROW = 9;
    private static final int MOB = 22;
    private static final int MOB_STRIDE = 24;
    private static final int MOBS_PER_ROW = 7;
    private static final int CLOSE = 9;
    static final int SIDE = 28;
    // Kept clear above and below: Xaero writes the coordinates and biome along the top and the
    // zoom along the bottom, and up to 1.38.0 a tall card sat over both.
    static final int EDGE = 14;
    // Opaque: at 0xF0 the region names and coordinates under a card showed through it.
    static final int BACK = 0xFF141414;
    // A little in front of the labels (300). NOT in front of Xaero's player arrow (971): tried,
    // and item icons and mob portraits add their own depth on top of the card's, which put them
    // over Xaero's right-click menu (973) and blanked the portraits on a shrunk card. The arrow
    // showing over a card is the lesser fault.
    static final float Z = 310f;

    // Where a card of sw x sh goes for a click at (ax, ay) on a w x h screen. Beside the click,
    // clear of Xaero's button columns and its readouts. A card that is big for the screen (a
    // third of its width or more: GUI scale 3 at 1280x720) docks against the side AWAY from the
    // click instead, so the place clicked - often a colony - stays in view and can be clicked.
    static int[] place(int ax, int ay, int sw, int sh, int w, int h) {
        int x;
        int y;
        if (sw * 3 > w) {
            x = ax > w / 2 ? SIDE : w - sw - SIDE;
            y = ay - sh / 3;
        } else {
            x = ax + 8;
            y = ay + 8;
            if (x + sw > w - 2) {
                x = ax - 8 - sw;
            }
        }
        // A few px more on the right, where Xaero's compass sits at the top.
        x = Math.max(SIDE, Math.min(x, w - sw - SIDE - 4));
        y = Math.max(EDGE, Math.min(y, h - sh - EDGE));
        return new int[] {x, y};
    }
    private static final int GREEN = 0xFF3BD16F;

    // Screen-space boxes from the last render, for the click handler.
    record Box(int x, int y, int w, int h) {
        boolean contains(double mx, double my) {
            return mx >= x && my >= y && mx < x + w && my < y + h;
        }
    }

    // `title` is the name's click box, null unless this player may rename it (#18). `deaths` is
    // the continent card's death line (#42), null elsewhere.
    record Bounds(Box tab, Box close, Box title, Box deaths) {
    }

    record Entry(ItemStack stack, EntityType<?> mob, Component name, boolean abundant) {
    }

    private record Section(String label, List<Entry> entries, boolean mobs) {
        int rows() {
            final int per = mobs ? MOBS_PER_ROW : ITEMS_PER_ROW;
            return (entries.size() + per - 1) / per;
        }

        int height() {
            return 11 + rows() * (mobs ? MOB_STRIDE : ITEM_STRIDE);
        }
    }

    private RegionTab() {
    }

    // A line of text under the header (#40-#42): the enemy levels, the traits, each hazard and boon.
    // `tip` is shown when hovered.
    private record Line(String text, int colour, String tip) {
    }

    // The enemy spawn rate (#48), from the region's monster-cap multiplier. Within 10% of vanilla
    // reads as Normal: traits multiply together, and a 0.95 is not worth a word.
    static Line spawnRate(double cap) {
        if (cap < 0.9) {
            return new Line("Enemy spawns: Low", 0xFF80D080, "Fewer monsters than usual spawn here");
        }
        if (cap > 1.1) {
            return new Line("Enemy spawns: High", 0xFFFF7060, "More monsters than usual spawn here");
        }
        return new Line("Enemy spawns: Normal", 0xFFC0C0C0, "Monsters spawn here at the usual rate");
    }

    private static List<Line> lines(RegionInfo info) {
        final List<Line> out = new ArrayList<>();
        if (info.levelMin() >= 0) {
            out.add(new Line("Enemies: Level " + info.levelMin()
                    + (info.levelMax() > info.levelMin() ? "-" + info.levelMax() : ""), 0xFFE0A050,
                    "Monster levels here, by distance from spawn and the region's danger"));
        }
        out.add(spawnRate(info.monsterCap()));
        if (!info.traits().isEmpty()) {
            out.add(new Line("Traits: " + String.join(", ", info.traits()), 0xFFB0B0FF, null));
        }
        for (String id : info.hazards()) {
            final EffectInfo.Info e = EffectInfo.get(id);
            if (e != null) {
                final int colour = switch (e.severity()) {
                    case PUNISHING -> 0xFFFF6060;
                    case MEDIUM -> 0xFFFFB040;
                    default -> 0xFFE8E070;
                };
                final String tag = switch (e.severity()) {
                    case PUNISHING -> " (punishing)";
                    case MEDIUM -> "";
                    default -> " (mild)";
                };
                out.add(new Line("\u26a0 " + e.name() + tag, colour, e.text()));
            }
        }
        for (String id : info.boons()) {
            final EffectInfo.Info e = EffectInfo.get(id);
            if (e != null) {
                out.add(new Line("\u2726 " + e.name(), 0xFF60E080, e.text()));
            }
        }
        return out;
    }

    // Draws the tab anchored at (ax, ay) - the click point - kept inside a w x h screen, plus the
    // tooltip for whatever icon or line is under the mouse. Scales itself down when the screen is
    // too small for it. Returns where it went, in screen space.
    static Bounds render(GuiGraphics gg, Font font, RegionInfo info, int ax, int ay, int w, int h, int mouseX,
            int mouseY) {
        final List<Section> sections = sections(info);
        final List<Line> lines = lines(info);
        final String title = info.name();
        // A preset region says so under its name: "Varrow, Great Desert (Rare)". A sea (#58) gives its
        // type and water instead: "Fishing Banks (Common), warm water".
        // A frontier tier (#99) is not shown: what it does shows in the rolls.
        final String land = info.continent();
        final String sub = info.sea() ? (info.continent().isEmpty() ? "" : info.continent() + ", ") + seaLine(info)
                : info.preset().isEmpty() ? land
                : land + ", " + info.preset() + " (" + info.tier() + ")";
        final String legend = info.sea() ? "" : "abundant in this region";

        int contentW = Math.max(ITEMS_PER_ROW * ITEM_STRIDE, MOBS_PER_ROW * MOB_STRIDE);
        for (Line l : lines) {
            contentW = Math.max(contentW, font.width(l.text));
        }
        for (Section s : sections) {
            contentW = Math.max(contentW, font.width(s.label));
        }
        final boolean mine = NameEdit.mine(info, false);
        final String finderText = NameEdit.finderText(info.regionFinder(), mine);
        final int cw = Math.max(Math.max(font.width(title) + CLOSE + 20, Math.max(font.width(sub),
                font.width(finderText))), contentW) + PAD * 2;
        final int linesH = lines.isEmpty() ? 0 : lines.size() * 10 + 3;
        int ch = 4 + 10 + 11 + 11 + 2 + linesH;
        for (Section s : sections) {
            ch += s.height();
        }
        ch += 12;

        final float scale = Math.min(1f, Math.min((h - 2f * EDGE) / ch, (w - 2f * SIDE) / cw));
        final int sw = (int) Math.ceil(cw * scale);
        final int sh = (int) Math.ceil(ch * scale);
        final int[] at = place(ax, ay, sw, sh, w, h);
        final int x = at[0];
        final int y = at[1];
        final double mx = x + (mouseX - x) / scale;
        final double my = y + (mouseY - y) / scale;

        gg.pose().pushPose();
        gg.pose().translate(x, y, 0);
        gg.pose().scale(scale, scale, 1);
        gg.pose().translate(-x, -y, 0);

        gg.fill(x, y, x + cw, y + ch, BACK);
        gg.renderOutline(x, y, cw, ch, 0xFF7A7A7A);
        final NameEdit.Target target = new NameEdit.Target(false, info.i(), info.j(), info.region());
        final Box titleBox = NameEdit.title(gg, font, target, title, mine, x + PAD, y + 4,
                cw - PAD * 2 - CLOSE - 4, (int) mx, (int) my);
        gg.drawString(font, sub, x + PAD, y + 15, 0xFFAAAAAA, false);
        NameEdit.finderLine(gg, font, info.regionFinder(), mine, x + PAD, y + 26, cw - PAD * 2);

        final Box close = new Box(x + cw - CLOSE - 3, y + 3, CLOSE, CLOSE);
        final boolean overClose = close.contains(mx, my);
        gg.fill(close.x, close.y, close.x + CLOSE, close.y + CLOSE, overClose ? 0xFF8A3030 : 0xFF3A3A3A);
        gg.drawString(font, "x", close.x + 2, close.y, 0xFFFFFFFF, false);

        int iy = y + 38;
        Line hoveredLine = null;
        for (Line l : lines) {
            gg.drawString(font, l.text, x + PAD, iy, l.colour, false);
            if (l.tip != null && mx >= x + PAD && mx < x + PAD + font.width(l.text) && my >= iy - 1 && my < iy + 9) {
                hoveredLine = l;
            }
            iy += 10;
        }
        if (!lines.isEmpty()) {
            iy += 3;
        }
        Entry hovered = null;
        for (Section s : sections) {
            gg.drawString(font, s.label, x + PAD, iy, 0xFFD8C98A, false);
            iy += 11;
            final int per = s.mobs ? MOBS_PER_ROW : ITEMS_PER_ROW;
            final int stride = s.mobs ? MOB_STRIDE : ITEM_STRIDE;
            final int size = s.mobs ? MOB : ITEM;
            for (int k = 0; k < s.entries.size(); k++) {
                final Entry e = s.entries.get(k);
                final int sx = x + PAD + 1 + (k % per) * stride;
                final int sy = iy + 1 + (k / per) * stride;
                drawEntry(gg, font, e, sx, sy, size);
                if (mx >= sx - 1 && my >= sy - 1 && mx < sx + size + 1 && my < sy + size + 1) {
                    hovered = e;
                }
            }
            iy += s.rows() * stride;
        }

        // Legend: the frame, then what it means.
        final int ly = y + ch - 11;
        if (!legend.isEmpty()) {
            gg.renderOutline(x + PAD, ly, 8, 8, GREEN);
            gg.drawString(font, legend, x + PAD + 12, ly, 0xFF8A8A8A, false);
        }
        gg.pose().popPose();

        if (hovered != null) {
            final List<Component> tip = new ArrayList<>();
            tip.add(hovered.name);
            if (hovered.abundant) {
                tip.add(Component.literal("Abundant here").withStyle(ChatFormatting.GREEN));
            }
            gg.renderComponentTooltip(font, tip, mouseX, mouseY);
        } else if (hoveredLine != null) {
            gg.renderComponentTooltip(font, List.of(Component.literal(hoveredLine.tip)), mouseX, mouseY);
        } else if (overClose) {
            gg.renderComponentTooltip(font, List.of(Component.literal("Close (Esc)")), mouseX, mouseY);
        } else if (titleBox != null && titleBox.contains(mx, my)) {
            gg.renderComponentTooltip(font, List.of(Component.literal(NameEdit.hint(NameEdit.editing(target)))),
                    mouseX, mouseY);
        }
        return new Bounds(new Box(x, y, sw, sh), ContinentTab.toScreen(close, x, y, scale),
                titleBox == null ? null : ContinentTab.toScreen(titleBox, x, y, scale), null);
    }

    static void drawEntry(GuiGraphics gg, Font font, Entry e, int x, int y, int size) {
        if (e.mob != null) {
            gg.fill(x, y, x + size, y + size, 0xFF262626);
        }
        if (e.abundant) {
            gg.renderOutline(x - 1, y - 1, size + 2, size + 2, GREEN);
            gg.renderOutline(x - 2, y - 2, size + 4, size + 4, GREEN);
        }
        if (e.mob == null) {
            gg.renderItem(e.stack, x, y);
            return;
        }
        if (MobPortraits.draw(gg, e.mob, x, y, size)) {
            return;
        }
        final int off = (size - ITEM) / 2;
        if (!e.stack.isEmpty()) {
            gg.renderItem(e.stack, x + off, y + off);
        } else {
            gg.drawString(font, "?", x + (size - font.width("?")) / 2, y + (size - 8) / 2, 0xFFAAAAAA, false);
        }
    }

    private static String seaLine(RegionInfo info) {
        if (info.tier().isEmpty()) {
            return info.preset();
        }
        return info.preset() + " (" + info.tier() + ")" + (info.kind().isEmpty() ? "" : ", "
                + info.kind().toLowerCase() + " water");
    }

    private static List<Section> sections(RegionInfo info) {
        final List<Section> out = new ArrayList<>();
        // The place's specialty (#104), worked out here from the preset or sea type name the card
        // already carries, so the packet is unchanged.
        final com.gonk.atlas.content.Specialties.Def special =
                com.gonk.atlas.content.Specialties.byName(info.sea(), info.preset());
        if (special != null) {
            final List<Entry> only = new ArrayList<>();
            only.add(item(special.item().getId().toString(), false));
            add(out, only.get(0) == null ? "Specialty" : "Specialty: " + only.get(0).name().getString(), only, false);
        }
        final List<Entry> ores = new ArrayList<>();
        // The region's stone leads the ore row, never framed. Seas have no ores; their `stone` is
        // the seabed (#70), shown on its own row when the sea has one.
        if (!info.sea()) {
            ores.add(item(info.stone().isEmpty() ? "minecraft:stone" : info.stone(), false));
        } else if (!info.stone().isEmpty()) {
            final List<Entry> bed = new ArrayList<>();
            bed.add(item(info.stone(), false));
            add(out, "Seabed", bed, false);
        }
        info.ores().forEach(e -> ores.add(item(e.id(), e.abundant())));
        add(out, "Stone & ores", ores, false);
        final List<Entry> plants = new ArrayList<>();
        info.plants().forEach(e -> plants.add(item(e.id(), e.abundant())));
        add(out, "Plants", plants, false);
        // Trees as their logs; the universal ones (oak) come first.
        final List<Entry> trees = new ArrayList<>();
        info.trees().forEach(e -> trees.add(item(e.id(), e.abundant())));
        add(out, "Trees", trees, false);
        final List<Entry> monsters = new ArrayList<>();
        info.monsters().forEach(e -> monsters.add(mob(e.id(), e.abundant())));
        add(out, "Monsters", monsters, true);
        final List<Entry> animals = new ArrayList<>();
        info.creatures().forEach(e -> animals.add(mob(e.id(), e.abundant())));
        add(out, "Animals", animals, true);
        return out;
    }

    private static void add(List<Section> out, String label, List<Entry> entries, boolean mobs) {
        entries.removeIf(e -> e == null);
        if (!entries.isEmpty()) {
            out.add(new Section(label, entries, mobs));
        }
    }

    // null when the id names no item in this game - a mod that the server has and we do not.
    static Entry item(String id, boolean abundant) {
        final ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl == null || !BuiltInRegistries.ITEM.containsKey(rl)) {
            return null;
        }
        final ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.get(rl));
        return stack.isEmpty() ? null : new Entry(stack, null, stack.getHoverName(), abundant);
    }

    private static Entry mob(String id, boolean abundant) {
        final ResourceLocation rl = ResourceLocation.tryParse(id);
        final EntityType<?> type = rl == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(rl).orElse(null);
        if (type == null) {
            return null;
        }
        final SpawnEggItem egg = SpawnEggItem.byId(type);
        return new Entry(egg == null ? ItemStack.EMPTY : new ItemStack(egg), type, type.getDescription(), abundant);
    }
}
