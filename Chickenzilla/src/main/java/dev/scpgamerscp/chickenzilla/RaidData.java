package dev.scpgamerscp.chickenzilla;

import it.unimi.dsi.fastutil.objects.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.saveddata.SavedData;

/** Tracks existence, not entity references. Chunk unloading must not end the raid. */
final class RaidData extends SavedData {
  final Map<UUID, BlockPos> bosses = new HashMap<>();
  private static final int MINI_LIMIT = 20;
  private final Set<UUID> minis = new HashSet<>();

  // Runtime-only health ceilings belong to a single dimension and raid.
  private final Reference2FloatOpenHashMap<LivingEntity> limits =
      new Reference2FloatOpenHashMap<>();
  private boolean seeded;

  RaidData() {
    limits.defaultReturnValue(Float.NaN);
  }

  int freeSlots() {
    return Math.max(0, MINI_LIMIT - minis.size());
  }

  boolean accepts(UUID id) {
    return minis.contains(id) || freeSlots() > 0;
  }

  void rememberMini(UUID id) {
    if (accepts(id) && minis.add(id)) setDirty();
  }

  void forgetMini(UUID id) {
    if (minis.remove(id)) setDirty();
  }

  void unwatch(LivingEntity entity) {
    limits.removeFloat(entity);
  }

  void damage(LivingEntity entity, float amount) {
    float after = Math.max(0F, entity.getHealth() - amount);
    float prev = limits.getFloat(entity);
    limits.put(entity, Float.isNaN(prev) ? after : Math.min(prev, after));
  }

  void usedTotem(LivingEntity entity) {
    limits.put(entity, 1F);
  }

  private void permitHealth(LivingEntity entity, float value) {
    entity.setHealth(value);
    if (active()) limits.put(entity, entity.getHealth());
  }

  void recover(LivingEntity entity, float amount) {
    float current = entity.getHealth();
    float prev = limits.getFloat(entity);
    float base = Float.isNaN(prev) ? current : Math.min(current, prev);
    if (base > 0F) permitHealth(entity, Math.min(entity.getMaxHealth(), base + amount));
  }

  // Catch setHealth calls that skipped Forge's LivingHealEvent without scanning all entities.
  void checkHealth(LivingEntity entity) {
    if (entity instanceof Kaiju) return;
    if (!entity.isAlive() || entity.isRemoved()) {
      unwatch(entity);
      return;
    }
    float limit = limits.getFloat(entity);
    float hp = entity.getHealth();
    if (!Float.isNaN(limit) && limit > 0F && hp > limit) {
      entity.setHealth(limit);
      hp = entity.getHealth();
    }
    if (Float.isNaN(limit) || hp != limit) limits.put(entity, hp);
  }

  private void seed(ServerLevel level) {
    if (seeded) return;
    seeded = true;
    for (Entity entity : level.getAllEntities()) {
      if (entity instanceof LivingEntity living) checkHealth(living);
    }
  }

  void enforceHealthLimits(ServerLevel level) {
    if (!active()) return;
    if (!seeded) {
      seed(level);
      return;
    }
    boolean pruneUnadded = level.getGameTime() % 200 == 0;
    ObjectIterator<Reference2FloatMap.Entry<LivingEntity>> it =
        limits.reference2FloatEntrySet().fastIterator();
    while (it.hasNext()) {
      Reference2FloatMap.Entry<LivingEntity> entry = it.next();
      LivingEntity entity = entry.getKey();
      if (entity instanceof Kaiju
          || entity.isRemoved()
          || !entity.isAlive()
          || entity.level() != level) {
        it.remove();
        continue;
      }
      float limit = entry.getFloatValue();
      float hp = entity.getHealth();
      if (limit > 0F && hp > limit) {
        entity.setHealth(limit);
        hp = entity.getHealth();
      }
      if (pruneUnadded && !entity.isAddedToWorld()) {
        it.remove();
        continue;
      }
      if (hp != limit) entry.setValue(hp);
    }
  }

  static RaidData in(ServerLevel level) {
    return level
        .getDataStorage()
        .computeIfAbsent(RaidData::load, RaidData::new, "chickenzilla_raids");
  }

  void remember(Kaiju boss) {
    boolean wasActive = active();
    BlockPos here = boss.blockPosition();
    if (!here.equals(bosses.put(boss.getUUID(), here))) setDirty();
    if (!wasActive && boss.level() instanceof ServerLevel s) seed(s);
  }

  void forget(Kaiju boss) {
    if (bosses.remove(boss.getUUID()) != null) setDirty();
    if (!active()) {
      limits.clear();
      seeded = false;
    }
  }

  boolean active() {
    return !bosses.isEmpty();
  }

  static RaidData load(CompoundTag tag) {
    RaidData data = new RaidData();
    for (Tag entry : tag.getList("Bosses", Tag.TAG_COMPOUND)) {
      CompoundTag n = (CompoundTag) entry;
      data.bosses.put(n.getUUID("Id"), BlockPos.of(n.getLong("Pos")));
    }
    for (Tag entry : tag.getList("Minions", Tag.TAG_INT_ARRAY)) {
      if (((IntArrayTag) entry).size() == 4) data.minis.add(NbtUtils.loadUUID(entry));
    }
    return data;
  }

  @Override
  public CompoundTag save(CompoundTag tag) {
    ListTag list = new ListTag();
    bosses.forEach(
        (uuid, pos) -> {
          CompoundTag n = new CompoundTag();
          n.putUUID("Id", uuid);
          n.putLong("Pos", pos.asLong());
          list.add(n);
        });
    tag.put("Bosses", list);
    ListTag minions = new ListTag();
    for (UUID id : minis) minions.add(NbtUtils.createUUID(id));
    tag.put("Minions", minions);
    return tag;
  }
}
