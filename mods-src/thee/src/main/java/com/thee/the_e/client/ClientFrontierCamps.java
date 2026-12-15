package com.thee.the_e.client;

import java.util.List;

import com.thee.the_e.outpost.FrontierCampNetwork;

// Frontier camps, as the server last sent them (thee 1.73.0, #130). Data only, no client
// classes, for the reason ClientTradeMap gives. The drawing is client/XaeroRouteLayer.
public final class ClientFrontierCamps {

    private static volatile List<FrontierCampNetwork.Camp> camps = List.of();

    private ClientFrontierCamps() {
    }

    public static void accept(List<FrontierCampNetwork.Camp> next) {
        camps = List.copyOf(next);
    }

    public static List<FrontierCampNetwork.Camp> camps() {
        return camps;
    }

    // The camp standing at this trade-map node, or null.
    public static FrontierCampNetwork.Camp at(String dimension, int x, int z) {
        for (FrontierCampNetwork.Camp camp : camps) {
            if (camp.x() == x && camp.z() == z && camp.dimension().equals(dimension)) {
                return camp;
            }
        }
        return null;
    }
}
