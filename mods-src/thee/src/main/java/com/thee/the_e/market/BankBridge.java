package com.thee.the_e.market;

import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import dev.ithundxr.createnumismatics.Numismatics;
import dev.ithundxr.createnumismatics.content.backend.BankAccount;
import dev.ithundxr.createnumismatics.content.bank.CardItem;
import dev.ithundxr.createnumismatics.registry.NumismaticsTags;

import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

// Adapter between settlement trade and Numismatics' bank accounts (§4C, §8.2), the ledger
// half of what CoinPurse does for physical coins.
//
// A bound card is a claim on an account, not money in itself: it is Numismatics' own
// SliderStylePriceBehaviour.deduct that this mirrors — card bound, account still exists,
// account authorises this player, account can pay. The one difference is WHERE the card is
// looked for. A Vendor reads the hand, because you tap a card on a block; the settlement
// market is a screen with no hand slot, so it reads the whole inventory instead.
//
// IMPORTANT, same caveat as VendorBridge: `Numismatics.BANK`, `CardItem.get/isBound` and
// `BankAccount.deduct` are public but unpublished. Re-verify them with javap whenever the
// pinned Numismatics version moves.
//
// Everything here is keyed by account UUID rather than by BankAccount, so callers in common
// code (MarketTransaction) can name an account without loading a Numismatics class. Only
// touch this class through NumismaticsIntegration, which does the ModList guard.
public final class BankBridge {
    private BankBridge() {
    }

    // The account that should pay `spurs` for this player, or null if none can.
    //
    // Their OWN account wins outright wherever it can cover the bill: a player who is
    // trusted on a company or town account should not silently spend it while their own
    // has the money. Only when it cannot does a trusted account get used, richest first,
    // so the choice does not depend on which pocket the card happens to sit in.
    //
    // Returns null for a zero bill as well, since there is then nothing to charge — callers
    // read a null as "no card involved", which is exactly right when the coins covered it.
    @Nullable
    public static UUID payingAccount(Player player, long spurs) {
        // BankAccount balances are ints. A bill past that is unpayable by card whatever the
        // balance says, and passing it to deduct(int) would truncate into a nonsense charge.
        if (spurs <= 0L || spurs > Integer.MAX_VALUE) {
            return null;
        }

        Container inventory = player.getInventory();
        BankAccount best = null;
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!NumismaticsTags.AllItemTags.CARDS.matches(stack) || !CardItem.isBound(stack)) {
                continue;
            }
            UUID id = CardItem.get(stack);
            BankAccount account = id == null ? null : Numismatics.BANK.getAccount(id);
            if (account == null || account.getBalance() < spurs || !account.isAuthorized(player)) {
                continue;
            }
            // A player account's id IS the player's uuid, which is what isAuthorized checks
            // first — so this is the "my own money" test, not a guess.
            if (id.equals(player.getUUID())) {
                return id;
            }
            if (best == null || account.getBalance() > best.getBalance()) {
                best = account;
            }
        }
        return best == null ? null : best.id;
    }

    // ---- Cards held by a machine ------------------------------------------------------
    //
    // The Mechanical Broker reads its account off a card sitting in a slot rather than out
    // of a player's inventory, so it needs the same "is this a real, bound, still-existing
    // account" question asked WITHOUT a Player to authorise against.
    //
    // **There is deliberately no isAuthorized check on this path**, and that is a decision
    // rather than an oversight: a card physically inserted into a block IS the authorisation,
    // exactly the way a card left in a Numismatics Vendor or an Andesite Depositor is. The
    // alternative — binding a Broker to whoever placed it — would make a shared town or
    // company account unusable for the one job it is most obviously for, and would silently
    // stop a working Broker the day its placer left the server. The consequence to be aware
    // of is the honest one: anyone who can open the Broker can spend the account it carries,
    // so a Broker is as trusted as the chest you would leave that card in.
    public static boolean isCard(ItemStack stack) {
        return NumismaticsTags.AllItemTags.CARDS.matches(stack);
    }

    // The account a card names, or null if the stack is not a card, is unbound, or names an
    // account that no longer exists.
    @Nullable
    public static UUID accountOf(ItemStack card) {
        if (!isCard(card) || !CardItem.isBound(card)) {
            return null;
        }
        UUID id = CardItem.get(card);
        return id != null && Numismatics.BANK.getAccount(id) != null ? id : null;
    }

    // Pays INTO an account. Same operation as refund() below and deliberately named
    // separately: refund is a compensating action on a failed trade, this is a Broker banking
    // its takings, and a money path reads better when the two are not the same call.
    //
    // No spurs are created. The coins being banked are destroyed from the Broker's till by
    // the caller in the same operation, which is precisely what a Numismatics Andesite
    // Depositor does — physical currency in, ledger balance out.
    public static void credit(UUID accountId, long spurs) {
        if (spurs <= 0L || spurs > Integer.MAX_VALUE) {
            return;
        }
        BankAccount account = Numismatics.BANK.getAccount(accountId);
        if (account != null) {
            account.deposit((int) spurs);
        }
    }

    // Every account and what is in it, or only players' own, whose id is the player's.
    public static java.util.Map<UUID, Long> balances(boolean playersOnly) {
        final java.util.Map<UUID, Long> out = new java.util.HashMap<>();
        for (BankAccount account : Numismatics.BANK.accounts.values()) {
            if (!playersOnly || account.type == BankAccount.Type.PLAYER) {
                out.put(account.id, (long) account.getBalance());
            }
        }
        return out;
    }

    public static long balance(UUID accountId) {
        BankAccount account = Numismatics.BANK.getAccount(accountId);
        return account == null ? 0L : account.getBalance();
    }

    // Takes `spurs` off the named account. False if the account has gone or cannot pay, in
    // which case nothing was charged — callers rely on that to refuse a trade cleanly.
    public static boolean deduct(UUID accountId, long spurs) {
        if (spurs <= 0L || spurs > Integer.MAX_VALUE) {
            return false;
        }
        BankAccount account = Numismatics.BANK.getAccount(accountId);
        return account != null && account.deduct((int) spurs);
    }

    // Puts a charge back, for the compensating path when a trade fails after the card was
    // already debited. setBalance() marks the account dirty itself, so unlike VendorBridge's
    // setPrice there is nothing extra to flush here.
    public static void refund(UUID accountId, long spurs) {
        credit(accountId, spurs);
    }

    // ---- Headless harness -------------------------------------------------------------
    //
    // Both of these exist for `/settlement <name> simulate buy <item> <n> <spurs> card <bank>`
    // and nothing else. Card payment otherwise needs a real client — a card is a credential
    // bound to an account, so there is no way to hand one to a chest and have it mean
    // anything — and "compiles" is not a standard this project accepts for a money path.

    // Sets a scratch account's balance to exactly `spurs` and returns its id. Deliberately
    // setBalance rather than deposit: a harness that ADDED funds would drift run to run, and
    // every result here has to be reproducible.
    public static UUID openTestAccount(UUID owner, long spurs) {
        BankAccount account = Numismatics.BANK.getOrCreateAccount(owner, BankAccount.Type.PLAYER);
        account.setBalance((int) Math.max(0L, Math.min(Integer.MAX_VALUE, spurs)));
        return account.id;
    }

    // A card bound to `accountId`, exactly as a Bank Terminal would write one.
    public static ItemStack boundCard(UUID accountId) {
        ItemStack card = new ItemStack(net.minecraft.core.registries.BuiltInRegistries.ITEM.get(
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(
                        NumismaticsIntegration.MODID, "white_card")));
        return CardItem.set(card, accountId);
    }
}
