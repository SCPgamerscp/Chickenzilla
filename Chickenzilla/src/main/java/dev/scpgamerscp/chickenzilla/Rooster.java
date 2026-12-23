package dev.scpgamerscp.chickenzilla;

import net.minecraft.network.syncher.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.level.Level;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.core.animation.*;
import software.bernie.geckolib.util.GeckoLibUtil;

abstract class Rooster extends PathfinderMob implements GeoEntity {
  enum Move {
    IDLE("idle", 0),
    WALK("walk", 0),
    STOMP("stomp", 44),
    TAIL("attack_tail", 52),
    PECK("attack_peck", 34),
    EGGS("attack_claw", 32),
    ROAR("roar", 70),
    STORM("storm", 64),
    DIVE("dive", 52),
    CALL("roar", 70),
    CHARGE("charge", 38),
    WARN("windup", 39),
    RAY("firing", 400),
    REST("release", 15),
    REVIVE("revive", 100),
    DAWN("roar", 70),
    DEATH("death", 80);
    final RawAnimation clip;
    final int duration;

    Move(String key, int duration) {
      String name = "animation.kaiju_rooster." + key;
      this.duration = duration;
      clip =
          (duration == 0 || key.equals("firing"))
              ? RawAnimation.begin().thenLoop(name)
              : RawAnimation.begin().thenPlayAndHold(name);
    }
  }

  private static final EntityDataAccessor<Integer> MOTION =
      SynchedEntityData.defineId(Rooster.class, EntityDataSerializers.INT);
  private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);

  protected Rooster(EntityType<? extends PathfinderMob> type, Level level) {
    super(type, level);
  }

  @Override
  protected void defineSynchedData() {
    super.defineSynchedData();
    entityData.define(MOTION, 0);
  }

  Move moveState() {
    return Move.values()[entityData.get(MOTION)];
  }

  void motion(Move move) {
    entityData.set(MOTION, move.ordinal());
  }

  double rate(Move move) {
    return 1;
  }

  @Override
  public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
    controllers.add(
        new AnimationController<Rooster>(
            this,
            "main",
            0,
            state -> {
              Move action = isDeadOrDying() ? Move.DEATH : moveState();
              if (action == Move.IDLE && state.isMoving()) action = Move.WALK;
              state.getController().setAnimationSpeed(rate(action));
              return state.setAndContinue(action.clip);
            }));
  }

  @Override
  public AnimatableInstanceCache getAnimatableInstanceCache() {
    return cache;
  }

  static boolean enemy(LivingEntity other) {
    return other != null
        && other.isAlive()
        && !(other instanceof Rooster)
        && !other.isSpectator()
        && !(other instanceof net.minecraft.world.entity.player.Player p && p.isCreative());
  }

  @Override
  public boolean isAlliedTo(Entity other) {
    return other instanceof Rooster || super.isAlliedTo(other);
  }
}
