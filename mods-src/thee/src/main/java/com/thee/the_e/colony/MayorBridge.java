package com.thee.the_e.colony;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

import com.minecolonies.api.IMinecoloniesAPI;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.registry.BuildingEntry;
import com.minecolonies.api.colony.workorders.IServerWorkOrder;
import com.thee.the_e.mayor.MayorPlan;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

// The puppet mayor's hands in Minecolonies (#121, docs/PUPPET-MAYOR.md). Reached only through
// ColonyIntegration, after isAvailable(), like every other bridge here.
//
// Read off minecolonies-1.1.1420-1.21.1 with javap:
//   IColony.isActive(), getPackageManager().getCloseSubscribers(): Set<ServerPlayer>
//   IColony.getServerBuildingManager().getBuildings(): Map<BlockPos, IBuilding>
//   ICommonBuilding.getBuildingType().getRegistryName(), getBuildingLevel(), getPosition()
//   ISchematicProvider.getMaxBuildingLevel(); IBuilding.getAllAssignedCitizen()
//   ICitizenManager.getCurrentCitizenCount(), getMaxCitizens()
//   IWorkManager.getWorkOrders(): Map<Integer, IServerWorkOrder>; IWorkOrder.getLocation(),
//     getTargetLevel(), getWorkOrderType()
//   IBuilding.requestUpgrade(Player, BlockPos builder): BUILD at level 0, else UPGRADE. It returns
//     nothing and only chats its refusals, so success is read back from the work manager.
//   AbstractBuilding.requestUpgrade's research gate, copied for the census:
//     IResearchManager.getResearchEffectIdFrom(block); IGlobalResearchTree.hasResearchEffect(id);
//     IResearchEffectManager.getEffectStrength(id). Locked below 1; level n needs strength >= n.
final class MayorBridge {

    private MayorBridge() {
    }

    // Is a real player in the colony now? Minecolonies has it awake (isActive: ACTIVE or
    // UNLOADED) AND one of its close subscribers is a player who is really there: not a
    // FakePlayer, not a spectator. Forced chunks, a train or pre-generation never count.
    static boolean present(ColonyIntegration.ColonyRef ref) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null || !colony.isActive()) {
            return false;
        }
        for (ServerPlayer player : colony.getPackageManager().getCloseSubscribers()) {
            if (!(player instanceof net.neoforged.neoforge.common.util.FakePlayer) && !player.isSpectator()) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    static MayorPlan.Census census(ColonyIntegration.ColonyRef ref) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null || !colony.getServerBuildingManager().hasTownHall()) {
            return null;
        }
        final List<MayorPlan.Hut> huts = new ArrayList<>();
        final List<net.minecraft.world.phys.AABB> occupied = new ArrayList<>();
        for (IBuilding building : colony.getServerBuildingManager().getBuildings().values()) {
            final var corners = building.getCorners();
            if (corners != null && corners.getA() != null && corners.getB() != null) {
                occupied.add(net.minecraft.world.phys.AABB.encapsulatingFullBlocks(corners.getA(), corners.getB()));
            }
            final String type = typeOf(building);
            if (type == null) {
                continue;
            }
            huts.add(new MayorPlan.Hut(type, building.getPosition(), building.getBuildingLevel(),
                    building.getMaxBuildingLevel(), !building.getAllAssignedCitizen().isEmpty()));
        }
        final Map<String, Integer> unlocked = new HashMap<>();
        for (String type : MayorPlan.types()) {
            final int gate = unlockedTo(colony, type);
            if (gate != Integer.MAX_VALUE) {
                unlocked.put(type, gate);
            }
        }
        return new MayorPlan.Census(huts, colony.getCitizenManager().getCurrentCitizenCount(),
                colony.getCitizenManager().getMaxCitizens(), project(colony), unlocked,
                colony.getServerBuildingManager().getTownHall().getPosition(), occupied);
    }

    // The build or upgrade under way, described, or null. Any work order the builders would
    // take counts, the owner's own included ("one project at a time" is about the colony, not
    // about who asked). A miner's shaft orders are his, not a builder's, and do not.
    @Nullable
    static String project(IColony colony) {
        for (IServerWorkOrder order : colony.getWorkManager().getWorkOrders().values()) {
            if (order.getClass().getSimpleName().contains("Miner")) {
                continue;
            }
            return order.getWorkOrderType() + " " + order.getTranslationKey() + " at "
                    + order.getLocation().toShortString() + " to level " + order.getTargetLevel();
        }
        return null;
    }

    @Nullable
    static String project(ColonyIntegration.ColonyRef ref) {
        final IColony colony = ColonyBridge.byId(ref);
        return colony == null ? null : project(colony);
    }

    // Asks for the building at `pos` to be raised one level, as a player's "build/upgrade"
    // click does. True when a work order for it now exists.
    static boolean requestUpgrade(ColonyIntegration.ColonyRef ref, BlockPos pos) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null || !(colony.getWorld() instanceof ServerLevel level)) {
            return false;
        }
        if (!(colony.getServerBuildingManager().getBuilding(pos) instanceof IBuilding building)) {
            return false;
        }
        building.requestUpgrade(net.neoforged.neoforge.common.util.FakePlayerFactory.getMinecraft(level),
                BlockPos.ZERO);
        for (IServerWorkOrder order : colony.getWorkManager().getWorkOrders().values()) {
            if (pos.equals(order.getLocation())) {
                return true;
            }
        }
        return false;
    }

    // ---- a new hut (docs/PUPPET-MAYOR.md 4.3, 5.2) ------------------------------------------
    //
    // Read off SurvivalHandler.handle (minecolonies 1.1.1420), which is what the build tool's
    // placement runs on the server: the hut block is the blueprint's own block at its primary
    // offset, after rotation; then Level.destroyBlock(pos, true), Level.setBlockAndUpdate(pos,
    // hut), AbstractBlockHut.onBlockPlacedByBuildTool(level, pos, hut, player, null, rotation,
    // pack, path), and one hut item out of the player's inventory. The mayor's "inventory" is the
    // Town Hall's: the item is asked for there as an ordinary request and taken from there.

    private static final com.ldtteam.structurize.api.RotationMirror[] ROTATIONS = {
            com.ldtteam.structurize.api.RotationMirror.NONE, com.ldtteam.structurize.api.RotationMirror.R90,
            com.ldtteam.structurize.api.RotationMirror.R180, com.ldtteam.structurize.api.RotationMirror.R270};

    private record Found(String pack, String path, com.ldtteam.structurize.blueprints.v1.Blueprint blueprint) {
    }

    // The level-1 blueprint for a hut type: in the colony's own style first, then any pack that
    // has one (the caravan station's is in thee's own pack).
    @Nullable
    private static Found blueprint(IColony colony, String type) {
        final String name = ResourceLocation.parse(type).getPath() + "1";
        final List<String> packs = new ArrayList<>();
        packs.add(colony.getStructurePack());
        for (var meta : com.ldtteam.structurize.storage.StructurePacks.getPackMetas()) {
            if (!packs.contains(meta.getName())) {
                packs.add(meta.getName());
            }
        }
        for (String pack : packs) {
            if (pack == null || !com.ldtteam.structurize.storage.StructurePacks.hasPack(pack)) {
                continue;
            }
            final java.nio.file.Path file = com.ldtteam.structurize.storage.StructurePacks.findBlueprint(pack, name);
            if (file == null) {
                continue;
            }
            final var blueprint = com.ldtteam.structurize.storage.StructurePacks.getBlueprint(pack, file,
                    colony.getWorld().registryAccess());
            if (blueprint != null) {
                return new Found(pack, com.ldtteam.structurize.storage.StructurePacks.getStructurePack(pack)
                        .getSubPath(file), blueprint);
            }
        }
        return null;
    }

    // The hut's footprint in each of the four rotations, or null when no style has its blueprint.
    @Nullable
    static List<com.thee.the_e.mayor.MayorSites.Footprint> footprints(ColonyIntegration.ColonyRef ref, String type) {
        final IColony colony = ColonyBridge.byId(ref);
        final Found found = colony == null ? null : blueprint(colony, type);
        if (found == null) {
            return null;
        }
        final List<com.thee.the_e.mayor.MayorSites.Footprint> out = new ArrayList<>();
        for (int rotation = 0; rotation < ROTATIONS.length; rotation++) {
            final var blueprint = found.blueprint();
            blueprint.setRotationMirror(ROTATIONS[rotation], colony.getWorld());
            final BlockPos offset = blueprint.getPrimaryBlockOffset();
            out.add(new com.thee.the_e.mayor.MayorSites.Footprint(rotation, blueprint.getSizeX(), blueprint.getSizeY(),
                    blueprint.getSizeZ(), offset.getX(), offset.getY(), offset.getZ(),
                    com.ldtteam.structurize.blueprints.v1.BlueprintTagUtils.getNumberOfGroundLevels(blueprint,
                            offset.getY())));
        }
        return out;
    }

    public enum HutItem {
        // In the Town Hall, ready to place.
        HAVE,
        // Asked for (now or before); the colony's couriers bring it when there is one.
        ASKED,
        FAILED
    }

    // Is the hut item for `type` in the Town Hall? If not, asks for one there, once.
    static HutItem hutItem(ColonyIntegration.ColonyRef ref, String type) {
        final IColony colony = ColonyBridge.byId(ref);
        final BuildingEntry entry = IMinecoloniesAPI.getInstance().getBuildingRegistry().get(ResourceLocation.parse(type));
        if (colony == null || entry == null || entry.getBuildingBlock() == null) {
            return HutItem.FAILED;
        }
        final IBuilding hall = (IBuilding) colony.getServerBuildingManager().getTownHall();
        final net.minecraft.world.item.Item item = entry.getBuildingBlock().asItem();
        final var inventory = hall.getItemHandlerCap();
        if (inventory != null && com.minecolonies.api.util.InventoryUtils.getItemCountInItemHandler(inventory, item) > 0) {
            return HutItem.HAVE;
        }
        final net.minecraft.world.item.ItemStack one = new net.minecraft.world.item.ItemStack(item);
        if (!asked(colony, hall, one)) {
            hall.createRequest(new com.minecolonies.api.colony.requestsystem.requestable.Stack(one, 1, 1), false);
        }
        return HutItem.ASKED;
    }

    // Places the hut for `type` at `hut` in rotation `rotation`, takes its item from the Town
    // Hall, and asks for it to be built. Null when done, else why not.
    @Nullable
    static String place(ColonyIntegration.ColonyRef ref, String type, BlockPos hut, int rotation) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null || !(colony.getWorld() instanceof ServerLevel level)) {
            return "no colony";
        }
        final Found found = blueprint(colony, type);
        if (found == null) {
            return "no blueprint for " + type;
        }
        final var mirror = ROTATIONS[Math.floorMod(rotation, ROTATIONS.length)];
        found.blueprint().setRotationMirror(mirror, level);
        final net.minecraft.world.level.block.state.BlockState state =
                found.blueprint().getBlockState(found.blueprint().getPrimaryBlockOffset());
        if (state == null || !(state.getBlock() instanceof com.minecolonies.api.blocks.AbstractBlockHut<?> block)) {
            return "the blueprint for " + type + " has no hut block at its anchor";
        }
        final IBuilding hall = (IBuilding) colony.getServerBuildingManager().getTownHall();
        final var inventory = hall.getItemHandlerCap();
        final net.minecraft.world.item.Item item = state.getBlock().asItem();
        if (inventory == null || com.minecolonies.api.util.InventoryUtils.getItemCountInItemHandler(inventory, item) < 1) {
            return "no " + item + " in the Town Hall";
        }
        final var player = net.neoforged.neoforge.common.util.FakePlayerFactory.getMinecraft(level);
        level.destroyBlock(hut, true);
        level.setBlockAndUpdate(hut, state);
        block.onBlockPlacedByBuildTool(level, hut, state, player, null, mirror, found.pack(), found.path());
        if (!(colony.getServerBuildingManager().getBuilding(hut) instanceof IBuilding building)) {
            return "the colony did not take the hut at " + hut.toShortString();
        }
        com.minecolonies.api.util.InventoryUtils.removeStackFromItemHandler(inventory,
                new net.minecraft.world.item.ItemStack(item), 1);
        building.requestUpgrade(player, BlockPos.ZERO);
        return null;
    }

    // ---- teaching a crafter (docs/PUPPET-MAYOR.md 7) -----------------------------------------
    //
    // Read off AddRemoveRecipeMessage (minecolonies 1.1.1420), what a player's "teach" runs on the
    // server: RecipeStorage.builder().withInputs(one ItemStorage per grid slot, empty ones too)
    // .withPrimaryOutput(result).withSecondaryOutputs(leftovers).withGridSize(2 or 3)
    // .withIntermediate(AIR).build(); IColonyManager.getRecipeManager().checkOrAddRecipe(storage)
    // gives the token; AbstractCraftingBuildingModule.addRecipe(token) is false when the hut will
    // not take it (incompatible, or full). No player is needed by either. The grid is built here
    // from the server's own crafting recipe, the first item of each ingredient standing in for
    // what a player would have put in the slot.

    public enum Taught {
        TAUGHT,
        // The hut knows a recipe for it already (taught or built in).
        KNOWN,
        // No crafting recipe makes it, the hut will not take it, or it is full.
        CANNOT
    }

    static Taught teach(ColonyIntegration.ColonyRef ref, BlockPos pos, net.minecraft.world.item.Item output) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null || !(colony.getWorld() instanceof ServerLevel level)
                || !(colony.getServerBuildingManager().getBuilding(pos) instanceof IBuilding building)) {
            return Taught.CANNOT;
        }
        final var small = com.minecolonies.api.crafting.ModCraftingTypes.SMALL_CRAFTING.get();
        final var large = com.minecolonies.api.crafting.ModCraftingTypes.LARGE_CRAFTING.get();
        for (var module : building.getModulesByType(com.minecolonies.api.colony.buildings.modules.ICraftingBuildingModule.class)) {
            if (!module.canLearn(small) && !module.canLearn(large)) {
                continue;
            }
            if (module.getFirstRecipe(stack -> stack.is(output)) != null) {
                return Taught.KNOWN;
            }
            for (var holder : level.getRecipeManager().getAllRecipesFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING)) {
                final var recipe = holder.value();
                final net.minecraft.world.item.ItemStack result = recipe.getResultItem(level.registryAccess());
                if (result.isEmpty() || !result.is(output) || recipe.isSpecial()) {
                    continue;
                }
                final boolean fitsSmall = recipe.canCraftInDimensions(2, 2);
                final int grid = fitsSmall && module.canLearn(small) ? 2 : module.canLearn(large) ? 3 : 0;
                if (grid == 0) {
                    continue;
                }
                final var generic = com.minecolonies.api.crafting.GenericRecipe.of(holder, level);
                if (generic == null || !module.isRecipeCompatible(generic)) {
                    continue;
                }
                final var storage = com.minecolonies.api.crafting.RecipeStorage.builder()
                        .withInputs(grid(recipe, grid))
                        .withPrimaryOutput(result.copy())
                        .withSecondaryOutputs(List.of())
                        .withGridSize(grid)
                        .withIntermediate(net.minecraft.world.level.block.Blocks.AIR)
                        .build();
                final var token = com.minecolonies.api.colony.IColonyManager.getInstance().getRecipeManager()
                        .checkOrAddRecipe(storage);
                if (module.addRecipe(token)) {
                    building.markDirty();
                    return Taught.TAUGHT;
                }
            }
        }
        return Taught.CANNOT;
    }

    // The recipe laid out on a grid x grid crafting grid, as a player would place it: a shaped
    // recipe from the top left, a shapeless one slot by slot. One entry per slot, empty or not.
    private static List<com.minecolonies.api.crafting.ItemStorage> grid(
            net.minecraft.world.item.crafting.CraftingRecipe recipe, int grid) {
        final net.minecraft.world.item.ItemStack[] slots = new net.minecraft.world.item.ItemStack[grid * grid];
        java.util.Arrays.fill(slots, net.minecraft.world.item.ItemStack.EMPTY);
        final var ingredients = recipe.getIngredients();
        final int width = recipe instanceof net.minecraft.world.item.crafting.ShapedRecipe shaped ? shaped.getWidth() : grid;
        for (int i = 0; i < ingredients.size(); i++) {
            final var choices = ingredients.get(i).getItems();
            final int slot = (i / width) * grid + (i % width);
            if (choices.length > 0 && slot < slots.length) {
                slots[slot] = choices[0].copyWithCount(1);
            }
        }
        final List<com.minecolonies.api.crafting.ItemStorage> out = new ArrayList<>();
        for (net.minecraft.world.item.ItemStack stack : slots) {
            out.add(new com.minecolonies.api.crafting.ItemStorage(stack));
        }
        return out;
    }

    // Does the crafter at `pos` hold a recipe for `output` now (taught or built in)?
    static boolean knows(ColonyIntegration.ColonyRef ref, BlockPos pos, net.minecraft.world.item.Item output) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null || !(colony.getServerBuildingManager().getBuilding(pos) instanceof IBuilding building)) {
            return false;
        }
        for (var module : building.getModulesByType(com.minecolonies.api.colony.buildings.modules.ICraftingBuildingModule.class)) {
            if (module.getFirstRecipe(stack -> stack.is(output)) != null) {
                return true;
            }
        }
        return false;
    }

    // ---- research (docs/PUPPET-MAYOR.md 6) ----------------------------------------------------
    //
    // Read off LocalResearchTree.attemptBeginResearch (minecolonies 1.1.1420): it checks
    // IGlobalResearch.hasEnoughResources(player, university) - the University's own inventory
    // first, then the player's - and takes the cost the same way. The mayor's player is a
    // FakePlayer with nothing on it, so every item comes from the University, delivered there by
    // the colony's couriers as an ordinary request. Nothing is skipped or minted.
    //
    // One research at a time. Which one: the first hut on the town's list (`types`, in priority
    // order) that research keeps locked; among the researches that unlock it, the first by sort
    // order that the University may start now (IGlobalResearch.canResearch: depth, parent,
    // either/or siblings) and whose requirements (a building at a level) are met. Q8 left the
    // either/or choice to the mayor: "I don't care".

    // What it did, or null when there is nothing to research now.
    @Nullable
    static String research(ColonyIntegration.ColonyRef ref, List<String> types) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null || !(colony.getWorld() instanceof ServerLevel level)) {
            return null;
        }
        com.minecolonies.core.colony.buildings.workerbuildings.BuildingUniversity university = null;
        for (IBuilding building : colony.getServerBuildingManager().getBuildings().values()) {
            if (building instanceof com.minecolonies.core.colony.buildings.workerbuildings.BuildingUniversity each
                    && each.getBuildingLevel() >= 1 && (university == null || each.getBuildingLevel() > university.getBuildingLevel())) {
                university = each;
            }
        }
        final var tree = colony.getResearchManager().getResearchTree();
        if (university == null || !tree.getResearchInProgress().isEmpty()) {
            return null;
        }
        final var global = IMinecoloniesAPI.getInstance().getGlobalResearchTree();
        com.minecolonies.api.research.IGlobalResearch chosen = null;
        for (String type : types) {
            final BuildingEntry entry = IMinecoloniesAPI.getInstance().getBuildingRegistry().get(ResourceLocation.parse(type));
            if (entry == null || entry.getBuildingBlock() == null || unlockedTo(colony, type) >= 1) {
                continue;
            }
            final ResourceLocation effect = colony.getResearchManager().getResearchEffectIdFrom(entry.getBuildingBlock());
            final List<com.minecolonies.api.research.IGlobalResearch> options = new ArrayList<>(global.getResearchForEffect(effect));
            options.sort(java.util.Comparator.comparingInt(com.minecolonies.api.research.IGlobalResearch::getSortOrder));
            for (var option : options) {
                if (!tree.isComplete(option.getId()) && option.canResearch(university, tree)
                        && global.isResearchRequirementsFulfilled(option.getResearchRequirements(), colony)) {
                    chosen = option;
                    break;
                }
            }
            if (chosen != null) {
                break;
            }
        }
        if (chosen == null) {
            return null;
        }
        final var player = net.neoforged.neoforge.common.util.FakePlayerFactory.getMinecraft(level);
        if (chosen.hasEnoughResources(player, university.getPosition())) {
            tree.attemptBeginResearch(player, colony, university, chosen);
            return tree.getResearchInProgress().isEmpty() ? null : "began the research " + chosen.getId();
        }
        // Short: ask for what is missing, at the University, once per item.
        final var inventory = university.getItemHandlerCap();
        int asked = 0;
        for (var cost : chosen.getCostList()) {
            final var choices = cost.ingredient().getItems();
            if (choices.length == 0) {
                continue;
            }
            final int have = inventory == null ? 0 : com.minecolonies.api.util.InventoryUtils.getItemCountInItemHandler(
                    inventory, stack -> cost.ingredient().test(stack));
            final int missing = cost.count() - have;
            if (missing <= 0 || asked(colony, university, choices[0])) {
                continue;
            }
            final List<net.minecraft.world.item.ItemStack> stacks = new ArrayList<>();
            for (var choice : choices) {
                stacks.add(choice.copyWithCount(1));
            }
            university.createRequest(new com.minecolonies.api.colony.requestsystem.requestable.StackList(stacks,
                    "research", missing), false);
            asked++;
        }
        return asked == 0 ? null : "asked for the cost of the research " + chosen.getId();
    }

    // Has `building` an open request that `stack` would fill? Read from its own open requests,
    // whatever kind they are (IBuilding.isItemStackInRequest only knows single-stack ones).
    private static boolean asked(IColony colony, IBuilding building, net.minecraft.world.item.ItemStack stack) {
        for (var tokens : building.getOpenRequestsByRequestableType().values()) {
            for (var token : tokens) {
                try {
                    final var request = colony.getRequestManager().getRequestForToken(token);
                    if (request != null && request.getRequest() instanceof
                            com.minecolonies.api.colony.requestsystem.requestable.IDeliverable deliverable
                            && deliverable.matches(stack)) {
                        return true;
                    }
                } catch (IllegalArgumentException gone) {
                    // A token whose request has been resolved and dropped in the meantime.
                }
            }
        }
        return false;
    }

    // RIG ONLY: sets a building's level, standing in for a builder finishing it.
    static boolean setLevelForTest(ColonyIntegration.ColonyRef ref, BlockPos pos, int level) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null || !(colony.getServerBuildingManager().getBuilding(pos) instanceof IBuilding building)) {
            return false;
        }
        building.setBuildingLevel(level);
        return building.getBuildingLevel() == level;
    }

    // RIG ONLY: puts a stack in a building, as a courier delivering a request would.
    static boolean stockForTest(ColonyIntegration.ColonyRef ref, BlockPos pos, net.minecraft.world.item.ItemStack stack) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null || !(colony.getServerBuildingManager().getBuilding(pos) instanceof IBuilding building)) {
            return false;
        }
        final var inventory = building.getItemHandlerCap();
        return inventory != null && net.neoforged.neoforge.items.ItemHandlerHelper.insertItem(inventory, stack, false).isEmpty();
    }

    // RIG ONLY: the research in progress, or null.
    @Nullable
    static String researchingForTest(ColonyIntegration.ColonyRef ref) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null) {
            return null;
        }
        final var running = colony.getResearchManager().getResearchTree().getResearchInProgress();
        return running.isEmpty() ? null : running.get(0).getId().toString();
    }

    // RIG ONLY: is `item` asked for by the building at `pos`?
    static boolean askedForTest(ColonyIntegration.ColonyRef ref, BlockPos pos, net.minecraft.world.item.Item item) {
        final IColony colony = ColonyBridge.byId(ref);
        return colony != null && colony.getServerBuildingManager().getBuilding(pos) instanceof IBuilding building
                && asked(colony, building, new net.minecraft.world.item.ItemStack(item));
    }

    // RIG ONLY: the blueprint path the mayor would store for `type`, and the one a building of
    // the village stores, to check they are the same shape.
    @Nullable
    static String blueprintPathForTest(ColonyIntegration.ColonyRef ref, String type) {
        final IColony colony = ColonyBridge.byId(ref);
        final Found found = colony == null ? null : blueprint(colony, type);
        return found == null ? null : found.pack() + "|" + found.path();
    }

    @Nullable
    static String buildingPathForTest(ColonyIntegration.ColonyRef ref, BlockPos pos) {
        final IColony colony = ColonyBridge.byId(ref);
        return colony == null || !(colony.getServerBuildingManager().getBuilding(pos) instanceof IBuilding building) ? null
                : building.getStructurePack() + "|" + building.getBlueprintPath();
    }

    // RIG ONLY: puts a stack in the Town Hall, as a courier delivering a request would.
    static boolean stockTownHallForTest(ColonyIntegration.ColonyRef ref, net.minecraft.world.item.ItemStack stack) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null) {
            return false;
        }
        final var inventory = ((IBuilding) colony.getServerBuildingManager().getTownHall()).getItemHandlerCap();
        return inventory != null && net.neoforged.neoforge.items.ItemHandlerHelper.insertItem(inventory, stack, false).isEmpty();
    }

    // RIG ONLY: the hut item for a type.
    @Nullable
    static net.minecraft.world.item.Item hutItemForTest(String type) {
        final BuildingEntry entry = IMinecoloniesAPI.getInstance().getBuildingRegistry().get(ResourceLocation.parse(type));
        return entry == null || entry.getBuildingBlock() == null ? null : entry.getBuildingBlock().asItem();
    }

    // RIG ONLY. A work order for the building at `pos` with none of requestUpgrade's checks, as
    // if an owner had queued one with a builder at work: the rig's villages have no citizens, so
    // no builder is ever staffed there. Never called in play.
    static boolean addWorkOrderForTest(ColonyIntegration.ColonyRef ref, BlockPos pos) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null || !(colony.getServerBuildingManager().getBuilding(pos) instanceof IBuilding building)) {
            return false;
        }
        colony.getWorkManager().addWorkOrder(com.minecolonies.core.colony.workorders.WorkOrderBuilding.create(
                com.minecolonies.api.colony.workorders.WorkOrderType.UPGRADE, building), false);
        return project(colony) != null;
    }

    @Nullable
    private static String typeOf(IBuilding building) {
        final BuildingEntry entry = building.getBuildingType();
        return entry == null || entry.getRegistryName() == null ? null : entry.getRegistryName().toString();
    }

    // The research gate AbstractBuilding.requestUpgrade applies: MAX_VALUE for a hut with none,
    // else the highest level research lets it be built to.
    private static int unlockedTo(IColony colony, String type) {
        final BuildingEntry entry = IMinecoloniesAPI.getInstance().getBuildingRegistry()
                .get(ResourceLocation.parse(type));
        if (entry == null || entry.getBuildingBlock() == null) {
            return Integer.MAX_VALUE;
        }
        final ResourceLocation effect = colony.getResearchManager().getResearchEffectIdFrom(entry.getBuildingBlock());
        if (effect == null || !IMinecoloniesAPI.getInstance().getGlobalResearchTree().hasResearchEffect(effect)) {
            return Integer.MAX_VALUE;
        }
        return (int) Math.floor(colony.getResearchManager().getResearchEffects().getEffectStrength(effect));
    }
}
