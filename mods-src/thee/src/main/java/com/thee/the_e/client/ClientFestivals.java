package com.thee.the_e.client;

import java.util.List;

import com.thee.the_e.festival.FestivalNetwork;

// Fairs, as the server last sent them (thee 1.73.0, #133). Data only, no client classes, for the
// reason ClientTradeMap gives. The drawing is client/XaeroRouteLayer.
public final class ClientFestivals {

    private static volatile List<FestivalNetwork.Fair> fairs = List.of();

    private ClientFestivals() {
    }

    public static void accept(List<FestivalNetwork.Fair> next) {
        fairs = List.copyOf(next);
    }

    public static List<FestivalNetwork.Fair> fairs() {
        return fairs;
    }

    // The fair at this trade-map node, or null.
    public static FestivalNetwork.Fair at(String dimension, int x, int z) {
        for (FestivalNetwork.Fair fair : fairs) {
            if (fair.x() == x && fair.z() == z && fair.dimension().equals(dimension)) {
                return fair;
            }
        }
        return null;
    }
}
