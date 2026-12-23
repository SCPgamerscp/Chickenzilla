package dev.scpgamerscp.chickenzilla;

import static dev.scpgamerscp.chickenzilla.Chickenzilla.*;
import static dev.scpgamerscp.chickenzilla.RaidNetwork.*;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.resources.sounds.*;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.*;
import net.minecraft.util.*;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.*;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;

@Mod.EventBusSubscriber(modid = Chickenzilla.ID, value = Dist.CLIENT)
public final class ClientRaid {
  private record Warning(int boss, long end, int total) {}

  private record Segment(Vec3 origin, Vec3 axis, long expiry) {}

  private static final Map<Integer, Long> bars = new HashMap<>();
  private static final Map<Integer, Warning> warnings = new HashMap<>();
  private static final Map<Integer, Segment> rays = new HashMap<>();
  private static Cutscene movie;
  private static Loop soundtrack;
  private static int showing = -1;
  private static long tick, guard;
  private static Loop battle, alarm, beam;

  private static final class Loop extends AbstractTickableSoundInstance {
    Loop(SoundEvent sound, SoundSource channel, float gain) {
      super(sound, channel, RandomSource.create());
      looping = true;
      relative = true;
      attenuation = SoundInstance.Attenuation.NONE;
      volume = gain;
    }

    @Override
    public void tick() {}

    void playOnce() {
      looping = false;
    }

    void gain(float target) {
      volume += Mth.clamp(target - volume, -.10F, .055F);
    }

    void end() {
      stop();
      Minecraft.getInstance().getSoundManager().stop(this);
    }
  }

  private static Warning currentWarning() {
    if (warnings.isEmpty()) return null;
    return warnings.values().stream()
        .min(Comparator.comparingLong(Warning::end).thenComparingInt(Warning::boss))
        .orElse(null);
  }

  private static void stopMovie() {
    if (movie != null) movie.close();
    if (soundtrack != null) soundtrack.end();
    movie = null;
    soundtrack = null;
    showing = -1;
  }

  private static void syncMovie() {
    Warning w = currentWarning();
    if (w == null || !SHOW_MOVIE.get()) {
      if (showing != -1) stopMovie();
      return;
    }
    if (showing == w.boss) return;
    stopMovie();
    showing = w.boss;
    Minecraft mc = Minecraft.getInstance();
    long elapsed = Math.max(0, w.total - (w.end - tick));
    movie = new Cutscene(mc.getResourceManager(), elapsed / (float) w.total);
    // The movie sound is a one-shot. Refresh packets and late arrivals must not restart it.
    if (movie.bundled && w.total == MOVIE_TICKS && elapsed <= 4) {
      soundtrack = new Loop(CUTIN.get(), SoundSource.HOSTILE, .78F);
      soundtrack.playOnce();
      mc.getSoundManager().play(soundtrack);
    }
  }

  private static Loop sound(
      Loop loop, boolean on, SoundEvent sound, SoundSource channel, float gain) {
    if (!on) {
      if (loop != null) loop.end();
      return null;
    }
    Minecraft mc = Minecraft.getInstance();
    if (loop == null || (tick % 40 == 0 && !mc.getSoundManager().isActive(loop))) {
      loop = new Loop(sound, channel, gain);
      mc.getSoundManager().play(loop);
    }
    loop.gain(gain);
    return loop;
  }

  static void receive(Cue c) {
    switch (c.kind()) {
      case RULES -> RaidEvents.clientActive = c.ticks() > 0;
      case BAR -> bars.put(c.boss(), tick + c.ticks());
      case CLEAR -> bars.remove(c.boss());
      case PREPARE -> {
        if (c.total() > 0 && c.ticks() > 0) {
          warnings.put(c.boss(), new Warning(c.boss(), tick + c.ticks(), c.total()));
        }
      }
      case FIRE -> {
        // The client can catch up several ticks before rendering the next S2C update.
        warnings.remove(c.boss());
        rays.put(
            c.boss(),
            new Segment(c.origin(), c.direction().normalize(), tick + Math.min(30, c.ticks() + 4)));
      }
      case STOP_RAY -> {
        warnings.remove(c.boss());
        rays.remove(c.boss());
      }
      case BLOCK -> guard = tick + Math.max(10, c.ticks());
    }
  }

  private static void reset() {
    stopMovie();
    bars.clear();
    warnings.clear();
    rays.clear();
    RaidEvents.clientActive = false;
    guard = 0;
    if (battle != null) battle.end();
    if (alarm != null) alarm.end();
    if (beam != null) beam.end();
    battle = alarm = beam = null;
  }

  @SubscribeEvent
  public static void logout(ClientPlayerNetworkEvent.LoggingOut e) {
    reset();
  }

  @SubscribeEvent
  public static void change(ClientPlayerNetworkEvent.Clone e) {
    reset();
  }

  @SubscribeEvent
  public static void unload(net.minecraftforge.event.level.LevelEvent.Unload e) {
    if (e.getLevel().isClientSide()) reset();
  }

  @SubscribeEvent
  public static void update(TickEvent.ClientTickEvent event) {
    if (event.phase != TickEvent.Phase.END) return;
    Minecraft mc = Minecraft.getInstance();
    if (mc.level == null || mc.player == null || mc.isPaused()) return;
    tick++;
    bars.values().removeIf(t -> t <= tick);
    warnings.values().removeIf(w -> w.end <= tick);
    rays.values().removeIf(r -> r.expiry <= tick);
    syncMovie();
    if (!bars.isEmpty() && (battle == null || tick % 40 == 0)) mc.getMusicManager().stopPlaying();
    battle =
        sound(
            battle,
            !bars.isEmpty(),
            BATTLE.get(),
            SoundSource.MUSIC,
            soundtrack == null ? .78F : .21F);
    alarm =
        sound(
            alarm,
            !warnings.isEmpty(),
            ALARM.get(),
            SoundSource.HOSTILE,
            soundtrack == null ? .85F : .38F);
    beam = sound(beam, !rays.isEmpty(), BEAM.get(), SoundSource.HOSTILE, .65F);
  }

  @SubscribeEvent
  public static void hud(RenderGuiEvent.Post event) {
    Minecraft mc = Minecraft.getInstance();
    GuiGraphics g = event.getGuiGraphics();
    int width = g.guiWidth(), height = g.guiHeight(), x = width / 2, y = height / 2;
    if (!warnings.isEmpty()) {
      Warning w = currentWarning();
      float left = Math.max(0, w.end - tick - event.getPartialTick());
      float progress = Mth.clamp(1 - left / w.total, 0, 1);
      boolean playing = movie != null && showing == w.boss && movie.draw(g, progress, left);
      Component title =
          Component.translatable("alert.chickenzilla.energy")
              .withStyle(net.minecraft.ChatFormatting.BOLD);
      int half = Math.min(width / 2 - 4, Math.max(88, mc.font.width(title) / 2 + 20));
      // Move below the beak as the shot tightens. The countdown stays visible.
      float slide = playing ? Cutscene.smooth((progress - .09F) / .08F) : 0;
      // Clear the inventory, armour and hearts as gameplay fades back in.
      int lift = Math.round(38 * Cutscene.smooth((progress - .825F) / .075F));
      int yy = y - 5 + Math.round(slide * Math.max(0, height - y - 36 - lift));
      g.fill(x - half, yy - 7, x + half, yy + 28, 0xde16060a);
      int bright = (int) (218 + 36 * Math.pow(Math.cos(tick * .17), 2));
      g.fill(x - half, yy - 6, x + half, yy - 5, 0xffff5838);
      g.fill(x - half, yy + 27, x - half + (int) (2 * half * (1 - progress)), yy + 28, 0xffff4327);
      g.drawCenteredString(mc.font, title, x, yy, 0xff003d33 | (bright << 16));
      g.drawCenteredString(
          mc.font,
          Component.translatable(
              "alert.chickenzilla.guard", String.format(Locale.ROOT, "%.1f", left / 20)),
          x,
          yy + 14,
          0xffffd6a2);
    }
    if (guard > tick) {
      int r = 23;
      for (int a = 0; a < 6; a++) {
        double u = a * Math.PI / 3, v = (a + 1) * Math.PI / 3;
        for (int j = 0; j <= r; j++) {
          int xx = x + (int) Math.round((r - j) * Math.cos(u) + j * Math.cos(v));
          int yy = y + (int) Math.round((r - j) * Math.sin(u) + j * Math.sin(v));
          g.fill(xx - 1, yy - 1, xx + 1, yy + 1, 0xbb6bffff);
        }
      }
    }
  }

  @SubscribeEvent
  public static void draw(RenderLevelStageEvent event) {
    if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES || rays.isEmpty()) return;
    Vec3 camera = event.getCamera().getPosition();
    Matrix4f m = event.getPoseStack().last().pose();
    RenderSystem.enableBlend();
    RenderSystem.defaultBlendFunc();
    RenderSystem.disableCull();
    RenderSystem.depthMask(false);
    RenderSystem.setShader(GameRenderer::getPositionColorShader);
    try {
      BufferBuilder b = Tesselator.getInstance().getBuilder();
      b.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
      for (Segment ray : rays.values()) {
        Vec3 d = ray.axis, p = ray.origin.subtract(camera), end = p.add(d.scale(HeatRay.LENGTH));
        Vec3 u = d.cross(Math.abs(d.y) > .95 ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0)).normalize(),
            v = d.cross(u);
        double time = tick + event.getPartialTick();
        // Draw the halo first, then the incandescent core. Taper at the beak.
        for (int layer = 0; layer < 6; layer++) {
          double radius =
              switch (layer) {
                case 0 -> 5.65;
                case 1 -> 5;
                case 2 -> 4.4;
                case 3 -> 3.6;
                case 4 -> 2.85;
                default -> 1.95;
              };
          int green =
              switch (layer) {
                case 0 -> 37;
                case 1 -> 54;
                case 2 -> 101;
                case 3 -> 154;
                case 4 -> 213;
                default -> 253;
              };
          int alpha =
              switch (layer) {
                case 0 -> 24;
                case 1 -> 65;
                case 2 -> 68;
                case 3 -> 96;
                case 4 -> 160;
                default -> 250;
              };
          Vec3 start = p.add(d.scale(4.2));
          for (int i = 0; i < 32; i++) {
            double angle = i * Math.PI / 16 + time * .039;
            Vec3 a = radial(u, v, angle, radius), c = radial(u, v, angle + Math.PI / 16, radius);
            vertex(b, m, p.add(a.scale(.27)), green, alpha);
            vertex(b, m, p.add(c.scale(.27)), green, alpha);
            vertex(b, m, start.add(c), green, alpha);
            vertex(b, m, start.add(a), green, alpha);
            vertex(b, m, start.add(a), green, alpha);
            vertex(b, m, start.add(c), green, alpha);
            vertex(b, m, end.add(c), green, alpha);
            vertex(b, m, end.add(a), green, alpha);
          }
        }
        for (int j = 0; j < 36; j++) {
          double dist = 4.4 + (j * 27.7 + time * 1.65) % 183;
          Vec3 start = p.add(d.scale(dist)), finish = start.add(d.scale(3 + j % 7));
          double angle = j * 2.39996 + .02 * time;
          double r = 4.55 + .16 * (j % 6);
          Vec3 a = radial(u, v, angle, r), c = radial(u, v, angle + .038, r);
          vertex(b, m, start.add(a), 230, 165);
          vertex(b, m, start.add(c), 230, 165);
          vertex(b, m, finish.add(c), 188, 15);
          vertex(b, m, finish.add(a), 188, 15);
        }
      }
      BufferUploader.drawWithShader(b.end());
    } finally {
      RenderSystem.depthMask(true);
      RenderSystem.enableCull();
      RenderSystem.disableBlend();
    }
  }

  private static Vec3 radial(Vec3 u, Vec3 v, double a, double r) {
    return u.scale(Math.cos(a) * r).add(v.scale(Math.sin(a) * r));
  }

  private static void vertex(BufferBuilder b, Matrix4f m, Vec3 p, int g, int a) {
    b.vertex(m, (float) p.x, (float) p.y, (float) p.z)
        .color(255, g, g > 200 ? 190 : 24, a)
        .endVertex();
  }
}
