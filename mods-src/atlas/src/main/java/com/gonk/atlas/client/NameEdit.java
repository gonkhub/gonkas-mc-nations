package com.gonk.atlas.client;

import com.gonk.atlas.ClientAtlas;
import com.gonk.atlas.net.RegionInfo;
import com.gonk.atlas.server.Renames;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

// The name on a card turned into a text field (#18). Only the player who discovered the
// continent or region gets one: they click the name, type, Enter saves, Esc puts it back. The
// server checks again on every rename (AtlasNetwork.rename), so this is a convenience, not the
// lock. Keys go here, not to the map, while it is open (XaeroAtlasLayer routes them).
final class NameEdit {
    record Target(boolean continent, int i, int j, int region) {
    }

    private static Target target;
    private static String text = "";

    private NameEdit() {
    }

    static boolean active() {
        return target != null;
    }

    static boolean editing(Target t) {
        return t.equals(target);
    }

    static void start(Target t, String current) {
        target = t;
        text = current;
    }

    static void cancel() {
        target = null;
        text = "";
    }

    static void submit() {
        if (target == null) {
            return;
        }
        final String name = Renames.clean(text);
        if (!name.isEmpty()) {
            ClientAtlas.rename(target.i(), target.j(), target.region(), target.continent(), name);
        }
        cancel();
    }

    static void type(char c) {
        if (Renames.allowed(c) && text.length() < Renames.MAX_NAME) {
            text += c;
        }
    }

    static void backspace() {
        if (!text.isEmpty()) {
            text = text.substring(0, text.length() - 1);
        }
    }

    static void paste() {
        for (char c : Minecraft.getInstance().keyboardHandler.getClipboard().toCharArray()) {
            type(c);
        }
    }

    // True when the local player is the one who found it - the only one who may rename it.
    static boolean mine(String finderId) {
        final var player = Minecraft.getInstance().player;
        return player != null && !finderId.isEmpty() && finderId.equals(player.getUUID().toString());
    }

    static boolean mine(RegionInfo info, boolean continent) {
        return mine(continent ? info.continentFinderId() : info.regionFinderId());
    }

    // Draws the card's name line at (x, y): a field while editing, the name with a pencil when it
    // is yours to rename, the plain name otherwise. Returns the box a click should open the field
    // from, or null when the name is not editable by this player.
    static RegionTab.Box title(GuiGraphics gg, Font font, Target t, String name, boolean mine, int x, int y,
            int width, int mx, int my) {
        if (editing(t)) {
            final int w = Math.max(width, font.width(text) + 10);
            gg.fill(x - 2, y - 2, x + w, y + 10, 0xFF000000);
            gg.renderOutline(x - 2, y - 2, w + 2, 12, 0xFFF2D27A);
            final boolean caret = (System.currentTimeMillis() / 500) % 2 == 0;
            gg.drawString(font, text + (caret ? "_" : ""), x, y, 0xFFFFFFFF, false);
            return new RegionTab.Box(x - 2, y - 2, w + 2, 12);
        }
        gg.drawString(font, name, x, y, 0xFFFFFFFF, true);
        if (!mine) {
            return null;
        }
        final int nw = font.width(name);
        final RegionTab.Box box = new RegionTab.Box(x - 1, y - 1, nw + 12, 11);
        final boolean over = box.contains(mx, my);
        gg.drawString(font, "✎", x + nw + 3, y, over ? 0xFFF2D27A : 0xFF8A8A8A, false);
        if (over) {
            gg.fill(x, y + 9, x + nw, y + 10, 0xFFF2D27A);
        }
        return box;
    }

    // The line under the name: how the last rename went for a few seconds, else who found it.
    static void finderLine(GuiGraphics gg, Font font, String finder, boolean mine, int x, int y, int maxW) {
        final var n = ClientAtlas.notice();
        if (n != null) {
            gg.drawString(font, font.plainSubstrByWidth(n.message(), maxW), x, y, n.ok() ? 0xFF6BDB8A : 0xFFFF7070,
                    false);
            return;
        }
        gg.drawString(font, font.plainSubstrByWidth(finderText(finder, mine), maxW), x, y, 0xFF8A8A8A, false);
    }

    static String finderText(String finder, boolean mine) {
        return finder.isEmpty() ? "Undiscovered"
                : mine ? "Discovered by you - click the name to rename" : "Discovered by " + finder;
    }

    static String hint(boolean editing) {
        return editing ? "Enter to save, Esc to cancel" : "Click to rename";
    }
}
