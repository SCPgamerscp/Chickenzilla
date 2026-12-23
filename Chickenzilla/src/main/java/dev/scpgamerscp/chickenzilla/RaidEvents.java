package dev.scpgamerscp.chickenzilla;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.*;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.*;
import net.minecraftforge.event.entity.living.*;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.*;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

@Mod.EventBusSubscriber(modid = Chickenzilla.ID)
public final class RaidEvents {
  private static final String COUNT = "ChickenzillaActions";
  private static final Set<ServerPlayer> notified = Collections.newSetFromMap(new WeakHashMap<>());
  static boolean clientActive;

  @SubscribeEvent
  public static void trample(net.minecraftforge.event.level.BlockEvent.FarmlandTrampleEvent e) {
    if (e.getEntity() instanceof Rooster) e.setCanceled(true);
  }

  static boolean active(Player p) {
    return p.level() instanceof ServerLevel s ? RaidData.in(s).active() : clientActive;
  }

  static boolean meat(ItemStack stack) {
    if (stack.isEmpty() || !stack.isEdible()) return false;
    ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
    return id != null
        && (id.toString().contains("chicken")
            || Chickenzilla.FOODS.get().contains(id.toString())
            || stack.getTags().anyMatch(t -> t.location().toString().contains("chicken")));
  }

  @SubscribeEvent(priority = EventPriority.LOWEST)
  public static void join(EntityJoinLevelEvent event) {
    if (!(event.getLevel() instanceof ServerLevel s)
        || !(event.getEntity() instanceof LivingEntity entity)
        || !entity.isAlive()) return;
    RaidData data = RaidData.in(s);
    if (entity instanceof Mini && !data.accepts(entity.getUUID())) {
      event.setCanceled(true);
      return;
    }
    if (entity instanceof Kaiju k) data.remember(k);
    if (data.active()) data.checkHealth(entity);
  }

  @SubscribeEvent
  public static void leave(EntityLeaveLevelEvent event) {
    if (!(event.getLevel() instanceof ServerLevel s)
        || !(event.getEntity() instanceof LivingEntity entity)) return;
    RaidData data = RaidData.in(s);
    data.unwatch(entity);
    var reason = entity.getRemovalReason();
    boolean removed =
        reason != null
            && (reason.shouldDestroy() || reason == Entity.RemovalReason.CHANGED_DIMENSION);
    if (entity instanceof Mini && removed) data.forgetMini(entity.getUUID());
    if (entity instanceof Kaiju k) {
      k.clearAudience();
      if (removed) data.forget(k);
      else if (k.isAlive()) data.remember(k);
    }
  }

  @SubscribeEvent(priority = EventPriority.LOWEST)
  public static void level(TickEvent.LevelTickEvent e) {
    if (e.phase != TickEvent.Phase.END || !(e.level instanceof ServerLevel s)) return;
    RaidData data = RaidData.in(s);
    if (!data.active()) return;
    data.enforceHealthLimits(s);
    if (s.isRaining() || s.isThundering() || s.getGameTime() % 40 == 0)
      s.setWeatherParameters(60, 0, false, false);
    if (Math.floorMod(s.getDayTime(), 24000L) >= 13000) {
      s.setDayTime(s.getDayTime() - Math.floorMod(s.getDayTime(), 24000L) + 25000L);
      for (UUID id : data.bosses.keySet()) if (s.getEntity(id) instanceof Kaiju k) k.dawn();
    }
  }

  @SubscribeEvent(priority = EventPriority.LOWEST)
  public static void death(LivingDeathEvent e) {
    if (e.getEntity() instanceof Mini m && m.level() instanceof ServerLevel s)
      RaidData.in(s).forgetMini(m.getUUID());
    if (e.getEntity() instanceof Kaiju k && k.level() instanceof ServerLevel s) {
      RaidData.in(s).forget(k);
      k.clearAudience();
    }
    if (!(e.getSource().getEntity() instanceof ServerPlayer p)) return;
    EntityType<?> type = e.getEntity().getType();
    if (type == EntityType.CHICKEN
        || type.builtInRegistryHolder()
            .tags()
            .anyMatch(t -> t.location().getPath().contains("chicken"))) count(p);
  }

  @SubscribeEvent
  public static void eatFull(PlayerInteractEvent.RightClickItem e) {
    Player p = e.getEntity();
    if (!p.isSpectator()
        && !p.isUsingItem()
        && !p.getFoodData().needsFood()
        && active(p)
        && meat(e.getItemStack())
        && !p.getCooldowns().isOnCooldown(e.getItemStack().getItem())) {
      p.startUsingItem(e.getHand());
      e.setCancellationResult(InteractionResult.CONSUME);
      e.setCanceled(true);
    }
  }

  @SubscribeEvent
  public static void ate(LivingEntityUseItemEvent.Finish e) {
    LivingEntity entity = e.getEntity();
    if (!meat(e.getItem())) return;
    RaidData data = restriction(entity);
    if (data != null && entity.isAlive()) data.recover(entity, 8);
    if (entity instanceof ServerPlayer p) count(p);
  }

  private static RaidData restriction(LivingEntity entity) {
    if (entity instanceof Kaiju || !(entity.level() instanceof ServerLevel s)) return null;
    RaidData data = RaidData.in(s);
    return data.active() ? data : null;
  }

  @SubscribeEvent(priority = EventPriority.HIGHEST)
  public static void heal(LivingHealEvent e) {
    if (restriction(e.getEntity()) != null) e.setCanceled(true);
  }

  @SubscribeEvent(priority = EventPriority.LOWEST)
  public static void damage(LivingDamageEvent e) {
    RaidData data = restriction(e.getEntity());
    if (data != null) data.damage(e.getEntity(), e.getAmount());
  }

  @SubscribeEvent(priority = EventPriority.LOWEST)
  public static void totem(LivingUseTotemEvent e) {
    RaidData data = restriction(e.getEntity());
    if (data != null) data.usedTotem(e.getEntity());
  }

  @SubscribeEvent
  public static void tickPlayer(TickEvent.PlayerTickEvent e) {
    if (e.phase != TickEvent.Phase.END || !(e.player instanceof ServerPlayer p)) return;
    boolean on = active(p);
    boolean changed = on ? notified.add(p) : notified.remove(p);
    if (changed || p.tickCount % 40 == 0) RaidNetwork.cue(p, RaidNetwork.RULES, 0, on ? 1 : 0, 0);
  }

  private static void count(ServerPlayer p) {
    if (!p.hasEffect(MobEffects.BAD_OMEN) || p.isSpectator()) return;
    CompoundTag root = p.getPersistentData(), data = root.getCompound(Player.PERSISTED_NBT_TAG);
    int n = Math.min(10, data.getInt(COUNT) + 1);
    if (n == 10) {
      if (summon(p)) n = 0;
      else p.displayClientMessage(Component.translatable("message.chickenzilla.no_space"), true);
    }
    data.putInt(COUNT, n);
    root.put(Player.PERSISTED_NBT_TAG, data);
  }

  private static boolean summon(ServerPlayer p) {
    ServerLevel s = p.serverLevel();
    Kaiju k = Chickenzilla.BOSS.get().create(s);
    if (k == null) return false;
    double start = s.random.nextDouble() * Math.PI * 2;
    for (int i = 0; i < 36; i++) {
      double theta = start + i * 2.399963;
      int r = 16 + i % 7 * 3;
      int x = (int) Math.floor(p.getX() + Math.cos(theta) * r),
          z = (int) Math.floor(p.getZ() + Math.sin(theta) * r);
      if (!s.hasChunkAt(new BlockPos(x, p.getBlockY(), z))) continue;
      int top = s.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
      if (s.dimensionType().hasCeiling()) top = Math.min(top, p.getBlockY() + 22);
      for (int y = top; y >= Math.max(s.getMinBuildHeight() + 1, top - 48); y--) {
        if (y + 22 >= s.getMaxBuildHeight() || s.getBlockState(new BlockPos(x, y - 1, z)).isAir())
          continue;
        k.moveTo(x + .5, y, z + .5, p.getYRot() + 180, 0);
        if (!s.getWorldBorder().isWithinBounds(k.getBoundingBox())) break;
        if (s.noCollision(k)) {
          if (!p.isCreative()) k.setTarget(p);
          return s.addFreshEntity(k);
        }
      }
    }
    return false;
  }
}
