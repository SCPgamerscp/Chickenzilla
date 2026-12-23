package dev.scpgamerscp.chickenzilla;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.*;
import net.minecraft.world.entity.ai.goal.*;
import net.minecraft.world.entity.ai.goal.target.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

public final class Mini extends Rooster {
  int attackTime;

  public Mini(EntityType<? extends Mini> type, Level level) {
    super(type, level);
  }

  @Override
  public void onAddedToWorld() {
    super.onAddedToWorld();
    // Register successful spawns only. The join event checks capacity first.
    if (isAlive() && level() instanceof ServerLevel s) {
      RaidData.in(s).rememberMini(getUUID());
      ensureResistance();
    }
  }

  private void ensureResistance() {
    MobEffectInstance current = getEffect(MobEffects.DAMAGE_RESISTANCE);
    if (current == null || current.getAmplifier() < 3)
      addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, -1, 3, false, false, true));
  }

  static AttributeSupplier.Builder attributes() {
    return Mob.createMobAttributes()
        .add(Attributes.MAX_HEALTH, 40)
        .add(Attributes.ARMOR, 0)
        .add(Attributes.ATTACK_DAMAGE, 10)
        .add(Attributes.FOLLOW_RANGE, 64)
        .add(Attributes.MOVEMENT_SPEED, .33);
  }

  @Override
  protected void registerGoals() {
    goalSelector.addGoal(0, new FloatGoal(this));
    goalSelector.addGoal(1, new MeleeAttackGoal(this, 1.1, true));
    goalSelector.addGoal(2, new WaterAvoidingRandomStrollGoal(this, 1));
    goalSelector.addGoal(3, new LookAtPlayerGoal(this, Player.class, 16));
    targetSelector.addGoal(1, new HurtByTargetGoal(this, Rooster.class));
    targetSelector.addGoal(2, new NearestAttackableTargetGoal<>(this, Player.class, true));
  }

  @Override
  public boolean doHurtTarget(Entity other) {
    motion(Move.PECK);
    attackTime = 16;
    return super.doHurtTarget(other);
  }

  @Override
  double rate(Move move) {
    return move == Move.PECK ? 2.2 : 1.6;
  }

  @Override
  public void tick() {
    super.tick();
    if (level().isClientSide || !isAlive()) return;
    if (attackTime > 0 && --attackTime == 0) motion(Move.IDLE);
    if (tickCount == 1 || tickCount % 20 == 0) ensureResistance();
  }

  @Override
  protected void dropCustomDeathLoot(DamageSource source, int looting, boolean hit) {
    super.dropCustomDeathLoot(source, looting, hit);
    spawnAtLocation(
        random.nextFloat() < .9F ? Items.COOKED_CHICKEN : Items.CHICKEN, 1 + random.nextInt(2));
  }
}
