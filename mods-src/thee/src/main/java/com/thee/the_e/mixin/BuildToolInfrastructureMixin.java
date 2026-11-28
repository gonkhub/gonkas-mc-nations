package com.thee.the_e.mixin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.ldtteam.structurize.blueprints.v1.Blueprint;
import com.ldtteam.structurize.client.gui.WindowExtendedBuildTool;
import com.ldtteam.structurize.network.messages.BuildToolPlacementMessage;
import com.ldtteam.structurize.storage.StructurePackMeta;
import com.ldtteam.structurize.storage.StructurePacks;
import com.ldtteam.structurize.storage.StructurePacks.Category;
import com.ldtteam.structurize.storage.rendering.RenderingCache;
import com.ldtteam.structurize.storage.rendering.types.BlueprintPreviewData;

import net.minecraft.core.HolderLookup;

// THE CARAVAN STATION, IN EVERY PACK'S INFRASTRUCTURE CATEGORY.
//
// The station ships in one structure pack — ours, "Gonk Nations" — because a pack cannot be
// merged into another one: Structurize keys packs by name in a plain map and `put`s them, so
// a second pack called "Caledonia" holding one blueprint would REPLACE Caledonia rather than
// add to it. CaravanStationBuilding has the long version of that.
//
// The server side was already pack-independent (the building reports our pack and our path
// whatever the colony's style is). This is the client half: the build tool is a file browser
// over the SELECTED pack, so without this the only way to see the station is to switch packs
// to ours, browse it, and switch back. The user's instruction was plain — show it under
// Infrastructure whatever pack is selected, one building, no levels and no style variants.
//
// FOUR INJECTIONS, AND EACH ONE IS A DIFFERENT SHAPE OF PACK:
//
//   1. onUpdate         — a pack with no `infrastructure` folder at all (the player's own
//                         scan pack) gets the category itself.
//   2. updateFolders    — the normal case. A Minecolonies style pack's `infrastructure`
//                         holds only subfolders (avenues, alleys, bridges, mineshafts...),
//                         so the station needs a folder of its own to be reachable.
//   3. updateBlueprints — a pack whose `infrastructure` holds blueprints directly, and the
//                         empty list that case 1 lands in.
//   4. handlePlacement  — the one that makes the other three do anything. See below.
//
// WHY NOT MIXIN StructurePacks INSTEAD, which is where the listing is actually built: that
// class runs on the dedicated server too, and lending a client browsing convenience to the
// server's own blueprint lookups is how a cosmetic change turns into a world-data one. Every
// hook here is on the build tool window, which is client-only by construction.
//
// The three constants read off CaravanStationBuilding are compile-time String constants, so
// javac inlines them and this class never loads a Minecolonies type. That matters: Structurize
// can be installed without Minecolonies, and this mixin applies whenever Structurize is here.
@Mixin(WindowExtendedBuildTool.class)
public abstract class BuildToolInfrastructureMixin {

    // Must match CaravanStationBuilding.PACK / CATEGORY / PATH. They are in the same jar and
    // are built together, which is the only reason duplicating them here is safe.
    private static final String THEE_PACK = "Gonk Nations";
    private static final String THEE_CATEGORY = "infrastructure";
    private static final String THEE_PATH = "infrastructure/caravanstation1.blueprint";

    // The pseudo-folder the station is shown in. It is a build tool category id and NEVER a
    // file path — nothing resolves it on disk, because the blueprint list behind it is put
    // into blueprintsAtDepth by hand below. The label the player sees is the last segment
    // with its first letter upper-cased (WindowExtendedBuildTool.handleSubCat), which is why
    // it is spelled with a space and a capital S.
    private static final String THEE_FOLDER = THEE_CATEGORY + "/Caravan Station";

    @Shadow
    private static String currentStructurePack;

    @Shadow
    private static Future<List<Category>> categoryFutures;

    @Shadow
    @Final
    private static Map<String, Future<List<Blueprint>>> blueprintsAtDepth;

    @Shadow
    @Final
    private HolderLookup.Provider provider;

    @Shadow
    protected abstract void cancelClicked();

    // 1. THE CATEGORY ROW. A pack with no `infrastructure` folder has no Infrastructure icon
    //    to click, so the station would be unreachable there however the rest of this works.
    //
    //    categoryFutures is consumed and nulled by the first onUpdate that finds it done, so
    //    this runs once per window open and mutates the list that same tick's loop reads. The
    //    list is the ArrayList getCategories builds; the instanceof guard is for the
    //    Collections.emptyList() it returns when a pack is missing or still loading.
    //
    //    Marked terminal, so Structurize asks for the folder's blueprints rather than its
    //    subfolders. Both ask about a folder that is not there, and it logs one "Error loading
    //    blueprints from folder" line either way; terminal is the shorter path to injection 3,
    //    which is what actually fills the list.
    @Inject(method = "onUpdate", at = @At("HEAD"), remap = false)
    private void thee$lendInfrastructureCategory(final CallbackInfo ci) {
        final Future<List<Category>> futures = categoryFutures;
        if (futures == null || !futures.isDone() || THEE_PACK.equals(currentStructurePack)) {
            return;
        }

        final List<Category> categories;
        try {
            categories = futures.get();
        } catch (final Exception e) {
            // Structurize's own handler reports this a few lines later; swallowing it here
            // keeps a failed pack load from becoming a crash in our injection instead.
            return;
        }

        if (!(categories instanceof ArrayList)) {
            return;
        }

        for (final Category category : categories) {
            if (category != null && THEE_CATEGORY.equals(category.subPath)) {
                return;
            }
        }

        final StructurePackMeta pack = StructurePacks.getStructurePack(currentStructurePack);
        if (pack == null) {
            return;
        }

        final Category lent = new Category();
        lent.packMeta = pack;
        lent.subPath = THEE_CATEGORY;
        lent.hasIcon = false;
        lent.isTerminal = true;
        lent.isCurrent = false;
        categories.add(lent);
    }

    // 2. THE FOLDER LIST, which is the case that actually fires in play. Every Minecolonies
    //    style pack's `infrastructure` is subfolders only, so there is no blueprint list at
    //    that level to append to — the station gets a folder of its own beside Avenues and
    //    Alleys, holding the one building.
    //
    //    The depth is read off the entries rather than off the window's `depth` field: this
    //    runs BEFORE Structurize sets it, and the entries already say where they are.
    @Inject(method = "updateFolders", at = @At("HEAD"), remap = false)
    private void thee$lendStationFolder(final List<Category> inputCategories, final String prevCat, final CallbackInfo ci) {
        if (THEE_PACK.equals(currentStructurePack)
                || inputCategories == null
                || inputCategories.isEmpty()
                || !(inputCategories instanceof ArrayList)) {
            return;
        }

        final Category first = inputCategories.get(0);
        if (first == null || first.subPath == null) {
            return;
        }

        final int slash = first.subPath.lastIndexOf('/');
        if (slash < 0 || !THEE_CATEGORY.equals(first.subPath.substring(0, slash))) {
            return;
        }

        for (final Category category : inputCategories) {
            if (category != null && THEE_FOLDER.equals(category.subPath)) {
                return;
            }
        }

        final Category lent = new Category();
        lent.packMeta = first.packMeta;
        lent.subPath = THEE_FOLDER;
        lent.hasIcon = false;
        lent.isTerminal = true;
        lent.isCurrent = false;
        inputCategories.add(lent);

        // What the folder opens onto. Structurize fills this map from the pack being browsed;
        // this one entry is read out of OUR pack instead, which is the whole trick. Async,
        // exactly like every other entry in the map, and the window already knows how to wait
        // for a future that is not done yet.
        blueprintsAtDepth.put(THEE_FOLDER, StructurePacks.getBlueprintsFuture(THEE_PACK, THEE_CATEGORY, this.provider));
    }

    // 3. THE BLUEPRINT LIST at `infrastructure` itself: a pack that keeps blueprints directly
    //    in that folder, and the empty list a pack from injection 1 arrives with.
    //
    //    Synchronous, unlike injection 2, because the list being built is already in hand and
    //    there is nowhere to hang a future. It is one 621-byte file off the jar's own pack.
    @Inject(method = "updateBlueprints", at = @At("HEAD"), remap = false)
    private void thee$lendStationBlueprint(final List<Blueprint> inputBlueprints, final String depth, final CallbackInfo ci) {
        if (THEE_PACK.equals(currentStructurePack)
                || !THEE_CATEGORY.equals(depth)
                || !(inputBlueprints instanceof ArrayList)) {
            return;
        }

        for (final Blueprint blueprint : inputBlueprints) {
            if (blueprint != null && THEE_PACK.equals(blueprint.getPackName())) {
                return;
            }
        }

        inputBlueprints.addAll(StructurePacks.getBlueprints(THEE_PACK, THEE_CATEGORY, this.provider));
    }

    // 4. PLACEMENT, and without this the other three would hand the player a button that
    //    fails on the server.
    //
    //    Structurize does not send the blueprint. It sends the pack the player is BROWSING
    //    and a path relative to it:
    //
    //        new BuildToolPlacementMessage(type, id, currentStructurePack,
    //            StructurePacks.getStructurePack(currentStructurePack).getSubPath(...), ...)
    //
    //    and getSubPath is a string `replace` of the pack's root prefix. Our blueprint's file
    //    path has none of that pack's root in it, so the "sub path" would come back as a whole
    //    absolute path — in a jar filesystem, no less — and the server would resolve it
    //    against a different pack and find nothing, or throw ProviderMismatchException.
    //
    //    So when the selected blueprint is ours, send our pack and our path. Those are the
    //    same two strings CaravanStationBuilding reports to the Builder afterwards, which is
    //    what makes the station identical whatever pack it was placed from.
    @Inject(method = "handlePlacement", at = @At("HEAD"), cancellable = true, remap = false)
    private void thee$placeFromOwnPack(final BuildToolPlacementMessage.HandlerType type, final String id, final CallbackInfo ci) {
        if (THEE_PACK.equals(currentStructurePack)) {
            return;
        }

        final BlueprintPreviewData previewData = RenderingCache.getOrCreateBlueprintPreviewData("blueprint");
        final Blueprint blueprint = previewData.getBlueprint();
        if (blueprint == null || !THEE_PACK.equals(blueprint.getPackName())) {
            return;
        }

        new BuildToolPlacementMessage(type, id, THEE_PACK, THEE_PATH, previewData.getPos(), previewData.getRotationMirror())
                .sendToServer();

        // Mirrors the tail of the method being replaced: a survival placement closes the tool,
        // a creative paste leaves it open to place another.
        if (type == BuildToolPlacementMessage.HandlerType.Survival) {
            this.cancelClicked();
        }

        ci.cancel();
    }
}
