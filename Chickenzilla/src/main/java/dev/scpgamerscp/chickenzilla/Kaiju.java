package dev.scpgamerscp.chickenzilla;

import static dev.scpgamerscp.chickenzilla.Chickenzilla.*;

import java.util.*;
import net.minecraft.core.*;
import net.minecraft.core.particles.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.*;
import net.minecraft.server.level.*;
import net.minecraft.sounds.*;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.*;
import net.minecraft.world.damagesource.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.*;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.*;

public final class Kaiju extends Rooster {
  static final EntityDataAccessor<Boolean> SECOND =
      SynchedEntityData.defineId(Kaiju.class, EntityDataSerializers.BOOLEAN);
  static final EntityDataAccessor<Integer> WARN_TIME =
      SynchedEntityData.defineId(Kaiju.class, EntityDataSerializers.INT);
  private final ServerBossEvent bar =
      new ServerBossEvent(
          getDisplayName(), BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.NOTCHED_10);
  private final Set<UUID> struck = new HashSet<>();
  private int elapsed, delay = 20, rotation, cooldown, regen, age2, nextRepathTick;
  private Vec3 facing = new Vec3(0, 0, 1), aim = facing, navGoal;
  private boolean dawnPending, landed;
  private UUID attacker, navTarget;
  private static final Move[] NORMAL = {
    Move.PECK, Move.STOMP, Move.EGGS, Move.TAIL, Move.STORM, Move.ROAR, Move.CALL, Move.DIVE
  };
  private static final Move[] ANGRY = {
    Move.CHARGE,
    Move.STOMP,
    Move.TAIL,
    Move.STORM,
    Move.CALL,
    Move.PECK,
    Move.EGGS,
    Move.DIVE,
    Move.ROAR
  };

  public Kaiju(EntityType<? extends Kaiju> type, Level level) {
    super(type, level);
    setPersistenceRequired();
    setMaxUpStep(2.5F);
  }

  static AttributeSupplier.Builder attributes() {
    return Mob.createMobAttributes()
        .add(Attributes.MAX_HEALTH, 5000)
        .add(Attributes.ARMOR, 60)
        .add(Attributes.ATTACK_DAMAGE, 60)
        .add(Attributes.KNOCKBACK_RESISTANCE, 1)
        .add(Attributes.FOLLOW_RANGE, 200)
        .add(Attributes.MOVEMENT_SPEED, .22);
  }

  @Override
  protected void defineSynchedData() {
    super.defineSynchedData();
    entityData.define(SECOND, false);
    entityData.define(WARN_TIME, MOVIE_TICKS);
  }

  boolean second() {
    return entityData.get(SECOND);
  }

  boolean reviving() {
    return moveState() == Move.REVIVE;
  }

  @Override
  double rate(Move m) {
    return switch (m) {
      case WARN -> 39.0 / entityData.get(WARN_TIME);
      case REVIVE, RAY, DEATH, REST, DAWN -> 1;
      default -> second() ? 1.5 : 1;
    };
  }

  @Override
  public boolean removeWhenFarAway(double d) {
    return false;
  }

  @Override
  public boolean isPushable() {
    return false;
  }

  @Override
  public boolean causeFallDamage(float a, float b, DamageSource s) {
    return false;
  }

  @Override
  public boolean canChangeDimensions() {
    return false;
  }

  @Override
  public AABB getBoundingBoxForCulling() {
    return getBoundingBox().inflate(21, 5, 21);
  }

  @Override
  public boolean isAlive() {
    return super.isAlive() || (!isRemoved() && reviving());
  }

  @Override
  public boolean isDeadOrDying() {
    return super.isDeadOrDying() && !reviving();
  }

  @Override
  protected boolean isImmobile() {
    return reviving() || super.isImmobile();
  }

  @Override
  public void heal(float value) {
    if (!reviving() && !isOnFire()) super.heal(value);
  }

  @Override
  public void setHealth(float hp) {
    super.setHealth(reviving() ? 0 : hp);
  }

  // Use the vanilla modifier order without its global range clamp, only on this mob.
  @Override
  public double getAttributeValue(Attribute attr) {
    if (attr != Attributes.MAX_HEALTH && attr != Attributes.ARMOR)
      return super.getAttributeValue(attr);
    AttributeInstance a = getAttribute(attr);
    if (a == null) return super.getAttributeValue(attr);
    double base = a.getBaseValue();
    for (AttributeModifier m : a.getModifiers(AttributeModifier.Operation.ADDITION))
      base += m.getAmount();
    double v = base;
    for (AttributeModifier m : a.getModifiers(AttributeModifier.Operation.MULTIPLY_BASE))
      v += base * m.getAmount();
    for (AttributeModifier m : a.getModifiers(AttributeModifier.Operation.MULTIPLY_TOTAL))
      v *= 1 + m.getAmount();
    return Math.max(attr == Attributes.MAX_HEALTH ? 1 : 0, v);
  }

  @Override
  protected float getDamageAfterArmorAbsorb(DamageSource source, float damage) {
    if (source.is(DamageTypeTags.BYPASSES_ARMOR)) return damage;
    double armor = getAttributeValue(Attributes.ARMOR);
    double protection =
        Math.max(
            .2 * armor, armor - damage / (2 + getAttributeValue(Attributes.ARMOR_TOUGHNESS) * .25));
    return (float) (damage * (protection <= 20 ? 1 - protection / 25 : 5 / (protection + 5)));
  }

  @Override
  public boolean hurt(DamageSource s, float amount) {
    if (reviving()) return false;
    boolean result = super.hurt(s, amount);
    if (result && s.getEntity() instanceof LivingEntity l && enemy(l) && l != this) {
      attacker = l.getUUID();
      setTarget(l);
    }
    return result;
  }

  @Override
  public void die(DamageSource source) {
    if (reviving()) return;
    if (!second() && !source.is(DamageTypes.GENERIC_KILL)) {
      start(Move.REVIVE);
      super.setHealth(0);
      deathTime = 0;
      bar.setProgress(0);
      getNavigation().stop();
      setDeltaMovement(Vec3.ZERO);
      return;
    }
    super.die(source);
  }

  @Override
  protected void tickDeath() {
    if (!reviving() && ++deathTime >= 82 && !level().isClientSide) {
      level().broadcastEntityEvent(this, (byte) 60);
      remove(RemovalReason.KILLED);
    }
  }

  @Override
  protected void dropCustomDeathLoot(DamageSource source, int looting, boolean hit) {
    super.dropCustomDeathLoot(source, looting, hit);
    if (!second()) return;
    for (int i = 0; i < 10; i++) {
      ItemStack box = new ItemStack(Items.SHULKER_BOX);
      NonNullList<ItemStack> items = NonNullList.withSize(27, ItemStack.EMPTY);
      for (int j = 0; j < 27; j++) items.set(j, new ItemStack(CHICKEN.get(), 64));
      CompoundTag tag = ContainerHelper.saveAllItems(new CompoundTag(), items);
      BlockItem.setBlockEntityData(box, BlockEntityType.SHULKER_BOX, tag);
      spawnAtLocation(box, 1F);
    }
  }

  private void phaseTwo() {
    entityData.set(SECOND, true);
    motion(Move.IDLE);
    elapsed = 0;
    age2 = 0;
    delay = 12;
    getAttribute(Attributes.ATTACK_DAMAGE).setBaseValue(90);
    getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(.32);
    setHealth(getMaxHealth());
    deathTime = 0;
    invulnerableTime = 0;
    wave(32, 0, 4.3, 1.2);
    sound(ROAR.get(), 1, 1.0F);
    particles(ParticleTypes.FLAME, position().add(0, 10, 0), 240, 5, 7, .4);
  }

  @Override
  public void tick() {
    super.tick();
    if (!(level() instanceof ServerLevel s) || !isAlive()) return;
    RaidData.in(s).remember(this);
    if (cooldown > 0) cooldown--;
    if (second()) age2++;
    if (!reviving() && !isOnFire()) {
      if (++regen >= 20) {
        regen = 0;
        heal(200);
      }
    } else regen = 0;
    if (reviving()) {
      if (++elapsed == 65) sound(ROAR.get(), 1.2F, .64F);
      if (elapsed >= 100) phaseTwo();
    }
    updateBar(s);
  }

  private void updateBar(ServerLevel level) {
    bar.setProgress(Mth.clamp(getHealth() / getMaxHealth(), 0F, 1F));
    bar.setColor(second() ? BossEvent.BossBarColor.PURPLE : BossEvent.BossBarColor.RED);
    if (tickCount % 5 != 1) return;
    bar.setName(getDisplayName().copy().append(second() ? "  II" : "  I"));
    double range = RANGE.get();
    for (ServerPlayer p : List.copyOf(bar.getPlayers())) {
      if (p.isRemoved() || p.level() != level || p.distanceToSqr(this) > range * range) {
        bar.removePlayer(p);
        if (!p.isRemoved()) RaidNetwork.cue(p, RaidNetwork.CLEAR, getId(), 0, 0);
      }
    }
    for (ServerPlayer p : level.players())
      if (p.distanceToSqr(this) <= range * range) {
        boolean fresh = !bar.getPlayers().contains(p);
        if (fresh) bar.addPlayer(p);
        if (fresh || tickCount % 20 == 1) RaidNetwork.cue(p, RaidNetwork.BAR, getId(), 50, 0);
      }
  }

  void clearAudience() {
    for (ServerPlayer p : bar.getPlayers())
      if (!p.isRemoved()) RaidNetwork.cue(p, RaidNetwork.CLEAR, getId(), 0, 0);
    bar.removeAllPlayers();
    stopRay();
  }

  private void stopRay() {
    if (level() instanceof ServerLevel s)
      for (ServerPlayer p : s.players()) RaidNetwork.cue(p, RaidNetwork.STOP_RAY, getId(), 0, 0);
  }

  void dawn() {
    sound(CROW.get(), 1F, 1F);
    dawnPending = true;
  }

  private void sound(SoundEvent sound, float volume, float pitch) {
    level()
        .playSound(
            null, getX(), getY() + 10, getZ(), sound, SoundSource.HOSTILE, volume * 9, pitch);
  }

  private void particles(
      ParticleOptions type, Vec3 spot, int count, double width, double height, double speed) {
    ((ServerLevel) level())
        .sendParticles(type, spot.x, spot.y, spot.z, count, width, height, width, speed);
  }

  private void face(Vec3 horizontal) {
    if (horizontal.horizontalDistanceSqr() < 1e-6) return;
    facing = new Vec3(horizontal.x, 0, horizontal.z).normalize();
    float angle = (float) Math.toDegrees(Math.atan2(-facing.x, facing.z));
    setYRot(angle);
    setYBodyRot(angle);
    setYHeadRot(angle);
  }

  private LivingEntity choose(ServerLevel s) {
    if (attacker != null) {
      if (s.getEntity(attacker) instanceof LivingEntity l
          && enemy(l)
          && l.distanceToSqr(this) < 200 * 200) return l;
      attacker = null;
    }
    if (enemy(getTarget())
        && getTarget().level() == s
        && getTarget().distanceToSqr(this) < 200 * 200) return getTarget();
    return s.getNearestPlayer(getX(), getY(), getZ(), 200, true);
  }

  @Override
  protected void customServerAiStep() {
    super.customServerAiStep();
    if (reviving() || !isAlive()) return;
    ServerLevel s = (ServerLevel) level();
    LivingEntity target = choose(s);
    if (!enemy(target)) target = null;
    if (target != getTarget()) setTarget(target);
    if (moveState() != Move.IDLE) {
      act(s, target);
      return;
    }
    if (dawnPending) {
      dawnPending = false;
      start(Move.DAWN);
      return;
    }
    if (target == null) {
      stopNav();
      return;
    }
    Vec3 offset = target.position().subtract(position());
    face(offset);
    double distance = offset.horizontalDistance();
    if (distance <= 7) {
      stopNav();
    } else if (shouldRepath(target, distance)) {
      navTarget = target.getUUID();
      navGoal = target.position();
      boolean found = getNavigation().moveTo(target, 1.0);
      int baseInterval = distance > 64 ? 25 : (distance > 32 ? 15 : 10);
      nextRepathTick = tickCount + (found ? baseInterval : Math.max(20, baseInterval + 10));
    }
    if (delay > 0) {
      delay--;
      return;
    }
    if (second() && cooldown <= 0 && age2 >= 160) {
      start(Move.WARN);
      return;
    }
    Move[] pattern = second() ? ANGRY : NORMAL;
    for (int i = 0; i < pattern.length; i++) {
      Move next = pattern[Math.floorMod(rotation++, pattern.length)];
      if (distance > 15
          && (next == Move.STOMP || next == Move.PECK || next == Move.TAIL || next == Move.ROAR))
        continue;
      if (next == Move.TAIL && distance < 18 && offset.horizontalDistanceSqr() > 0)
        face(offset.scale(-1));
      start(next);
      return;
    }
  }

  private boolean shouldRepath(LivingEntity target, double distance) {
    if (tickCount < nextRepathTick) return false;
    if (getNavigation().isDone() || navGoal == null || !target.getUUID().equals(navTarget))
      return true;
    double threshold = distance > 48 ? 16.0 : 4.0;
    return target.position().distanceToSqr(navGoal) >= threshold;
  }

  private void stopNav() {
    getNavigation().stop();
    navGoal = null;
    navTarget = null;
  }

  void start(Move action) {
    motion(action);
    elapsed = 0;
    struck.clear();
    landed = false;
    stopNav();
    if (action == Move.WARN) {
      entityData.set(WARN_TIME, warningLength(WARNING.get(), UPGRADE_TIMING.get()));
      aim = facing;
      warn((ServerLevel) level());
    }
    if (action == Move.RAY) cooldown = HeatRay.COOLDOWN;
  }

  private void warn(ServerLevel s) {
    int duration = entityData.get(WARN_TIME);
    for (ServerPlayer p : s.players())
      if (p.distanceToSqr(this) <= 256 * 256)
        RaidNetwork.cue(p, RaidNetwork.PREPARE, getId(), duration - elapsed, duration);
  }

  private void act(ServerLevel s, LivingEntity target) {
    Move a = moveState();
    double speed = rate(a);
    int prev = (int) (elapsed * speed), t = (int) (++elapsed * speed);
    float power = (float) getAttributeValue(Attributes.ATTACK_DAMAGE);
    face(facing);
    switch (a) {
      case WARN -> {
        if (target != null) {
          face(target.position().subtract(position()));
          aim = target.getBoundingBox().getCenter().subtract(mouth()).normalize();
        }
        if (elapsed % 10 == 0 && elapsed < entityData.get(WARN_TIME)) warn(s);
        particles(ParticleTypes.LAVA, mouth(), 3, 1, 1, .04);
        if (elapsed >= entityData.get(WARN_TIME)) {
          start(Move.RAY);
          return;
        }
      }
      case RAY -> {
        if (target != null)
          aim = HeatRay.turn(aim, target.getBoundingBox().getCenter().subtract(mouth()));
        face(aim);
        HeatRay.fire(this, s, mouth(), aim, HeatRay.DURATION - elapsed + 1);
        if (elapsed >= HeatRay.DURATION) {
          stopRay();
          start(Move.REST);
          return;
        }
      }
      case PECK -> {
        if (prev < 15
            && t >= 15
            && target != null
            && distanceToSqr(target) < 15 * 15
            && inFront(target) > .38) deal(target, power);
      }
      case STOMP -> {
        if (prev < 20 && t >= 20) wave(11, power, 1, .5);
      }
      case TAIL -> {
        if (t >= 20 && t <= 32)
          for (LivingEntity l : near(22, 9))
            if (inFront(l) < .5 && struck.add(l.getUUID())) {
              deal(l, power);
              pushOut(l, 3.2, .85);
            }
      }
      case ROAR, DAWN, CALL -> {
        if (prev < 22 && t >= 22 && a != Move.DAWN) {
          sound(ROAR.get(), 1F, a == Move.CALL ? 1.18F : .9F);
          if (a == Move.CALL) minions(s, target);
          else wave(28, 0, 3, .8);
        }
      }
      case EGGS -> {
        if (t >= 6 && t <= 29 && target != null) {
          Vec3 dst = target.position().add(random.triangle(0, 13), 0, random.triangle(0, 13));
          Vec3 src = position().add(0, 15, 0).add(facing.scale(3));
          // 37 steps of projectile drag, then gravity. The initial velocity points upward.
          double travel = (1 - Math.pow(.99, 37)) / .01;
          Vec3 v = dst.subtract(src).add(0, 6.5 * (37 - travel), 0).scale(1 / travel);
          Volley.launch(this, Items.EGG, src, v, power);
        }
      }
      case STORM -> {
        if ((t / 6) > (prev / 6) && t >= 12 && t <= 54) storm(target, power, t);
      }
      case DIVE -> dive(target, prev, t, power);
      case CHARGE -> {
        if (t >= 10 && t < 32) {
          setDeltaMovement(facing.scale(2.6).add(0, getDeltaMovement().y, 0));
          for (LivingEntity l : near(7.5, 18))
            if (struck.add(l.getUUID())) {
              deal(l, power);
              pushOut(l, 2.5, .95);
            }
          particles(ParticleTypes.CLOUD, position(), 18, 3, .45, .2);
        } else if (t >= 32) setDeltaMovement(0, getDeltaMovement().y, 0);
      }
      default -> {}
    }
    if (t >= a.duration && (a != Move.DIVE || landed || elapsed > 100)) {
      motion(Move.IDLE);
      elapsed = 0;
      delay = second() ? 10 : 18;
    }
  }

  private Vec3 mouth() {
    return position().add(0, 11.65, 0).add(facing.scale(8.8));
  }

  private void dive(LivingEntity target, int prev, int t, float power) {
    if (prev < 10 && t >= 10) {
      double distance =
          target == null ? 0 : target.position().subtract(position()).horizontalDistance();
      setDeltaMovement(facing.scale(Math.min(1.8, distance / 11)).add(0, 1.48, 0));
      hasImpulse = true;
    }
    if (t >= 18 && !landed && (onGround() || isInWater())) {
      landed = true;
      wave(24, power, 2.1, 1.1);
    }
  }

  private void storm(LivingEntity target, float power, int time) {
    Vec3 center = position().add(0, 11, 0);
    for (int i = 0; i < 18; i++) {
      double a = i * Math.PI / 9 + time * .047;
      Vec3 dir = new Vec3(Math.sin(a), random.nextDouble() * .48 - .32, Math.cos(a)).normalize();
      Volley.launch(this, Items.FEATHER, center, dir.scale(1.65), power * .5F);
    }
    if (target != null) {
      Vec3 lead = target.getEyePosition().add(target.getDeltaMovement().scale(5));
      for (int i = -2; i <= 2; i++)
        Volley.launch(
            this,
            Items.FEATHER,
            center,
            lead.subtract(center).normalize().yRot(i * .06F).scale(2.6),
            power * .5F);
    }
    if (time < 18)
      for (int j = -2; j <= 2; j++)
        Volley.launch(
            this,
            Items.WHITE_DYE,
            position().add(0, .3, 0),
            facing.yRot(j * .65F).scale(.77),
            power * .5F);
  }

  void minions(ServerLevel s, LivingEntity target) {
    int count = Math.min(10, RaidData.in(s).freeSlots());
    for (int i = 0; i < count; i++) {
      Mini m = MINI.get().create(s);
      if (m == null) continue;
      for (int n = 0; n < 8; n++) {
        double a = i * Math.PI * .2 + n * .3, r = 8 + n;
        double x = getX() + r * Math.cos(a), z = getZ() + r * Math.sin(a);
        int y = s.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, Mth.floor(x), Mth.floor(z));
        if (Math.abs(y - getY()) > 15) y = getBlockY();
        m.moveTo(x, y, z, getYRot(), 0);
        if (!s.noCollision(m)) continue;
        m.setTarget(target);
        if (!s.addFreshEntity(m)) break;
        particles(ParticleTypes.POOF, m.position(), 12, .3, .8, .12);
        break;
      }
    }
  }

  private List<LivingEntity> near(double radius, double height) {
    return level()
        .getEntitiesOfClass(
            LivingEntity.class,
            new AABB(position(), position()).inflate(radius, height, radius),
            l ->
                enemy(l)
                    && l.position().subtract(position()).horizontalDistanceSqr()
                        <= radius * radius);
  }

  private double inFront(LivingEntity l) {
    Vec3 d = l.position().subtract(position());
    return d.horizontalDistanceSqr() < .01 ? 1 : facing.dot(d) / d.horizontalDistance();
  }

  private void deal(LivingEntity l, float amount) {
    l.hurt(damageSources().mobAttack(this), amount);
  }

  private void pushOut(LivingEntity l, double power, double up) {
    Vec3 d = l.position().subtract(position()).multiply(1, 0, 1).normalize();
    l.push(d.x * power, up, d.z * power);
    l.hurtMarked = true;
  }

  private void wave(double radius, float damage, double power, double up) {
    for (LivingEntity l : near(radius, damage > 0 ? 8 : 28)) {
      if (damage > 0) deal(l, damage);
      pushOut(l, power, up);
    }
    for (int i = 0; i < 48; i++) {
      double a = i * Math.PI / 24;
      particles(
          ParticleTypes.CLOUD,
          position().add(Math.cos(a) * radius, .5, Math.sin(a) * radius),
          3,
          .4,
          .2,
          .1);
    }
    sound(SoundEvents.GENERIC_EXPLODE, .65F, .65F);
  }

  @Override
  public void addAdditionalSaveData(CompoundTag n) {
    super.addAdditionalSaveData(n);
    n.putBoolean("PhaseTwo", second());
    n.putString("Motion", moveState().name());
    n.putInt("ActionAge", elapsed);
    n.putInt("Next", delay);
    n.putInt("Pattern", rotation);
    n.putInt("LaserCooldown", cooldown);
    n.putInt("PhaseAge", age2);
    n.putInt("WarnTime", entityData.get(WARN_TIME));
    n.putDouble("AimX", aim.x);
    n.putDouble("AimY", aim.y);
    n.putDouble("AimZ", aim.z);
    n.putDouble("FaceX", facing.x);
    n.putDouble("FaceZ", facing.z);
    if (attacker != null) n.putUUID("Attacker", attacker);
  }

  @Override
  public void readAdditionalSaveData(CompoundTag n) {
    super.readAdditionalSaveData(n);
    entityData.set(SECOND, n.getBoolean("PhaseTwo"));
    if (n.contains("WarnTime"))
      entityData.set(WARN_TIME, Mth.clamp(n.getInt("WarnTime"), 20, 1200));
    try {
      motion(Move.valueOf(n.getString("Motion")));
    } catch (IllegalArgumentException ignored) {
      motion(Move.IDLE);
    }
    elapsed = n.getInt("ActionAge");
    delay = n.getInt("Next");
    rotation = n.getInt("Pattern");
    cooldown = n.getInt("LaserCooldown");
    age2 = n.getInt("PhaseAge");
    if (n.hasUUID("Attacker")) attacker = n.getUUID("Attacker");
    if (n.contains("AimX"))
      aim = new Vec3(n.getDouble("AimX"), n.getDouble("AimY"), n.getDouble("AimZ")).normalize();
    if (n.contains("FaceX")) face(new Vec3(n.getDouble("FaceX"), 0, n.getDouble("FaceZ")));
    if (second()) {
      getAttribute(Attributes.ATTACK_DAMAGE).setBaseValue(90);
      getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(.32);
    }
  }
}
