package com.thee.the_e.proto.bells;

import java.util.LinkedHashSet;
import java.util.Set;

import com.thee.the_e.caravan.presence.CaravanPorter;
import com.thee.the_e.caravan.presence.CaravanPorters;
import com.thee.the_e.proto.Prototypes;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

// PROTOTYPE - CARAVAN BELLS (gonkhub/gonkas-mc-nations#141). Switched by
// data/thee/prototypes/caravan_bells.json; see proto/Prototypes.
//
// A caravan on the road jingles: every porter within `range` blocks of a player rings a soft
// bell now and then, each on its own beat, so a string of pack animals sounds like a string of
// pack animals and a caravan can be heard coming before it is seen. Nothing but sound: no rule,
// no packet, no registry entry. The porters are found by their entity type, so the caravan code
// knows nothing about this.
public final class CaravanBells {
    private CaravanBells() {
    }

    public static final String NAME = "caravan_bells";

    public static void init() {
        NeoForge.EVENT_BUS.addListener(CaravanBells::tick);
    }

    private static void tick(ServerTickEvent.Post event) {
        final MinecraftServer server = event.getServer();
        final long now = server.overworld().getGameTime();
        if (now % 10L != 0L || !Prototypes.on(NAME)) {
            return;
        }
        final double range = Prototypes.number(NAME, "range", 32);
        final int every = Math.max(1, (int) Prototypes.number(NAME, "every_ticks", 50));
        final float volume = (float) Prototypes.number(NAME, "volume", 0.35);
        final Set<CaravanPorter> heard = new LinkedHashSet<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            heard.addAll(player.serverLevel().getEntities(CaravanPorters.PORTER.get(),
                    player.getBoundingBox().inflate(range), p -> p.isAlive()));
        }
        for (CaravanPorter porter : heard) {
            if (!rings(porter.getId(), now, every)) {
                continue;
            }
            final ServerLevel level = (ServerLevel) porter.level();
            // Two bells to a porter, a little out of tune with the next one.
            final float pitch = 1.2f + ((porter.getId() * 37) % 9) * 0.05f;
            level.playSound(null, porter.getX(), porter.getY() + 1, porter.getZ(),
                    ((now / every) & 1L) == 0 ? SoundEvents.NOTE_BLOCK_BELL : SoundEvents.NOTE_BLOCK_CHIME,
                    SoundSource.NEUTRAL, volume, pitch);
        }
    }

    // Whether the porter with entity id `id` rings in the 10-tick window ending at `now`: once
    // every `every` ticks, each porter offset by its id so they do not ring together.
    public static boolean rings(int id, long now, int every) {
        final long offset = Math.floorMod(id * 17L, (long) every);
        return Math.floorMod(now - offset, (long) every) < 10L;
    }
}
