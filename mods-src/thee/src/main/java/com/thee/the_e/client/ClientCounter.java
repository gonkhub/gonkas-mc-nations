package com.thee.the_e.client;

import com.thee.the_e.caravan.CounterNetwork;

// What the server last said about the counter of the colony this player is standing in
// (thee 1.65.0, #113). Data only, no client classes, for the reason ClientTradeMap gives: the
// handlers that fill it are registered on both sides. The drawing is client/XaeroTradePanel.
public final class ClientCounter {

    private static volatile CounterNetwork.Offers offers = CounterNetwork.Offers.NONE;
    private static volatile CounterNetwork.Priced priced;
    private static volatile CounterNetwork.Sold sold;
    private static volatile long soldAt;
    // The owner's settings as the server last sent them, for the station's Trade Stats tab.
    private static volatile CounterNetwork.Settings settings;
    // Every colony's wanted board (#114). Which of them this player may read is the panel's call.
    private static volatile java.util.List<CounterNetwork.Board> boards = java.util.List.of();

    private ClientCounter() {
    }

    public static void acceptOffers(CounterNetwork.Offers next) {
        offers = next;
    }

    public static void acceptPriced(CounterNetwork.Priced next) {
        priced = next;
    }

    public static void acceptSold(CounterNetwork.Sold next) {
        sold = next;
        soldAt = System.currentTimeMillis();
    }

    public static void acceptBoards(java.util.List<CounterNetwork.Board> next) {
        boards = java.util.List.copyOf(next);
    }

    public static java.util.List<CounterNetwork.Board> boards() {
        return boards;
    }

    public static void acceptSettings(CounterNetwork.Settings next) {
        settings = next;
    }

    public static void clearSettings() {
        settings = null;
    }

    public static CounterNetwork.Settings settings() {
        return settings;
    }

    public static CounterNetwork.Offers offers() {
        return offers;
    }

    public static CounterNetwork.Priced priced() {
        return priced;
    }

    // The last sale's outcome while it is under `forMillis` old, else null.
    public static CounterNetwork.Sold sold(long forMillis) {
        return sold != null && System.currentTimeMillis() - soldAt < forMillis ? sold : null;
    }
}
