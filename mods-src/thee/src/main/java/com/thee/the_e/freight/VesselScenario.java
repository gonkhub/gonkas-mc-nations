package com.thee.the_e.freight;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import com.thee.the_e.market.MarketData;
import com.thee.the_e.test.TheeTest;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.items.IItemHandler;

// `/theetest run vessel` - what vessel freight reads from a REAL Sable vehicle: that a raft on
// water is a ship, that one at rest counts as stopped, and that its chests take cargo on and give
// it back. Docking and the exchange itself are rail freight's code, covered by `freight`.
//
// Needs a vehicle: run the server with -Psable, then build one on water near where the command
// runs (planks with a chest on top, `/sable assemble area <from> <to>`). The nearest loaded
// vehicle is the one tested. Package-private helpers are why this lives in freight.
public final class VesselScenario {
    private VesselScenario() {
    }

    public static void run(CommandSourceStack source, TheeTest.Report report) {
        dockReport(report);
        if (!Vessels.isAvailable()) {
            report.skip("Sable is not loaded (run with -Psable)");
            return;
        }
        Vec3 at = source.getPosition();
        List<VesselBridge.Seen> seen = VesselBridge.loaded(source.getServer(), Vessels.CARGO);
        VesselBridge.Seen vessel = seen.stream()
                .filter(v -> v.dimension() == source.getLevel().dimension())
                .min(Comparator.comparingDouble(v -> Vessels.distanceSq(v.box(), at.x, at.y, at.z)))
                .orElse(null);
        if (vessel == null) {
            report.skip("no Sable vehicle loaded here; assemble a raft with a chest on water");
            return;
        }
        String where = String.format(Locale.ROOT, "%s at %.0f %.0f %.0f", vessel.id().toString().substring(0, 8),
                vessel.box().getCenter().x, vessel.box().minY, vessel.box().getCenter().z);
        report.equal("a raft on water is a ship (" + where + ")", Vessels.SHIP, vessel.kind().get());
        double max = MarketData.config().freight().vesselMaxSpeed();
        report.check(String.format(Locale.ROOT, "speed is read: %.3f blocks/s (docks below %.2f)", vessel.speed(), max),
                vessel.speed() >= 0 && vessel.speed() < 200);
        List<IItemHandler> holds = vessel.holds().get();
        report.check("the chest aboard is a hold", !holds.isEmpty(), holds.size() + " holds");
        if (holds.isEmpty()) {
            return;
        }
        int before = count(holds);
        int in = FreightService.insert(holds, Items.WHEAT, 40);
        report.equal("40 wheat go aboard", 40, in);
        int out = FreightService.extract(holds, Items.WHEAT, 40);
        report.equal("and come back off", 40, out);
        report.equal("the hold is as it was", before, count(holds));
    }

    // The crew's dock report (#62), from manifests and hold counts: no Sable needed.
    private static void dockReport(TheeTest.Report report) {
        java.util.UUID ship = java.util.UUID.randomUUID();
        java.util.UUID here = java.util.UUID.randomUUID();
        java.util.UUID east = java.util.UUID.randomUUID();
        java.util.function.Function<java.util.UUID, String> names = id -> id.equals(here) ? "Northgate" : "Eastholm";
        java.util.Map<DockReport.Line, Integer> wheat = java.util.Map.of(new DockReport.Line(here, Items.WHEAT), 64);
        java.util.Map<DockReport.Line, Integer> none = java.util.Map.of();
        java.util.Map<DockReport.Line, Integer> cobble = java.util.Map.of(new DockReport.Line(east, Items.COBBLESTONE), 128);
        try {
            // Nothing moved.
            DockReport.exchanged(ship, "Sea Swallow", "Northgate", wheat, java.util.Map.of(Items.WHEAT, 64), wheat,
                    java.util.Map.of(Items.WHEAT, 64), wheat);
            report.check("nothing moved, nothing said", DockReport.preview(ship, names) == null);
            // The wheat came out of the hold onto the shelf; cobblestone went aboard for Eastholm.
            DockReport.exchanged(ship, "Sea Swallow", "Northgate", wheat, java.util.Map.of(Items.WHEAT, 64), none,
                    java.util.Map.of(), cobble);
            String text = DockReport.preview(ship, names);
            report.check("the crew hears what came off and what went aboard for where",
                    text != null && text.contains("unloaded 64 Wheat") && text.contains("loaded 128 Cobblestone for Eastholm")
                            && !text.contains("missing"),
                    String.valueOf(text));
            DockReport.forget(ship);
            // A player had emptied the hold: the waybill settles, but nothing was delivered.
            DockReport.exchanged(ship, "Sea Swallow", "Northgate", wheat, java.util.Map.of(), none,
                    java.util.Map.of(), none);
            text = DockReport.preview(ship, names);
            report.check("goods taken out of the hold are reported missing, not unloaded",
                    text != null && text.contains("64 Wheat for here was missing") && !text.contains("unloaded"),
                    String.valueOf(text));
        } finally {
            DockReport.forget(ship);
        }
    }

    private static int count(List<IItemHandler> holds) {
        int n = 0;
        for (IItemHandler hold : holds) {
            for (int slot = 0; slot < hold.getSlots(); slot++) {
                n += hold.getStackInSlot(slot).getCount();
            }
        }
        return n;
    }
}
