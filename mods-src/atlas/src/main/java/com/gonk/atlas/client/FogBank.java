package com.gonk.atlas.client;

import org.joml.Matrix4fStack;

import com.gonk.atlas.Atlas;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

// THE FOG ITSELF (#102): fog days, sea fog, ash fall and sandstorms.
//
// It used to be vanilla's own fog, pulled in close. The pack's shader draws its own fog and never
// looks at vanilla's, and Distant Horizons turns vanilla's off, so nobody saw any. This is fog that
// both of them draw, because to them it is ordinary see-through particles: it is drawn right after
// the particles, with the particles' own shader.
//
// It is SHELLS: a nest of see-through bubbles around the camera. Anything in the world is seen
// through every shell nearer than it is, so the further off a thing stands the more of them lie in
// front of it and the fainter it gets; past the last shell nothing shows at all. That includes the
// sky and Distant Horizons' far terrain.
//
// HOW THIN A SHELL MAY BE is not ours to choose. The game, and every shader pack after it, throws
// away any speck of a particle less than a tenth solid, so a shell fainter than that is not drawn
// at all. So every shell hides an eighth of the clear view, the least that is safely drawn, and
// what changes with the fog's strength is WHERE the shells stand: each sits at the distance where
// that much should be hidden. Thin fog has its shells far off, thick fog has them close, and fog
// rolling in is shells closing in from the distance.
//
// A plain nest would draw a ring on the ground where each bubble cuts it. So each shell is a
// little cloudy (a soft tiling picture), bulges in and out, and turns slowly, each at its own
// pace: the cuts wander.
//
// Under the pack's shader a thin shell comes out dimmer than a thick one of the same colour (seen,
// not explained), so there the fog is an overcast grey where the plain game shows it white. Fewer,
// thicker shells would be whiter but would stand as walls; the smooth grey won.
//
// The shells leave no mark of their own depth, or the rain, the clouds and every later particle
// behind the nearest one would vanish. All of it is this client's own; the server knows nothing.
public final class FogBank {
    private static final ResourceLocation CLOUDS =
            ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "textures/misc/fog_bank.png");
    private static final int SHELLS = 11;
    // What each shell hides, as a share of the clear view; the far ones, with little left to hide,
    // hide up to HEAVY of what reaches them. Nothing is drawn further than EDGE reaches away.
    private static final double STEP = 0.125;
    private static final double HEAVY = 0.6;
    private static final double EDGE = 2.2;
    // Each shell is a ball of AROUND by UP flat pieces, and the cloud picture repeats across
    // every TILE_AROUND by TILE_UP of them.
    private static final int AROUND = 24;
    private static final int UP = 10;
    private static final int TILE_AROUND = 6;
    private static final int TILE_UP = 5;
    // The cloud picture's average see-through-ness, so the shells add up to what was asked.
    private static final float CLOUD = 0.90f;

    // How thick the fog is, 0 to 1, and last tick's for the frames between.
    private static float strength;
    private static float strengthO;
    // How open to the sky the camera is, 0 to 1: fog stays out of caves and closed rooms.
    private static float open = 1;
    // What the fog looks like now: its colour and how far the eye reaches in it at full strength.
    private static final float[] COLOUR = {0.93f, 0.96f, 0.98f};
    private static float reach = 48;

    private FogBank() {
    }

    public static float strength() {
        return strength;
    }

    // The colour fog gives the horizon, for the vanilla fog colour.
    static float[] colour() {
        return COLOUR;
    }

    // For the test client: what the fog is doing.
    static String state() {
        return "fog strength " + strength + " open " + open + " reach " + reach;
    }

    public static void onTick(ClientTickEvent.Post e) {
        final Minecraft mc = Minecraft.getInstance();
        final ClientLevel level = mc.level;
        if (level == null || level.dimension() != Level.OVERWORLD) {
            strength = strengthO = 0;
            return;
        }
        if (mc.isPaused()) {
            return;
        }
        final Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
        final int sky = level.getBrightness(LightLayer.SKY, BlockPos.containing(cam));
        open = Mth.approach(open, Mth.clamp((sky - 3) / 8f, 0f, 1f), 0.02f);
        final RegionFog.Kind kind = RegionFog.kind();
        strengthO = strength;
        strength = Mth.approach(strength, kind.strength() * open, 0.01f);
        if (kind.strength() > 0) {
            final float k = strength <= 0.011f ? 1f : 0.04f;
            for (int i = 0; i < 3; i++) {
                COLOUR[i] = Mth.lerp(k, COLOUR[i], kind.colour()[i]);
            }
            reach = Mth.lerp(k, reach, kind.reach());
        }
    }

    public static void onRender(RenderLevelStageEvent e) {
        if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) {
            return;
        }
        final Minecraft mc = Minecraft.getInstance();
        final Camera camera = e.getCamera();
        final float partial = e.getPartialTick().getGameTimeDeltaPartialTick(false);
        final float s = Mth.lerp(partial, strengthO, strength);
        if (mc.level == null || s <= 0.001f || camera.getFluidInCamera() != FogType.NONE) {
            return;
        }
        final int light = LevelRenderer.getLightColor(mc.level, BlockPos.containing(camera.getPosition()));
        final double time = mc.level.getGameTime() + partial;
        // Where each shell stands and how much it hides, nearest first.
        final double[] far = new double[SHELLS];
        final float[] alpha = new float[SHELLS];
        int count = 0;
        // What is still seen past the shells so far.
        double through = 1;
        for (; count < SHELLS; count++) {
            final double hides = Math.min(HEAVY, STEP / through);
            through *= 1 - hides;
            // Where that much is hidden: sight falls off as exp(-strength * (far + 2 far^2)), far
            // in reaches, which leaves 5% at one reach in full fog.
            far[count] = (-1 + Math.sqrt(1 - 8 * Math.log(through) / s)) / 4;
            if (far[count] > EDGE) {
                break;
            }
            alpha[count] = (float) (hides / CLOUD);
        }
        if (count == 0) {
            return;
        }
        final BufferBuilder buffer = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.PARTICLE);
        final float us = 1f / TILE_AROUND;
        final float vs = 1f / TILE_UP;
        // Furthest first, so each is laid over the ones behind it.
        for (int i = count - 1; i >= 0; i--) {
            final double r = far[i] * reach;
            final double turn = i * 2.4 + time * 0.0012 * (i % 2 == 0 ? 1 : -0.7);
            final double beat = time * 0.004 + i * 1.3;
            for (int a = 0; a < AROUND; a++) {
                for (int b = 0; b < UP; b++) {
                    final float ua = us * (a % TILE_AROUND);
                    final float va = vs * (b % TILE_UP);
                    corner(buffer, r, turn, beat, a, b, ua, va, alpha[i], light);
                    corner(buffer, r, turn, beat, a + 1, b, ua + us, va, alpha[i], light);
                    corner(buffer, r, turn, beat, a + 1, b + 1, ua + us, va + vs, alpha[i], light);
                    corner(buffer, r, turn, beat, a, b + 1, ua, va + vs, alpha[i], light);
                }
            }
        }
        final MeshData mesh = buffer.build();
        if (mesh == null) {
            return;
        }
        final Matrix4fStack view = RenderSystem.getModelViewStack();
        view.pushMatrix();
        view.set(e.getModelViewMatrix());
        RenderSystem.applyModelViewMatrix();
        RenderSystem.setShader(GameRenderer::getParticleShader);
        RenderSystem.setShaderTexture(0, CLOUDS);
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        mc.gameRenderer.lightTexture().turnOnLightLayer();
        BufferUploader.drawWithShader(mesh);
        mc.gameRenderer.lightTexture().turnOffLightLayer();
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
        view.popMatrix();
        RenderSystem.applyModelViewMatrix();
    }

    private static void corner(BufferBuilder buffer, double r, double turn, double beat, int a, int b, float u,
            float v, float alpha, int light) {
        final double around = a * (Math.PI * 2 / AROUND);
        final double up = b * (Math.PI / UP) - Math.PI / 2;
        final double flat = Math.cos(up);
        // The bulge: a slow swell twice round and a quicker one five times, none at the poles.
        final double rr = r * (1 + flat * (0.10 * Math.sin(2 * around + beat) + 0.05 * Math.sin(5 * around - beat * 1.7)));
        final double at = around + turn;
        buffer.addVertex((float) (rr * flat * Math.cos(at)), (float) (rr * Math.sin(up)),
                (float) (rr * flat * Math.sin(at))).setUv(u, v).setColor(COLOUR[0], COLOUR[1], COLOUR[2], alpha)
                .setLight(light);
    }
}
