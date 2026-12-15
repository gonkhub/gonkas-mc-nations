package com.thee.the_e.proto;

import java.util.HashMap;
import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.thee.the_e.theE;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.AddReloadListenerEvent;

// PROTOTYPES (2026-12-15): experimental features, each in a package of its own under proto/ and
// each switched by a file of its own, data/thee/prototypes/<name>.json:
//
//   { "enabled": true, ...whatever the prototype reads... }
//
// No file, or "enabled": false, and the prototype does nothing: its commands answer that it is
// off and its ticks return at once. A datapack can turn one off or retune it, and `/reload`
// takes it. To REMOVE one, delete its package, its json and its line in init() below. Nothing
// outside proto/ names a prototype, so nothing else breaks.
//
// Kept apart from prices.json on purpose: that file is the economy, and a prototype that does
// not survive review should not leave a record type threaded through MarketConfig behind it.
public final class Prototypes extends SimpleJsonResourceReloadListener {
    private static final Gson GSON = new Gson();
    private static volatile Map<String, JsonObject> settings = Map.of();

    private Prototypes() {
        super(GSON, "prototypes");
    }

    public static void init() {
        NeoForge.EVENT_BUS.addListener((AddReloadListenerEvent event) -> event.addListener(new Prototypes()));
        // One line per prototype.
        com.thee.the_e.proto.postcard.Postcards.init();
        com.thee.the_e.proto.bells.CaravanBells.init();
    }

    @Override
    protected void apply(Map<ResourceLocation, JsonElement> files, ResourceManager manager, ProfilerFiller profiler) {
        final Map<String, JsonObject> next = new HashMap<>();
        files.forEach((id, json) -> {
            if (id.getNamespace().equals(theE.MODID) && json.isJsonObject()) {
                next.put(id.getPath(), json.getAsJsonObject());
            }
        });
        settings = Map.copyOf(next);
        theE.LOGGER.info("[thee] prototypes on: {}", next.entrySet().stream()
                .filter(e -> on(e.getValue())).map(Map.Entry::getKey).sorted().toList());
    }

    private static boolean on(JsonObject o) {
        return o.has("enabled") && o.get("enabled").getAsBoolean();
    }

    public static boolean on(String name) {
        final JsonObject o = settings.get(name);
        return o != null && on(o);
    }

    public static double number(String name, String key, double fallback) {
        final JsonObject o = settings.get(name);
        return o != null && o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsDouble() : fallback;
    }

    // For a test: switch a prototype on or off without a datapack. Returns what it was.
    public static boolean force(String name, boolean enabled) {
        final boolean was = on(name);
        final Map<String, JsonObject> next = new HashMap<>(settings);
        final JsonObject o = next.containsKey(name) ? next.get(name).deepCopy() : new JsonObject();
        o.addProperty("enabled", enabled);
        next.put(name, o);
        settings = Map.copyOf(next);
        return was;
    }
}
