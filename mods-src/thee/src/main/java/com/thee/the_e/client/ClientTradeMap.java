package com.thee.the_e.client;

import java.util.List;

import com.thee.the_e.caravan.TradeMapNetwork;

// The trade routes and shipments the server last sent for the world map (thee 1.51.0, #33).
//
// Data only, no client classes: the payload handler that fills it is registered on both sides, so
// nothing client-only may be dragged onto a dedicated server by a stray load of this class. The
// drawing is client/XaeroRouteLayer.
public final class ClientTradeMap {

    private static volatile List<TradeMapNetwork.Line> lines = List.of();
    private static volatile List<TradeMapNetwork.Sea> seas = List.of();
    private static volatile List<TradeMapNetwork.Node> nodes = List.of();
    private static volatile List<TradeMapNetwork.Marker> markers = List.of();
    // The colony this player may order to from where they stand, and the last quote asked for.
    private static volatile TradeMapNetwork.Home home = TradeMapNetwork.Home.NONE;
    private static volatile TradeMapNetwork.Quoted quote;

    private ClientTradeMap() {
    }

    public static void acceptHome(TradeMapNetwork.Home next) {
        home = next;
    }

    public static void acceptQuote(TradeMapNetwork.Quoted next) {
        quote = next;
    }

    public static TradeMapNetwork.Home home() {
        return home;
    }

    public static TradeMapNetwork.Quoted quote() {
        return quote;
    }

    public static void accept(List<TradeMapNetwork.Line> nextLines, List<TradeMapNetwork.Sea> nextSeas,
            List<TradeMapNetwork.Node> nextNodes, List<TradeMapNetwork.Marker> nextMarkers) {
        lines = List.copyOf(nextLines);
        seas = List.copyOf(nextSeas);
        nodes = List.copyOf(nextNodes);
        markers = List.copyOf(nextMarkers);
    }

    public static List<TradeMapNetwork.Line> lines() {
        return lines;
    }

    public static List<TradeMapNetwork.Sea> seas() {
        return seas;
    }

    public static List<TradeMapNetwork.Node> nodes() {
        return nodes;
    }

    public static List<TradeMapNetwork.Marker> markers() {
        return markers;
    }
}
