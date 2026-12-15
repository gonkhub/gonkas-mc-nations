package com.thee.the_e.broker.menu.client;

import java.util.Locale;

import com.thee.the_e.broker.BrokerMode;
import com.thee.the_e.broker.BrokerStatus;
import com.thee.the_e.broker.BrokerVault;
import com.thee.the_e.broker.MechanicalBrokerBlockEntity;
import com.thee.the_e.broker.menu.BrokerMenu;
import com.thee.the_e.broker.menu.BrokerNetwork;
import com.thee.the_e.market.CoinPurse;

import com.simibubi.create.foundation.gui.widget.Label;
import com.simibubi.create.foundation.gui.widget.ScrollInput;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.network.PacketDistributor;

// The Mechanical Broker's configuration dialogue.
//
// Drawn programmatically rather than from a background texture, matching
// SettlementMarketScreen and for the identical reason recorded there: a missing or malformed
// GUI texture is a hard failure the moment a player opens the block, and primitives always
// render. Restyling to Create's visual language (AbstractSimiContainerScreen + AllGuiTextures)
// is a polish pass once the interaction is confirmed working, not a prerequisite for it.
//
// THE SAME LAYOUT RULE APPLIES. AbstractContainerScreen draws background -> widgets -> slots
// -> renderLabels, so every string drawn in renderLabels paints OVER the buttons. Text and
// buttons here are kept in separate horizontal bands (text at y = 6/18/28/70/82/114, controls
// at y = 48..64) and must stay that way — a collision does not resolve itself, it just looks
// broken.
//
// Everything shown comes off the block entity, which is synced (see the clientPacket branch
// of MechanicalBrokerBlockEntity.write). The menu carries only real slots: the till and the
// card. There is no filter control on this screen — the filter is a Create value box on the
// block's own face.
public class BrokerScreen extends AbstractContainerScreen<BrokerMenu> {
    private static final int PANEL = 0xFFC6C6C6;
    private static final int PANEL_EDGE = 0xFF8B8B8B;
    private static final int SLOT_BG = 0xFF8B8B8B;
    private static final int BAR_BG = 0xFF555555;
    private static final int BAR_FILL = 0xFF4C8F3A;
    private static final int BAR_FILL_FULL = 0xFFB8A02E;
    private static final int TEXT = 0xFF404040;
    private static final int TEXT_DIM = 0xFF808080;
    private static final int TEXT_GOOD = 0xFF2C6E1F;
    private static final int TEXT_WARN = 0xFF9C5B12;
    private static final int TEXT_BAD = 0xFF9C2B2B;

    private Button modeButton;
    private ScrollInput targetInput;
    private Label targetLabel;
    // The capacity the input's range was last built for. The ceiling is not a constant — a
    // Broker filtered to a diamond pickaxe holds 32, one filtered to cobblestone holds 2,048 —
    // and the filter is set on the block face while this screen is open, so the range has to
    // be able to follow it.
    private int targetRangeBuiltFor = -1;

    public BrokerScreen(BrokerMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = BrokerMenu.IMAGE_WIDTH;
        this.imageHeight = BrokerMenu.IMAGE_HEIGHT;
        // Vanilla's default puts the "Inventory" label 94 pixels above the bottom, which is
        // nowhere near where this screen's inventory actually starts.
        this.inventoryLabelY = BrokerMenu.INVENTORY_LABEL_Y;
        this.titleLabelY = BrokerMenu.TITLE_Y;
    }

    @Override
    protected void init() {
        super.init();

        modeButton = addRenderableWidget(Button.builder(modeLabel(), button -> send(BrokerMenu.BUTTON_TOGGLE_MODE))
                .bounds(leftPos + BrokerMenu.MODE_BUTTON_X, topPos + BrokerMenu.CONTROLS_Y,
                        BrokerMenu.MODE_BUTTON_WIDTH, BrokerMenu.CONTROLS_HEIGHT)
                .build());

        // Create's own ScrollInput, which is what every Create block uses to set a number and
        // therefore what a player already knows how to drive: hover and scroll, hold shift to
        // move in stacks. It also renders the "Scroll to modify / Hold Shift to scroll faster"
        // hints itself, so the interaction needs no explaining on the screen.
        targetLabel = new Label(leftPos + BrokerMenu.TARGET_X + 6,
                topPos + BrokerMenu.CONTROLS_Y + 4, Component.empty()).withShadow();
        targetInput = new ScrollInput(leftPos + BrokerMenu.TARGET_X, topPos + BrokerMenu.CONTROLS_Y,
                BrokerMenu.TARGET_WIDTH, BrokerMenu.CONTROLS_HEIGHT)
                .titled(Component.translatable("thee.broker.target"))
                .withShiftStep(64)
                .writingTo(targetLabel)
                .calling(this::sendTarget);
        rebuildTargetRange();
        addRenderableWidget(targetInput);
        addRenderableWidget(targetLabel);
        refreshControls();
    }

    private void send(int buttonId) {
        if (minecraft != null && minecraft.gameMode != null) {
            minecraft.gameMode.handleInventoryButtonClick(menu.containerId, buttonId);
        }
    }

    private void sendTarget(int amount) {
        PacketDistributor.sendToServer(new BrokerNetwork.SetBuyTarget(menu.pos(), amount));
    }

    // Range follows the vault's real ceiling for whatever is filtered right now. Create's
    // withRange is [min, max), hence the +1 — a Broker able to hold exactly 2,048 must be
    // settable to 2,048.
    private void rebuildTargetRange() {
        MechanicalBrokerBlockEntity broker = menu.broker();
        int capacity = broker == null ? 1 : Math.max(1, broker.capacity());
        targetRangeBuiltFor = capacity;
        targetInput.withRange(1, capacity + 1);
        targetInput.setState(broker == null ? 1 : broker.buyTarget());
        targetInput.onChanged();
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        // Create's widgets are TickableGuiEventListeners and expect to be ticked; its own
        // screen base does this for them. ScrollInput uses the tick to drive its hover state
        // and the hint text below, so without it the widget renders but feels dead.
        if (targetInput != null) {
            targetInput.tick();
        }
        refreshControls();
    }

    // The target control exists only in buy mode: a sell-mode Broker has no target, and a live
    // number box that governs nothing would invite the question of what it does.
    private void refreshControls() {
        boolean buying = menu.mode() == BrokerMode.BUY;
        if (modeButton != null) {
            modeButton.setMessage(modeLabel());
        }
        if (targetInput == null) {
            return;
        }
        targetInput.visible = buying;
        targetInput.active = buying;
        targetLabel.visible = buying;

        MechanicalBrokerBlockEntity broker = menu.broker();
        if (broker == null) {
            return;
        }
        if (Math.max(1, broker.capacity()) != targetRangeBuiltFor) {
            rebuildTargetRange();
            return;
        }
        // Follow the SERVER's value when it disagrees, but never while the player is actively
        // scrolling this box - setBuyTarget clamps, so a target the vault cannot hold comes
        // back smaller, and snapping the widget out from under a mid-scroll hand would make it
        // feel broken rather than corrected.
        if (!targetInput.isHoveredOrFocused() && targetInput.getState() != broker.buyTarget()) {
            targetInput.setState(broker.buyTarget());
            targetInput.onChanged();
        }
    }

    private Component modeLabel() {
        return Component.translatable("thee.broker.mode." + menu.mode().getSerializedName());
    }

    // ------------------------------------------------------------------------------------
    // Drawing.

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        graphics.fill(leftPos - 1, topPos - 1, leftPos + imageWidth + 1, topPos + imageHeight + 1, PANEL_EDGE);
        graphics.fill(leftPos, topPos, leftPos + imageWidth, topPos + imageHeight, PANEL);

        // Slot backings, drawn from the menu's own slot positions so they cannot drift from
        // where the slots actually are.
        for (Slot slot : menu.slots) {
            graphics.fill(leftPos + slot.x - 1, topPos + slot.y - 1,
                    leftPos + slot.x + 17, topPos + slot.y + 17, SLOT_BG);
        }

        drawCapacityBar(graphics);
    }

    private void drawCapacityBar(GuiGraphics graphics) {
        MechanicalBrokerBlockEntity broker = menu.broker();
        int x = leftPos + BrokerMenu.BAR_X;
        int y = topPos + BrokerMenu.BAR_Y;
        graphics.fill(x, y, x + BrokerMenu.BAR_WIDTH, y + BrokerMenu.BAR_HEIGHT, BAR_BG);
        if (broker == null) {
            return;
        }
        int capacity = Math.max(1, broker.capacity());
        int stored = Math.min(broker.storedCount(), capacity);
        int filled = (int) ((long) BrokerMenu.BAR_WIDTH * stored / capacity);
        if (filled > 0) {
            graphics.fill(x, y, x + filled, y + BrokerMenu.BAR_HEIGHT,
                    stored >= capacity ? BAR_FILL_FULL : BAR_FILL);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, title, 8, titleLabelY, TEXT, false);
        graphics.drawString(font, playerInventoryTitle, BrokerMenu.INVENTORY_X, inventoryLabelY, TEXT, false);

        MechanicalBrokerBlockEntity broker = menu.broker();
        if (broker == null) {
            return;
        }

        drawServing(graphics, broker);
        drawStored(graphics, broker);
        drawStatus(graphics, broker);
        drawFunds(graphics, broker);
    }

    private void drawServing(GuiGraphics graphics, MechanicalBrokerBlockEntity broker) {
        boolean known = !broker.servingName().isEmpty();
        Component line = known
                ? Component.translatable("thee.broker.serving", broker.servingName())
                : Component.translatable("thee.broker.serving_none");
        graphics.drawString(font, clip(line), 8, BrokerMenu.SERVING_Y, known ? TEXT : TEXT_BAD, false);
    }

    private void drawStored(GuiGraphics graphics, MechanicalBrokerBlockEntity broker) {
        Item good = menu.displayedGood();
        Component name = good == Items.AIR
                ? Component.translatable("thee.broker.no_filter")
                : new ItemStack(good).getHoverName();
        Component line = Component.translatable("thee.broker.stored",
                format(broker.storedCount()), format(broker.capacity()), name);
        graphics.drawString(font, clip(line), 8, BrokerMenu.STORED_Y,
                good == Items.AIR ? TEXT_DIM : TEXT, false);
    }

    private void drawStatus(GuiGraphics graphics, MechanicalBrokerBlockEntity broker) {
        BrokerStatus status = broker.status();
        Component line = broker.statusDetail().isEmpty()
                ? Component.translatable(status.translationKey())
                : Component.literal(broker.statusDetail());
        int colour = status.healthy() ? TEXT_GOOD
                : (status == BrokerStatus.ARRESTED || status == BrokerStatus.STOPPED ? TEXT_WARN : TEXT_BAD);
        graphics.drawString(font, clip(line), 8, BrokerMenu.STATUS_Y, colour, false);
    }

    // Till on the left over the coin slots, card on the right over the card slot. The card
    // side says "no card" rather than a balance of zero, because a Broker with no card and a
    // Broker on an empty account fail in completely different ways.
    private void drawFunds(GuiGraphics graphics, MechanicalBrokerBlockEntity broker) {
        Component till = Component.translatable("thee.broker.till", format(broker.coins()));

        // Three states, not two. cardFunds() answers -1 both for "no card at all" and for
        // "a card that names no usable account", and those need different words in front of a
        // player holding a freshly crafted, never-bound card.
        long card = broker.cardFunds();
        Component label = card >= 0
                ? Component.translatable("thee.broker.card", format(card))
                : Component.translatable(broker.hasCardItem()
                        ? "thee.broker.card_unbound" : "thee.broker.card_none");
        int width = font.width(label);
        int cardX = BrokerMenu.IMAGE_WIDTH - 8 - width;
        graphics.drawString(font, label, cardX, BrokerMenu.TILL_LABEL_Y, card < 0 ? TEXT_DIM : TEXT, false);
        // Clipped short of the card: a big till and a big balance used to print over each other.
        graphics.drawString(font, font.plainSubstrByWidth(till.getString(), cardX - 6 - BrokerMenu.TILL_X),
                BrokerMenu.TILL_X, BrokerMenu.TILL_LABEL_Y, TEXT, false);
    }

    // Every line on this screen is server-authored and at least one of them (a settlement name
    // is up to 32 characters, and a status detail is a whole sentence) will run off the panel
    // if allowed to. Clipped rather than wrapped: there is exactly one line of room.
    private Component clip(Component line) {
        String text = line.getString();
        int limit = BrokerMenu.IMAGE_WIDTH - 16;
        if (font.width(text) <= limit) {
            return line;
        }
        return Component.literal(font.plainSubstrByWidth(text, limit - font.width("...")) + "...");
    }

    private static String format(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    // Exposed so the tooltip on a coin slot can say what the till is worth in Numismatics'
    // own words rather than a bare number, matching /coins and the market screen.
    @Override
    protected void renderTooltip(GuiGraphics graphics, int mouseX, int mouseY) {
        super.renderTooltip(graphics, mouseX, mouseY);

        // Create's widgets hold their tooltip in getToolTip() and rely on the screen to draw
        // it; AbstractSimiContainerScreen does that for Create's own screens and this vanilla
        // one does not. Without these three lines the ScrollInput works perfectly and never
        // tells anyone that it can be scrolled, which is the entire reason for using it.
        if (targetInput != null && targetInput.visible && targetInput.isHovered()
                && !targetInput.getToolTip().isEmpty()) {
            graphics.renderComponentTooltip(font, targetInput.getToolTip(), mouseX, mouseY);
            return;
        }

        MechanicalBrokerBlockEntity broker = menu.broker();
        if (broker == null || hoveredSlot == null || broker.coins() <= 0L) {
            return;
        }
        int index = menu.slots.indexOf(hoveredSlot);
        if (index < 0 || index >= BrokerVault.COIN_SLOTS || hoveredSlot.hasItem()) {
            return;
        }
        graphics.renderTooltip(font, Component.translatable("thee.broker.till_tooltip",
                CoinPurse.describe(broker.coins())), mouseX, mouseY);
    }
}
