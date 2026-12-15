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
//   header     region name (editable by its discoverer, #18), continent and preset, who
//              discovered it, a close box
//   danger     enemy levels and spawn rate on one line, then traits, hazards and boons
//              (#40-#42); hovering a line explains it
//   land       Specialty (#104), Ground (stone and ores, or a sea's bed), Trees
//   life       Monsters, Animals, drawn as themselves (MobPortraits), falling back to the
//              spawn egg, then to a "?" slot. A hovered mob turns.
//   footer     the legend for the green "abundant" frame, only when something is framed
//   tooltip    hovering over any icon names it, and says when it is abundant
//
// Laid out 2026-12-15 (atlas 1.39.0) after "the region info card is getting busy and cluttered":
// each section's label sits to the left of its row instead of on a line of its own, the two
// enemy lines are one, and the groups are split by a rule. The Plants row is gone: it showed
// the region's ROLLED wild plants, which read as everything that grows there and was not (a
// biome's own plants still grow beside them), so it misled more than it told. The roll itself
// is unchanged and `/atlas info` still lists it.
//
// Laid out fresh every frame from the RegionInfo; nothing here is cached beyond the frame, so a
// resized window or a late-arriving info just lays out again.
final class RegionTab {
    private static final int PAD = 6;
    private static final int ITEM = 16;
    private static final int ITEM_STRIDE = 18;
    private static final int MOB = 22;
    private static final int MOB_STRIDE = 24;
    // Both grids are the same width, so every row lines up under the one before.
    private static final int GRID = 144;
    private static final int ITEMS_PER_ROW = GRID / ITEM_STRIDE;
    private static final int MOBS_PER_ROW = GRID / MOB_STRIDE;
    private static final int GAP = 4;
    private static final int RULE = 0xFF3A3A3A;
    private static final int LABEL = 0xFFD8C98A;
    private static final int CLOSE = 9;
    static final int SIDE = 28;
    // Kept clear above and below: Xaero writes the coordinates and biome along the top and the
    // zoom along the bottom, and up to 1.38.0 a tall card sat over both.
    static final int EDGE = 14;
    // Opaque: at 0xF0 the region names and coordinates under a card showed through it.
    static final int BACK = 0xFF141414;
    // A little in front of the labels (300). NOT in front of Xaero's player arrow (971): tried,
    // and item icons and mob portraits add their own depth on top of the card's, which put them
    // over Xaero's right-click menu (973). The arrow showing over a card is the lesser fault.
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

    // A labelled row (or rows) of icons. `group` changes where a rule is drawn above it. `note`
    // is written after the icons, on the first row: the specialty's name.
    private record Section(String label, List<Entry> entries, boolean mobs, int group, String note) {
        int per() {
            return mobs ? MOBS_PER_ROW : ITEMS_PER_ROW;
        }

        int stride() {
            return mobs ? MOB_STRIDE : ITEM_STRIDE;
        }

        int size() {
            return mobs ? MOB : ITEM;
        }

        int rows() {
            return (entries.size() + per() - 1) / per();
        }

        int height() {
            return rows() * stride();
        }
    }

    private RegionTab() {
    }

    // A line of text under the header (#40-#42): the enemies, the traits, each hazard and boon.
    // `tip` is shown when hovered.
    private record Line(String text, int colour, String tip) {
    }

    // The enemy spawn rate (#48), from the region's monster-cap multiplier. Within 10% of vanilla
    // reads as Normal: traits multiply together, and a 0.95 is not worth a word.
    static Line spawnRate(double cap) {
        if (cap < 0.9) {
            return new Line("Low", 0xFF80D080, "Fewer monsters than usual spawn here");
        }
        if (cap > 1.1) {
            return new Line("High", 0xFFFF7060, "More monsters than usual spawn here");
        }
        return new Line("Normal", 0xFFC0C0C0, "Monsters spawn here at the usual rate");
    }

    // "Enemies: Level 1-8, Normal spawns", or "Enemies: High spawns" where there are no levels.
    // One line, one tooltip saying both.
    static Line enemies(RegionInfo info) {
        final Line rate = spawnRate(info.monsterCap());
        if (info.levelMin() < 0) {
            return new Line("Enemies: " + rate.text + " spawns", rate.colour, rate.tip);
        }
        final String levels = "Level " + info.levelMin()
                + (info.levelMax() > info.levelMin() ? "-" + info.levelMax() : "");
        final int colour = rate.colour == 0xFFC0C0C0 ? 0xFFE0A050 : rate.colour;
        return new Line("Enemies: " + levels + ", " + rate.text + " spawns", colour,
                "Monster levels here, by distance from spawn and the region's danger. " + rate.tip + ".");
    }

    private static List<Line> lines(RegionInfo info) {
        final List<Line> out = new ArrayList<>();
        out.add(enemies(info));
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
                out.add(new Line("⚠ " + e.name() + tag, colour, e.text()));
            }
        }
        for (String id : info.boons()) {
            final EffectInfo.Info e = EffectInfo.get(id);
            if (e != null) {
                out.add(new Line("✦ " + e.name(), 0xFF60E080, e.text()));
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
        boolean anyAbundant = false;
        int labelW = 0;
        for (Section s : sections) {
            labelW = Math.max(labelW, font.width(s.label));
            for (Entry e : s.entries) {
                anyAbundant |= e.abundant;
            }
        }
        labelW += 6;
        final String legend = anyAbundant ? "abundant in this region" : "";

        int contentW = labelW + GRID;
        for (Line l : lines) {
            contentW = Math.max(contentW, font.width(l.text));
        }
        for (Section s : sections) {
            if (s.note != null) {
                contentW = Math.max(contentW, labelW + s.entries.size() * ITEM_STRIDE + 2 + font.width(s.note));
            }
        }
        final boolean mine = NameEdit.mine(info, false);
        final String finderText = NameEdit.finderText(info.regionFinder(), mine);
        final int cw = Math.max(Math.max(font.width(title) + CLOSE + 20, Math.max(font.width(sub),
                font.width(finderText))), contentW) + PAD * 2;
        // header 37, rule + 4, the lines, then each group behind a rule, then the legend.
        int ch = 37 + 4 + lines.size() * 10;
        int group = -1;
        for (Section s : sections) {
            ch += s.group != group ? 2 + GAP * 2 : GAP;
            group = s.group;
            ch += s.height();
        }
        ch += legend.isEmpty() ? 4 : 4 + 11;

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

        int iy = y + 37;
        rule(gg, x, iy, cw);
        iy += 4;
        Line hoveredLine = null;
        for (Line l : lines) {
            gg.drawString(font, l.text, x + PAD, iy, l.colour, false);
            if (l.tip != null && mx >= x + PAD && mx < x + PAD + font.width(l.text) && my >= iy - 1 && my < iy + 9) {
                hoveredLine = l;
            }
            iy += 10;
        }
        Entry hovered = null;
        group = -1;
        final int gx = x + PAD + labelW;
        for (Section s : sections) {
            if (s.group != group) {
                iy += GAP;
                rule(gg, x, iy, cw);
                iy += 2 + GAP;
                group = s.group;
            } else {
                iy += GAP;
            }
            final int size = s.size();
            final int stride = s.stride();
            gg.drawString(font, s.label, x + PAD, iy + 1 + (size - 8) / 2, LABEL, false);
            for (int k = 0; k < s.entries.size(); k++) {
                final Entry e = s.entries.get(k);
                final int sx = gx + 1 + (k % s.per()) * stride;
                final int sy = iy + 1 + (k / s.per()) * stride;
                final boolean over = mx >= sx - 1 && my >= sy - 1 && mx < sx + size + 1 && my < sy + size + 1;
                drawEntry(gg, font, e, sx, sy, size, over);
                if (over) {
                    hovered = e;
                }
            }
            if (s.note != null) {
                gg.drawString(font, s.note, gx + s.entries.size() * stride + 2, iy + 1 + (size - 8) / 2,
                        0xFFE8E0C0, false);
            }
            iy += s.height();
        }

        // Legend: the frame, then what it means.
        if (!legend.isEmpty()) {
            final int ly = y + ch - 11;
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

    private static void rule(GuiGraphics gg, int x, int y, int cw) {
        gg.fill(x + PAD, y, x + cw - PAD, y + 1, RULE);
    }

    static void drawEntry(GuiGraphics gg, Font font, Entry e, int x, int y, int size, boolean hovered) {
        if (e.mob != null) {
            gg.fill(x, y, x + size, y + size, hovered ? 0xFF343434 : 0xFF262626);
        }
        if (e.abundant) {
            gg.renderOutline(x - 1, y - 1, size + 2, size + 2, GREEN);
        }
        if (e.mob == null) {
            gg.renderItem(e.stack, x, y);
            return;
        }
        if (MobPortraits.draw(gg, e.mob, x, y, size, hovered)) {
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

    private static final int LAND = 0;
    private static final int LIFE = 1;

    private static List<Section> sections(RegionInfo info) {
        final List<Section> out = new ArrayList<>();
        // The place's specialty (#104), worked out here from the preset or sea type name the card
        // already carries, so the packet is unchanged.
        final com.gonk.atlas.content.Specialties.Def special =
                com.gonk.atlas.content.Specialties.byName(info.sea(), info.preset());
        if (special != null) {
            final Entry e = item(special.item().getId().toString(), false);
            if (e != null) {
                final List<Entry> only = new ArrayList<>();
                only.add(e);
                add(out, "Specialty", only, false, LAND, e.name().getString());
            }
        }
        final List<Entry> ground = new ArrayList<>();
        // The region's stone leads the ground row, never framed. Seas have no ores; their `stone`
        // is the seabed (#70).
        if (!info.sea()) {
            ground.add(item(info.stone().isEmpty() ? "minecraft:stone" : info.stone(), false));
        } else if (!info.stone().isEmpty()) {
            final List<Entry> bed = new ArrayList<>();
            bed.add(item(info.stone(), false));
            add(out, "Seabed", bed, false, LAND, null);
        }
        info.ores().forEach(e -> ground.add(item(e.id(), e.abundant())));
        add(out, "Ground", ground, false, LAND, null);
        // Trees as their logs; the universal ones (oak) come first.
        final List<Entry> trees = new ArrayList<>();
        info.trees().forEach(e -> trees.add(item(e.id(), e.abundant())));
        add(out, "Trees", trees, false, LAND, null);
        final List<Entry> monsters = new ArrayList<>();
        info.monsters().forEach(e -> monsters.add(mob(e.id(), e.abundant())));
        add(out, "Monsters", monsters, true, LIFE, null);
        final List<Entry> animals = new ArrayList<>();
        info.creatures().forEach(e -> animals.add(mob(e.id(), e.abundant())));
        add(out, "Animals", animals, true, LIFE, null);
        return out;
    }

    private static void add(List<Section> out, String label, List<Entry> entries, boolean mobs, int group,
            String note) {
        entries.removeIf(e -> e == null);
        if (!entries.isEmpty()) {
            out.add(new Section(label, entries, mobs, group, note));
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
