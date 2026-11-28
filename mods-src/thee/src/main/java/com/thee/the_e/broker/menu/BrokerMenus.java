package com.thee.the_e.broker.menu;

import com.thee.the_e.theE;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.inventory.MenuType;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

// Menu type registration for the Mechanical Broker's configuration dialogue. Same shape as
// MarketMenus, including the extended constructor — the client needs the block's position in
// the open packet so the menu can find the block entity that carries everything else it
// shows.
public final class BrokerMenus {
    public static final DeferredRegister<MenuType<?>> MENUS =
            DeferredRegister.create(Registries.MENU, theE.MODID);

    public static final DeferredHolder<MenuType<?>, MenuType<BrokerMenu>> MECHANICAL_BROKER =
            MENUS.register("mechanical_broker", () -> IMenuTypeExtension.create(BrokerMenu::new));

    private BrokerMenus() {
    }

    // Forces class initialization so the DeferredRegister entry exists before the registry
    // events fire. Called from the mod constructor.
    public static void init() {
    }
}
