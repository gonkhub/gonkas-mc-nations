package com.gonk.atlas.effects;

import java.util.LinkedHashMap;
import java.util.Map;

// Every region hazard and boon by id (#40): its name, how hard it hits, and one line on what it does
// and how to deal with it. Shared by the server (entry warnings) and the client (region card), so
// the card always says the same thing the warning did. Presets and traits name these ids.
public final class EffectInfo {
    public enum Kind { HAZARD, BOON }

    // MILD never deals damage. MEDIUM is a nuisance you can handle as it happens. PUNISHING needs
    // preparing for, or it wears you down.
    public enum Severity { MILD, MEDIUM, PUNISHING, BOON }

    public record Info(String id, Kind kind, Severity severity, String name, String text) {
    }

    private static final Map<String, Info> ALL = new LinkedHashMap<>();

    private static void hazard(String id, Severity s, String name, String text) {
        ALL.put(id, new Info(id, Kind.HAZARD, s, name, text));
    }

    private static void boon(String id, String name, String text) {
        ALL.put(id, new Info(id, Kind.BOON, Severity.BOON, name, text));
    }

    static {
        hazard("miasma", Severity.MILD, "Miasma", "Now and then the air turns your stomach (brief nausea).");
        hazard("pollen", Severity.MILD, "Pollen", "Sneezing fits slow you for a moment in daylight.");
        hazard("gusts", Severity.MILD, "Gusts", "On high ground the wind sometimes nudges you. Never off an edge.");
        hazard("tremors", Severity.MILD, "Tremors", "The ground rumbles and sheds dust. Harmless.");
        hazard("whispers", Severity.MILD, "Whispers", "Strange sounds at night. Only sounds.");
        hazard("sandstorm", Severity.MILD, "Sandstorms", "Sandstorms blow up often and cut how far you can see.");
        hazard("ash_fall", Severity.MEDIUM, "Ash Fall", "Ash hangs in the air. Without a helmet you cough (brief weakness).");
        hazard("heat_exhaustion", Severity.MEDIUM, "Heat Exhaustion",
                "Daytime sun drains hunger fast. Shade, water or fire resistance stop it.");
        hazard("thorns", Severity.MEDIUM, "Thorns", "Sprinting through leaves and brush cuts you. Leggings or walking stop it.");
        hazard("rockfall", Severity.MEDIUM, "Rockfall", "Mining stone underground can bring rock down on you. A helmet takes most of it.");
        hazard("mosquitoes", Severity.MEDIUM, "Mosquitoes", "From dusk to dawn they bite. A helmet keeps them off.");
        hazard("infested", Severity.MEDIUM, "Infested Stone", "Silverfish nest in the stone you mine.");
        hazard("thunderheads", Severity.MEDIUM, "Thunderheads",
                "Thunderstorms of its own, often. They strike lightning near you, never on you. Lightning rods draw it.");
        hazard("venom", Severity.MEDIUM, "Venom", "Every spider bite poisons. Milk cures it.");
        hazard("gloom", Severity.MEDIUM, "Gloom", "At night, darkness comes over you in waves.");
        hazard("frostbite", Severity.MEDIUM, "Frostbite",
                "Outdoors at night you slowly freeze. Any leather armour, a roof or a nearby fire stop it.");
        hazard("freezing", Severity.PUNISHING, "Freezing",
                "Outdoors you slowly freeze, then take damage. Any leather armour, a roof or a nearby fire stop it.");
        hazard("witchwater", Severity.PUNISHING, "Witchwater",
                "The water poisons. Use a boat, or water breathing.");
        hazard("radiation", Severity.PUNISHING, "Radiation", "The land is irradiated. A full hazmat suit protects you.");
        hazard("corrosive_rain", Severity.PUNISHING, "Corrosive Rain",
                "It rains here often, and the rain burns you and eats your armour. Get under a roof.");
        hazard("scorching", Severity.PUNISHING, "Scorching Sun",
                "After a few seconds in daytime sun you catch fire. Wear a helmet or stay in shade or water.");
        hazard("unending_dusk", Severity.PUNISHING, "Unending Dusk",
                "Darkness comes in waves and phantoms hunt at any hour.");
        hazard("ender_drift", Severity.PUNISHING, "Ender Drift", "Taking a hit can blink you a few blocks away.");
        // Seas (#58).
        hazard("rough_seas", Severity.MILD, "Rough Seas", "Squalls blow up often. Choppy water slows boats and ships and rocks them, worse in storms.");
        hazard("sea_fog", Severity.MILD, "Sea Fog", "Fog lies on the water. You cannot see far.");
        hazard("stingers", Severity.MEDIUM, "Stingers",
                "At night, jellyfish sting swimmers (poison). A boat keeps you out of reach.");
        hazard("frigid_water", Severity.MEDIUM, "Frigid Water",
                "The water freezes swimmers. A boat, any leather armour or fire resistance keep the cold out.");

        boon("geothermal", "Geothermal", "Create boilers get one free level of heat.");
        boon("geothermal_2", "Deep Geothermal", "Create boilers get two free levels of heat.");
        boon("high_winds", "High Winds", "Create windmills turn half again as fast.");
        boon("swift_rivers", "Swift Rivers", "Create water wheels turn half again as fast.");
        boon("oil_country", "Oil Country", "Far more TFMG oil deposits underground.");
        boon("ley_convergence", "Ley Convergence", "The aura refills faster around you, and aura nodes are common.");
        boon("crystal_fields", "Crystal Fields", "Aspect crystals grow on the surface.");
        boon("flux_sink", "Flux Sink", "Flux drains out of the aura around you.");
        boon("fertile_soil", "Fertile Soil", "Crops grow faster.");
        boon("rich_pasture", "Rich Pasture", "Young animals grow up twice as fast.");
        boon("bee_country", "Bee Country", "Hives fill with honey faster.");
        boon("fishing_grounds", "Fishing Grounds", "Fish bite twice as fast.");
        boon("low_gravity", "Low Gravity", "You jump higher, fall slower and take less fall damage.");
        boon("tailwinds", "Tailwinds", "Horses run faster.");
        boon("calm_waters", "Calm Waters", "Boats and ships go faster, and it never rains.");
        boon("brittle_stone", "Brittle Stone", "You mine faster.");
        boon("proving_grounds", "Proving Grounds", "Monsters you kill drop half again as much experience.");
        boon("hallowed_ground", "Hallowed Ground", "You slowly heal, all the time, and it never rains.");
        boon("alchemical_springs", "Alchemical Springs",
                "Potions brewed here last half again as long, wherever they are drunk.");
        // Seas (#58).
        boon("clear_water", "Clear Water", "You see much farther under water.");
        boon("dolphin_waters", "Dolphin Waters", "You swim as fast as a dolphin.");
        boon("deep_breath", "Deep Breath", "Under water you hold your breath twice as long.");
        boon("bioluminescence", "Bioluminescence", "At night the water glows: under water you can see in the dark.");
        boon("treasure_tides", "Treasure Tides", "Fishing brings up more treasure (luck +2).");
    }

    private EffectInfo() {
    }

    public static Info get(String id) {
        return ALL.get(id);
    }

    public static Map<String, Info> all() {
        return ALL;
    }
}
