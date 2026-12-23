package dev.scpgamerscp.chickenzilla;

import com.mojang.blaze3d.vertex.*;
import net.minecraft.client.renderer.*;
import net.minecraft.client.renderer.entity.*;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.model.DefaultedEntityGeoModel;
import software.bernie.geckolib.renderer.GeoEntityRenderer;
import software.bernie.geckolib.renderer.layer.GeoRenderLayer;

@Mod.EventBusSubscriber(
    modid = Chickenzilla.ID,
    bus = Mod.EventBusSubscriber.Bus.MOD,
    value = Dist.CLIENT)
public final class RoosterRenderer<T extends Rooster> extends GeoEntityRenderer<T> {
  static final ResourceLocation GLOW =
      Chickenzilla.id("textures/entity/kaiju_rooster_glowmask.png");

  private BakedGeoModel activeModel;
  private RoosterMesh activeMesh;
  private boolean passHandled;
  private boolean usedGpuThisFrame;

  public RoosterRenderer(EntityRendererProvider.Context context, boolean mini) {
    super(context, new DefaultedEntityGeoModel<T>(Chickenzilla.id("kaiju_rooster"), false));
    withScale(mini ? .2F : 2.4F);
    shadowRadius = mini ? .55F : 4.6F;
    if (!mini)
      addRenderLayer(
          new GeoRenderLayer<T>(this) {
            @Override
            public void render(
                PoseStack pose,
                T mob,
                BakedGeoModel baked,
                RenderType base,
                MultiBufferSource out,
                VertexConsumer buffer,
                float pt,
                int light,
                int overlay) {
              if (!(mob instanceof Kaiju boss) || !boss.second() || mob.isInvisible()) return;
              RoosterMesh mesh = activeMesh;
              RenderType eyes = RenderType.eyes(GLOW);
              if (mesh != null && mesh.hasPreparedBones()) {
                if (usedGpuThisFrame && mesh.canUseGpuGlow(out)) {
                  mesh.drawGlowGpu(eyes, 1F, 1F, 1F, 1F);
                } else {
                  mesh.emitGlowCpu(
                      out.getBuffer(eyes),
                      LightTexture.FULL_BRIGHT,
                      OverlayTexture.NO_OVERLAY,
                      1F,
                      1F,
                      1F,
                      1F);
                }
                return;
              }
              getRenderer()
                  .reRender(
                      baked,
                      pose,
                      out,
                      mob,
                      eyes,
                      out.getBuffer(eyes),
                      pt,
                      LightTexture.FULL_BRIGHT,
                      OverlayTexture.NO_OVERLAY,
                      1,
                      1,
                      1,
                      1);
            }
          });
  }

  @Override
  public void preRender(
      PoseStack poseStack,
      T animatable,
      BakedGeoModel model,
      MultiBufferSource bufferSource,
      VertexConsumer buffer,
      boolean isReRender,
      float partialTick,
      int packedLight,
      int packedOverlay,
      float red,
      float green,
      float blue,
      float alpha) {
    super.preRender(
        poseStack,
        animatable,
        model,
        bufferSource,
        buffer,
        isReRender,
        partialTick,
        packedLight,
        packedOverlay,
        red,
        green,
        blue,
        alpha);
    activeModel = model;
    activeMesh = RoosterMesh.getOrBake(model, GLOW);
    passHandled = false;
    if (!isReRender) {
      usedGpuThisFrame = false;
      activeMesh.invalidateFrameBones();
    }
  }

  @Override
  public void renderRecursively(
      PoseStack poseStack,
      T animatable,
      GeoBone bone,
      RenderType renderType,
      MultiBufferSource bufferSource,
      VertexConsumer buffer,
      boolean isReRender,
      float partialTick,
      int packedLight,
      int packedOverlay,
      float red,
      float green,
      float blue,
      float alpha) {
    if (passHandled) return;
    RoosterMesh mesh = activeMesh;
    BakedGeoModel model = activeModel;
    if (mesh == null || model == null) {
      super.renderRecursively(
          poseStack,
          animatable,
          bone,
          renderType,
          bufferSource,
          buffer,
          isReRender,
          partialTick,
          packedLight,
          packedOverlay,
          red,
          green,
          blue,
          alpha);
      return;
    }
    passHandled = true;
    if (isReRender) {
      mesh.prepareBones(poseStack.last(), model, false);
      if (RenderType.eyes(GLOW).equals(renderType)) {
        mesh.emitGlowCpu(buffer, packedLight, packedOverlay, red, green, blue, alpha);
      } else {
        mesh.emitBaseCpu(buffer, packedLight, packedOverlay, red, green, blue, alpha);
      }
      return;
    }
    RenderType expected =
        getRenderType(animatable, getTextureLocation(animatable), bufferSource, partialTick);
    boolean gpu = mesh.canUseGpuBase(bufferSource, renderType, expected);
    mesh.prepareBones(poseStack.last(), model, gpu);
    usedGpuThisFrame = gpu;
    if (gpu) {
      mesh.drawBaseGpu(renderType, packedLight, packedOverlay, red, green, blue, alpha);
    } else {
      mesh.emitBaseCpu(buffer, packedLight, packedOverlay, red, green, blue, alpha);
    }
  }

  @Override
  public void render(
      T mob, float yaw, float partial, PoseStack stack, MultiBufferSource out, int light) {
    super.render(
        mob,
        yaw,
        partial,
        stack,
        out,
        mob instanceof Kaiju k && k.second() ? LightTexture.FULL_BRIGHT : light);
  }

  @Override
  protected float getDeathMaxRotation(T mob) {
    return 0;
  }

  @SubscribeEvent
  public static void register(EntityRenderersEvent.RegisterRenderers event) {
    event.registerEntityRenderer(
        Chickenzilla.BOSS.get(), ctx -> new RoosterRenderer<Kaiju>(ctx, false));
    event.registerEntityRenderer(
        Chickenzilla.MINI.get(), ctx -> new RoosterRenderer<Mini>(ctx, true));
    event.registerEntityRenderer(
        Chickenzilla.SHOT.get(), ctx -> new ThrownItemRenderer<>(ctx, 1.65F, true));
  }
}
