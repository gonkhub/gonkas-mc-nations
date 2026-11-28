package com.thee.the_e.nation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.PacketDistributor;

// The nation's territory as a SHAPE: the second of the two layers the user asked for on the map.
//
//   1. Each colony's own border — chunk-exact, crisp, Minecolonies' real claim. Already drawn on
//      Xaero by `mapcolonies`, so thee does not redraw it.
//   2. The nation's territory — an amorphous, dotted-outline blob around its colonies, NOT
//      snapped to chunks, and hand-drawn by the nation's founder on Xaero's world map
//      (client/XaeroTerritoryLayer). This class is the server half of that layer.
//
// A DRAWING, NOT A CLAIM (2026-11-22, the user's call). The outline grants no rights and blocks
// nobody. The only rules are the ones that keep the map honest: it must enclose the nation's own
// colonies, and it must not overlap another nation's shape or swallow another nation's colony.
//
// A NATION THAT HAS NEVER DRAWN ONE STILL GETS A BLOB: the convex hull of its member colonies'
// claimed chunks, pushed out a little and corner-smoothed (autoOutline). So the layer is never
// empty for a nation that exists, and drawing is an upgrade, not a chore.
//
// SYNC is a timer plus a push. Auto outlines follow colony claims, which grow as buildings go up
// and fire no event of ours (the same reason MapIntegration redraws on a timer), so every
// SYNC_INTERVAL the payload is rebuilt and sent only if it changed. Explicit edits push at once.
public final class TerritoryService {

    // A drawn outline's point budget. The client simplifies a freehand stroke down to this
    // before sending; the server refuses anything larger outright.
    public static final int MAX_POINTS = 256;

    // World coordinates the outline may use. Comfortably past the pack's 1,000,000 guard-rail
    // border, and far inside int range so geometry on the server cannot overflow.
    private static final int COORD_LIMIT = 2_000_000;

    // How far the auto blob sits outside the outermost claimed chunk corner, in blocks.
    private static final double AUTO_MARGIN = 12.0;

    // Ten seconds. The payload rebuild is a claim-map read per dimension plus a hull per
    // nation — cheap — and it is only SENT when it changed.
    private static final long SYNC_INTERVAL_TICKS = 200L;

    private static int lastSentHash;

    private TerritoryService() {
    }

    // One nation's shape, ready to send or test against.
    public record Outline(UUID nation, String name, int colour, String dimension, boolean drawn,
            int[] points) {
    }

    // ---- shapes ---------------------------------------------------------------------

    public static List<Outline> all(MinecraftServer server, SettlementData data) {
        final List<Outline> out = new ArrayList<>();
        for (Nation nation : data.nations()) {
            final Outline outline = outlineOf(server, data, nation);
            if (outline != null) {
                out.add(outline);
            }
        }
        return out;
    }

    @Nullable
    public static Outline outlineOf(MinecraftServer server, SettlementData data, Nation nation) {
        if (nation.hasDrawnTerritory()) {
            return new Outline(nation.id(), nation.name(), nation.colour(), nation.territoryDim(),
                    true, nation.territory());
        }
        final int[] auto = autoOutline(data, nation);
        if (auto == null) {
            return null;
        }
        final Settlement capital = data.byId(nation.seat());
        return new Outline(nation.id(), nation.name(), nation.colour(),
                capital.dimension().location().toString(), false, auto);
    }

    // The blob a nation gets before anyone draws one. Built in the CAPITAL's dimension from
    // every member colony there: the corners of their claimed chunks when Minecolonies can say
    // what those are, otherwise a square around each colony centre.
    @Nullable
    static int[] autoOutline(SettlementData data, Nation nation) {
        final Settlement capital = data.byId(nation.seat());
        if (capital == null) {
            return null;
        }
        final ResourceKey<Level> dimension = capital.dimension();
        final Set<Integer> colonyIds = new java.util.HashSet<>();
        final List<Double> pts = new ArrayList<>();
        for (UUID member : nation.members()) {
            final Settlement settlement = data.byId(member);
            if (settlement == null || settlement.dimension() != dimension) {
                continue;
            }
            final StationLedger ledger = data.ledgerForSettlement(member);
            if (ledger != null) {
                colonyIds.add(ledger.colonyId());
            }
            // The centre is always included, so a colony whose claim map is unreadable still
            // pulls the blob towards it.
            final double cx = settlement.center().getX();
            final double cz = settlement.center().getZ();
            final double r = 48;
            pts.add(cx - r); pts.add(cz - r);
            pts.add(cx + r); pts.add(cz - r);
            pts.add(cx + r); pts.add(cz + r);
            pts.add(cx - r); pts.add(cz + r);
        }
        if (!colonyIds.isEmpty() && ColonyIntegration.isAvailable()) {
            for (Map.Entry<ChunkPos, Integer> claim : ColonyIntegration.claimedChunks(dimension).entrySet()) {
                if (!colonyIds.contains(claim.getValue())) {
                    continue;
                }
                final ChunkPos chunk = claim.getKey();
                pts.add((double) chunk.getMinBlockX()); pts.add((double) chunk.getMinBlockZ());
                pts.add((double) chunk.getMaxBlockX() + 1); pts.add((double) chunk.getMinBlockZ());
                pts.add((double) chunk.getMaxBlockX() + 1); pts.add((double) chunk.getMaxBlockZ() + 1);
                pts.add((double) chunk.getMinBlockX()); pts.add((double) chunk.getMaxBlockZ() + 1);
            }
        }
        if (pts.size() < 6) {
            return null;
        }
        final double[] raw = new double[pts.size()];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = pts.get(i);
        }
        final double[] hull = TerritoryGeometry.convexHull(raw);
        if (TerritoryGeometry.count(hull) < 3) {
            return null;
        }
        return TerritoryGeometry.toInt(
                TerritoryGeometry.chaikin(TerritoryGeometry.inflate(hull, AUTO_MARGIN), 2));
    }

    // ---- validation -----------------------------------------------------------------

    // Why this outline cannot be saved for this nation, or null when it can. Every refusal is
    // a sentence the founder can act on, because they will read it in chat with the map open.
    @Nullable
    public static String validate(MinecraftServer server, SettlementData data, Nation nation,
            String dimension, int[] points) {
        if (points.length % 2 != 0 || points.length < 6) {
            return "A territory needs at least three points - draw a closed loop";
        }
        if (points.length / 2 > MAX_POINTS) {
            return "That outline has too many points (" + points.length / 2 + ", max "
                    + MAX_POINTS + ")";
        }
        for (int v : points) {
            if (Math.abs(v) > COORD_LIMIT) {
                return "That outline reaches outside the world";
            }
        }
        final Settlement capital = data.byId(nation.seat());
        if (capital == null) {
            return nation.name() + " has no capital any more";
        }
        final String capitalDim = capital.dimension().location().toString();
        if (!capitalDim.equals(dimension)) {
            return "Draw the territory in the capital's dimension (" + capitalDim + ")";
        }
        final double[] poly = TerritoryGeometry.toDouble(points);
        if (Math.abs(TerritoryGeometry.signedArea2(poly)) < 2 * 16 * 16) {
            return "That outline is too small to be a territory";
        }
        // MUST ENCLOSE ITS OWN COLONIES, every one in this dimension. A territory that leaves
        // a member colony outside it would draw the nation as something it is not.
        for (UUID member : nation.members()) {
            final Settlement settlement = data.byId(member);
            if (settlement == null || !settlement.dimension().location().toString().equals(dimension)) {
                continue;
            }
            if (!TerritoryGeometry.contains(poly, settlement.center().getX() + 0.5,
                    settlement.center().getZ() + 0.5)) {
                return "The outline leaves " + settlement.name() + " outside - a territory has"
                        + " to enclose every colony of " + nation.name();
            }
        }
        // MUST NOT TAKE ANOTHER NATION'S GROUND, drawn or automatic, nor any of its colonies.
        for (Nation other : data.nations()) {
            if (other.id().equals(nation.id())) {
                continue;
            }
            for (UUID member : other.members()) {
                final Settlement settlement = data.byId(member);
                if (settlement != null
                        && settlement.dimension().location().toString().equals(dimension)
                        && TerritoryGeometry.contains(poly, settlement.center().getX() + 0.5,
                                settlement.center().getZ() + 0.5)) {
                    return "The outline swallows " + settlement.name() + ", a colony of "
                            + other.name();
                }
            }
            final Outline theirs = outlineOf(server, data, other);
            if (theirs != null && theirs.dimension().equals(dimension)
                    && TerritoryGeometry.overlaps(poly, TerritoryGeometry.toDouble(theirs.points()))) {
                return "The outline overlaps " + other.name() + "'s territory";
            }
        }
        return null;
    }

    public static ResourceKey<Level> dimensionKey(String id) {
        return ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(id));
    }

    // ---- sync -----------------------------------------------------------------------

    public static void tick(MinecraftServer server) {
        if (server.overworld().getGameTime() % SYNC_INTERVAL_TICKS != 0L) {
            return;
        }
        final TerritoryNetwork.Territories payload = payload(server);
        final int hash = payload.contentHash();
        if (hash == lastSentHash) {
            return;
        }
        lastSentHash = hash;
        PacketDistributor.sendToAllPlayers(payload);
    }

    // After an explicit change: send now, whatever the timer says.
    public static void push(MinecraftServer server) {
        final TerritoryNetwork.Territories payload = payload(server);
        lastSentHash = payload.contentHash();
        PacketDistributor.sendToAllPlayers(payload);
    }

    public static void sendTo(ServerPlayer player) {
        PacketDistributor.sendToPlayer(player, payload(player.getServer()));
    }

    private static TerritoryNetwork.Territories payload(MinecraftServer server) {
        return new TerritoryNetwork.Territories(all(server, SettlementData.get(server)));
    }
}
