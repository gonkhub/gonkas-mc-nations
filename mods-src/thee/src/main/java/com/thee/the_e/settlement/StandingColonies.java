package com.thee.the_e.settlement;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

// STANDING COLONIES (thee 1.72.0, gonkhub/gonkas-mc-nations#121): colonies with no mayor, that a
// player takes over by volunteering.
//
// The user's goal, 2026-12-12: "pre-existing colonies ... someone can commandeer them and take
// them over, volunteering as their mayor. Then it becomes their colony." And the rulings that
// followed: taking one over is FREE, and there is NO LIMIT to how many a player may take.
//
// This is the take-over. A colony with no mayor is Minecolonies' own "abandoned" colony
// (ColonyBridge.isUnowned), however it came to be one: generated that way, or left that way by an
// operator's /minecolonies colony setAbandoned. Standing inside it, `/mayor volunteer` makes the
// player its owner in Minecolonies, and so everywhere else: its record, its bank, its station.
//
// NOTHING IS PAID AND NOTHING IS COUNTED, by the ruling. The one founding grant a player ever
// gets (#108) is not a price for this: an unowned colony is paid none (ColonyBridge.ownerOf says
// nobody owns it), and its first mayor's grant goes to it like any first colony's would.
//
// NAMES NO MINECOLONIES TYPE; everything goes through ColonyIntegration.
public final class StandingColonies {

    public enum Result {
        OK,
        // The player is not standing in a colony.
        NOT_IN_A_COLONY,
        // The colony has an owner already. Only one with none can be taken.
        HAS_A_MAYOR,
        // Minecolonies refused the change of owner.
        FAILED
    }

    private StandingColonies() {
    }

    public static void register(final RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("mayor")
                .then(Commands.literal("volunteer").executes(StandingColonies::volunteer)));
    }

    private static int volunteer(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        final CommandSourceStack source = context.getSource();
        final ServerPlayer player = source.getPlayerOrException();
        final ColonyIntegration.ColonyRef ref = ColonyIntegration.colonyAt(source.getServer(),
                player.serverLevel().dimension(), player.blockPosition());
        final Result result = volunteer(source.getServer(), player, ref);
        switch (result) {
            case OK -> source.sendSuccess(() -> Component.literal("You are the mayor of "
                    + nameOf(source.getServer(), ref) + ". It is your colony now."), false);
            case NOT_IN_A_COLONY -> source.sendFailure(Component.literal(
                    "Stand inside a colony that has no mayor to volunteer as its mayor"));
            case HAS_A_MAYOR -> source.sendFailure(Component.literal(nameOf(source.getServer(), ref)
                    + " already has a mayor"));
            default -> source.sendFailure(Component.literal("The colony would not take a new mayor"));
        }
        return result == Result.OK ? 1 : 0;
    }

    private static String nameOf(MinecraftServer server, ColonyIntegration.ColonyRef ref) {
        final String name = ref == null ? null : ColonyIntegration.nameOf(server, ref);
        return name == null ? "this colony" : name;
    }

    // `player` becomes the owner of the unowned colony `ref`. Free, and whatever else they own.
    public static Result volunteer(MinecraftServer server, ServerPlayer player,
            @org.jetbrains.annotations.Nullable ColonyIntegration.ColonyRef ref) {
        if (ref == null) {
            return Result.NOT_IN_A_COLONY;
        }
        if (!ColonyIntegration.isUnowned(ref)) {
            return Result.HAS_A_MAYOR;
        }
        if (!ColonyIntegration.takeOver(ref, player)) {
            return Result.FAILED;
        }
        // The record follows now rather than at the next pass over the colonies, so the new
        // mayor's station, bank and founding grant are theirs from this tick.
        final SettlementData data = SettlementData.get(server);
        final StationLedger ledger = data.ledgerForColony(ref.id(), ref.dimension());
        final Settlement record = ledger == null ? data.byId(SettlementData.idForColony(ref))
                : ledger.settlementId().map(data::byId).orElse(data.byId(SettlementData.idForColony(ref)));
        if (record != null) {
            record.setOwner(player.getUUID());
            data.setDirty();
        }
        theE.LOGGER.info("[{}] {} volunteered as mayor of {} (colony {})", theE.MODID,
                player.getGameProfile().getName(), nameOf(server, ref), ref.id());
        return Result.OK;
    }
}
