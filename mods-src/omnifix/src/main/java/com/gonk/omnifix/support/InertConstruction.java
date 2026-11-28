package com.gonk.omnifix.support;

import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.requestsystem.location.ILocation;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.requestable.IDeliverable;
import com.minecolonies.api.colony.requestsystem.requestable.Stack;
import com.minecolonies.api.colony.requestsystem.requester.IRequester;
import com.minecolonies.core.colony.buildings.AbstractBuildingStructureBuilder;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

/**
 * Lets MineColonies Builders use thee's inert cobblestone and inert stone where a blueprint asks
 * for cobblestone or stone (issue #23). Construction only - nothing else in MineColonies, and
 * nothing outside it, sees the two as the same item.
 *
 * WHY INERT BLOCKS EXIST. thee swaps the block a lava+water generator produces for
 * {@code thee:inert_cobblestone} / {@code thee:inert_stone} (thee's FaucetInterception and
 * InertBlocks). The inert items carry no item tags at all, so they sit in zero recipes, and an
 * AFK generator can't be crushed, milled or washed into iron, diamonds and the rest. They look
 * and place exactly like the real blocks. Players had generators for building material, and
 * then found that colony Builders refuse it.
 *
 * WHY BUILDERS REFUSE IT. MineColonies never asks "is this cobblestone-ish". A Builder's needs
 * are the exact items Structurize reads off the blueprint, and every step compares by item
 * identity through {@code ItemStackUtils.compareItemStacksIgnoreStackSize} or by a
 * {@code descriptionId} string key:
 *   - BuildingResourcesModule.checkOrRequestBucket  counts the hut + Builder, then opens a Stack request
 *   - BuildingResourcesModule.updateAvailableResources  the hut window's "available" column
 *   - the warehouse resolvers                       Stack.matches / exact ItemStorage counts
 *   - AbstractEntityAIStructure.pickUpMaterial      what the Builder takes from its hut
 *   - AbstractEntityAIStructure.hasListOfResInInvOrRequest  "do I hold the block for this spot"
 *   - BuildingStructureHandler.consume              removes the item when the block is placed
 *   - AbstractBuildingStructureBuilder              which hut/Builder items are kept, not cleared out
 * Miss any one of those and the Builder either never gets the item or gets it and stalls.
 *
 * WHY NOT A GLOBAL EQUIVALENCE. Making compareItemStacksIgnoreStackSize itself treat the two as
 * equal would be one mixin instead of seven, and it would reopen the exploit inside MineColonies:
 * the Crusher would accept inert cobble as cobblestone, make gravel, and the Sifter turns gravel
 * into ores - the same farm thee closed, run by a colony. So every patch here is placed on a
 * construction-only call site, and the warehouse patch also checks that the requester is a
 * structure-builder hut (Builder, Miner and the other AbstractBuildingStructureBuilder huts),
 * because the same warehouse code serves Crusher and Stonemason requests.
 *
 * WHAT THE BUILDER PLACES. The blueprint's block - real cobblestone. So a structure built from
 * inert cobble can be mined back as real cobblestone. That is accepted: it costs a Builder's time
 * per block and a player breaking blocks by hand, so it is not an AFK farm. Placing the inert
 * block instead would fail Structurize's "is this spot already right" check, and the Builder
 * would tear it down and place it again forever.
 *
 * If thee is not loaded the inert items resolve to air and every check here is a no-op.
 */
public final class InertConstruction {
   private static final ResourceLocation INERT_COBBLESTONE = ResourceLocation.fromNamespaceAndPath("thee", "inert_cobblestone");
   private static final ResourceLocation INERT_STONE = ResourceLocation.fromNamespaceAndPath("thee", "inert_stone");

   // Resolved on first use, after registries are frozen. Items.AIR when thee is absent.
   private static Item inertCobblestone;
   private static Item inertStone;

   private InertConstruction() {
   }

   private static void resolve() {
      if (inertCobblestone == null) {
         inertCobblestone = BuiltInRegistries.ITEM.get(INERT_COBBLESTONE);
         inertStone = BuiltInRegistries.ITEM.get(INERT_STONE);
      }
   }

   /** The real block an inert item builds as, or null if {@code item} is not inert. */
   public static Item realTwin(Item item) {
      resolve();
      if (item == Items.AIR) {
         return null;
      }
      if (item == inertCobblestone) {
         return Items.COBBLESTONE;
      }
      if (item == inertStone) {
         return Items.STONE;
      }
      return null;
   }

   /** The inert item that may stand in for {@code item}, or null if there is none. */
   public static Item inertTwin(Item item) {
      resolve();
      Item twin = item == Items.COBBLESTONE ? inertCobblestone : item == Items.STONE ? inertStone : null;
      return twin == null || twin == Items.AIR ? null : twin;
   }

   /**
    * True when one stack is cobblestone (stone) and the other inert cobblestone (inert stone),
    * either way round. Only the pairing is tested; the caller has already compared exactly.
    */
   public static boolean twins(ItemStack a, ItemStack b) {
      if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
         return false;
      }
      return realTwin(a.getItem()) == b.getItem() || realTwin(b.getItem()) == a.getItem();
   }

   /** An inert stack re-labelled as the real block, same count; any other stack unchanged. */
   public static ItemStack asReal(ItemStack stack) {
      if (stack == null || stack.isEmpty()) {
         return stack;
      }
      Item real = realTwin(stack.getItem());
      return real == null ? stack : new ItemStack(real, stack.getCount());
   }

   /**
    * Warehouse side: may {@code candidate} fill {@code request}? Only for a plain Stack request
    * for cobblestone/stone, only with its inert twin, and only when a structure-builder hut is
    * the one asking. Cheap item checks first - this runs for every stack a warehouse scans.
    */
   public static boolean builderAccepts(IRequest<?> request, ItemStack candidate) {
      if (request == null || candidate == null || candidate.isEmpty()) {
         return false;
      }
      if (!(request.getRequest() instanceof Stack wanted)) {
         return false;
      }
      if (realTwin(candidate.getItem()) != wanted.getStack().getItem()) {
         return false;
      }
      return isStructureBuilder(request.getRequester());
   }

   /** The Stack request's inert twin item when a structure-builder hut is asking, else null. */
   public static Item inertForBuilderRequest(IRequest<? extends IDeliverable> request) {
      if (request == null || !(request.getRequest() instanceof Stack wanted)) {
         return null;
      }
      Item twin = inertTwin(wanted.getStack().getItem());
      return twin != null && isStructureBuilder(request.getRequester()) ? twin : null;
   }

   // Building requests are filed under a BuildingBasedRequester, a stand-in that holds only a
   // location, so the hut is looked up by position. Citizen requests (a Builder asking for the
   // block in front of it) go through its work building and arrive the same way.
   private static boolean isStructureBuilder(IRequester requester) {
      if (requester == null) {
         return false;
      }
      if (requester instanceof AbstractBuildingStructureBuilder) {
         return true;
      }
      ILocation location = requester.getLocation();
      MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
      if (location == null || server == null) {
         return false;
      }
      ServerLevel level = server.getLevel(location.getDimension());
      if (level == null) {
         return false;
      }
      IBuilding building = IColonyManager.getInstance().getBuilding(level, location.getInDimensionLocation());
      return building instanceof AbstractBuildingStructureBuilder;
   }

   /**
    * Removes {@code quantity} of {@code wanted} from a Builder's inventory, real blocks first and
    * the inert twin for the rest. Returns false (removing nothing) if the two together fall short,
    * matching InventoryUtils.attemptReduceStackInItemHandler, which this stands in for.
    */
   public static boolean reduceWithTwin(IItemHandler inventory, ItemStack wanted, int quantity) {
      Item real = wanted.getItem();
      Item inert = inertTwin(real);
      if (inert == null) {
         return false;
      }
      int have = 0;
      for (int i = 0; i < inventory.getSlots(); i++) {
         ItemStack s = inventory.getStackInSlot(i);
         if (s.is(real) || s.is(inert)) {
            have += s.getCount();
         }
      }
      if (have < quantity) {
         return false;
      }
      int left = quantity;
      for (Item pass : new Item[] { real, inert }) {
         for (int i = 0; i < inventory.getSlots() && left > 0; i++) {
            ItemStack s = inventory.getStackInSlot(i);
            if (s.is(pass)) {
               left -= inventory.extractItem(i, Math.min(left, s.getCount()), false).getCount();
            }
         }
      }
      return left <= 0;
   }
}
