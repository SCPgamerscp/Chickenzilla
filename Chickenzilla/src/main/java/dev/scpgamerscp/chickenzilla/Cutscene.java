package dev.scpgamerscp.chickenzilla;

import static dev.scpgamerscp.chickenzilla.Chickenzilla.*;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.*;
import net.minecraft.util.Mth;

/** One texture on the render thread, with a small sliding decode queue on a worker. */
final class Cutscene implements AutoCloseable {
  private static final ResourceLocation SCREEN = id("dynamic/charge");
  private static final int LOOKAHEAD = 3;
  private final List<Resource> frames;
  final boolean bundled;
  private final NavigableMap<Integer, NativeImage> ready = new TreeMap<>();
  private boolean draining, closed;
  private int requested, next;
  private DynamicTexture texture;
  private int w, h;

  Cutscene(ResourceManager manager, float progress) {
    List<Resource> custom = ordered(manager, "textures/cutin", "png");
    bundled = custom.isEmpty();
    frames = bundled ? ordered(manager, "movie/charge", "jpg") : custom;
    request(index(progress));
  }

  private static List<Resource> ordered(ResourceManager manager, String dir, String ext) {
    var name = java.util.regex.Pattern.compile(dir + "/[0-9]{4}[.]" + ext);
    return manager
        .listResources(dir, k -> k.getNamespace().equals(ID) && name.matcher(k.getPath()).matches())
        .entrySet()
        .stream()
        .sorted(Map.Entry.comparingByKey(Comparator.comparing(ResourceLocation::getPath)))
        .map(Map.Entry::getValue)
        .toList();
  }

  private int index(float progress) {
    return Math.max(0, Math.min(frames.size() - 1, (int) (progress * frames.size())));
  }

  private synchronized void request(int index) {
    requested = Math.max(requested, index);
    if (!closed && !draining && next < frames.size() && next <= requested + LOOKAHEAD) {
      draining = true;
      Util.backgroundExecutor().execute(this::decode);
    }
  }

  private void decode() {
    while (true) {
      int index;
      synchronized (this) {
        // Fast-forward if the client skipped render frames or joined the battle late.
        next = Math.max(next, requested);
        if (closed || next >= frames.size() || next > requested + LOOKAHEAD) {
          draining = false;
          return;
        }
        index = next++;
      }
      try (InputStream in = frames.get(index).open()) {
        NativeImage pixels = NativeImage.read(in);
        synchronized (this) {
          if (closed) pixels.close();
          else ready.put(index, pixels);
        }
      } catch (IOException | RuntimeException ex) {
        LogUtils.getLogger().warn("Skipping unreadable Chickenzilla frame {}", index, ex);
      }
    }
  }

  private synchronized NativeImage take(int index) {
    Integer best = ready.floorKey(index);
    if (best == null) return null;
    while (ready.firstKey() < best) ready.pollFirstEntry().getValue().close();
    return ready.remove(best);
  }

  boolean draw(GuiGraphics g, float progress, float left) {
    int index = index(progress);
    request(index);
    NativeImage pixels = take(index);
    if (pixels != null) {
      var textures = Minecraft.getInstance().getTextureManager();
      if (texture == null || w != pixels.getWidth() || h != pixels.getHeight()) {
        w = pixels.getWidth();
        h = pixels.getHeight();
        texture = new DynamicTexture(pixels);
        textures.register(SCREEN, texture);
      } else {
        texture.setPixels(pixels);
        texture.upload();
      }
      texture.setFilter(true, false);
    }
    if (texture == null) return false;
    int width = g.guiWidth(), height = g.guiHeight();
    float scale = Math.min(width / (float) w, height / (float) h);
    int dw = Math.round(w * scale), dh = Math.round(h * scale);
    // Leave the HUD/input active. Reveal the battlefield before the shield check.
    float fade = smooth(Math.min(progress * 25, Math.min(left / 30f, (1 - progress) * 6.666667f)));
    if (fade <= 0) return true;
    if (bundled && (dw < width || dh < height)) {
      g.fill(0, 0, width, height, Math.round(255 * fade) << 24);
    }
    RenderSystem.enableBlend();
    RenderSystem.defaultBlendFunc();
    g.setColor(1, 1, 1, fade);
    try {
      g.blit(SCREEN, (width - dw) / 2, (height - dh) / 2, 0, 0, dw, dh, dw, dh);
    } finally {
      g.setColor(1, 1, 1, 1);
      RenderSystem.disableBlend();
    }
    return true;
  }

  static float smooth(float t) {
    t = Mth.clamp(t, 0, 1);
    return t * t * (3 - 2 * t);
  }

  @Override
  public synchronized void close() {
    closed = true;
    ready.values().forEach(NativeImage::close);
    ready.clear();
    if (texture != null) {
      Minecraft.getInstance().getTextureManager().release(SCREEN);
      texture = null;
    }
  }
}
