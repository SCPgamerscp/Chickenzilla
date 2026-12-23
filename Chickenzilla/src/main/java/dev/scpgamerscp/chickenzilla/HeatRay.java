package dev.scpgamerscp.chickenzilla;

import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.*;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.*;
import net.minecraft.world.damagesource.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.phys.*;

final class HeatRay {
  static final int LENGTH = 200, RADIUS = 5, DURATION = 400, COOLDOWN = 36000;
  static final int HITS = 50, POWER = 100;
  private static final int SLICES = 8;

  private HeatRay() {}

  static Vec3 turn(Vec3 from, Vec3 to) {
    double distance = to.length();
    if (distance < 1e-5) return from;
    Vec3 aim = to.scale(1 / distance);
    double dot = Math.max(-1, Math.min(1, from.dot(aim)));
    double angle = Math.acos(dot), max = Math.min(.042, .307 / distance);
    if (angle <= max) return aim;
    Vec3 side = aim.subtract(from.scale(dot));
    if (side.lengthSqr() < 1e-8)
      side = from.cross(Math.abs(from.y) > .95 ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0));
    return from.scale(Math.cos(max)).add(side.normalize().scale(Math.sin(max))).normalize();
  }

  static boolean intersects(Vec3 origin, Vec3 unit, AABB box) {
    // Minimise distance from a finite beam axis to an axis-aligned mob box.
    Vec3 c = box.getCenter().subtract(origin);
    double t = c.dot(unit);
    double extent =
        (Math.abs(unit.x) * box.getXsize()
                + Math.abs(unit.y) * box.getYsize()
                + Math.abs(unit.z) * box.getZsize())
            * .5;
    if (t + extent < 0 || t - extent > LENGTH) return false;
    double low = Math.max(0, t - extent), high = Math.min(LENGTH, t + extent);
    for (int i = 0; i < 13; i++) {
      double a = (low * 2 + high) / 3, b = (low + 2 * high) / 3;
      double da = box.distanceToSqr(origin.add(unit.scale(a))),
          db = box.distanceToSqr(origin.add(unit.scale(b)));
      if (Math.min(da, db) <= RADIUS * RADIUS) return true;
      if (da < db) high = b;
      else low = a;
    }
    return box.distanceToSqr(origin.add(unit.scale((low + high) * .5))) <= RADIUS * RADIUS;
  }

  static boolean facesBeam(Vec3 look, Vec3 direction) {
    return look.dot(direction) < -.5;
  }

  private static Collection<LivingEntity> collectCandidates(
      ServerLevel level, Vec3 mouth, Vec3 dir, Vec3 end) {
    AABB full = new AABB(mouth, end).inflate(RADIUS);
    // Near-axis-aligned beams already have a compact bounding box; slice diagonal beams.
    if (full.getXsize() * full.getYsize() * full.getZsize() <= 80_000.0) {
      return level.getEntitiesOfClass(LivingEntity.class, full, Rooster::enemy);
    }
    Set<LivingEntity> found = new ReferenceOpenHashSet<>();
    double step = (double) LENGTH / SLICES;
    Vec3 a = mouth;
    for (int s = 1; s <= SLICES; s++) {
      Vec3 b = s == SLICES ? end : mouth.add(dir.scale(step * s));
      found.addAll(
          level.getEntitiesOfClass(LivingEntity.class, new AABB(a, b).inflate(RADIUS), Rooster::enemy));
      a = b;
    }
    return found;
  }

  static void fire(Kaiju boss, ServerLevel level, Vec3 mouth, Vec3 dir, int remaining) {
    Vec3 end = mouth.add(dir.scale(LENGTH));
    RaidNetwork.Cue packet =
        new RaidNetwork.Cue(RaidNetwork.FIRE, boss.getId(), remaining, DURATION, mouth, dir);
    for (ServerPlayer p : level.players())
      if (p.distanceToSqr(boss) <= 256 * 256) RaidNetwork.send(p, packet);
    DamageSource source =
        new DamageSource(
            level
                .registryAccess()
                .registryOrThrow(Registries.DAMAGE_TYPE)
                .getHolderOrThrow(Chickenzilla.RAY),
            boss);
    for (LivingEntity hit : collectCandidates(level, mouth, dir, end)) {
      if (!intersects(mouth, dir, hit.getBoundingBox())) continue;
      if (hit.isBlocking() && facesBeam(hit.getLookAngle(), dir)) {
        if (hit instanceof ServerPlayer p && remaining % 3 == 0)
          RaidNetwork.cue(p, RaidNetwork.BLOCK, boss.getId(), 5, 5);
        continue;
      }
      for (int i = 0; i < HITS && hit.isAlive(); i++) {
        float beforeHp = hit.getHealth(), beforeAbs = hit.getAbsorptionAmount();
        hit.invulnerableTime = 0;
        if (!hit.hurt(source, POWER)
            && hit.getHealth() >= beforeHp
            && hit.getAbsorptionAmount() >= beforeAbs) break;
      }
    }
  }
}
