package com.gonk.atlas;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.gonk.atlas.net.AtlasNetwork;
import com.gonk.atlas.server.AtlasCommand;
import com.gonk.atlas.spawn.SpawnHooks;
import com.gonk.atlas.world.PlateContinents;
import com.gonk.atlas.world.RegionClimate;
import com.gonk.atlas.world.WorldgenHooks;
import com.mojang.serialization.MapCodec;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.registries.DeferredRegister;

// Atlas: named continents, each cut into three or four regions, and each region rolling its own
// climate, ores and mobs - shown on Xaero's World Map. See AtlasGeometry for the layout,
// WorldgenHooks for how it gets into the overworld generator, RegionRolls for the rolls.
@Mod(Atlas.MODID)
public final class Atlas {
    public static final String MODID = "atlas";
    public static final Logger LOGGER = LoggerFactory.getLogger("atlas");

    private static final DeferredRegister<MapCodec<? extends DensityFunction>> DENSITY_TYPES =
            DeferredRegister.create(Registries.DENSITY_FUNCTION_TYPE, MODID);

    // The foam that drifts along an ocean current (#101); only ever made by a client for itself.
    private static final DeferredRegister<net.minecraft.core.particles.ParticleType<?>> PARTICLES =
            DeferredRegister.create(Registries.PARTICLE_TYPE, MODID);
    public static final java.util.function.Supplier<net.minecraft.core.particles.SimpleParticleType> CURRENT_FOAM =
            PARTICLES.register("current_foam", () -> new net.minecraft.core.particles.SimpleParticleType(false));

    static {
        // Registered so the wrapped functions can be encoded if anything ever asks; nothing in
        // a datapack uses these types.
        DENSITY_TYPES.register("plates", () -> PlateContinents.MAP_CODEC);
        DENSITY_TYPES.register("region_climate", () -> RegionClimate.MAP_CODEC);
        DENSITY_TYPES.register("sea_floor", () -> com.gonk.atlas.world.SeaFloor.MAP_CODEC);
        DENSITY_TYPES.register("sea_cut", () -> com.gonk.atlas.world.SeaCut.MAP_CODEC);
        DENSITY_TYPES.register("sea_floor_alone", () -> com.gonk.atlas.world.SeaFloor.Sea.MAP_CODEC);
        DENSITY_TYPES.register("river_bank", () -> com.gonk.atlas.world.RiverWater.Bank.MAP_CODEC);
        DENSITY_TYPES.register("riverless_ridges", () -> com.gonk.atlas.world.RiverlessRidges.MAP_CODEC);
        DENSITY_TYPES.register("sea_depth_shift", () -> com.gonk.atlas.world.SeaDepthShift.MAP_CODEC);
    }

    public Atlas(IEventBus modBus, ModContainer container, Dist dist) {
        container.registerConfig(ModConfig.Type.COMMON, AtlasConfig.SPEC);
        DENSITY_TYPES.register(modBus);
        PARTICLES.register(modBus);
        // The deep ocean's blocks and items (#59).
        com.gonk.atlas.content.OceanContent.register(modBus);
        // What Deep Chitin makes besides hull blocks (#71).
        com.gonk.atlas.content.ChitinGear.register(modBus);
        // Regional specialties (#104): one luxury item per region preset and rarer sea type.
        com.gonk.atlas.content.Specialties.register(modBus);
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOWEST,
                com.gonk.atlas.content.Specialties::onBreak);
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOWEST,
                com.gonk.atlas.content.Specialties::onDeath);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.content.Specialties::onShear);
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOWEST,
                com.gonk.atlas.content.Specialties::onFished);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.content.TrawlNet::onServerAboutToStart);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.content.TrawlNet::onLevelTick);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.content.TrenchMaps::onLevelTick);
        // Messages in bottles (#127): a rare catch, and the caches their maps lead to.
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOWEST,
                com.gonk.atlas.content.MessageBottles::onFished);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.content.MessageBottles::onLevelTick);
        // Rough seas toss and slow ships (#60).
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.effects.ShipSeas::onLevelTick);
        if (net.neoforged.fml.ModList.get().isLoaded("sable")) {
            com.gonk.atlas.effects.ShipSeas.registerSable();
        }
        modBus.addListener(AtlasNetwork::register);
        NeoForge.EVENT_BUS.addListener(WorldgenHooks::onServerAboutToStart);
        NeoForge.EVENT_BUS.addListener(WorldgenHooks::onServerStopped);
        NeoForge.EVENT_BUS.addListener(SpawnHooks::onPotentialSpawns);
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.HIGHEST,
                com.gonk.atlas.spawn.RegionSpawning::onJoin);
        NeoForge.EVENT_BUS.addListener(AtlasNetwork::onLogin);
        NeoForge.EVENT_BUS.addListener(AtlasCommand::register);
        // Region hazards and boons (#40).
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.effects.RegionTicker::onTick);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.effects.RegionTicker::onLogin);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.effects.RegionTicker::onLogout);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.effects.RegionTicker::onRespawn);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.effects.RegionTicker::onDimension);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.effects.RegionTicker::onTeleport);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.effects.EffectEvents::onDamaged);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.effects.EffectEvents::onBreak);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.effects.EffectEvents::onCropGrow);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.effects.EffectEvents::onBaby);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.effects.EffectEvents::onExperience);
        // Continent death tallies for the continent card (#42).
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.server.DeathRecords::onDeath);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.server.Discovery::onPlayerTick);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.server.Discovery::onPortalLit);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.server.Discovery::onChangedDimension);
        // Names and discoverers on the web map (#120); does nothing without BlueMap.
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.server.WebMap::onServerStarted);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.server.WebMap::onServerTick);
        // Farthest reach (#132): records, the first across each frontier line, the top ten.
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.server.Reach::onPlayerTick);
        // Discovery advancements (#106).
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.server.Explorer::onLogin);
        NeoForge.EVENT_BUS.addListener(com.gonk.atlas.server.Explorer::onLogout);
        if (dist.isClient()) {
            com.gonk.atlas.client.AtlasClient.init(modBus);
        }
    }
}
