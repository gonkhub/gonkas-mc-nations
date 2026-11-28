package com.gonk.omnifix.support;

import com.gonk.omnifix.OmniFix;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.stats.Stats;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.common.Tags;
import net.neoforged.neoforge.event.level.BlockEvent;

/**
 * The logic behind {@link com.gonk.omnifix.mixin.FarFromHomeOresMixin} (#51): which blocks get Far
 * From Home's distance ore bonus, and what a cancelled break still owes the player.
 */
public final class FarFromHomeOres {
   /** Ores a mod forgot to put in {@code c:ores}. */
   public static final TagKey<Block> EXTRA = TagKey.create(Registries.BLOCK,
         ResourceLocation.fromNamespaceAndPath(OmniFix.MOD_ID, "far_from_home_extra_ores"));
   /** Blocks that never get the bonus, vanilla ones included. */
   public static final TagKey<Block> EXCLUDED = TagKey.create(Registries.BLOCK,
         ResourceLocation.fromNamespaceAndPath(OmniFix.MOD_ID, "far_from_home_excluded_ores"));

   private FarFromHomeOres() {
   }

   /** {@code vanilla} is Far From Home's own answer (its hard-coded list). */
   public static boolean isOre(Block block, boolean vanilla) {
      final BlockState state = block.defaultBlockState();
      if (state.is(EXCLUDED)) {
         return false;
      }
      return vanilla || state.is(Tags.Blocks.ORES) || state.is(EXTRA);
   }

   public static boolean silkTouch(BlockEvent.BreakEvent event) {
      final Player player = event.getPlayer();
      if (player == null || !(event.getLevel() instanceof ServerLevel level)) {
         return false;
      }
      final var silk = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT)
            .getHolderOrThrow(Enchantments.SILK_TOUCH);
      return EnchantmentHelper.getItemEnchantmentLevel(silk, player.getMainHandItem()) > 0;
   }

   /** The block's own XP drop, as vanilla would have given it for this break. */
   public static int ownXp(BlockEvent.BreakEvent event) {
      final Player player = event.getPlayer();
      final ItemStack tool = player == null ? ItemStack.EMPTY : player.getMainHandItem();
      // The block is already gone (Far From Home destroyed it before asking for XP), so there is
      // no block entity left to pass; ore blocks don't have one anyway.
      return Math.max(0, event.getState().getExpDrop(event.getLevel(), event.getPos(), null, player, tool));
   }

   /**
    * What {@code ServerPlayerGameMode.destroyBlock} does after a successful break and skips for a
    * cancelled one: wear the tool, count the block as mined, tire the player.
    */
   public static void finishBreak(BlockEvent.BreakEvent event) {
      final Player player = event.getPlayer();
      if (player == null || player.isCreative() || !(event.getLevel() instanceof ServerLevel level)) {
         return;
      }
      final BlockState state = event.getState();
      // Only when the block really went: a cancel by some other rule leaves it in place.
      if (level.getBlockState(event.getPos()).is(state.getBlock())) {
         return;
      }
      final ItemStack tool = player.getMainHandItem();
      if (!tool.isEmpty()) {
         tool.mineBlock(level, state, event.getPos(), player);
      }
      player.awardStat(Stats.BLOCK_MINED.get(state.getBlock()));
      player.causeFoodExhaustion(0.005F);
   }
}
