package dev.scpgamerscp.chickenzilla;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.projectile.ThrowableItemProjectile;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.*;
import net.minecraftforge.network.NetworkHooks;

/** Uses visual and sound events only. No Explosion and no block updates. */
public final class Volley extends ThrowableItemProjectile {
  private float damage = 30;

  public Volley(EntityType<? extends Volley> type, Level level) {
    super(type, level);
  }

  static void launch(Kaiju owner, Item item, Vec3 origin, Vec3 velocity, float power) {
    Volley v = new Volley(Chickenzilla.SHOT.get(), owner.level());
    v.setOwner(owner);
    v.setItem(new ItemStack(item));
    v.damage = power;
    v.setPos(origin);
    v.setDeltaMovement(velocity);
    owner.level().addFreshEntity(v);
  }

  @Override
  protected Item getDefaultItem() {
    return Items.EGG;
  }

  boolean feather() {
    return getItem().is(Items.FEATHER);
  }

  boolean vortex() {
    return getItem().is(Items.WHITE_DYE);
  }

  @Override
  protected float getGravity() {
    return feather() || vortex() ? 0 : .065F;
  }

  @Override
  protected boolean canHitEntity(Entity entity) {
    return !vortex()
        && entity instanceof LivingEntity l
        && Rooster.enemy(l)
        && super.canHitEntity(entity);
  }

  @Override
  public Packet<ClientGamePacketListener> getAddEntityPacket() {
    return NetworkHooks.getEntitySpawningPacket(this);
  }

  @Override
  public void tick() {
    if (vortex()) noPhysics = true;
    super.tick();
    if (isRemoved()) return;
    if (tickCount > (vortex() ? 82 : 120)) {
      discard();
      return;
    }
    if (level().isClientSide) {
      if (vortex()) {
        for (int i = 0; i < 12; i++) {
          double a = tickCount * .48 + i * 1.37, r = .7 + i * .19;
          level()
              .addParticle(
                  ParticleTypes.CLOUD,
                  getX() + Math.cos(a) * r,
                  getY() + i * .62,
                  getZ() + Math.sin(a) * r,
                  0,
                  .07,
                  0);
        }
      } else
        level()
            .addParticle(
                feather() ? ParticleTypes.CRIT : ParticleTypes.FLAME,
                getX(),
                getY(),
                getZ(),
                0,
                0,
                0);
    } else if (vortex() && tickCount % 8 == 0) {
      for (LivingEntity l :
          level()
              .getEntitiesOfClass(
                  LivingEntity.class,
                  getBoundingBox().inflate(3, 0, 3).expandTowards(0, 9, 0),
                  Rooster::enemy)) strike(l, true);
    }
  }

  private void strike(LivingEntity l, boolean air) {
    l.hurt(damageSources().thrown(this, getOwner()), damage);
    if (air) {
      if (l instanceof net.minecraft.world.entity.player.Player p && p.isFallFlying())
        p.stopFallFlying();
      Vec3 v = l.getDeltaMovement();
      l.setDeltaMovement(v.x * .25, Math.min(v.y, -1.7), v.z * .25);
      l.hurtMarked = true;
    }
  }

  @Override
  protected void onHit(HitResult hit) {
    if (!(level() instanceof ServerLevel s) || vortex()) return;
    if (feather()) {
      if (hit instanceof EntityHitResult e && e.getEntity() instanceof LivingEntity l)
        strike(l, true);
      s.sendParticles(ParticleTypes.POOF, getX(), getY(), getZ(), 3, .15, .15, .15, .02);
    } else {
      Vec3 pos = hit.getLocation();
      s.sendParticles(ParticleTypes.EXPLOSION_EMITTER, pos.x, pos.y, pos.z, 1, 0, 0, 0, 0);
      s.playSound(
          null,
          blockPosition(),
          SoundEvents.GENERIC_EXPLODE,
          SoundSource.HOSTILE,
          1.7F,
          .8F + random.nextFloat() * .35F);
      for (LivingEntity l :
          s.getEntitiesOfClass(LivingEntity.class, new AABB(pos, pos).inflate(5), Rooster::enemy))
        if (l.getBoundingBox().distanceToSqr(pos) <= 25) strike(l, false);
    }
    discard();
  }

  @Override
  public void addAdditionalSaveData(CompoundTag n) {
    super.addAdditionalSaveData(n);
    n.putFloat("Power", damage);
  }

  @Override
  public void readAdditionalSaveData(CompoundTag n) {
    super.readAdditionalSaveData(n);
    damage = n.getFloat("Power");
  }
}
