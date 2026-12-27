package com.gonk.omnifix;

import com.gonk.omnifix.support.IdlePlayers;
import com.gonk.omnifix.support.MonsterJoin;
import com.gonk.omnifix.support.TickRateGuard;

import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Entrypoint for the javafml loader. Almost every patch this mod carries is a mixin, in
 * {@link com.gonk.omnifix.mixin}; the event listeners are {@link MonsterJoin} (1.12.0) and
 * {@link IdlePlayers} (1.13.0).
 *
 * <p>It used to register an "is fully charged" Create attribute filter for Apokinetics gems.
 * That went with the rest of the Apokinetics support when the nations pack dropped the mod;
 * the code is kept in {@code cut/apokinetics/}, beside a note on why.
 */
@Mod(OmniFix.MOD_ID)
public class OmniFix {
   public static final String MOD_ID = "omnifix";

   public OmniFix(IEventBus modEventBus, ModContainer modContainer) {
      // The mixin configs do the patching. The one thing registered here is omnifix-common.toml,
      // which holds the Far From Home band tables (1.7.0) -- see OmniFixConfig.
      modContainer.registerConfig(ModConfig.Type.COMMON, OmniFixConfig.SPEC);
      // 1.12.0 (#45): the first plain event listener. It strips champions on the starter continent
      // and rebases monsters scaled under older rules; LOWEST so it runs after every other mod's
      // join handler (Far From Home's bands, Thaumaturge's trait refresh) has had its say. It reads
      // Far From Home's, Thaumaturge's and Mob Champions' classes, so it needs all three.
      final ModList mods = ModList.get();
      if (mods.isLoaded("farfromhome") && mods.isLoaded("thaumaturge") && mods.isLoaded("mobchampions")) {
         NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, MonsterJoin::onJoin);
      }
      // 1.13.0 (#50): where each player has been standing, for the idle-player champion rule.
      NeoForge.EVENT_BUS.addListener(IdlePlayers::onTick);
      NeoForge.EVENT_BUS.addListener(IdlePlayers::onLogout);
      // 1.18.0 (#143): a raised tick rate ends when the last player leaves.
      NeoForge.EVENT_BUS.addListener(TickRateGuard::onServerTick);
   }
}
