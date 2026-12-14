package com.thee.the_e.client;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.mayor.MayorNetwork;

// What the server last said about the mayor of the Town Hall whose Mayor page is open (#121).
// Data and a listener only: the handler that fills it is registered on both sides, and the page
// itself (colony/MayorWindow) is a Minecolonies window that only the client loads.
public final class ClientMayor {

    @Nullable
    private static volatile java.util.function.Consumer<MayorNetwork.Status> listener;

    private ClientMayor() {
    }

    public static void listen(@Nullable java.util.function.Consumer<MayorNetwork.Status> next) {
        listener = next;
    }

    public static void accept(MayorNetwork.Status status) {
        final java.util.function.Consumer<MayorNetwork.Status> current = listener;
        if (current != null) {
            current.accept(status);
        }
    }
}
