package com.gonk.omnifix.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.simibubi.create.content.contraptions.ContraptionCollider;
import com.simibubi.create.foundation.collision.CollisionList;
import com.simibubi.create.foundation.collision.ContinuousOBBCollider;
import com.simibubi.create.foundation.collision.OrientedBB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Stops one bad contraption-vs-entity collision test from taking the whole server down.
 *
 * Every server tick, {@code ContraptionCollider.collideEntities} asks
 * {@code ContinuousOBBCollider.collideMany} whether each nearby entity's box overlaps the
 * contraption's blocks. collideMany runs a separating-axis test per block: each
 * {@code ContinuousSeparationManifold.separate(...)} call compares the overlap on one axis against
 * the best so far and, if smaller, records that axis in {@code mf.axis}. Once all six axes say
 * "overlapping", it pushes the entity out along {@code mf.axis} (ContinuousOBBCollider.java:153).
 *
 * That relies on at least one comparison succeeding. If any input is NaN - the entity's box, its
 * motion, or the contraption's rotation matrix - every {@code <} comparison is false, nothing is
 * ever recorded, the "not separated" branch is still taken (NaN also fails the "separated" test),
 * and line 153 dereferences a null {@code mf.axis}. Create doesn't catch it; neither does the tick
 * loop, so the NPE is "Exception in server tick loop" and the server stops.
 *
 * Hit on the nations server 2026-11-25: twice in three minutes, each time about a second after one
 * particular player loaded in next to a contraption they had just built, so every restart crashed
 * again the moment they rejoined. The stack runs through Sable's ContraptionColliderMixin, which
 * swaps the contraption's position, bounds and rotation for its sub-level (ship) frame - the most
 * likely NaN source, but it can't be proven from the crash report, so this guards the symptom
 * rather than guessing at one supplier.
 *
 * The guard: run collideMany as normal; if it throws that NPE, or returns a push-out vector that
 * isn't finite (the same NaN surviving down a path that doesn't dereference the axis, which would
 * then be written straight into the entity's position), answer with exactly what collideMany
 * itself returns for "these boxes don't touch" - zero response, zero normal, zero location,
 * temporalResponse 1. That entity simply isn't pushed by that contraption for that tick. Healthy
 * collisions never reach either branch, so they are untouched.
 *
 * Wrapping the call site (MixinExtras, shipped inside NeoForge) rather than redirecting it keeps
 * this chainable with Sable, Aeronautics and Create Big Cannons, all of which mixin into
 * ContraptionCollider; none of them target this invoke.
 */
@Mixin(value = ContraptionCollider.class, remap = false)
public abstract class CreateContraptionCollisionGuardMixin {
   @Unique
   private static final Logger OMNIFIX$LOG = LoggerFactory.getLogger("omnifix");
   @Unique
   private static long omnifix$lastWarn;

   @WrapOperation(
      method = "collideEntities",
      at = @At(
         value = "INVOKE",
         target = "Lcom/simibubi/create/foundation/collision/ContinuousOBBCollider;collideMany(Lcom/simibubi/create/foundation/collision/CollisionList;Lcom/simibubi/create/foundation/collision/CollisionList;Lcom/simibubi/create/foundation/collision/OrientedBB;Lnet/minecraft/world/phys/Vec3;FZ)Lcom/simibubi/create/foundation/collision/ContinuousOBBCollider$CollisionResponse;"
      ),
      require = 1
   )
   private static ContinuousOBBCollider.CollisionResponse omnifix$guardCollideMany(
      CollisionList a, CollisionList b, OrientedBB obb, Vec3 motion, float stepHeight, boolean allowStep,
      Operation<ContinuousOBBCollider.CollisionResponse> original) {
      ContinuousOBBCollider.CollisionResponse result;
      try {
         result = original.call(a, b, obb, motion, stepHeight, allowStep);
      } catch (NullPointerException e) {
         omnifix$warn("threw " + e.getMessage(), obb, motion);
         return omnifix$noCollision();
      }
      if (result != null && result.collisionResponse != null && !omnifix$finite(result.collisionResponse)) {
         omnifix$warn("returned a non-finite push-out " + result.collisionResponse, obb, motion);
         return omnifix$noCollision();
      }
      return result;
   }

   @Unique
   private static ContinuousOBBCollider.CollisionResponse omnifix$noCollision() {
      ContinuousOBBCollider.CollisionResponse r = new ContinuousOBBCollider.CollisionResponse();
      r.surfaceCollision = false;
      r.collisionResponse = Vec3.ZERO;
      r.normal = Vec3.ZERO;
      r.location = Vec3.ZERO;
      r.temporalResponse = 1.0;
      return r;
   }

   @Unique
   private static boolean omnifix$finite(Vec3 v) {
      return Double.isFinite(v.x) && Double.isFinite(v.y) && Double.isFinite(v.z);
   }

   /** At most one line a minute: this runs every tick for every entity near the contraption. */
   @Unique
   private static void omnifix$warn(String what, OrientedBB obb, Vec3 motion) {
      long now = System.currentTimeMillis();
      if (now - omnifix$lastWarn < 60_000L) return;
      omnifix$lastWarn = now;
      OMNIFIX$LOG.warn("Create contraption collision {} - skipped instead of crashing (entity box center {}, motion {})",
         what, obb.getCenter(), motion);
   }
}
