package com.thee.the_e.test;

import com.thee.the_e.broker.BrokerMode;
import com.thee.the_e.broker.BrokerStatus;
import com.thee.the_e.broker.BrokerTradeService;
import com.thee.the_e.broker.MechanicalBrokerBlockEntity;
import com.thee.the_e.broker.MechanicalBrokers;
import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

// A BROKER BUYS ONLY WHAT IS FOR SALE (thee 1.74.0, gonkhub/gonkas-mc-nations#111). A real Broker
// block, asked to buy from a colony's station. The rig has no Numismatics and so no coins: goods
// that are for sale get as far as the bill (NO_FUNDS) and goods that are not never do (NO_STOCK).
// Paying and carrying away needs the pack.
final class BrokerScenario {

    private static final int COLONY = -950_021;

    private BrokerScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final SettlementData data = SettlementData.get(server);
        final TestFixtures.Fixture fixture = TestFixtures.settlement(server, null, "BrokerA", 0, null, 0);
        if (fixture == null) {
            report.skip("settlement fixture unavailable");
            return;
        }
        final Settlement colony = fixture.settlement();
        final ServerLevel level = server.overworld();
        final BlockPos pos = level.getSharedSpawnPos().atY(level.getMaxBuildHeight() - 8);
        final StationLedger ledger = data.ledgerForColonyOrCreate(COLONY, level.dimension());
        ledger.addStation(colony.center());
        ledger.bindSettlement(colony.id());
        final Item bricks = Items.BRICKS;
        try {
            level.setBlock(pos, MechanicalBrokers.BLOCK.get().defaultBlockState(), 2);
            if (!(level.getBlockEntity(pos) instanceof MechanicalBrokerBlockEntity broker)) {
                report.check("a Broker can be placed", false, "at " + pos);
                return;
            }
            broker.setMode(BrokerMode.BUY);
            if (!report.check("it takes a filter", broker.setFilterFromCommand(new ItemStack(bricks)))) {
                return;
            }
            broker.setBuyTarget(32);
            data.stock(colony).withdraw(bricks, data.stock(colony).count(bricks));
            data.stock(colony).deposit(bricks, 64);

            ledger.setQuota(bricks, 0);
            ledger.setNeverExport(bricks, false);
            report.equal("a delivery on its way to the Warehouse is not for sale", BrokerStatus.NO_STOCK,
                    ask(server, broker, colony));
            ledger.setNeverExport(bricks, true);
            report.equal("nor is what the owner keeps back", BrokerStatus.NO_STOCK, ask(server, broker, colony));
            ledger.setNeverExport(bricks, false);
            ledger.setQuota(bricks, 10);
            report.equal("ten put up for sale are ten for sale", 10,
                    CaravanService.doorstepSurplus(server, colony, bricks).amount());
            report.equal("and only the money is missing", BrokerStatus.NO_FUNDS, ask(server, broker, colony));
            report.equal("nothing left the shelf", 64, data.stock(colony).count(bricks));
        } finally {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
            ledger.setQuota(bricks, 0);
            ledger.setNeverExport(bricks, false);
            data.stock(colony).withdraw(bricks, data.stock(colony).count(bricks));
            ledger.removeStation(colony.center());
            ledger.bindSettlement(null);
        }
    }

    private static BrokerStatus ask(MinecraftServer server, MechanicalBrokerBlockEntity broker, Settlement colony) {
        broker.setStatus(BrokerStatus.IDLE, "");
        BrokerTradeService.buy(server, broker, colony);
        return broker.status();
    }
}
