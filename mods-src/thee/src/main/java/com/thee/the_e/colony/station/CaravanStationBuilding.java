package com.thee.the_e.colony.station;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.core.colony.buildings.AbstractBuilding;

import net.minecraft.core.BlockPos;

// The colony-side building behind a caravan station hut.
//
// TOUCHES MINECOLONIES TYPES — same guard as BlockHutCaravanStation.
//
// DELIBERATELY ALMOST EMPTY. No job, no worker, no levels. The reasoning is recorded in
// NATION-MODEL-SURVEY.md and is worth repeating here because the emptiness looks like an
// omission:
//
//   IBuilding.createRequest(R requestable, boolean async)   // note: NO ICitizenData
//
// A building can raise a request with no worker assigned to it. The colony's existing
// Couriers then fulfil it from the Warehouse exactly as they do for a Builder's materials.
// So the station needs no citizen of its own: the courier network IS the automation, and it
// already exists. Giving the station a worker would mean a second job competing for the same
// citizens to move goods a Courier was already going to move.
//
// It also keeps `thee` out of the warehouse entirely. We ask and are given; we never read or
// walk racks. That is what removed the loaded-chunk problem that the previous two increments
// (CachedStock, StockSync) were built around, both now deleted.
//
// WHAT IS NOT HERE, ON PURPOSE: the station's goods. They live in a global SavedData ledger
// keyed by colony, not on this object and not in this building's inventory. Several station
// huts in one colony are frontages onto one ledger, and breaking a hut therefore cannot take
// stock with it. See StationLedger.
public class CaravanStationBuilding extends AbstractBuilding {

    // Must match the blueprint file's base name: the pack ships
    // blueprints/thee/gonk/infrastructure/caravanstation1.blueprint, and Minecolonies finds
    // levels by the trailing digits (AbstractBlockHut splits on "[^0-9]").
    private static final String SCHEMATIC_NAME = "caravanstation";

    // Game time of this hut's last work pass, for StationService.tick's gate. Transient by
    // design: the comment there says why a lost value costs one early pass and nothing more.
    long lastWorkTick = Long.MIN_VALUE;
    // When this hut last re-read the Warehouse for automatic exports (thee 1.50.0, #32). Not saved:
    // a reload just means one early read.
    long lastAutoExportTick = Long.MIN_VALUE;

    public CaravanStationBuilding(final IColony colony, final BlockPos pos) {
        super(colony, pos);
    }

    @Override
    public String getSchematicName() {
        return SCHEMATIC_NAME;
    }

    // TWO LEVELS, AND THE SECOND IS THE RAILWAY (thee 1.72.0, #122; the user's ruling, 2026-12-12).
    //
    // Level 1 is the early-game station: planks, gravel and fences, nothing from Create, so a
    // new colony can join the trade network before it has any automation. It used to come with
    // a Create train station and a postbox built in, and its hut took a brass casing to craft,
    // which made the door to trade a mid-game build.
    //
    // Level 2 is the same building with the train station and the postbox back, and a line of
    // track laid down the gravel bed for a train to pull in on. A colony upgrades to it once it
    // has the track and the station to give its Builder.
    //
    // The level changes nothing in the trade code. Rail is found by a Create station standing
    // near the hut (rail.RailLinks), whoever put it there, so a level 1 station with a station
    // built by hand beside it is on the railway too.
    @Override
    public int getMaxBuildingLevel() {
        return 2;
    }

    // THE PACK AND PATH ARE FIXED, NOT TAKEN FROM THE COLONY'S STYLE.
    //
    // Minecolonies resolves a building's blueprint from `structurePack` + `blueprintPath`,
    // both normally set at placement from whatever the player had selected in the build tool.
    // That is right for Minecolonies' own huts, which ship in every style pack. The caravan
    // station ships in exactly one — ours — so a colony built in "Caledonia" or "Minecolonies
    // Original" would resolve a path that does not exist there and the Builder would have
    // nothing to build.
    //
    // WHY THE BLUEPRINT CANNOT SIMPLY BE ADDED TO THE OTHER PACKS. Structurize keys packs by
    // their `name` in a plain map and uses `put`:
    //
    //     packMetas.put(meta.getName(), meta)      // StructurePacks.discoverPackAtPath
    //
    // So shipping a pack called "Minecolonies Original" containing one blueprint would not
    // merge into theirs — it would REPLACE the whole pack, deleting every style in it,
    // depending only on discovery order. That is not a risk worth taking for a convenience.
    //
    // Overriding both accessors is the server-side answer and it is what the user asked for:
    // one station that looks the same whatever style the colony is built in. The building
    // reports our pack and our path no matter what was selected when the hut went down, so
    // the Builder always has something to build.
    //
    // THE CLIENT HALF OF THE SAME PROBLEM is BuildToolInfrastructureMixin: it lends this one
    // blueprint to every pack's Infrastructure category so the player never has to switch
    // packs to find it, and it rewrites the placement message to name the two constants
    // below. Both ends therefore agree on one pack and one path, whatever is selected.
    //
    // Both are public and non-final on AbstractSchematicProvider — checked, not assumed.
    //
    // NOTE the deliberate difference from the inherited behaviour: the superclass delegates
    // to a PARENT building's pack when this one has a parent, so a sub-building inherits its
    // parent's style. A caravan station is never a sub-building of anything, so there is no
    // case to preserve.
    public static final String PACK = "Gonk Nations";

    // THE FULL PATH INSIDE THE PACK, FILE NAME AND EXTENSION INCLUDED. Not a directory —
    // read off AbstractBlockHut.setup, which does this to the path it is handed:
    //
    //     int level = parseInt(path.replace(".blueprint", "")
    //                              .substring(len - 2, len - 1));   // the digit before .blueprint
    //     building.setStructurePack(pack);
    //     building.setBlueprintPath(path);
    //
    // So Minecolonies parses the BUILDING LEVEL out of the last digit of this string, and
    // StructurePacks.getBlueprintFuture(pack, path, registries) loads it as a file path. A
    // directory here would fail both: no digit to parse and no file to load.
    //
    // Hard-coded to level 1 because getMaxBuildingLevel() returns 1 — there is no
    // caravanstation2 to upgrade to. IF THAT EVER CHANGES this override must change with it,
    // or the station will be stuck reporting level 1 forever however far it is upgraded.
    //
    // IT LIVES UNDER infrastructure/ RATHER THAN craftsmanship/storage/, where it started.
    // Nothing in Minecolonies cares which folder a blueprint sits in — the folder IS the
    // build tool's category tree and nothing else — and Infrastructure is both where the
    // user asked for it and the honest category for a building that exists to move goods
    // between towns. BuildToolInfrastructureMixin keys off this same folder name.
    public static final String PATH = "infrastructure/caravanstation1.blueprint";

    // The folder half of PATH, as the build tool's category id. Kept beside it so the two
    // cannot drift: the mixin matches this against the category the player is browsing.
    public static final String CATEGORY = "infrastructure";

    @Override
    public String getStructurePack() {
        return PACK;
    }

    // Minecolonies reads the level a building is AT from the last digit of this, and swaps that
    // digit for the next level's when it writes an upgrade order (WorkOrderBuilding.create), so
    // it has to follow the level. An unbuilt station (level 0) names level 1, the one to build.
    @Override
    public String getBlueprintPath() {
        return getBuildingLevel() >= 2 ? PATH.replace("1.blueprint", "2.blueprint") : PATH;
    }

    // ---- lifecycle ------------------------------------------------------------------
    //
    // All three hooks delegate to StationService. Nothing of substance lives on this class,
    // deliberately: the building object is recreated whenever a colony reloads, so any state
    // held here would need its own serialization alongside the ledger's — two stores for one
    // fact, which is the redundancy MINECOLONIES-INTEGRATION.md exists to stamp out.

    @Override
    public void onPlacement() {
        super.onPlacement();
        StationService.register(this);
    }

    // The ledger survives this. See StationService.deregister — the hut stops being a
    // frontage, the goods stay, and re-placing a hut restores access to them.
    @Override
    public void onDestroyed() {
        super.onDestroyed();
        StationService.deregister(this);
    }

    @Override
    public void onColonyTick(final IColony colony) {
        super.onColonyTick(colony);
        StationService.tick(this);
    }
}
