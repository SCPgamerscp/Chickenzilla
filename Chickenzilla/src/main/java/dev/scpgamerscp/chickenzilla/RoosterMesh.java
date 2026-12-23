package dev.scpgamerscp.chickenzilla;

import com.google.common.collect.ImmutableMap;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.shaders.Uniform;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterShadersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.slf4j.Logger;
import software.bernie.geckolib.cache.object.*;
import software.bernie.geckolib.util.RenderUtils;

/**
 * Pre-bakes static per-cube rotations/pivots and culls non-glowing Phase II quads once per resource
 * load. Renders via a single static GPU-skinned VBO per pass (1 draw call per entity) and falls
 * back automatically to a zero-allocation CPU pre-baked emitter when shader packs (Oculus/Iris) or
 * special buffer wrappers are active.
 */
@Mod.EventBusSubscriber(
    modid = Chickenzilla.ID,
    bus = Mod.EventBusSubscriber.Bus.MOD,
    value = Dist.CLIENT)
public final class RoosterMesh implements AutoCloseable {
  private static final Logger LOGGER = LogUtils.getLogger();
  static final int MAX_BONES = 56;
  private static final int FLOATS_PER_QUAD = 23; // nx, ny, nz + 4 * (px, py, pz, u, v)

  static final VertexFormatElement ELEMENT_BONE =
      new VertexFormatElement(0, VertexFormatElement.Type.UBYTE, VertexFormatElement.Usage.GENERIC, 4);

  static final VertexFormat SKINNED_FORMAT =
      new VertexFormat(
          ImmutableMap.<String, VertexFormatElement>builder()
              .put("Position", DefaultVertexFormat.ELEMENT_POSITION)
              .put("UV0", DefaultVertexFormat.ELEMENT_UV0)
              .put("Bone", ELEMENT_BONE)
              .put("Normal", DefaultVertexFormat.ELEMENT_NORMAL)
              .put("Padding", DefaultVertexFormat.ELEMENT_PADDING)
              .build());

  private static ShaderInstance cutoutShader;
  private static ShaderInstance glowShader;
  private static final Map<BakedGeoModel, RoosterMesh> CACHE = new IdentityHashMap<>(2);

  private static boolean shaderProbeInitialized;
  private static MethodHandle irisInstanceGetter;
  private static MethodHandle irisInUseChecker;
  private static Field optifineShaderLoadedField;

  private final GeoBone[] bones;
  final int boneCount;
  private final float[][] baseCpuQuads;
  private final byte[][] baseCpuFlatFlags;
  private final float[][] glowCpuQuads;
  private final byte[][] glowCpuFlatFlags;
  final int totalQuads;
  final int glowQuads;

  private final VertexBuffer baseVbo;
  private final VertexBuffer glowVbo;

  // Render-thread reusable scratch buffers (zero per-frame allocations).
  private final PoseStack boneStack = new PoseStack();
  private final Matrix4f[] bonePoses;
  private final Matrix3f[] boneNormals;
  private final boolean[] boneVisible;
  private final float[] boneFloats = new float[MAX_BONES * 16];
  private boolean bonesValid;

  private RoosterMesh(
      GeoBone[] bones,
      float[][] baseCpuQuads,
      byte[][] baseCpuFlatFlags,
      float[][] glowCpuQuads,
      byte[][] glowCpuFlatFlags,
      int totalQuads,
      int glowQuads,
      VertexBuffer baseVbo,
      VertexBuffer glowVbo) {
    this.bones = bones;
    this.boneCount = bones.length;
    this.baseCpuQuads = baseCpuQuads;
    this.baseCpuFlatFlags = baseCpuFlatFlags;
    this.glowCpuQuads = glowCpuQuads;
    this.glowCpuFlatFlags = glowCpuFlatFlags;
    this.totalQuads = totalQuads;
    this.glowQuads = glowQuads;
    this.baseVbo = baseVbo;
    this.glowVbo = glowVbo;
    this.bonePoses = new Matrix4f[boneCount];
    this.boneNormals = new Matrix3f[boneCount];
    this.boneVisible = new boolean[boneCount];
    for (int i = 0; i < boneCount; i++) {
      this.bonePoses[i] = new Matrix4f();
      this.boneNormals[i] = new Matrix3f();
    }
  }

  @SubscribeEvent
  public static void registerShaders(RegisterShadersEvent event) {
    try {
      event.registerShader(
          new ShaderInstance(
              event.getResourceProvider(), Chickenzilla.id("rooster_cutout"), SKINNED_FORMAT),
          s -> cutoutShader = s);
      event.registerShader(
          new ShaderInstance(
              event.getResourceProvider(), Chickenzilla.id("rooster_glow"), SKINNED_FORMAT),
          s -> glowShader = s);
    } catch (IOException ex) {
      LOGGER.warn("Chickenzilla GPU skinning shaders unavailable; using CPU pre-baked path", ex);
      cutoutShader = null;
      glowShader = null;
    }
    invalidateCache();
  }

  static synchronized void invalidateCache() {
    for (RoosterMesh mesh : CACHE.values()) mesh.close();
    CACHE.clear();
  }

  static RoosterMesh getOrBake(BakedGeoModel model, ResourceLocation glowTexture) {
    RoosterMesh existing = CACHE.get(model);
    if (existing != null) return existing;
    RoosterMesh baked = bake(model, glowTexture, true);
    CACHE.put(model, baked);
    return baked;
  }

  /** Headless-safe bake entry point (uploadVbo = false skips OpenGL VBO creation in unit tests). */
  static RoosterMesh bake(
      BakedGeoModel model, ResourceLocation glowTexture, boolean uploadVbo) {
    List<GeoBone> flatBones = new ArrayList<>(64);
    Map<GeoBone, Integer> indexMap = new IdentityHashMap<>(64);
    for (GeoBone top : model.topLevelBones()) collectBones(top, flatBones, indexMap);

    int boneCount = flatBones.size();
    float[][] baseQuads = new float[boneCount][];
    byte[][] baseFlags = new byte[boneCount][];
    float[][] glowQuadsArr = new float[boneCount][];
    byte[][] glowFlagsArr = new byte[boneCount][];

    NativeImage glowImage = uploadVbo ? loadGlowImage(glowTexture) : null;
    int totalQuadCount = 0;
    int glowQuadCount = 0;

    List<BakedQuad> gpuBase = (uploadVbo && boneCount <= MAX_BONES) ? new ArrayList<>(8000) : null;
    List<BakedQuad> gpuGlow = (uploadVbo && boneCount <= MAX_BONES) ? new ArrayList<>(1200) : null;

    try {
      PoseStack cubePose = new PoseStack();
      Vector4f tmpPos = new Vector4f();
      Vector3f tmpNorm = new Vector3f();

      for (int bIdx = 0; bIdx < boneCount; bIdx++) {
        GeoBone bone = flatBones.get(bIdx);
        List<GeoCube> cubes = bone.getCubes();
        if (cubes.isEmpty()) continue;

        FloatList bVerts = new FloatList(cubes.size() * 4 * FLOATS_PER_QUAD);
        ByteList bFlat = new ByteList(cubes.size() * 4);
        FloatList gVerts = new FloatList(64);
        ByteList gFlat = new ByteList(16);

        for (GeoCube cube : cubes) {
          cubePose.pushPose();
          RenderUtils.translateToPivotPoint(cubePose, cube);
          RenderUtils.rotateMatrixAroundCube(cubePose, cube);
          RenderUtils.translateAwayFromPivotPoint(cubePose, cube);
          Matrix4f cMat = cubePose.last().pose();
          Matrix3f cNorm = cubePose.last().normal();

          boolean flipX = cube.size().y() == 0.0 || cube.size().z() == 0.0;
          boolean flipY = cube.size().x() == 0.0 || cube.size().z() == 0.0;
          boolean flipZ = cube.size().x() == 0.0 || cube.size().y() == 0.0;
          byte flatMask =
              (byte) ((flipX ? 1 : 0) | (flipY ? 2 : 0) | (flipZ ? 4 : 0));

          for (GeoQuad quad : cube.quads()) {
            if (quad == null) continue;
            GeoVertex[] vertices = quad.vertices();
            if (vertices.length != 4) continue;

            cNorm.transform(quad.normal(), tmpNorm);
            float nx = tmpNorm.x, ny = tmpNorm.y, nz = tmpNorm.z;

            float[] qv = new float[20];
            for (int v = 0; v < 4; v++) {
              GeoVertex gv = vertices[v];
              Vector3f p = gv.position();
              tmpPos.set(p.x(), p.y(), p.z(), 1.0F);
              cMat.transform(tmpPos);
              int o = v * 5;
              qv[o] = tmpPos.x;
              qv[o + 1] = tmpPos.y;
              qv[o + 2] = tmpPos.z;
              qv[o + 3] = gv.texU();
              qv[o + 4] = gv.texV();
            }

            appendQuad(bVerts, bFlat, nx, ny, nz, qv, flatMask);
            totalQuadCount++;

            BakedQuad bq =
                gpuBase != null
                    ? new BakedQuad(bIdx, flipX, flipY, flipZ, nx, ny, nz, qv)
                    : null;
            if (gpuBase != null) gpuBase.add(bq);

            if (isQuadGlowing(vertices, glowImage)) {
              appendQuad(gVerts, gFlat, nx, ny, nz, qv, flatMask);
              glowQuadCount++;
              if (gpuGlow != null) gpuGlow.add(bq);
            }
          }
          cubePose.popPose();
        }

        if (bFlat.size > 0) {
          baseQuads[bIdx] = bVerts.toArray();
          baseFlags[bIdx] = bFlat.toArray();
        }
        if (gFlat.size > 0) {
          glowQuadsArr[bIdx] = gVerts.toArray();
          glowFlagsArr[bIdx] = gFlat.toArray();
        }
      }
    } finally {
      if (glowImage != null) glowImage.close();
    }

    VertexBuffer baseBuffer = gpuBase != null && !gpuBase.isEmpty() ? uploadStaticVbo(gpuBase) : null;
    VertexBuffer glowBuffer = gpuGlow != null && !gpuGlow.isEmpty() ? uploadStaticVbo(gpuGlow) : null;

    return new RoosterMesh(
        flatBones.toArray(GeoBone[]::new),
        baseQuads,
        baseFlags,
        glowQuadsArr,
        glowFlagsArr,
        totalQuadCount,
        glowQuadCount,
        baseBuffer,
        glowBuffer);
  }

  private static void collectBones(
      GeoBone bone, List<GeoBone> out, Map<GeoBone, Integer> indexMap) {
    indexMap.put(bone, out.size());
    out.add(bone);
    for (GeoBone child : bone.getChildBones()) collectBones(child, out, indexMap);
  }

  private static NativeImage loadGlowImage(ResourceLocation location) {
    if (location == null || Minecraft.getInstance() == null) return null;
    try {
      Optional<Resource> res =
          Minecraft.getInstance().getResourceManager().getResource(location);
      if (res.isEmpty()) return null;
      try (InputStream in = res.get().open()) {
        return NativeImage.read(in);
      }
    } catch (IOException | RuntimeException ex) {
      LOGGER.warn("Could not inspect glowmask {}; retaining all glow quads", location, ex);
      return null;
    }
  }

  static boolean isQuadGlowing(GeoVertex[] vertices, NativeImage img) {
    // When glowmask cannot be inspected, conservatively treat every quad as potentially glowing.
    if (img == null) return true;
    float minU = 1.0F, maxU = 0.0F, minV = 1.0F, maxV = 0.0F;
    for (GeoVertex v : vertices) {
      minU = Math.min(minU, v.texU());
      maxU = Math.max(maxU, v.texU());
      minV = Math.min(minV, v.texV());
      maxV = Math.max(maxV, v.texV());
    }
    int w = img.getWidth(), h = img.getHeight();
    int x0 = Math.max(0, (int) java.lang.Math.floor(minU * w) - 1);
    int x1 = Math.min(w - 1, (int) java.lang.Math.ceil(maxU * w) + 1);
    int y0 = Math.max(0, (int) java.lang.Math.floor(minV * h) - 1);
    int y1 = Math.min(h - 1, (int) java.lang.Math.ceil(maxV * h) + 1);
    for (int y = y0; y <= y1; y++) {
      for (int x = x0; x <= x1; x++) {
        if ((img.getPixelRGBA(x, y) & 0x00FFFFFF) != 0) return true;
      }
    }
    return false;
  }

  private static VertexBuffer uploadStaticVbo(List<BakedQuad> quads) {
    RenderSystem.assertOnRenderThread();
    BufferBuilder builder = new BufferBuilder(quads.size() * 4 * SKINNED_FORMAT.getVertexSize());
    builder.begin(VertexFormat.Mode.QUADS, SKINNED_FORMAT);
    for (BakedQuad q : quads) {
      byte b0 = (byte) q.boneIdx;
      byte fx = (byte) (q.flipX ? 1 : 0);
      byte fy = (byte) (q.flipY ? 1 : 0);
      byte fz = (byte) (q.flipZ ? 1 : 0);
      for (int v = 0; v < 4; v++) {
        int o = v * 5;
        builder.vertex(q.verts[o], q.verts[o + 1], q.verts[o + 2]);
        builder.uv(q.verts[o + 3], q.verts[o + 4]);
        builder.putByte(0, b0);
        builder.putByte(1, fx);
        builder.putByte(2, fy);
        builder.putByte(3, fz);
        builder.nextElement();
        builder.normal(q.nx, q.ny, q.nz);
        builder.endVertex();
      }
    }
    VertexBuffer vbo = new VertexBuffer(VertexBuffer.Usage.STATIC);
    vbo.bind();
    vbo.upload(builder.end());
    VertexBuffer.unbind();
    return vbo;
  }

  void invalidateFrameBones() {
    bonesValid = false;
  }

  boolean hasPreparedBones() {
    return bonesValid;
  }

  /** Evaluates the 53 bone hierarchy matrices once for this entity render (reused by Phase II glow). */
  void prepareBones(PoseStack.Pose rootPose, BakedGeoModel model, boolean buildGpuArray) {
    Arrays.fill(boneVisible, false);
    if (buildGpuArray) Arrays.fill(boneFloats, 0.0F);

    while (!boneStack.clear()) boneStack.popPose();
    boneStack.last().pose().set(rootPose.pose());
    boneStack.last().normal().set(rootPose.normal());

    int[] cursor = {0};
    for (GeoBone top : model.topLevelBones()) {
      walkBone(top, cursor, buildGpuArray);
    }
    bonesValid = true;
  }

  private void walkBone(GeoBone bone, int[] cursor, boolean buildGpuArray) {
    int myIdx = cursor[0]++;
    boneStack.pushPose();
    RenderUtils.prepMatrixForBone(boneStack, bone);
    if (!bone.isHidden()) {
      boneVisible[myIdx] = true;
      Matrix4f p = bonePoses[myIdx].set(boneStack.last().pose());
      boneNormals[myIdx].set(boneStack.last().normal());
      if (buildGpuArray && myIdx < MAX_BONES) p.get(boneFloats, myIdx * 16);
    }
    if (!bone.isHidingChildren()) {
      for (GeoBone child : bone.getChildBones()) walkBone(child, cursor, buildGpuArray);
    } else {
      skipSubtree(bone, cursor);
    }
    boneStack.popPose();
  }

  private void skipSubtree(GeoBone bone, int[] cursor) {
    for (GeoBone child : bone.getChildBones()) {
      cursor[0]++;
      skipSubtree(child, cursor);
    }
  }

  boolean canUseGpuBase(MultiBufferSource bufferSource, RenderType actual, RenderType expected) {
    return Chickenzilla.GPU_SKINNING.get()
        && boneCount <= MAX_BONES
        && baseVbo != null
        && !baseVbo.isInvalid()
        && cutoutShader != null
        && bufferSource instanceof MultiBufferSource.BufferSource
        && actual.equals(expected)
        && !externalShadersActive();
  }

  boolean canUseGpuGlow(MultiBufferSource bufferSource) {
    return Chickenzilla.GPU_SKINNING.get()
        && boneCount <= MAX_BONES
        && glowVbo != null
        && !glowVbo.isInvalid()
        && glowShader != null
        && bufferSource instanceof MultiBufferSource.BufferSource
        && !externalShadersActive();
  }

  void drawBaseGpu(
      RenderType renderType,
      int packedLight,
      int packedOverlay,
      float red,
      float green,
      float blue,
      float alpha) {
    ShaderInstance shader = cutoutShader;
    if (shader == null || baseVbo == null) return;
    renderType.setupRenderState();
    try {
      Uniform color = shader.getUniform("EntityColor");
      if (color != null) color.set(red, green, blue, alpha);
      Uniform overlay = shader.getUniform("EntityOverlay");
      if (overlay != null) overlay.set(packedOverlay & 0xFFFF, (packedOverlay >> 16) & 0xFFFF);
      Uniform light = shader.getUniform("EntityLight");
      if (light != null) light.set(packedLight & 0xFFFF, (packedLight >> 16) & 0xFFFF);
      Uniform mats = shader.getUniform("BoneMatrices");
      if (mats != null) mats.set(boneFloats);

      baseVbo.bind();
      baseVbo.drawWithShader(
          RenderSystem.getModelViewMatrix(), RenderSystem.getProjectionMatrix(), shader);
    } finally {
      VertexBuffer.unbind();
      renderType.clearRenderState();
    }
  }

  void drawGlowGpu(RenderType eyesType, float red, float green, float blue, float alpha) {
    if (glowQuads == 0 || glowVbo == null) return;
    ShaderInstance shader = glowShader;
    if (shader == null) return;
    eyesType.setupRenderState();
    try {
      Uniform color = shader.getUniform("EntityColor");
      if (color != null) color.set(red, green, blue, alpha);
      Uniform mats = shader.getUniform("BoneMatrices");
      if (mats != null) mats.set(boneFloats);

      glowVbo.bind();
      glowVbo.drawWithShader(
          RenderSystem.getModelViewMatrix(), RenderSystem.getProjectionMatrix(), shader);
    } finally {
      VertexBuffer.unbind();
      eyesType.clearRenderState();
    }
  }

  void emitBaseCpu(
      VertexConsumer buffer,
      int packedLight,
      int packedOverlay,
      float red,
      float green,
      float blue,
      float alpha) {
    emitCpu(
        baseCpuQuads,
        baseCpuFlatFlags,
        buffer,
        packedLight,
        packedOverlay,
        red,
        green,
        blue,
        alpha);
  }

  void emitGlowCpu(
      VertexConsumer buffer,
      int packedLight,
      int packedOverlay,
      float red,
      float green,
      float blue,
      float alpha) {
    if (glowQuads == 0) return;
    emitCpu(
        glowCpuQuads,
        glowCpuFlatFlags,
        buffer,
        packedLight,
        packedOverlay,
        red,
        green,
        blue,
        alpha);
  }

  private void emitCpu(
      float[][] quadsByBone,
      byte[][] flagsByBone,
      VertexConsumer buffer,
      int packedLight,
      int packedOverlay,
      float red,
      float green,
      float blue,
      float alpha) {
    for (int b = 0; b < boneCount; b++) {
      if (!boneVisible[b]) continue;
      float[] data = quadsByBone[b];
      if (data == null) continue;
      byte[] flags = flagsByBone[b];

      Matrix4f m = bonePoses[b];
      float m00 = m.m00(), m01 = m.m01(), m02 = m.m02();
      float m10 = m.m10(), m11 = m.m11(), m12 = m.m12();
      float m20 = m.m20(), m21 = m.m21(), m22 = m.m22();
      float m30 = m.m30(), m31 = m.m31(), m32 = m.m32();

      Matrix3f n = boneNormals[b];
      float n00 = n.m00(), n01 = n.m01(), n02 = n.m02();
      float n10 = n.m10(), n11 = n.m11(), n12 = n.m12();
      float n20 = n.m20(), n21 = n.m21(), n22 = n.m22();

      int quadCount = flags.length;
      int ptr = 0;
      for (int q = 0; q < quadCount; q++) {
        float lx = data[ptr], ly = data[ptr + 1], lz = data[ptr + 2];
        ptr += 3;
        float tnx = n00 * lx + n10 * ly + n20 * lz;
        float tny = n01 * lx + n11 * ly + n21 * lz;
        float tnz = n02 * lx + n12 * ly + n22 * lz;
        byte fl = flags[q];
        if ((fl & 1) != 0 && tnx < 0.0F) tnx = -tnx;
        if ((fl & 2) != 0 && tny < 0.0F) tny = -tny;
        if ((fl & 4) != 0 && tnz < 0.0F) tnz = -tnz;

        for (int v = 0; v < 4; v++) {
          float px = data[ptr], py = data[ptr + 1], pz = data[ptr + 2];
          float u = data[ptr + 3], tv = data[ptr + 4];
          ptr += 5;
          float tx = m00 * px + m10 * py + m20 * pz + m30;
          float ty = m01 * px + m11 * py + m21 * pz + m31;
          float tz = m02 * px + m12 * py + m22 * pz + m32;
          buffer.vertex(
              tx,
              ty,
              tz,
              red,
              green,
              blue,
              alpha,
              u,
              tv,
              packedOverlay,
              packedLight,
              tnx,
              tny,
              tnz);
        }
      }
    }
  }

  static boolean externalShadersActive() {
    if (!shaderProbeInitialized) initShaderProbe();
    try {
      if (irisInstanceGetter != null && irisInUseChecker != null) {
        Object api = irisInstanceGetter.invoke();
        if (api != null && (boolean) irisInUseChecker.invoke(api)) return true;
      }
      if (optifineShaderLoadedField != null && optifineShaderLoadedField.getBoolean(null)) {
        return true;
      }
    } catch (Throwable ignored) {
    }
    return false;
  }

  private static synchronized void initShaderProbe() {
    if (shaderProbeInitialized) return;
    shaderProbeInitialized = true;
    MethodHandles.Lookup lookup = MethodHandles.publicLookup();
    for (String clsName :
        List.of("net.irisshaders.iris.api.v0.IrisApi", "net.coderbot.iris.api.v0.IrisApi")) {
      try {
        Class<?> apiClass = Class.forName(clsName);
        irisInstanceGetter =
            lookup.findStatic(apiClass, "getInstance", MethodType.methodType(apiClass));
        irisInUseChecker =
            lookup.findVirtual(apiClass, "isShaderPackInUse", MethodType.methodType(boolean.class));
        break;
      } catch (Throwable ignored) {
      }
    }
    try {
      Class<?> ofShaders = Class.forName("net.optifine.shaders.Shaders");
      Field f = ofShaders.getDeclaredField("shaderPackLoaded");
      f.setAccessible(true);
      optifineShaderLoadedField = f;
    } catch (Throwable ignored) {
    }
  }

  @Override
  public void close() {
    if (baseVbo != null) baseVbo.close();
    if (glowVbo != null) glowVbo.close();
  }

  private static void appendQuad(
      FloatList verts, ByteList flags, float nx, float ny, float nz, float[] qv, byte flatMask) {
    verts.add(nx);
    verts.add(ny);
    verts.add(nz);
    verts.addAll(qv);
    flags.add(flatMask);
  }

  private record BakedQuad(
      int boneIdx,
      boolean flipX,
      boolean flipY,
      boolean flipZ,
      float nx,
      float ny,
      float nz,
      float[] verts) {}

  private static final class FloatList {
    float[] data;
    int size;

    FloatList(int cap) {
      data = new float[Math.max(16, cap)];
    }

    void add(float v) {
      if (size == data.length) data = Arrays.copyOf(data, data.length * 2);
      data[size++] = v;
    }

    void addAll(float[] arr) {
      if (size + arr.length > data.length)
        data = Arrays.copyOf(data, Math.max(data.length * 2, size + arr.length));
      System.arraycopy(arr, 0, data, size, arr.length);
      size += arr.length;
    }

    float[] toArray() {
      return Arrays.copyOf(data, size);
    }
  }

  private static final class ByteList {
    byte[] data;
    int size;

    ByteList(int cap) {
      data = new byte[Math.max(16, cap)];
    }

    void add(byte v) {
      if (size == data.length) data = Arrays.copyOf(data, data.length * 2);
      data[size++] = v;
    }

    byte[] toArray() {
      return Arrays.copyOf(data, size);
    }
  }
}
