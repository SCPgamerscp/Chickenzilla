package dev.scpgamerscp.chickenzilla;

import static dev.scpgamerscp.chickenzilla.Chickenzilla.*;

import java.util.*;
import net.minecraft.core.*;
import net.minecraft.gametest.framework.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.effect.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.*;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.*;
import net.minecraft.world.phys.*;
import net.minecraftforge.gametest.*;

@GameTestHolder("chickenzilla")
@PrefixGameTestTemplate(false)
public class RaidTest {
  @GameTest(template = "arena", timeoutTicks = 175)
  public static void revival(GameTestHelper h) {
    Kaiju k = h.spawnWithNoFreeWill(BOSS.get(), 12, 1, 12);
    h.assertTrue(
        k.getHealth() == 5000 && k.getMaxHealth() == 5000,
        "Max/initial HP: " + k.getMaxHealth() + "/" + k.getHealth());
    h.assertTrue(
        k.getArmorValue() == 60 && k.getBbHeight() >= 20,
        "Incorrect dimensions or armour: " + k.getArmorValue());
    AttributeInstance armor = k.getAttribute(Attributes.ARMOR);
    AttributeModifier curse =
        new AttributeModifier("raid_test", -12, AttributeModifier.Operation.ADDITION);
    armor.addTransientModifier(curse);
    h.assertTrue(k.getAttributeValue(Attributes.ARMOR) == 48, "Armour debuff suppressed");
    armor.removeModifier(curse);
    k.setHealth(4100);
    h.runAtTickTime(
        22,
        () -> {
          h.assertTrue(k.getHealth() == 4300, "Regen: " + k.getHealth());
          k.setSecondsOnFire(10);
        });
    h.runAtTickTime(
        45,
        () -> {
          h.assertTrue(k.getHealth() <= 4300, "Regeneration while burning");
          k.clearFire();
          k.invulnerableTime = 0;
          k.hurt(k.damageSources().generic(), 999999);
          h.assertTrue(k.isAlive() && k.reviving() && k.getHealth() == 0, "Revival entry");
          h.assertTrue(!k.hurt(k.damageSources().generic(), 100), "Vulnerable while reviving");
          CompoundTag state = k.saveWithoutId(new CompoundTag());
          Kaiju twin = BOSS.get().create(h.getLevel());
          twin.load(state);
          h.assertTrue(
              twin.isAlive() && twin.reviving() && twin.getHealth() == 0, "Save/load revival");
        });
    h.runAtTickTime(
        139, () -> h.assertTrue(k.getHealth() == 0 && k.reviving(), "Revival ended early"));
    h.runAtTickTime(
        148,
        () -> {
          h.assertTrue(
              k.getHealth() == 5000
                  && k.second()
                  && k.getAttributeValue(Attributes.ATTACK_DAMAGE) == 90,
              "Phase II");
          k.invulnerableTime = 0;
          k.hurt(k.damageSources().generic(), 999999);
          var boxes =
              h.getLevel()
                  .getEntitiesOfClass(
                      ItemEntity.class,
                      k.getBoundingBox().inflate(4),
                      e -> e.getItem().is(Items.SHULKER_BOX));
          h.assertTrue(boxes.size() == 10, "Box count " + boxes.size());
          for (ItemEntity box : boxes) {
            var items = NonNullList.withSize(27, ItemStack.EMPTY);
            ContainerHelper.loadAllItems(BlockItem.getBlockEntityData(box.getItem()), items);
            for (ItemStack stack : items)
              h.assertTrue(stack.is(CHICKEN.get()) && stack.getCount() == 64, "Missing reward");
          }
          h.assertTrue(
              !RaidData.in(h.getLevel()).bosses.containsKey(k.getUUID()), "Raid did not end");
          h.succeed();
        });
  }

  @GameTest(template = "arena", timeoutTicks = 30)
  public static void geometry(GameTestHelper h) {
    Vec3 o = new Vec3(0, 0, 0), f = new Vec3(0, 0, 1);
    h.assertTrue(HeatRay.intersects(o, f, new AABB(4.95, 0, 199, 5.5, 1, 201)), "Edge inside");
    h.assertTrue(!HeatRay.intersects(o, f, new AABB(5.1, 0, 50, 6, 1, 53)), "Edge outside");
    h.assertTrue(!HeatRay.intersects(o, f, new AABB(-1, -1, 201, 1, 1, 204)), "Out of range");
    h.assertTrue(HeatRay.facesBeam(f.scale(-1), f) && !HeatRay.facesBeam(f, f), "Guard direction");
    h.assertTrue(HeatRay.turn(f, new Vec3(50, 0, 0)).x < .007, "Turn speed");
    h.assertTrue(
        RaidEvents.meat(new ItemStack(Items.COOKED_CHICKEN))
            && !RaidEvents.meat(new ItemStack(Items.BEEF)),
        "Food filter");
    h.assertTrue(CHICKEN.get().getFoodProperties().getEffects().size() == 6, "Effects missing");
    for (var pair : CHICKEN.get().getFoodProperties().getEffects())
      h.assertTrue(
          pair.getFirst().getDuration() == 12000 && pair.getFirst().getAmplifier() == 3,
          "Effect level or duration");
    h.succeed();
  }

  @GameTest(template = "arena", timeoutTicks = 40)
  public static void projectiles(GameTestHelper h) {
    Kaiju k = h.spawnWithNoFreeWill(BOSS.get(), 5, 1, 5);
    Mini m = h.spawnWithNoFreeWill(MINI.get(), 19, 5, 18);
    m.setNoGravity(true);
    var pig = h.spawnWithNoFreeWill(EntityType.PIG, 12, 1, 14);
    h.assertTrue(
        m.getMaxHealth() == 40 && m.getHealth() == 40,
        "Initial mini HP " + m.getHealth() + " / " + m.getMaxHealth());
    var pos = h.absolutePos(new BlockPos(12, 1, 12));
    h.getLevel()
        .setBlockAndUpdate(pos, net.minecraft.world.level.block.Blocks.GLASS.defaultBlockState());
    h.runAtTickTime(
        4,
        () -> {
          Vec3 origin = Vec3.atCenterOf(pos).add(0, 0, -4), path = new Vec3(0, 0, 1);
          h.assertTrue(pig.isAlive(), "Pig died before test " + pig.getLastDamageSource());
          h.assertTrue(
              HeatRay.intersects(origin, path, pig.getBoundingBox()),
              "Pig missed ray axis " + origin + " " + pig.getBoundingBox());
          h.assertTrue(
              h.getLevel()
                  .getEntitiesOfClass(
                      LivingEntity.class,
                      new AABB(origin, origin.add(0, 0, 200)).inflate(5),
                      Rooster::enemy)
                  .contains(pig),
              "Pig not visible in loaded chunks " + pig.position());
          HeatRay.fire(k, h.getLevel(), origin, path, 400);
          h.assertTrue(
              !pig.isAlive(),
              "Heat ray failed through glass: "
                  + pig.getHealth()
                  + " "
                  + pig.getLastDamageSource());
        });
    h.runAtTickTime(
        6,
        () ->
            Volley.launch(k, Items.EGG, Vec3.atCenterOf(pos).add(0, 2, 0), new Vec3(0, -1, 0), 60));
    h.runAtTickTime(
        12,
        () -> {
          h.assertTrue(
              h.getLevel().getBlockState(pos).is(net.minecraft.world.level.block.Blocks.GLASS),
              "Terrain damage");
          h.assertTrue(
              m.getHealth() == 40
                  && m.getEffect(MobEffects.DAMAGE_RESISTANCE) != null
                  && m.getEffect(MobEffects.DAMAGE_RESISTANCE).getAmplifier() == 3,
              "Mini " + m.getHealth() + " " + m.getActiveEffects() + " " + m.getLastDamageSource());
          k.discard();
          m.discard();
          h.succeed();
        });
  }

  @GameTest(template = "arena", timeoutTicks = 80)
  public static void food(GameTestHelper h) {
    Kaiju k = h.spawnWithNoFreeWill(BOSS.get(), 12, 1, 12);
    var p =
        new net.minecraftforge.common.util.FakePlayer(
            h.getLevel(), new com.mojang.authlib.GameProfile(UUID.randomUUID(), "raid_test"));
    p.setPos(k.position().add(8, 0, 0));
    p.setHealth(6);
    p.heal(10);
    h.assertTrue(p.getHealth() == 6, "Ordinary healing not blocked");
    p.setItemInHand(
        net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.COOKED_CHICKEN));
    var use =
        new net.minecraftforge.event.entity.player.PlayerInteractEvent.RightClickItem(
            p, net.minecraft.world.InteractionHand.MAIN_HAND);
    RaidEvents.eatFull(use);
    h.assertTrue(p.isUsingItem(), "Full hunger use was rejected");
    RaidEvents.ate(
        new net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Finish(
            p, p.getMainHandItem(), 0, ItemStack.EMPTY));
    h.assertTrue(p.getHealth() == 14, "Chicken recovery " + p.getHealth());
    k.discard();
    h.succeed();
  }

  @GameTest(template = "arena", timeoutTicks = 80)
  public static void barrier(GameTestHelper h) {
    Kaiju k = h.spawnWithNoFreeWill(BOSS.get(), 5, 1, 5);
    var guard = h.spawnWithNoFreeWill(EntityType.VILLAGER, 12, 1, 14);
    guard.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.SHIELD));
    guard.startUsingItem(net.minecraft.world.InteractionHand.MAIN_HAND);
    h.runAtTickTime(
        10,
        () -> {
          guard.setYRot(180);
          guard.setYHeadRot(180);
          guard.setXRot(0);
          Vec3 origin = guard.getEyePosition().add(0, 0, -9);
          h.assertTrue(guard.isBlocking(), "Not blocking");
          float before = guard.getHealth();
          int durability = guard.getMainHandItem().getDamageValue();
          h.assertTrue(guard.isAlive(), "Guard already defeated before test: " + before);
          h.assertTrue(
              HeatRay.facesBeam(guard.getLookAngle(), new Vec3(0, 0, 1)),
              "Guard facing " + guard.getLookAngle());
          HeatRay.fire(k, h.getLevel(), origin, new Vec3(0, 0, 1), 400);
          h.assertTrue(
              guard.isAlive()
                  && guard.getHealth() == before
                  && guard.getMainHandItem().getDamageValue() == durability,
              "Guard consumed durability or health "
                  + before
                  + " to "
                  + guard.getHealth()
                  + " item "
                  + guard.getMainHandItem()
                  + " look "
                  + guard.getLookAngle());
          guard.setYRot(0);
          guard.setYHeadRot(0);
          HeatRay.fire(k, h.getLevel(), origin, new Vec3(0, 0, 1), 399);
          h.assertTrue(!guard.isAlive(), "Backwards shield blocked heat ray");
          k.discard();
          h.succeed();
        });
  }

  @GameTest(template = "arena", timeoutTicks = 20)
  public static void movieTiming(GameTestHelper h) {
    h.assertTrue(MOVIE_TICKS == 10 * 20, "Movie length");
    h.assertTrue(warningLength(100, true) == MOVIE_TICKS, "v1.0 upgrade");
    h.assertTrue(warningLength(100, false) == 100, "Manual 5 second setting");
    h.assertTrue(warningLength(168, true) == 168, "Custom timing changed");
    Kaiju k = h.spawnWithNoFreeWill(BOSS.get(), 12, 1, 12);
    k.start(Rooster.Move.WARN);
    CompoundTag n = k.saveWithoutId(new CompoundTag());
    h.assertTrue(
        n.getInt("WarnTime") == warningLength(WARNING.get(), UPGRADE_TIMING.get()),
        "Server duration");
    n.putInt("ActionAge", 72);
    n.putInt("WarnTime", 200);
    k.load(n);
    CompoundTag after = k.saveWithoutId(new CompoundTag());
    h.assertTrue(
        after.getInt("ActionAge") == 72
            && after.getInt("WarnTime") == 200
            && k.moveState() == Rooster.Move.WARN,
        "Timeline lost on reload");
    k.discard();
    h.succeed();
  }

  @GameTest(template = "arena", timeoutTicks = 1240)
  public static void heatSequence(GameTestHelper h) {
    Kaiju k = h.spawn(BOSS.get(), 12, 1, 12);
    k.start(Rooster.Move.WARN);
    int duration = warningLength(WARNING.get(), UPGRADE_TIMING.get());
    h.runAtTickTime(
        duration - 3, () -> h.assertTrue(k.moveState() == Rooster.Move.WARN, "Warning too short"));
    h.runAtTickTime(
        duration + 3,
        () -> {
          CompoundTag state = k.saveWithoutId(new CompoundTag());
          h.assertTrue(k.moveState() == Rooster.Move.RAY, "Ray not firing");
          h.assertTrue(
              state.getInt("LaserCooldown") > 35970 && state.getInt("LaserCooldown") <= 36000,
              "Ray cooldown");
          h.assertTrue(
              HeatRay.HITS * HeatRay.POWER * 20 == 100000 && HeatRay.DURATION == 400,
              "Laser properties");
          k.discard();
          h.succeed();
        });
  }

  @GameTest(template = "arena", timeoutTicks = 80)
  public static void summon(GameTestHelper h) {
    var s = h.getLevel();
    var p =
        new net.minecraftforge.common.util.FakePlayer(
            s, new com.mojang.authlib.GameProfile(UUID.randomUUID(), "test_summon"));
    // GameTest can place the arena under forested terrain. Provide a clear surface
    // over its footprint and put the fake player one summon radius to its west.
    BlockPos origin = h.absolutePos(BlockPos.ZERO);
    int y = s.getMaxBuildHeight() - 32;
    BlockPos floor = new BlockPos(origin.getX(), y, origin.getZ());
    p.setPos(floor.getX() - 10.5, y + 1, floor.getZ() + 12.5);
    var previous = new HashMap<BlockPos, net.minecraft.world.level.block.state.BlockState>();
    try {
      for (BlockPos point : BlockPos.betweenClosed(floor, floor.offset(23, 0, 23))) {
        previous.put(point.immutable(), s.getBlockState(point));
        s.setBlock(point, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), 2);
      }
      checkSummon(h, p);
    } finally {
      previous.forEach((point, block) -> s.setBlock(point, block, 2));
    }
  }

  private static void checkSummon(GameTestHelper h, net.minecraft.server.level.ServerPlayer p) {
    var s = h.getLevel();
    p.addEffect(new MobEffectInstance(MobEffects.BAD_OMEN, 300, 0));
    var meat =
        new net.minecraftforge.event.entity.living.LivingEntityUseItemEvent.Finish(
            p, new ItemStack(Items.CHICKEN), 0, ItemStack.EMPTY);
    var chicken = EntityType.CHICKEN.create(s);
    var kill =
        new net.minecraftforge.event.entity.living.LivingDeathEvent(
            chicken, p.damageSources().playerAttack(p));
    List<UUID> existing = List.copyOf(RaidData.in(s).bosses.keySet());
    for (int i = 0; i < 5; i++) RaidEvents.ate(meat);
    for (int i = 0; i < 4; i++) RaidEvents.death(kill);
    h.assertTrue(RaidData.in(s).bosses.size() == existing.size(), "Spawned too early");
    h.assertTrue(
        p.getPersistentData()
                .getCompound(net.minecraft.world.entity.player.Player.PERSISTED_NBT_TAG)
                .getInt("ChickenzillaActions")
            == 9,
        "Personal counter");
    RaidEvents.death(kill);
    var added = new HashSet<>(RaidData.in(s).bosses.keySet());
    added.removeAll(existing);
    h.assertTrue(added.size() == 1, "Unexpected summon count " + added.size());
    var id = added.iterator().next();
    if (s.getEntity(id) instanceof Kaiju spawned) spawned.discard();
    h.succeed();
  }

  @GameTest(template = "arena", batch = "recovery", timeoutTicks = 50)
  public static void livingRecovery(GameTestHelper h) {
    var level = h.getLevel();
    Kaiju boss = h.spawnWithNoFreeWill(BOSS.get(), 12, 1, 12);
    var pig = h.spawnWithNoFreeWill(EntityType.PIG, 3, 1, 4);
    var zombie = h.spawnWithNoFreeWill(EntityType.ZOMBIE, 4, 1, 6);
    zombie.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
    var villager = h.spawnWithNoFreeWill(EntityType.VILLAGER, 18, 1, 19);
    var mini = h.spawnWithNoFreeWill(MINI.get(), 5, 1, 19);
    List<LivingEntity> mobs = List.of(pig, zombie, villager, mini);
    boss.setHealth(4100);
    boss.heal(40);
    h.assertTrue(boss.getHealth() == 4140, "Boss heal was blocked");
    for (LivingEntity e : mobs) {
      e.setNoGravity(true);
      e.setPos(e.getX(), e.getY() + 2, e.getZ());
      e.setHealth(4);
      e.heal(3);
      h.assertTrue(e.getHealth() == 4, "Ordinary heal: " + e);
    }
    pig.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 80, 5));
    h.runAtTickTime(
        4,
        () -> {
          h.assertTrue(boss.getHealth() == 4140, "Boss ceiling");
          boss.setHealth(4380);
          for (LivingEntity e : mobs) {
            h.assertTrue(
                e.getHealth() == 4,
                "Regen: " + e + " hp " + e.getHealth() + " hurt " + e.getLastDamageSource());
            e.setHealth(9);
          }
        });
    h.runAtTickTime(
        7,
        () -> {
          for (LivingEntity e : mobs)
            h.assertTrue(e.getHealth() == 4, "Direct heal: " + e + " " + e.getHealth());
          h.assertTrue(boss.getHealth() == 4380, "Boss direct HP update blocked");
          boss.setSecondsOnFire(2);
          boss.heal(50);
          h.assertTrue(boss.getHealth() == 4380, "Boss heal while burning");
          villager.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.TOTEM_OF_UNDYING));
          villager.hurt(villager.damageSources().generic(), 50);
          h.assertTrue(villager.isAlive() && villager.getHealth() == 1, "Mob totem");
          villager.heal(5);
          h.assertTrue(
              villager.getHealth() == 1 && villager.getAbsorptionAmount() > 0,
              "Totem or absorption");
        });
    h.runAtTickTime(
        12,
        () -> {
          h.assertTrue(villager.getHealth() == 1, "Totem regen");
          boss.discard();
          h.assertTrue(!RaidData.in(level).active(), "Unexpected remaining bosses");
          pig.heal(3);
          h.assertTrue(pig.getHealth() == 7, "Healing not restored at raid end");
          mobs.forEach(Entity::discard);
          h.succeed();
        });
  }

  @GameTest(template = "arena", batch = "cap", timeoutTicks = 40)
  public static void miniCap(GameTestHelper h) {
    var s = h.getLevel();
    var data = RaidData.in(s);
    h.assertTrue(data.freeSlots() == 20, "Unexpected initial slots " + data.freeSlots());
    var a = h.spawnWithNoFreeWill(BOSS.get(), 12, 1, 12);
    var b = h.spawnWithNoFreeWill(BOSS.get(), 12, 1, 12);
    a.minions(s, null);
    h.assertTrue(
        data.freeSlots() >= 10 && data.freeSlots() < 20, "First call slots " + data.freeSlots());
    b.minions(s, null);
    for (int i = 0; i < 5 && data.freeSlots() > 0; i++) a.minions(s, null);
    h.assertTrue(data.freeSlots() == 0, "Could not fill slots " + data.freeSlots());
    a.minions(s, null);
    var area = a.getBoundingBox().inflate(23);
    var live = s.getEntitiesOfClass(Mini.class, area, Entity::isAlive);
    h.assertTrue(live.size() == 20, "Count after 3 calls " + live.size());
    var extra = MINI.get().create(s);
    extra.moveTo(a.position());
    h.assertTrue(!s.addFreshEntity(extra), "Allowed 21st");
    var saved = RaidData.load(data.save(new CompoundTag()));
    h.assertTrue(
        saved.freeSlots() == 0
            && saved.accepts(live.get(0).getUUID())
            && !saved.accepts(extra.getUUID()),
        "Lost UUIDs on save/load");
    Mini unloaded = live.get(0);
    CompoundTag n = unloaded.saveWithoutId(new CompoundTag());
    unloaded.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
    h.assertTrue(data.freeSlots() == 0, "Unloading freed a slot");
    Mini reloaded = MINI.get().create(s);
    reloaded.load(n);
    h.assertTrue(s.addFreshEntity(reloaded) && data.freeSlots() == 0, "Double count on reload");
    live.get(1).kill();
    live.get(2).discard();
    live.get(3).discard();
    h.assertTrue(data.freeSlots() == 3, "3 slots expected, got " + data.freeSlots());
    b.minions(s, null);
    h.assertTrue(
        data.freeSlots() == 0
            && s.getEntitiesOfClass(Mini.class, area, Entity::isAlive).size() == 20,
        "Partial refill");
    s.getEntitiesOfClass(Mini.class, area).forEach(Entity::discard);
    a.discard();
    b.discard();
    h.assertTrue(data.freeSlots() == 20, "Removal cleanup");
    h.succeed();
  }

  @GameTest(template = "arena", batch = "opt_ray", timeoutTicks = 40)
  public static void diagonalRayAndImmunity(GameTestHelper h) {
    var s = h.getLevel();
    Kaiju boss = h.spawnWithNoFreeWill(BOSS.get(), 4, 1, 4);
    var nearPig = h.spawnWithNoFreeWill(EntityType.PIG, 10, 3, 10);
    var farPig = h.spawnWithNoFreeWill(EntityType.PIG, 18, 6, 18);
    var offAxisPig = h.spawnWithNoFreeWill(EntityType.PIG, 18, 1, 4);
    nearPig.setNoGravity(true);
    farPig.setNoGravity(true);
    offAxisPig.setNoGravity(true);

    final int[] immuneHurtCalls = {0};
    var immune =
        new net.minecraft.world.entity.animal.Pig(EntityType.PIG, s) {
          @Override
          public boolean hurt(net.minecraft.world.damagesource.DamageSource src, float amount) {
            immuneHurtCalls[0]++;
            return false;
          }
        };
    immune.setNoAi(true);
    immune.setNoGravity(true);
    immune.moveTo(nearPig.getX() + 2, nearPig.getY() + 0.85, nearPig.getZ() + 2, 0, 0);
    s.addFreshEntity(immune);

    h.runAtTickTime(
        4,
        () -> {
          Vec3 origin = nearPig.getBoundingBox().getCenter().subtract(6, 2.55, 6);
          Vec3 dir =
              farPig.getBoundingBox().getCenter().subtract(origin).normalize();
          AABB full = new AABB(origin, origin.add(dir.scale(HeatRay.LENGTH))).inflate(HeatRay.RADIUS);
          h.assertTrue(
              full.getXsize() * full.getYsize() * full.getZsize() > 80_000.0,
              "Expected sliced diagonal query path");
          HeatRay.fire(boss, s, origin, dir, 400);
          h.assertTrue(!nearPig.isAlive(), "Diagonal ray missed near target");
          h.assertTrue(!farPig.isAlive(), "Diagonal ray missed far target");
          h.assertTrue(offAxisPig.isAlive(), "Diagonal ray hit off-axis target");
          h.assertTrue(
              immuneHurtCalls[0] == 1,
              "Expected 1 hurt attempt on immune entity, got " + immuneHurtCalls[0]);
          offAxisPig.discard();
          immune.discard();
          boss.discard();
          h.succeed();
        });
  }

  @GameTest(template = "arena", batch = "opt_seed", timeoutTicks = 40)
  public static void preexistingRecoveryAndCulling(GameTestHelper h) {
    // Spawn living entity BEFORE the raid becomes active to verify one-time seed without getAllEntities spam.
    var earlyPig = h.spawnWithNoFreeWill(EntityType.PIG, 6, 3, 6);
    earlyPig.setNoGravity(true);
    earlyPig.setHealth(5);

    Kaiju boss = h.spawnWithNoFreeWill(BOSS.get(), 12, 1, 12);
    AABB cull = boss.getBoundingBoxForCulling();
    h.assertTrue(
        cull.getXsize() >= 50.0 && cull.getZsize() >= 50.0 && cull.getYsize() <= 34.0,
        "Unexpected culling box dimensions: " + cull);
    h.assertTrue(GPU_SKINNING.get(), "gpuSkinning should default to true");

    earlyPig.heal(4);
    h.assertTrue(earlyPig.getHealth() == 5, "Pre-existing mob ordinary heal was not blocked");
    earlyPig.setHealth(10);

    h.runAtTickTime(
        3,
        () -> {
          h.assertTrue(
              earlyPig.getHealth() == 5,
              "Pre-existing mob direct setHealth was not clamped: " + earlyPig.getHealth());
          boss.discard();
          earlyPig.heal(3);
          h.assertTrue(earlyPig.getHealth() == 8, "Healing not restored after boss removal");
          earlyPig.discard();
          h.succeed();
        });
  }
}
