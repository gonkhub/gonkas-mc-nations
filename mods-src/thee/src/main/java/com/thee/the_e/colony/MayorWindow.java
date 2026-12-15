package com.thee.the_e.colony;

import com.ldtteam.blockui.controls.Button;
import com.ldtteam.blockui.controls.Text;
import com.minecolonies.core.client.gui.townhall.AbstractWindowTownHall;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingTownHall;
import com.thee.the_e.client.ClientMayor;
import com.thee.the_e.mayor.MayorNetwork;

import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

// THE MAYOR PAGE of Minecolonies' Town Hall window (#121, ruled Q9: "within the Town Hall Blocks
// UI somewhere, but like having a new page or something to tab over to is totally fine"). Built on
// Minecolonies' own AbstractWindowTownHall, so it is a page of the same book with the same
// bookmarks down the side; mixin/TownHallMayorTabMixin puts its bookmark on the other pages.
//
// Its layout is assets/minecolonies/gui/townhall/layouttheemayor.xml: AbstractWindowTownHall
// reads every page from Minecolonies' own folder. It shows whether the colony runs itself, the
// daily budget and what is spent of it today, and what the mayor means to do next. The owner
// switches it on and off and moves the budget in steps; the server checks they are the owner.
//
// CLIENT ONLY. Opened from the bookmark, never loaded on a server.
public class MayorWindow extends AbstractWindowTownHall {

    public static final String ID = "theemayor";
    private static final long STEP = 500L;

    private final BuildingTownHall.View hall;
    private MayorNetwork.Status last;

    public MayorWindow(BuildingTownHall.View hall) {
        super(hall, "layouttheemayor.xml");
        this.hall = hall;
        registerButton("puppettoggle", this::toggle);
        registerButton("budgetup", () -> budget(STEP));
        registerButton("budgetdown", () -> budget(-STEP));
        registerButton("temperbutton", this::temper);
    }

    @Override
    protected String getWindowId() {
        return ID;
    }

    @Override
    public void onOpened() {
        super.onOpened();
        ClientMayor.listen(this::accept);
        ClientMayor.listenMood(this::mood);
        text("next", "Asking the town hall...");
        PacketDistributor.sendToServer(new MayorNetwork.Ask(hall.getPosition()));
    }

    @Override
    public void onClosed() {
        ClientMayor.listen(null);
        ClientMayor.listenMood(null);
        super.onClosed();
    }

    private void toggle() {
        if (last != null && last.mine()) {
            PacketDistributor.sendToServer(new MayorNetwork.Set(hall.getPosition(), last.on() ? 0 : 1, -1L));
        }
    }

    // The owner moves the colony on to its next temperament (#134); the server checks they own it.
    private void temper() {
        if (last != null && last.mine() && canTemper()) {
            PacketDistributor.sendToServer(new MayorNetwork.Temper(hall.getPosition()));
        }
    }

    // A server without the channel would drop the message: the row is not shown there.
    private static boolean canTemper() {
        final net.minecraft.client.multiplayer.ClientPacketListener connection =
                net.minecraft.client.Minecraft.getInstance().getConnection();
        return connection != null && connection.hasChannel(MayorNetwork.Temper.TYPE);
    }

    private void budget(long by) {
        if (last != null && last.mine()) {
            PacketDistributor.sendToServer(new MayorNetwork.Set(hall.getPosition(), -1, Math.max(0L, last.budget() + by)));
        }
    }

    private void accept(MayorNetwork.Status status) {
        if (!status.hall().equals(hall.getPosition())) {
            return;
        }
        last = status;
        text("state", status.unowned() ? "This colony has no mayor: it runs itself."
                : status.on() ? "The colony runs itself, one project at a time." : "You run the colony yourself.");
        final Button toggle = findPaneOfTypeByID("puppettoggle", Button.class);
        toggle.setText(Component.literal(status.on() ? "On" : "Off"));
        toggle.setEnabled(status.mine());
        // Only the owner chooses; anyone else reads the line above it.
        findPaneByID("temper").setVisible(status.mine() && canTemper());
        findPaneOfTypeByID("budgetup", Button.class).setEnabled(status.mine());
        findPaneOfTypeByID("budgetdown", Button.class).setEnabled(status.mine() && status.budget() > 0L);
        text("budgetvalue", status.budget() + " spurs a day");
        text("spent", status.spent() + " spent today");
        text("next", status.on() ? "Next: " + status.next() : "");
        text("note", !status.note().isEmpty() ? status.note()
                : status.mine() || status.unowned() ? "" : "Only the colony's owner can change this.");
    }

    // The colony's temperament (#134). A server without it sends none and the line stays empty.
    private void mood(MayorNetwork.Mood mood) {
        if (mood.hall().equals(hall.getPosition())) {
            text("temperament", mood.line());
        }
    }

    private void text(String id, String line) {
        findPaneOfTypeByID(id, Text.class).setText(Component.literal(line));
    }
}
