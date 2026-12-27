package com.gonk.atlas.net;

import java.util.ArrayList;
import java.util.List;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.ClientAtlas;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.server.ContinentStats;
import com.gonk.atlas.server.RegionInfoService;
import com.gonk.atlas.server.Renames;
import com.gonk.atlas.world.AtlasNames;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

// The packets.
//   Params        server -> client at login: the atlas seed and layout, so the client's map can
//                 work out continents and regions itself (AtlasGeometry is the same code on both
//                 sides).
//   Request       client -> server: "tell me about these regions" (the ones on screen).
//   Infos         server -> client: the answers - and, unasked, the new infos after a rename or a
//                 discovery.
//   StatsRequest  client -> server: the continent card opened on plate i,j (#18).
//   Stats         server -> client: that continent's numbers.
//   Rename        client -> server: the discoverer typed a new name on a card (#18). Checked on
//                 the server: only the finder may, and the name goes through Renames.problem.
//   Notice        server -> client: how a rename went, shown on the card.
// The client never learns the world seed, only the atlas seed derived from it.
public final class AtlasNetwork {
    private static final int MAX_REQUEST = 48;

    private AtlasNetwork() {
    }

    public record Params(long seed, int spacing, double landChance, int seaLayout) implements CustomPacketPayload {
        public static final Type<Params> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "params"));
        public static final StreamCodec<FriendlyByteBuf, Params> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeLong(p.seed);
                    buf.writeVarInt(p.spacing);
                    buf.writeDouble(p.landChance);
                    buf.writeVarInt(p.seaLayout);
                },
                buf -> new Params(buf.readLong(), buf.readVarInt(), buf.readDouble(), buf.readVarInt()));

        @Override
        public Type<Params> type() {
            return TYPE;
        }
    }

    public record Request(int[] triples) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "request"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeVarIntArray(p.triples),
                buf -> new Request(buf.readVarIntArray(MAX_REQUEST * 3)));

        @Override
        public Type<Request> type() {
            return TYPE;
        }
    }

    public record Infos(List<RegionInfo> infos) implements CustomPacketPayload {
        public static final Type<Infos> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "infos"));
        public static final StreamCodec<FriendlyByteBuf, Infos> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeVarInt(p.infos.size());
                    p.infos.forEach(i -> i.write(buf));
                },
                buf -> {
                    final int n = Math.min(buf.readVarInt(), MAX_REQUEST);
                    final List<RegionInfo> list = new ArrayList<>(n);
                    for (int k = 0; k < n; k++) {
                        list.add(RegionInfo.read(buf));
                    }
                    return new Infos(List.copyOf(list));
                });

        @Override
        public Type<Infos> type() {
            return TYPE;
        }
    }

    // River names for the map (#100). `known` is false while the continent's rivers have not been
    // worked out yet (nobody has been near): the client asks again later. kind: 0 river, 1 tributary,
    // 2 inland sea.
    public record RiversRequest(int i, int j) implements CustomPacketPayload {
        public static final Type<RiversRequest> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "rivers_request"));
        public static final StreamCodec<FriendlyByteBuf, RiversRequest> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeVarInt(p.i);
                    buf.writeVarInt(p.j);
                },
                buf -> new RiversRequest(buf.readVarInt(), buf.readVarInt()));

        @Override
        public Type<RiversRequest> type() {
            return TYPE;
        }
    }

    public record RiverName(String name, int kind, int x, int z) {
    }

    public record RiverNames(int i, int j, boolean known, List<RiverName> names) implements CustomPacketPayload {
        public static final Type<RiverNames> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "river_names"));
        public static final StreamCodec<FriendlyByteBuf, RiverNames> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeVarInt(p.i);
                    buf.writeVarInt(p.j);
                    buf.writeBoolean(p.known);
                    buf.writeVarInt(p.names.size());
                    for (RiverName n : p.names) {
                        buf.writeUtf(n.name);
                        buf.writeVarInt(n.kind);
                        buf.writeVarInt(n.x);
                        buf.writeVarInt(n.z);
                    }
                },
                buf -> {
                    final int i = buf.readVarInt();
                    final int j = buf.readVarInt();
                    final boolean known = buf.readBoolean();
                    final int n = Math.min(64, buf.readVarInt());
                    final List<RiverName> names = new ArrayList<>(n);
                    for (int k = 0; k < n; k++) {
                        names.add(new RiverName(buf.readUtf(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt()));
                    }
                    return new RiverNames(i, j, known, names);
                });

        @Override
        public Type<RiverNames> type() {
            return TYPE;
        }
    }

    // Ocean currents (#101): the client asks for a tile of the stream (see geo/Currents) and gets
    // it once the server has worked it out; `known` false means ask again shortly. The values are
    // sent as shorts, 1/16000 of the stream each. `speed` is blocks a second mid-current; 0 when
    // currents are off.
    public record FlowRequest(int tx, int tz) implements CustomPacketPayload {
        public static final Type<FlowRequest> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "flow_request"));
        public static final StreamCodec<FriendlyByteBuf, FlowRequest> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeVarInt(p.tx);
                    buf.writeVarInt(p.tz);
                },
                buf -> new FlowRequest(buf.readVarInt(), buf.readVarInt()));

        @Override
        public Type<FlowRequest> type() {
            return TYPE;
        }
    }

    public record FlowTile(int tx, int tz, boolean known, float speed, float[] values) implements CustomPacketPayload {
        public static final Type<FlowTile> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "flow_tile"));
        public static final StreamCodec<FriendlyByteBuf, FlowTile> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeVarInt(p.tx);
                    buf.writeVarInt(p.tz);
                    buf.writeBoolean(p.known);
                    buf.writeFloat(p.speed);
                    buf.writeVarInt(p.values.length);
                    for (float v : p.values) {
                        buf.writeShort(Math.round(Math.max(-2f, Math.min(2f, v)) * 16000f));
                    }
                },
                buf -> {
                    final int tx = buf.readVarInt();
                    final int tz = buf.readVarInt();
                    final boolean known = buf.readBoolean();
                    final float speed = buf.readFloat();
                    final int n = buf.readVarInt();
                    if (n < 0 || n > com.gonk.atlas.geo.Currents.SIDE * com.gonk.atlas.geo.Currents.SIDE) {
                        throw new IllegalArgumentException("flow tile of " + n + " values");
                    }
                    final float[] values = new float[n];
                    for (int k = 0; k < n; k++) {
                        values[k] = buf.readShort() / 16000f;
                    }
                    return new FlowTile(tx, tz, known, speed, values);
                });

        @Override
        public Type<FlowTile> type() {
            return TYPE;
        }
    }

    private static void flow(ServerPlayer player, FlowRequest p) {
        if (!com.gonk.atlas.server.CurrentField.enabled()) {
            PacketDistributor.sendToPlayer(player, new FlowTile(p.tx, p.tz, true, 0f, new float[0]));
            return;
        }
        final com.gonk.atlas.geo.Currents.Tile t = com.gonk.atlas.server.CurrentField.tile(p.tx, p.tz);
        PacketDistributor.sendToPlayer(player, new FlowTile(p.tx, p.tz, t != null,
                (float) com.gonk.atlas.server.CurrentField.speed(), t == null ? new float[0] : t.values()));
    }

    private static void rivers(ServerPlayer player, RiversRequest p) {
        final AtlasGeometry g = WorldgenState.geometry();
        final com.gonk.atlas.roll.RegionRolls rolls = WorldgenState.rolls();
        if (g == null || rolls == null) {
            return;
        }
        final AtlasGeometry.Plate plate = g.plate(p.i, p.j);
        if (!plate.exists()) {
            return;
        }
        PacketDistributor.sendToPlayer(player, riverNames(player.server, g, rolls, plate));
    }

    // A continent's rivers by name, in the order everything else numbers them: the name a player
    // gave (1.38.0, #100) where there is one, the generated name otherwise.
    private static RiverNames riverNames(net.minecraft.server.MinecraftServer server, AtlasGeometry g,
            com.gonk.atlas.roll.RegionRolls rolls, AtlasGeometry.Plate plate) {
        final List<RiverName> names = new ArrayList<>();
        // A continent frozen before great rivers has none, whatever a command may have worked out.
        if (rolls.features(plate) < com.gonk.atlas.roll.RuleSet.RIVERS) {
            return new RiverNames(plate.i(), plate.j(), true, names);
        }
        final com.gonk.atlas.geo.Rivers.Network network = g.rivers().ready(plate);
        if (network != null) {
            final AtlasNames given = AtlasNames.get(server);
            for (int k = 0; k < network.rivers().size() && names.size() < RegionInfo.MAX_RIVERS; k++) {
                final com.gonk.atlas.geo.Rivers.River r = network.rivers().get(k);
                final String name = given.river(plate.i(), plate.j(), k);
                names.add(new RiverName(name != null ? name
                        : com.gonk.atlas.roll.Names.river(g.seed, plate.i(), plate.j(), k, r.kind()),
                        r.kind().equals("river") ? 0 : r.kind().equals("tributary") ? 1 : 2, (int) r.mx(), (int) r.mz()));
            }
        }
        return new RiverNames(plate.i(), plate.j(), network != null, names);
    }

    // A river's name changed: everyone gets the continent's rivers again.
    public static void pushRivers(net.minecraft.server.MinecraftServer server, AtlasGeometry g,
            AtlasGeometry.Plate plate) {
        final com.gonk.atlas.roll.RegionRolls rolls = WorldgenState.rolls();
        if (rolls != null) {
            PacketDistributor.sendToAllPlayers(riverNames(server, g, rolls, plate));
        }
    }

    // A river renamed from its card on the map (1.38.0, #100) by the player who discovered its
    // continent. Rivers are not discovered one by one, so the continent's discoverer holds them.
    private static void renameRiver(ServerPlayer player, AtlasGeometry g, int i, int j, int index, String name) {
        final com.gonk.atlas.roll.RegionRolls rolls = WorldgenState.rolls();
        final AtlasGeometry.Plate plate = g.plate(i, j);
        if (rolls == null || !plate.exists()) {
            return;
        }
        final RiverNames now = riverNames(player.server, g, rolls, plate);
        if (!now.known() || index < 0 || index >= now.names().size()) {
            return;
        }
        final AtlasNames.Finder finder = AtlasNames.get(player.server).continentFinder(i, j);
        if (finder == null || !finder.id().equals(player.getUUID())) {
            PacketDistributor.sendToPlayer(player, new Notice(false,
                    "Only the player who discovered this continent can rename its rivers"));
            return;
        }
        final List<String> current = new ArrayList<>();
        for (RiverName n : now.names()) {
            current.add(n.name());
        }
        final Renames.Result r = Renames.applyRiver(player.server, plate, index, current, name,
                Renames.By.player(player));
        if (r.ok()) {
            pushRivers(player.server, g, plate);
        }
        PacketDistributor.sendToPlayer(player, new Notice(r.ok(), r.message()));
    }

    public record StatsRequest(int i, int j) implements CustomPacketPayload {
        public static final Type<StatsRequest> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "stats_request"));
        public static final StreamCodec<FriendlyByteBuf, StatsRequest> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeVarInt(p.i);
                    buf.writeVarInt(p.j);
                },
                buf -> new StatsRequest(buf.readVarInt(), buf.readVarInt()));

        @Override
        public Type<StatsRequest> type() {
            return TYPE;
        }
    }

    // -1 for a count whose mod is not installed. width/depth are the continent's extent in blocks.
    // 1.6.0 (#42): the enemy level range (-1 when there is none), deaths, Mob Champions slain, the
    // deadliest foe (an entity id, empty when no mob has killed anyone) and the top deaths by player.
    // The train station and Nether portal counts are gone.
    public record Stats(int i, int j, int colonies, int citizens, int regionsFound, int regionCount, int players,
            int width, int depth, int levelMin, int levelMax, int deaths, int champions, String foe, int foeKills,
            List<String> topDeaths) implements CustomPacketPayload {
        public static final Type<Stats> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "stats"));
        public static final StreamCodec<FriendlyByteBuf, Stats> CODEC = StreamCodec.of(
                (buf, p) -> {
                    for (int v : new int[] {p.i, p.j, p.colonies + 1, p.citizens + 1, p.regionsFound, p.regionCount,
                            p.players, p.width, p.depth, p.levelMin + 1, p.levelMax + 1, p.deaths, p.champions,
                            p.foeKills}) {
                        buf.writeVarInt(v);
                    }
                    buf.writeUtf(p.foe);
                    buf.writeCollection(p.topDeaths, FriendlyByteBuf::writeUtf);
                },
                buf -> {
                    final int[] v = new int[14];
                    for (int k = 0; k < v.length; k++) {
                        v[k] = buf.readVarInt();
                    }
                    final String foe = buf.readUtf();
                    final List<String> top = buf.readList(FriendlyByteBuf::readUtf);
                    return new Stats(v[0], v[1], v[2] - 1, v[3] - 1, v[4], v[5], v[6], v[7], v[8], v[9] - 1,
                            v[10] - 1, v[11], v[12], foe, v[13], List.copyOf(top.subList(0, Math.min(5, top.size()))));
                });

        @Override
        public Type<Stats> type() {
            return TYPE;
        }
    }

    // region is ignored when continent is true.
    public record Rename(int i, int j, int region, boolean continent, String name) implements CustomPacketPayload {
        public static final Type<Rename> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "rename"));
        public static final StreamCodec<FriendlyByteBuf, Rename> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeVarInt(p.i);
                    buf.writeVarInt(p.j);
                    buf.writeVarInt(p.region);
                    buf.writeBoolean(p.continent);
                    buf.writeUtf(p.name, 64);
                },
                buf -> new Rename(buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readBoolean(),
                        buf.readUtf(64)));

        @Override
        public Type<Rename> type() {
            return TYPE;
        }
    }

    public record Notice(boolean ok, String message) implements CustomPacketPayload {
        public static final Type<Notice> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "notice"));
        public static final StreamCodec<FriendlyByteBuf, Notice> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeBoolean(p.ok);
                    buf.writeUtf(p.message, 256);
                },
                buf -> new Notice(buf.readBoolean(), buf.readUtf(256)));

        @Override
        public Type<Notice> type() {
            return TYPE;
        }
    }

    // server -> client whenever the player walks into a different region (#40): what that region
    // does, for the client-side parts (hazard fog, boat speed).
    public record Here(List<String> hazards, List<String> boons) implements CustomPacketPayload {
        public static final Type<Here> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "here"));
        public static final StreamCodec<FriendlyByteBuf, Here> CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeCollection(p.hazards, FriendlyByteBuf::writeUtf);
                    buf.writeCollection(p.boons, FriendlyByteBuf::writeUtf);
                },
                buf -> new Here(buf.readList(FriendlyByteBuf::readUtf), buf.readList(FriendlyByteBuf::readUtf)));

        @Override
        public Type<Here> type() {
            return TYPE;
        }
    }

    // server -> client whenever the local weather over the player changes (#61): LocalWeather's
    // NONE, FAIR, RAIN or THUNDER.
    public record Sky(int sky) implements CustomPacketPayload {
        public static final Type<Sky> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "sky"));
        public static final StreamCodec<FriendlyByteBuf, Sky> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeByte(p.sky), buf -> new Sky(buf.readByte()));

        @Override
        public Type<Sky> type() {
            return TYPE;
        }
    }

    // server -> client (#71): the air left in the player's backpack air tank, in ticks, or -1 when
    // they wear none.
    public record Air(int ticks) implements CustomPacketPayload {
        public static final Type<Air> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "air"));
        public static final StreamCodec<FriendlyByteBuf, Air> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeVarInt(p.ticks + 1), buf -> new Air(buf.readVarInt() - 1));

        @Override
        public Type<Air> type() {
            return TYPE;
        }
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        // optional(): a client without Atlas can still join; it just has no region map.
        // "3" since 1.4.0 added the finders and region kind to Infos and the card packets (#18);
        // a client on an older layout gets no map data rather than misreading it.
        // "4" since 1.6.0 (#40-#42): Here, and region effects and level ranges on the cards.
        // "5" since 1.7.0 (#48): the monster-cap multiplier on the region card.
        // "6" since 1.9.0 (#61): Sky, the local weather.
        // "7" since 1.13.0 (#71): Air, the backpack air tank.
        final PayloadRegistrar r = event.registrar("11").optional();
        r.playToClient(Params.TYPE, Params.CODEC,
                (p, ctx) -> ctx.enqueueWork(() -> ClientAtlas.setParams(p.seed, p.spacing, p.landChance, p.seaLayout)));
        r.playToClient(Infos.TYPE, Infos.CODEC,
                (p, ctx) -> ctx.enqueueWork(() -> ClientAtlas.receive(p.infos)));
        r.playToClient(Stats.TYPE, Stats.CODEC, (p, ctx) -> ctx.enqueueWork(() -> ClientAtlas.receive(p)));
        r.playToClient(Notice.TYPE, Notice.CODEC, (p, ctx) -> ctx.enqueueWork(() -> ClientAtlas.notice(p)));
        r.playToClient(Here.TYPE, Here.CODEC,
                (p, ctx) -> ctx.enqueueWork(() -> com.gonk.atlas.effects.ClientRegion.set(p.hazards, p.boons)));
        r.playToClient(Sky.TYPE, Sky.CODEC,
                (p, ctx) -> ctx.enqueueWork(() -> com.gonk.atlas.effects.ClientSky.set(p.sky)));
        r.playToClient(Air.TYPE, Air.CODEC,
                (p, ctx) -> ctx.enqueueWork(() -> com.gonk.atlas.backpack.ClientAir.set(p.ticks)));
        r.playToServer(Request.TYPE, Request.CODEC,
                (p, ctx) -> ctx.enqueueWork(() -> answer((ServerPlayer) ctx.player(), p.triples)));
        r.playToClient(RiverNames.TYPE, RiverNames.CODEC, (p, ctx) -> ctx.enqueueWork(() -> ClientAtlas.receive(p)));
        r.playToClient(FlowTile.TYPE, FlowTile.CODEC, (p, ctx) -> ctx.enqueueWork(() -> ClientAtlas.receive(p)));
        r.playToServer(FlowRequest.TYPE, FlowRequest.CODEC,
                (p, ctx) -> ctx.enqueueWork(() -> flow((ServerPlayer) ctx.player(), p)));
        r.playToServer(RiversRequest.TYPE, RiversRequest.CODEC,
                (p, ctx) -> ctx.enqueueWork(() -> rivers((ServerPlayer) ctx.player(), p)));
        r.playToServer(StatsRequest.TYPE, StatsRequest.CODEC,
                (p, ctx) -> ctx.enqueueWork(() -> stats((ServerPlayer) ctx.player(), p)));
        r.playToServer(Rename.TYPE, Rename.CODEC,
                (p, ctx) -> ctx.enqueueWork(() -> rename((ServerPlayer) ctx.player(), p)));
    }

    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        final AtlasGeometry g = WorldgenState.geometry();
        if (g != null && event.getEntity() instanceof ServerPlayer player) {
            PacketDistributor.sendToPlayer(player, new Params(g.seed, g.spacing, g.landChance, g.seaLayout));
        }
    }

    // After a rename or a discovery: every online client gets the changed regions' infos again.
    // ClientAtlas replaces cached infos by key, so the change shows without a relog.
    public static void pushToAll(List<RegionInfo> infos) {
        for (int k = 0; k < infos.size(); k += MAX_REQUEST) {
            PacketDistributor.sendToAllPlayers(
                    new Infos(List.copyOf(infos.subList(k, Math.min(infos.size(), k + MAX_REQUEST)))));
        }
    }

    private static void answer(ServerPlayer player, int[] triples) {
        final AtlasGeometry g = WorldgenState.geometry();
        if (g == null) {
            return;
        }
        final List<RegionInfo> out = new ArrayList<>();
        for (int k = 0; k + 2 < triples.length && out.size() < MAX_REQUEST; k += 3) {
            if (triples[k + 2] == RegionInfo.SEA) {
                if (WorldgenState.seas() != null) {
                    out.add(RegionInfoService.sea(player.server, new AtlasGeometry.Sea(triples[k], triples[k + 1])));
                }
                continue;
            }
            final AtlasGeometry.Plate plate = g.plate(triples[k], triples[k + 1]);
            final int region = triples[k + 2];
            if (plate.exists() && region >= 0 && region < plate.regionCount()) {
                out.add(RegionInfoService.info(player.server, plate, region));
            }
        }
        if (!out.isEmpty()) {
            PacketDistributor.sendToPlayer(player, new Infos(List.copyOf(out)));
        }
    }

    private static void renameSea(ServerPlayer player, AtlasGeometry g, AtlasGeometry.Sea sea, String name) {
        final AtlasNames.Finder finder = RegionInfoService.seaRegionFinder(player.server, sea);
        if (finder == null || !finder.id().equals(player.getUUID())) {
            PacketDistributor.sendToPlayer(player, new Notice(false, "Only the first player to sail there can rename it"));
            return;
        }
        final Renames.Result r = Renames.applySea(player.server, g, sea, name, Renames.By.player(player));
        PacketDistributor.sendToPlayer(player, new Notice(r.ok(), r.message()));
    }

    // The ocean a sea cell lies in, renamed from its card by whoever first sailed into it (1.38.0,
    // #87). That player has been its finder, and told to rename it from the map, since oceans were
    // named; until now only an operator's /atlas rename ocean could.
    private static void renameOcean(ServerPlayer player, AtlasGeometry g, AtlasGeometry.Sea sea, String name) {
        if (WorldgenState.seas() == null) {
            return;
        }
        final AtlasNames.Finder finder = RegionInfoService.oceanFinder(player.server, g, sea);
        if (finder == null || !finder.id().equals(player.getUUID())) {
            PacketDistributor.sendToPlayer(player, new Notice(false, "Only the first player to sail there can rename it"));
            return;
        }
        final Renames.Result r = Renames.applySea(player.server, g, sea, name, Renames.By.player(player),
                true);
        PacketDistributor.sendToPlayer(player, new Notice(r.ok(), r.message()));
    }

    private static void stats(ServerPlayer player, StatsRequest p) {
        final AtlasGeometry g = WorldgenState.geometry();
        if (g == null || !g.plate(p.i, p.j).exists()) {
            return;
        }
        PacketDistributor.sendToPlayer(player, ContinentStats.of(player.server, p.i, p.j));
    }

    private static void rename(ServerPlayer player, Rename p) {
        final AtlasGeometry g = WorldgenState.geometry();
        if (g == null) {
            return;
        }
        if (!p.continent && p.region == RegionInfo.SEA) {
            renameSea(player, g, new AtlasGeometry.Sea(p.i, p.j), p.name);
            return;
        }
        if (!p.continent && p.region == RegionInfo.OCEAN) {
            renameOcean(player, g, new AtlasGeometry.Sea(p.i, p.j), p.name);
            return;
        }
        if (!p.continent && p.region >= RegionInfo.RIVER && p.region < RegionInfo.RIVER + RegionInfo.MAX_RIVERS) {
            renameRiver(player, g, p.i, p.j, p.region - RegionInfo.RIVER, p.name);
            return;
        }
        final AtlasGeometry.Plate plate = g.plate(p.i, p.j);
        if (!plate.exists() || (!p.continent && (p.region < 0 || p.region >= plate.regionCount()))) {
            return;
        }
        final int region = p.continent ? 0 : p.region;
        final AtlasNames names = AtlasNames.get(player.server);
        final AtlasNames.Finder finder = p.continent ? names.continentFinder(p.i, p.j)
                : names.regionFinder(p.i, p.j, region);
        if (finder == null || !finder.id().equals(player.getUUID())) {
            PacketDistributor.sendToPlayer(player, new Notice(false,
                    "Only the first player to set foot there can rename it"));
            return;
        }
        final Renames.Result r = Renames.apply(player.server, g, plate, region, p.continent, p.name,
                Renames.By.player(player));
        PacketDistributor.sendToPlayer(player, new Notice(r.ok(), r.message()));
    }
}
