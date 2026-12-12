package com.thee.the_e.client;

import java.util.List;

import com.thee.the_e.sculk.SculkMapNetwork;

// The ways the Sculk has cut, as the server last sent them (thee 1.70.0, #118). Data only, no
// client classes, for the reason ClientTradeMap gives. The drawing is client/XaeroRouteLayer.
public final class ClientSculkMap {

    private static volatile List<SculkMapNetwork.CutLine> cuts = List.of();

    private ClientSculkMap() {
    }

    public static void accept(List<SculkMapNetwork.CutLine> next) {
        cuts = List.copyOf(next);
    }

    public static List<SculkMapNetwork.CutLine> cuts() {
        return cuts;
    }
}
