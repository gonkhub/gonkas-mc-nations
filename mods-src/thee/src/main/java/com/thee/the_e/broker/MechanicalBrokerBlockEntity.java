package com.thee.the_e.broker;

import java.util.List;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import com.simibubi.create.content.logistics.filter.FilterItem;
import com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour;
import com.simibubi.create.foundation.blockEntity.behaviour.CenteredSideValueBoxTransform;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;

import com.thee.the_e.market.CoinPurse;
import com.thee.the_e.market.NumismaticsIntegration;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Containers;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.items.IItemHandler;

// The Mechanical Broker: a settlement-facing item vault that trades itself.
//
// WHAT IT IS A PORT OF
//
// the deleted hall counter, which turned a Villager Overhaul Trading Hall into an automated
// settlement counter. That feature works and the operator asked for it as a block of this
// mod's own, so the trading half of this class is deliberately not a second economy -- it is
// the same MarketTransaction against the same deficit brain, with the block-specific parts
// (filter, mode, funds, rotation, redstone) layered on top. Every economic property the hall
// has, this inherits: spread, marginal bulk pricing, roundTripMargin, treasury bounds, tier
// capacity, the gear-component locker, spoilage freshness, coins-are-never-goods.
//
// WHAT IT ADDS OVER THE HALL
//
//   - A BUY leg. The hall is sell-only, and for a reason recorded in its own header: with no
//     sell leg, coin sitting in a hall is unambiguously the player's takings and needs no
//     protecting. A Broker can afford both legs because it does NOT run both at once -- see
//     BrokerMode on why one block is one direction.
//   - A filter, so the block deals in exactly one good and can therefore report its state
//     honestly and be reasoned about at a glance.
//   - Bank card funding, so a Broker can be given a budget bigger than the coins it can hold
//     and so its takings do not pile up waiting to be collected.
//   - Rotation and redstone: it is a machine, and it has an off switch.
//
// STRESS AND ROTATION. Impact 4 (MechanicalBrokers.registerStressValues), consumed whenever
// the block is connected, exactly like every other Create machine -- the cost is for having a
// Broker on the network, not for each trade. A Broker with no rotation, or on an overstressed
// network, does not trade. Rotation does not change HOW MUCH it trades; cadence rides
// MarketData's caravan scan interval so that "how often does trade happen in this world" is
// still one number and not two.
//
// REDSTONE ARRESTS IT. Checked before anything else, including before the settlement lookup,
// so a powered Broker is inert rather than merely quiet.
public class MechanicalBrokerBlockEntity extends KineticBlockEntity {
    private static final String VAULT_KEY = "Vault";
    private static final String CARD_KEY = "Card";
    private static final String MODE_KEY = "Mode";
    private static final String TARGET_KEY = "BuyTarget";
    private static final String STATUS_KEY = "Status";
    private static final String DETAIL_KEY = "StatusDetail";
    private static final String OWNER_KEY = "Owner";
    private static final String OWNER_NAME_KEY = "OwnerName";

    // Mirrors of vault state, written only for the client packet. The vault itself is not
    // synced: 32 goods slots nobody draws is a lot of bytes for a number, and the two things
    // a client actually needs -- "how much is in there" and "of what" -- are two fields.
    private static final String STORED_KEY = "StoredCount";
    private static final String STORED_ITEM_KEY = "StoredItem";
    private static final String COINS_KEY = "Coins";
    private static final String CARD_FUNDS_KEY = "CardFunds";
    private static final String SERVING_KEY = "Serving";
    private static final String HAS_CARD_KEY = "HasCard";

    private final BrokerVault vault = new BrokerVault(this::acceptsGood);
    // Its own one-slot container rather than a slot in the vault, because the card must not
    // be reachable through the item capability -- see BrokerItemHandler.
    private final SimpleContainer cardSlot = new SimpleContainer(1) {
        @Override
        public boolean canPlaceItem(int slot, ItemStack stack) {
            return stack.isEmpty() || NumismaticsIntegration.isCard(stack);
        }
    };
    private final IItemHandler itemHandler = new BrokerItemHandler(vault);

    private FilteringBehaviour filtering;

    private BrokerMode mode = BrokerMode.SELL;
    // Buy mode's standing order: keep this many of the filtered good on hand. Clamped into
    // [1, vault capacity] whenever it is set or the filter changes, so it can never name an
    // amount the vault could not physically hold and then report not-full forever.
    private int buyTarget = 64;

    private BrokerStatus status = BrokerStatus.IDLE;
    // One line of human-readable detail behind the status -- "Redhollow paid 1,204 spurs for
    // 64 iron ingot". Server-authored and synced as a plain string rather than assembled
    // client-side from parts, because the settlement name and the payout are both server
    // state the client has no other reason to know.
    private String statusDetail = "";

    // The settlement this Broker was serving as of its last scan, for the dialogue's top
    // line. Resolved by proximity on every scan (BrokerTradeService.serve) rather than stored
    // as a binding: a stored binding goes stale the moment a nearer settlement is chartered. Kept here purely so the client has a name to draw --
    // nothing decides anything from it.
    private String servingName = "";

    // Whoever placed the block, captured at placement: an automated on-bill sale still
    // vests reputation, so automating a
    // delivery does not silently cost a player the standing that hand-delivering it earns.
    // Empty for a Broker placed by a machine or a contraption; those trade perfectly well,
    // they simply credit nobody.
    @Nullable
    private UUID owner;
    private String ownerName = "";

    // Client-side mirrors. Never read on the server, which uses the vault directly.
    private int syncedStored;
    private Item syncedStoredItem = Items.AIR;
    private long syncedCoins;
    private long syncedCardFunds = -1L;
    private boolean syncedHasCard;

    // What was last PUSHED to the client, so the lazy tick can notice the block's summary has
    // drifted and send a fresh one.
    //
    // WHY THIS EXISTS, reported from play twice in one sitting: every figure the dialogue
    // shows is DERIVED — the settlement being served, the till, the card balance, the amount
    // stored — and none of them is a field a setter can hook. They change because a funnel
    // pushed goods in, because a player dropped a card in the slot, because a settlement was
    // chartered nearby. All of those go through Container listeners or through nothing at
    // all, and `setChanged()` marks the chunk dirty WITHOUT sending a packet. So the screen
    // kept showing whatever was true at the last notifyUpdate() — which only fires on a scan
    // or a config change — and a player who slotted a bank card saw "No card" until they
    // happened to poke the mode button. Same cause made a Broker standing inside a settlement
    // insist "No settlement in range".
    //
    // Comparing six values once a second is far cheaper than pushing a packet once a second,
    // which is the other obvious fix and the wrong one: a wall of Brokers would then be a
    // steady stream of block-entity updates to every client in render distance, forever,
    // almost all of them saying nothing had changed.
    private int lastSyncedStored = Integer.MIN_VALUE;
    private Item lastSyncedGood;
    private long lastSyncedCoins = Long.MIN_VALUE;
    private long lastSyncedCardFunds = Long.MIN_VALUE;
    private boolean lastSyncedHasCard;
    private String lastSyncedServing;

    public MechanicalBrokerBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
        vault.addListener(container -> setChanged());
        cardSlot.addListener(container -> setChanged());
        // Idle status (redstone, rotation, is there even a settlement here) is recomputed on
        // the lazy tick so the dialogue answers within a second of a player flipping a lever,
        // rather than making them wait out the five-minute trade interval to learn why
        // nothing is happening.
        setLazyTickRate(20);
    }

    @Override
    public void addBehaviours(List<BlockEntityBehaviour> behaviours) {
        super.addBehaviours(behaviours);
        // The in-world filter slot, positioned like a Threshold Switch's: centred on a face,
        // and offered on every face that is not a shaft end -- a filter slot on the shaft
        // socket would be unclickable behind the cogwheel driving the block.
        filtering = new FilteringBehaviour(this, new CenteredSideValueBoxTransform(
                (state, direction) -> direction.getAxis() != MechanicalBrokerBlock.axisOf(state)))
                .withPredicate(this::acceptsFilter)
                .withCallback(filter -> onFilterChanged());
        behaviours.add(filtering);
    }

    // ------------------------------------------------------------------------------------
    // Filter and storage rules.

    // Which filter items the value box will accept.
    //
    // Rejects Create's list/attribute/package filters outright. A Broker exists to hold ONE
    // good -- that is what lets it report "1,240 / 2,048 Iron Ingot", what lets the sell leg
    // know what it is offering without picking a favourite, and what lets the buy leg have a
    // target at all. A list filter would quietly turn all three of those into lies.
    //
    // Rejects currency for the reason BrokerVault.isCurrency gives: a settlement buying money
    // with money mints or burns spurs on every scan.
    //
    // Rejects any change of good while the vault still holds the previous one. The
    // alternative -- accept the change and strand the old stock in a vault that only accepts
    // the new good -- leaves items the player can no longer put anywhere, in a block whose
    // readout now describes something else. Emptying it first is one belt or one wrench-drop
    // away, and Create's own behaviour on a refused filter (nothing happens) is a familiar
    // enough answer that it needs no message of its own.
    private boolean acceptsFilter(ItemStack filter) {
        if (filter.isEmpty()) {
            return vault.goodsEmpty();
        }
        if (filter.getItem() instanceof FilterItem || BrokerVault.isCurrency(filter)) {
            return false;
        }
        return vault.goodsEmpty() || vault.storedGood() == filter.getItem();
    }

    // Which goods the vault will take in. Asked by BrokerVault.canPlaceItem on every insert,
    // whether that insert comes from a funnel, an arm, a player's shift-click, or a purchase.
    private boolean acceptsGood(ItemStack stack) {
        Item filtered = filteredItem();
        return filtered != Items.AIR && stack.is(filtered);
    }

    private void onFilterChanged() {
        clampBuyTarget();
        setStatus(BrokerStatus.IDLE, "");
        notifyUpdate();
    }

    // The good this Broker deals in, or AIR when no filter is set.
    public Item filteredItem() {
        if (filtering == null) {
            return Items.AIR;
        }
        ItemStack filter = filtering.getFilter();
        return filter.isEmpty() ? Items.AIR : filter.getItem();
    }

    public ItemStack filterStack() {
        return filtering == null ? ItemStack.EMPTY : filtering.getFilter();
    }

    // Sets the filter from BrokerCommand, going through the same FilteringBehaviour a value
    // box click goes through so the operator path and the player path share every refusal in
    // acceptsFilter above. False means the behaviour turned it down.
    public boolean setFilterFromCommand(ItemStack filter) {
        if (filtering == null || !filtering.setFilter(filter)) {
            return false;
        }
        onFilterChanged();
        return true;
    }

    // ------------------------------------------------------------------------------------
    // Configuration, set from the dialogue's buttons.

    public BrokerMode mode() {
        return mode;
    }

    public void setMode(BrokerMode mode) {
        if (this.mode == mode) {
            return;
        }
        this.mode = mode;
        setStatus(BrokerStatus.IDLE, "");
        notifyUpdate();
    }

    public int buyTarget() {
        return buyTarget;
    }

    public void setBuyTarget(int target) {
        int clamped = clamp(target);
        if (clamped == buyTarget) {
            return;
        }
        buyTarget = clamped;
        if (mode == BrokerMode.BUY) {
            setStatus(BrokerStatus.IDLE, "");
        }
        notifyUpdate();
    }

    private void clampBuyTarget() {
        buyTarget = clamp(buyTarget);
    }

    private int clamp(int target) {
        Item good = filteredItem() != Items.AIR ? filteredItem() : vault.storedGood();
        return Math.max(1, Math.min(target, vault.capacityFor(good)));
    }

    // ------------------------------------------------------------------------------------
    // Storage, funds and status, read by the menu, the dialogue and the goggle tooltip.

    public BrokerVault vault() {
        return vault;
    }

    public SimpleContainer cardSlot() {
        return cardSlot;
    }

    public IItemHandler itemHandler() {
        return itemHandler;
    }

    public ItemStack card() {
        return cardSlot.getItem(0);
    }

    // Whether a card ITEM is physically in the slot, which is a different question from
    // whether it names a usable account. An unbound card - one straight off the crafting grid,
    // never touched to a Bank Terminal - is present but worth nothing, and telling a player
    // "No card" while one sits in front of them is the least helpful thing the dialogue could
    // say. Synced separately for the goggle tooltip, which has no menu to read the slot from.
    public boolean hasCardItem() {
        return isClient() ? syncedHasCard : !card().isEmpty();
    }

    // The bank account this Broker may draw on and pay into, or null when no bound card is
    // slotted. Possession of the card is the authorisation -- see BankBridge.accountOf.
    @Nullable
    public UUID account() {
        return NumismaticsIntegration.accountOf(card());
    }

    public int storedCount() {
        return isClient() ? syncedStored : vault.storedCount();
    }

    public Item storedGood() {
        return isClient() ? syncedStoredItem : vault.storedGood();
    }

    // What the readout should call the vault's ceiling: the filtered good's capacity when a
    // filter is set, otherwise whatever is actually in there.
    public int capacity() {
        Item good = filteredItem() != Items.AIR ? filteredItem() : storedGood();
        return vault.capacityFor(good);
    }

    public long coins() {
        return isClient() ? syncedCoins : vault.coinValue();
    }

    // The carded account's balance, or -1 when there is no usable card. -1 rather than 0 so
    // the dialogue can tell "no card" from "a card on an empty account", which are very
    // different things to be looking at when a Broker will not buy.
    public long cardFunds() {
        if (isClient()) {
            return syncedCardFunds;
        }
        UUID account = account();
        return account == null ? -1L : NumismaticsIntegration.accountBalance(account);
    }

    private boolean isClient() {
        return level != null && level.isClientSide;
    }

    public String servingName() {
        return servingName;
    }

    public void setServingName(String name) {
        this.servingName = name == null ? "" : name;
    }

    public BrokerStatus status() {
        return status;
    }

    public String statusDetail() {
        return statusDetail;
    }

    public void setStatus(BrokerStatus status, String detail) {
        this.status = status;
        this.statusDetail = detail == null ? "" : detail;
    }

    @Nullable
    public UUID owner() {
        return owner;
    }

    public String ownerName() {
        return ownerName;
    }

    public void setPlacedBy(@Nullable LivingEntity placer) {
        if (placer instanceof Player player) {
            owner = player.getUUID();
            ownerName = player.getName().getString();
            setChanged();
        }
    }

    // ------------------------------------------------------------------------------------
    // Ticking.

    @Override
    public void tick() {
        super.tick();
        if (!(level instanceof ServerLevel)) {
            return;
        }
        int interval = BrokerTradeService.scanInterval();
        if (interval <= 0) {
            return;
        }
        // Offset by position so a wall of twenty Brokers does not all resolve settlements,
        // price quotes and walk deficits on the same tick. Same trick, same reason, as any
        // other per-block scan in this mod.
        long offset = Math.floorMod(worldPosition.hashCode(), interval);
        if (Math.floorMod(level.getGameTime(), interval) != offset) {
            return;
        }
        BrokerTradeService.serve(this);
    }

    @Override
    public void lazyTick() {
        super.lazyTick();
        if (level instanceof ServerLevel) {
            BrokerTradeService.refreshIdleStatus(this);
        }
    }

    // Whether the block is currently held off by redstone. Public because BrokerTradeService
    // asks it and the dialogue explains it.
    public boolean arrestedByRedstone() {
        return level != null && level.hasNeighborSignal(worldPosition);
    }

    public boolean running() {
        return getSpeed() != 0 && !isOverStressed();
    }

    // Pushes a block-entity update if anything the client actually draws has changed since
    // the last one. Called from the lazy tick; see lastSynced* above for why.
    public void syncSummaryIfChanged() {
        if (!(level instanceof ServerLevel)) {
            return;
        }
        int stored = vault.storedCount();
        Item good = vault.storedGood();
        long coins = vault.coinValue();
        long funds = cardFunds();
        boolean hasCard = !card().isEmpty();
        if (stored == lastSyncedStored && good == lastSyncedGood && coins == lastSyncedCoins
                && funds == lastSyncedCardFunds && hasCard == lastSyncedHasCard
                && servingName.equals(lastSyncedServing)) {
            return;
        }
        lastSyncedStored = stored;
        lastSyncedGood = good;
        lastSyncedCoins = coins;
        lastSyncedCardFunds = funds;
        lastSyncedHasCard = hasCard;
        lastSyncedServing = servingName;
        notifyUpdate();
    }

    // ------------------------------------------------------------------------------------
    // Persistence.

    @Override
    protected void write(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.write(tag, registries, clientPacket);
        tag.putString(MODE_KEY, mode.getSerializedName());
        tag.putInt(TARGET_KEY, buyTarget);
        tag.putInt(STATUS_KEY, status.ordinal());
        tag.putString(DETAIL_KEY, statusDetail);

        if (clientPacket) {
            // Summary only. See the *_KEY comment block above on why the vault itself does
            // not travel.
            tag.putInt(STORED_KEY, vault.storedCount());
            tag.putString(STORED_ITEM_KEY, BuiltInRegistries.ITEM.getKey(vault.storedGood()).toString());
            tag.putLong(COINS_KEY, vault.coinValue());
            tag.putLong(CARD_FUNDS_KEY, cardFunds());
            tag.putString(SERVING_KEY, servingName);
            tag.putBoolean(HAS_CARD_KEY, !card().isEmpty());
            return;
        }

        tag.put(VAULT_KEY, vault.createTag(registries));
        tag.put(CARD_KEY, cardSlot.createTag(registries));
        if (owner != null) {
            tag.putUUID(OWNER_KEY, owner);
            tag.putString(OWNER_NAME_KEY, ownerName);
        }
    }

    @Override
    protected void read(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.read(tag, registries, clientPacket);
        mode = BrokerMode.BUY.getSerializedName().equals(tag.getString(MODE_KEY))
                ? BrokerMode.BUY : BrokerMode.SELL;
        buyTarget = Math.max(1, tag.getInt(TARGET_KEY));
        status = BrokerStatus.byOrdinal(tag.getInt(STATUS_KEY));
        statusDetail = tag.getString(DETAIL_KEY);

        if (clientPacket) {
            syncedStored = tag.getInt(STORED_KEY);
            syncedStoredItem = BuiltInRegistries.ITEM.get(
                    ResourceLocation.parse(tag.getString(STORED_ITEM_KEY)));
            syncedCoins = tag.getLong(COINS_KEY);
            syncedCardFunds = tag.getLong(CARD_FUNDS_KEY);
            servingName = tag.getString(SERVING_KEY);
            syncedHasCard = tag.getBoolean(HAS_CARD_KEY);
            return;
        }

        vault.fromTag(tag.getList(VAULT_KEY, ListTag.TAG_COMPOUND), registries);
        cardSlot.fromTag(tag.getList(CARD_KEY, ListTag.TAG_COMPOUND), registries);
        owner = tag.hasUUID(OWNER_KEY) ? tag.getUUID(OWNER_KEY) : null;
        ownerName = tag.getString(OWNER_NAME_KEY);
    }

    // Everything the block was holding, including the card. Called from the block's onRemove
    // rather than driven by a loot table: a loot table can drop the block item, but the
    // contents of a 42-slot container are not a loot pool.
    public void dropContents(Level level, BlockPos pos) {
        Containers.dropContents(level, pos, vault);
        Containers.dropContents(level, pos, cardSlot);
    }

    // ------------------------------------------------------------------------------------
    // Goggles.

    @Override
    public boolean addToGoggleTooltip(List<Component> tooltip, boolean isPlayerSneaking) {
        // Speed and stress first, from Create's own implementation, so a Broker reads like
        // every other kinetic block before it reads like a shop.
        super.addToGoggleTooltip(tooltip, isPlayerSneaking);

        tooltip.add(Component.literal(" ").append(
                Component.translatable("thee.broker.goggles.title").withStyle(ChatFormatting.GRAY)));

        Item good = filteredItem() != Items.AIR ? filteredItem() : storedGood();
        Component goodName = good == Items.AIR
                ? Component.translatable("thee.broker.no_filter").withStyle(ChatFormatting.DARK_GRAY)
                : new ItemStack(good).getHoverName().copy().withStyle(ChatFormatting.WHITE);
        tooltip.add(Component.literal("    ").append(
                Component.translatable("thee.broker.goggles.mode",
                        Component.translatable("thee.broker.mode." + mode.getSerializedName())
                                .withStyle(ChatFormatting.GOLD),
                        goodName).withStyle(ChatFormatting.GRAY)));

        tooltip.add(Component.literal("    ").append(
                Component.translatable("thee.broker.goggles.stored",
                        Component.literal(storedCount() + " / " + capacity())
                                .withStyle(ChatFormatting.WHITE)).withStyle(ChatFormatting.GRAY)));

        long card = cardFunds();
        Component funds = card < 0
                ? Component.literal(CoinPurse.describe(coins())).withStyle(ChatFormatting.WHITE)
                : Component.translatable("thee.broker.goggles.funds_carded",
                        coins(), card).withStyle(ChatFormatting.WHITE);
        tooltip.add(Component.literal("    ").append(
                Component.translatable("thee.broker.goggles.funds", funds).withStyle(ChatFormatting.GRAY)));

        tooltip.add(Component.literal("    ").append(
                Component.translatable(status.translationKey())
                        .withStyle(status.healthy() ? ChatFormatting.GREEN : ChatFormatting.YELLOW)));
        if (!statusDetail.isEmpty()) {
            tooltip.add(Component.literal("    ").append(
                    Component.literal(statusDetail).withStyle(ChatFormatting.DARK_GRAY)));
        }
        return true;
    }

    // Written so callers can ask without knowing which blockstate property carries the axis.
    public boolean isShaftFace(Direction direction) {
        return direction.getAxis() == MechanicalBrokerBlock.axisOf(getBlockState());
    }
}
