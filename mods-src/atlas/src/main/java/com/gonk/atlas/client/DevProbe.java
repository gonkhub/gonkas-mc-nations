package com.gonk.atlas.client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.effects.ClientRegion;
import com.gonk.atlas.effects.ClientSky;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.neoforged.neoforge.client.event.ClientTickEvent;

// For the development client only (run with -Datlas.probe): lets a test drive what a client sees
// without anyone at the keyboard. Twice a second it looks for `atlas-probe.txt` in the game folder,
// does each line of it, and deletes it:
//   sky <n>          hold the local weather at n (LocalWeather's numbers); -1 lets the server say
//   hazards <a,b|->  hold the region's hazards; `hazards` alone lets the server say
//   shot <name>      save screenshots/<name>.png
//   shaders <on|off> turn the shader pack on or off, if Iris is there
//   fps              write the frame rate to atlas-probe-out.txt
//   map [zoom]       open Xaero's World Map on the player, at that zoom if given
//   pin              click the middle of the open map, as a player would
//   close            close whatever screen is open
// Nothing here runs in a player's game.
public final class DevProbe {
    private static int sky = -1;
    private static List<String> hazards;

    private DevProbe() {
    }

    public static void onTick(ClientTickEvent.Pre e) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        // The window may have the keyboard, but never the mouse: whoever is at the desk keeps it.
        if (mc.mouseHandler.isMouseGrabbed()) {
            mc.mouseHandler.releaseMouse();
        }
        if (sky >= 0) {
            ClientSky.set(sky);
        }
        if (hazards != null) {
            ClientRegion.set(hazards, List.of());
        }
        if (mc.level.getGameTime() % 10 != 0) {
            return;
        }
        final Path file = mc.gameDirectory.toPath().resolve("atlas-probe.txt");
        if (!Files.exists(file)) {
            return;
        }
        try {
            final List<String> lines = Files.readAllLines(file);
            Files.delete(file);
            for (String line : lines) {
                final String[] w = line.trim().split("\\s+");
                switch (w[0]) {
                    case "sky" -> sky = Integer.parseInt(w[1]);
                    case "hazards" -> {
                        hazards = w.length < 2 ? null : new ArrayList<>();
                        if (w.length >= 2 && !w[1].equals("-")) {
                            hazards.addAll(List.of(w[1].split(",")));
                        }
                    }
                    case "shot" -> Screenshot.grab(mc.gameDirectory, w[1] + ".png", mc.getMainRenderTarget(), m -> {
                    });
                    case "shaders" -> {
                        final Object api = Class.forName("net.irisshaders.iris.api.v0.IrisApi").getMethod("getInstance")
                                .invoke(null);
                        final Object config = api.getClass().getMethod("getConfig").invoke(api);
                        final var set = config.getClass().getMethod("setShadersEnabledAndApply", boolean.class);
                        set.setAccessible(true);
                        set.invoke(config, w[1].equals("on"));
                    }
                    case "fps" -> Files.writeString(mc.gameDirectory.toPath().resolve("atlas-probe-out.txt"),
                            mc.getFps() + " fps, " + FogBank.state() + "\n");
                    case "map" -> MapProbe.open(mc, w.length < 2 ? -1 : Double.parseDouble(w[1]));
                    case "pin" -> XaeroAtlasLayer.pinAt(mc.screen.width / 2.0, mc.screen.height / 2.0);
                    case "close" -> mc.setScreen(null);
                    default -> Atlas.LOGGER.warn("[atlas] probe: unknown line {}", line);
                }
            }
        } catch (Exception | LinkageError ex) {
            Atlas.LOGGER.warn("[atlas] probe failed", ex);
        }
    }

    // On its own so the probe still loads without Xaero's map.
    private static final class MapProbe {
        static void open(Minecraft mc, double zoom) throws ReflectiveOperationException {
            final xaero.map.WorldMapSession session = xaero.map.WorldMapSession.getCurrentSession();
            mc.setScreen(new xaero.map.gui.GuiMap(null, null, session.getMapProcessor(), mc.getCameraEntity()));
            if (zoom > 0) {
                final java.lang.reflect.Field f = xaero.map.gui.GuiMap.class.getDeclaredField("destScale");
                f.setAccessible(true);
                f.setDouble(null, zoom);
            }
        }
    }
}
