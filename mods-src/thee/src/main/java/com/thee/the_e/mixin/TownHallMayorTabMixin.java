package com.thee.the_e.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.ldtteam.blockui.controls.ButtonImage;
import com.ldtteam.blockui.controls.Image;
import com.ldtteam.blockui.views.View;
import com.minecolonies.core.client.gui.AbstractWindowSkeleton;
import com.minecolonies.core.client.gui.townhall.AbstractWindowTownHall;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingTownHall;
import com.thee.the_e.colony.MayorWindow;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

// THE MAYOR BOOKMARK (#121, ruled Q9). Minecolonies' Town Hall window is a book with seven
// bookmarks down its left edge, each a wax seal that opens one page, every page an
// AbstractWindowTownHall. This adds an eighth under them, opening thee's Mayor page
// (colony/MayorWindow), on every page that does not already have it (the Mayor page carries its
// own, in its layout). Same textures and sizes as Minecolonies' own bookmarks
// (assets/minecolonies/gui/townhall/windowtownhall.xml, minecolonies 1.1.1420), in the free slot
// ABOVE the first: up to 1.72.0 it went one step below the last, at y 239 in a 243-tall window,
// and on a 240-high GUI only two pixels of it were on screen.
//
// CLIENT ONLY (thee.colony.mixins.json "client"). Optional like the rest of that config: should
// a Minecolonies update move the constructor, the bookmark is simply missing, and /mayor puppet
// still switches the mayor.
@Mixin(value = AbstractWindowTownHall.class, remap = false)
public abstract class TownHallMayorTabMixin {

    @Inject(method = "<init>", at = @At("TAIL"), require = 0)
    private void thee$addMayorTab(BuildingTownHall.View hall, String layout, CallbackInfo info) {
        final View window = (View) (Object) this;
        if (window.findPaneByID(MayorWindow.ID) != null) {
            return;
        }
        final Image ribbon = new Image();
        ribbon.setID(MayorWindow.ID + "0");
        ribbon.setPosition(56, 25);
        ribbon.setSize(31, 14);
        ribbon.setImage(ResourceLocation.fromNamespaceAndPath("minecolonies", "textures/gui/bookmark_short_ribbon_01.png"), false);
        window.addChild(ribbon);

        final ButtonImage label = new ButtonImage();
        label.setID(MayorWindow.ID + "Ext");
        label.setPosition(-17, 25);
        label.setSize(104, 14);
        label.setImage(ResourceLocation.fromNamespaceAndPath("minecolonies", "textures/gui/bookmark_medium_ribbon_01.png"));
        label.setText(Component.literal("Mayor"));
        label.setTextAlignment(com.ldtteam.blockui.Alignment.MIDDLE_LEFT);
        label.setTextColor(0xFFFFFF);
        label.setTextOffset(8, 1);
        label.setVisible(false);
        window.addChild(label);

        final ButtonImage seal = new ButtonImage();
        seal.setID(MayorWindow.ID);
        seal.setPosition(62, 23);
        seal.setSize(17, 17);
        seal.setImage(ResourceLocation.fromNamespaceAndPath("minecolonies", "textures/gui/red_wax_home.png"));
        seal.setHoverPane(label);
        window.addChild(seal);

        ((AbstractWindowSkeleton) (Object) this).registerButton(MayorWindow.ID, () -> new MayorWindow(hall).open());
    }
}
