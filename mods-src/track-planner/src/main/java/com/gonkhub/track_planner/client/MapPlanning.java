package com.gonkhub.track_planner.client;

import com.gonkhub.track_planner.BlueprintsPayload;
import com.gonkhub.track_planner.MapPlanRequest;
import com.gonkhub.track_planner.TrackPlanner;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Matrix4f;

import java.util.List;

/**
 * Planning a line from Xaero's World Map, Factorio style. The rail button (top left, under Create's
 * train map toggle) turns planning on; then left-click the start, a guide line follows the cursor, and
 * left-click the destination. The server plans it and the new blueprint appears on the map and as ghost
 * track in the world. Right-click drops the start, or turns planning off when there is none.
 * The option buttons below it only show while planning is on, folding back into the rail button when it is off
 * (which then shows small marks for whichever options are on). The first switches single / double track (second
 * line on the right or left); it starts from the
 * Rail Planner in hand and changes that planner too, so the map and the N key agree. The third button turns
 * automatic signals on or off for lines planned here (off to begin with; the Rail Planner itself never plans them).
 * The fourth switches what the two clicks mean: instead of planning a new line, put signals along the track that is
 * already there, from the first click to the second (the way trains run).
 */
@EventBusSubscriber(modid = TrackPlanner.MOD_ID, value = Dist.CLIENT)
public final class MapPlanning {
    public static final int BUTTON_X = 3, BUTTON_Y = 46, BUTTON_W = 26, BUTTON_H = 14;
    public static final int DOUBLE_Y = BUTTON_Y + BUTTON_H + 2;
    public static final int SIGNALS_Y = DOUBLE_Y + BUTTON_H + 2;
    public static final int EXISTING_Y = SIGNALS_Y + BUTTON_H + 2;
    static final int BLUE = 0xFF78CDFF, DARK = 0xC0102030, WHITE = 0xFFFFFFFF, GREY = 0xFF9AA4AE;

    static boolean active;
    /** Double track for lines planned here: 0 single, 1 second line on the right, -1 on the left. */
    static int parallel;
    /** Plan automatic signals along lines planned here. */
    static boolean signals;

    /** The two clicks put signals along existing track instead of planning a new line. */
    static boolean existing;

    static boolean overExisting(double mx, double my) {
        return active && mx >= BUTTON_X && my >= EXISTING_Y && mx < BUTTON_X + BUTTON_W && my < EXISTING_Y + BUTTON_H;
    }

    static boolean overSignals(double mx, double my) {
        return active && mx >= BUTTON_X && my >= SIGNALS_Y && mx < BUTTON_X + BUTTON_W && my < SIGNALS_Y + BUTTON_H;
    }
    /** World x,z of the start, once clicked. */
    static double[] start;
    /** Waiting for the server: when the request went out, and which blueprint set was current then. */
    static long pendingSince;
    static int pendingVersion;
    /** A click handled here also has its release kept from the map. */
    static boolean swallowRelease;

    static boolean overButton(double mx, double my) {
        return mx >= BUTTON_X && my >= BUTTON_Y && mx < BUTTON_X + BUTTON_W && my < BUTTON_Y + BUTTON_H;
    }

    static boolean overDouble(double mx, double my) {
        return active && mx >= BUTTON_X && my >= DOUBLE_Y && mx < BUTTON_X + BUTTON_W && my < DOUBLE_Y + BUTTON_H;
    }

    /** Opening the map picks up the double-track setting of the Rail Planner in hand. */
    @SubscribeEvent
    static void opened(ScreenEvent.Init.Post e) {
        Minecraft mc = Minecraft.getInstance();
        if (!XaeroMapOverlay.isMap(e.getScreen()) || mc.player == null) return;
        var held = com.gonkhub.track_planner.RailPlannerItem.held(mc.player);
        if (held != null) parallel = com.gonkhub.track_planner.RailPlannerItem.parallel(held);
    }

    static String parallelLabel() {
        String s = switch (parallel) { case 1 -> "double track, second line on the right"; case -1 -> "double track, second line on the left"; default -> "single track"; };
        return s + (signals ? ", with signals" : "");
    }

    static boolean pending() {
        if (pendingSince == 0) return false;
        if (BlueprintsPayload.version != pendingVersion || System.currentTimeMillis() - pendingSince > 60_000) pendingSince = 0;
        return pendingSince != 0;
    }

    @SubscribeEvent
    static void click(ScreenEvent.MouseButtonPressed.Pre e) {
        Screen screen = e.getScreen();
        if (!XaeroMapOverlay.isMap(screen)) return;
        double mx = e.getMouseX(), my = e.getMouseY();
        if (overButton(mx, my) && e.getButton() == 0) {
            active = !active;
            start = null;
            swallow(e);
            return;
        }
        if (overDouble(mx, my) && e.getButton() == 0) {
            parallel = switch (parallel) { case 0 -> 1; case 1 -> -1; default -> 0; };
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null && com.gonkhub.track_planner.RailPlannerItem.held(mc.player) != null)
                PacketDistributor.sendToServer(new com.gonkhub.track_planner.PlannerKeyRequest(com.gonkhub.track_planner.PlannerKeyRequest.SET_PARALLEL + parallel));
            swallow(e);
            return;
        }
        if (overExisting(mx, my) && e.getButton() == 0) {
            existing = !existing;
            start = null;
            swallow(e);
            return;
        }
        if (overSignals(mx, my) && e.getButton() == 0) {
            signals = !signals;
            swallow(e);
            return;
        }
        if (!active) return;
        Minecraft mc = Minecraft.getInstance();
        if (e.getButton() == 1) {
            if (start != null) start = null;
            else active = false;
            swallow(e);
            return;
        }
        if (e.getButton() != 0 || mc.level == null || mc.level.dimension() != Level.OVERWORLD) return;
        XaeroMapOverlay.MapView v = XaeroMapOverlay.view(screen);
        if (v == null) return;
        double wx = v.worldX(mx), wz = v.worldZ(my);
        if (start == null) {
            start = new double[]{wx, wz};
        } else if (existing) {
            PacketDistributor.sendToServer(new com.gonkhub.track_planner.MapSignalRequest((int) Math.floor(start[0]), (int) Math.floor(start[1]), (int) Math.floor(wx), (int) Math.floor(wz)));
            start = null;
        } else if (!pending()) {
            PacketDistributor.sendToServer(new MapPlanRequest((int) Math.floor(start[0]), (int) Math.floor(start[1]), (int) Math.floor(wx), (int) Math.floor(wz), parallel, signals));
            pendingSince = System.currentTimeMillis();
            pendingVersion = BlueprintsPayload.version;
            start = null;
        }
        swallow(e);
    }

    static void swallow(ScreenEvent.MouseButtonPressed.Pre e) {
        e.setCanceled(true);
        swallowRelease = true;
    }

    @SubscribeEvent
    static void release(ScreenEvent.MouseButtonReleased.Pre e) {
        if (swallowRelease && XaeroMapOverlay.isMap(e.getScreen())) {
            swallowRelease = false;
            e.setCanceled(true);
        }
    }

    @SubscribeEvent
    static void render(ScreenEvent.Render.Post e) {
        Screen screen = e.getScreen();
        XaeroMapOverlay.MapView v = XaeroMapOverlay.view(screen);
        if (v == null) return;
        Minecraft mc = Minecraft.getInstance();
        GuiGraphics g = e.getGuiGraphics();
        int mx = e.getMouseX(), my = e.getMouseY();
        g.pose().pushPose();
        g.pose().translate(0, 0, 450);
        Matrix4f m = g.pose().last().pose();
        VertexConsumer vc = g.bufferSource().getBuffer(RenderType.gui());

        // the button: a little length of track, blue while planning is on
        boolean hover = overButton(mx, my);
        int fg = active ? BLUE : hover ? WHITE : GREY;
        XaeroMapOverlay.quad(vc, m, BUTTON_X, BUTTON_Y, BUTTON_X, BUTTON_Y + BUTTON_H, BUTTON_X + BUTTON_W, BUTTON_Y + BUTTON_H, BUTTON_X + BUTTON_W, BUTTON_Y, active ? 0xE0203850 : DARK);
        for (int i = 0; i < 5; i++) {
            float x = BUTTON_X + 4 + i * 4.5f;
            XaeroMapOverlay.quad(vc, m, x, BUTTON_Y + 3, x, BUTTON_Y + BUTTON_H - 3, x + 1.5f, BUTTON_Y + BUTTON_H - 3, x + 1.5f, BUTTON_Y + 3, fg & 0x99FFFFFF);
        }
        XaeroMapOverlay.segment(vc, m, BUTTON_X + 2, BUTTON_Y + 4.5f, BUTTON_X + BUTTON_W - 2, BUTTON_Y + 4.5f, 1.5f, fg);
        XaeroMapOverlay.segment(vc, m, BUTTON_X + 2, BUTTON_Y + BUTTON_H - 4.5f, BUTTON_X + BUTTON_W - 2, BUTTON_Y + BUTTON_H - 4.5f, 1.5f, fg);

        // folded: marks on the rail button for the options that are on (a second rail, a red signal arm)
        if (!active) {
            if (parallel != 0) {
                float y = parallel > 0 ? BUTTON_Y + BUTTON_H - 1.2f : BUTTON_Y + 1.2f;
                XaeroMapOverlay.segment(vc, m, BUTTON_X + 2, y, BUTTON_X + BUTTON_W - 9, y, 1.4f, BLUE);
            }
            if (signals) {
                XaeroMapOverlay.segment(vc, m, BUTTON_X + BUTTON_W - 4, BUTTON_Y + BUTTON_H - 1, BUTTON_X + BUTTON_W - 4, BUTTON_Y + 2, 1.4f, WHITE);
                XaeroMapOverlay.segment(vc, m, BUTTON_X + BUTTON_W - 4, BUTTON_Y + 2.5f, BUTTON_X + BUTTON_W - 0.5f, BUTTON_Y + 1, 1.6f, 0xFFE05050);
            }
        }

        // the option buttons, only while planning is on
        boolean hoverD = overDouble(mx, my), hoverS = overSignals(mx, my), hoverE = overExisting(mx, my);
        if (active) {
        // the double-track button: one track, or two with the new second line on its side brighter
        XaeroMapOverlay.quad(vc, m, BUTTON_X, DOUBLE_Y, BUTTON_X, DOUBLE_Y + BUTTON_H, BUTTON_X + BUTTON_W, DOUBLE_Y + BUTTON_H, BUTTON_X + BUTTON_W, DOUBLE_Y,
                parallel != 0 ? 0xE0203850 : DARK);
        int base = hoverD ? WHITE : GREY;
        if (parallel == 0) {
            XaeroMapOverlay.segment(vc, m, BUTTON_X + 3, DOUBLE_Y + 7, BUTTON_X + BUTTON_W - 3, DOUBLE_Y + 7, 3f, base);
        } else {
            // looking along the line: right is down the button, left is up
            float yFirst = DOUBLE_Y + (parallel > 0 ? 4.5f : 9.5f), yTwin = DOUBLE_Y + (parallel > 0 ? 9.5f : 4.5f);
            XaeroMapOverlay.segment(vc, m, BUTTON_X + 3, yFirst, BUTTON_X + BUTTON_W - 3, yFirst, 2.2f, base);
            XaeroMapOverlay.segment(vc, m, BUTTON_X + 3, yTwin, BUTTON_X + BUTTON_W - 3, yTwin, 2.2f, BLUE);
        }

        // the signal button: a little semaphore, post and arm, blue while signals are planned
        XaeroMapOverlay.quad(vc, m, BUTTON_X, SIGNALS_Y, BUTTON_X, SIGNALS_Y + BUTTON_H, BUTTON_X + BUTTON_W, SIGNALS_Y + BUTTON_H, BUTTON_X + BUTTON_W, SIGNALS_Y,
                signals ? 0xE0203850 : DARK);
        int sc = signals ? BLUE : hoverS ? WHITE : GREY;
        XaeroMapOverlay.segment(vc, m, BUTTON_X + 11, SIGNALS_Y + BUTTON_H - 2, BUTTON_X + 11, SIGNALS_Y + 3, 2f, sc);
        XaeroMapOverlay.segment(vc, m, BUTTON_X + 11, SIGNALS_Y + 4, BUTTON_X + 19, SIGNALS_Y + 2.5f, 2.2f, signals ? 0xFFE05050 : sc);
        XaeroMapOverlay.segment(vc, m, BUTTON_X + 8, SIGNALS_Y + BUTTON_H - 2, BUTTON_X + 14, SIGNALS_Y + BUTTON_H - 2, 2f, sc);

        // the existing-track button: a solid (built) track with a signal beside it, blue while the clicks mean that
        XaeroMapOverlay.quad(vc, m, BUTTON_X, EXISTING_Y, BUTTON_X, EXISTING_Y + BUTTON_H, BUTTON_X + BUTTON_W, EXISTING_Y + BUTTON_H, BUTTON_X + BUTTON_W, EXISTING_Y,
                existing ? 0xE0203850 : DARK);
        int ec = existing ? BLUE : hoverE ? WHITE : GREY;
        XaeroMapOverlay.segment(vc, m, BUTTON_X + 2, EXISTING_Y + BUTTON_H - 3, BUTTON_X + BUTTON_W - 2, EXISTING_Y + BUTTON_H - 3, 2.5f, 0xFF8A8F96);
        XaeroMapOverlay.segment(vc, m, BUTTON_X + 16, EXISTING_Y + BUTTON_H - 5, BUTTON_X + 16, EXISTING_Y + 2, 1.6f, ec);
        XaeroMapOverlay.segment(vc, m, BUTTON_X + 16, EXISTING_Y + 3, BUTTON_X + 22, EXISTING_Y + 1.5f, 1.8f, existing ? 0xFFE05050 : ec);
        }

        // while choosing the destination: a straight guide from the start to the cursor
        if (active && start != null) {
            float sx = (float) v.screenX(start[0]), sy = (float) v.screenY(start[1]);
            XaeroMapOverlay.segment(vc, m, sx, sy, mx, my, 3.5f, DARK);
            float len = (float) Math.hypot(mx - sx, my - sy);
            for (float d = 0; d < len; d += 8) {
                float t0 = d / len, t1 = Math.min(1, (d + 5) / len);
                XaeroMapOverlay.segment(vc, m, sx + (mx - sx) * t0, sy + (my - sy) * t0, sx + (mx - sx) * t1, sy + (my - sy) * t1, 1.8f, BLUE);
            }
            XaeroMapOverlay.square(vc, m, sx, sy, 9, DARK);
            XaeroMapOverlay.square(vc, m, sx, sy, 7, WHITE);
        }
        g.flush();

        String banner = null;
        if (existing && active) banner = start == null ? "Signals on existing track: click where they start (right-click to stop)"
                : "Click where they end; trains run from the first click to this one";
        else if (pending()) banner = "Planning the line...";
        else if (active && start == null) banner = "Track planning, " + parallelLabel() + ": click where the line starts (right-click to stop)";
        else if (active) banner = "Click the destination (right-click to drop the start) - " + parallelLabel();
        if (banner != null) {
            int w = mc.font.width(banner);
            g.fill(screen.width / 2 - w / 2 - 4, 22, screen.width / 2 + w / 2 + 4, 35, DARK);
            g.drawString(mc.font, banner, screen.width / 2 - w / 2, 25, active || pending() ? BLUE : WHITE, false);
        }
        if (active && start != null) {
            double dist = Math.hypot(v.worldX(mx) - start[0], v.worldZ(my) - start[1]);
            g.drawString(mc.font, String.format("%.0f blocks", dist), mx + 10, my + 10, WHITE, true);
        }
        g.pose().popPose();
        if (hoverE)
            g.renderComponentTooltip(mc.font, List.of(Component.literal(existing ? "Signals on existing track: on" : "Signals on existing track: off"),
                    Component.literal("On: click two points on track that is already built,").withStyle(s -> s.withColor(GREY)),
                    Component.literal("and it gets a signal every 80 blocks on the right").withStyle(s -> s.withColor(GREY)),
                    Component.literal("of trains running from the first point to the second").withStyle(s -> s.withColor(GREY))), mx, my);
        if (hoverS)
            g.renderComponentTooltip(mc.font, List.of(Component.literal(signals ? "Signals: on" : "Signals: off"),
                    Component.literal("Click to switch. On: a signal every 80 blocks").withStyle(s -> s.withColor(GREY)),
                    Component.literal("beside each line, put up as you build").withStyle(s -> s.withColor(GREY))), mx, my);
        if (hoverD)
            g.renderComponentTooltip(mc.font, List.of(Component.literal("Planning " + parallelLabel()),
                    Component.literal("Click to switch: single, double right, double left").withStyle(s -> s.withColor(GREY)),
                    Component.literal("Double track adds a second line " + TrackPlanner.SPACING + " blocks beside each line").withStyle(s -> s.withColor(GREY))), mx, my);
        if (hover)
            g.renderComponentTooltip(mc.font, List.of(Component.literal(active ? "Stop planning track" : "Plan track: " + parallelLabel()),
                    Component.literal(active ? "Click the start, then the destination" : "Options show below while planning").withStyle(s -> s.withColor(GREY))), mx, my);
    }

    private MapPlanning() {}
}
