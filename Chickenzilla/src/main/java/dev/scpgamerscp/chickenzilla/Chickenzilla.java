package dev.scpgamerscp.chickenzilla;

import java.util.List;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.*;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.effect.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.*;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.ForgeSpawnEggItem;
import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.*;
import software.bernie.geckolib.GeckoLib;

@Mod(Chickenzilla.ID)
public final class Chickenzilla {
  public static final String ID = "chickenzilla";

  public static ResourceLocation id(String name) {
    return new ResourceLocation(ID, name);
  }

  private static final DeferredRegister<EntityType<?>> ENTITIES =
      DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, ID);
  private static final DeferredRegister<Item> ITEMS =
      DeferredRegister.create(ForgeRegistries.ITEMS, ID);
  private static final DeferredRegister<SoundEvent> SOUNDS =
      DeferredRegister.create(ForgeRegistries.SOUND_EVENTS, ID);
  public static final RegistryObject<EntityType<Kaiju>> BOSS =
      ENTITIES.register(
          "chickenzilla",
          () ->
              EntityType.Builder.of(Kaiju::new, MobCategory.MONSTER)
                  .sized(8.4F, 22F)
                  .clientTrackingRange(16)
                  .updateInterval(2)
                  .build(id("chickenzilla").toString()));
  public static final RegistryObject<EntityType<Mini>> MINI =
      ENTITIES.register(
          "mini_chickenzilla",
          () ->
              EntityType.Builder.of(Mini::new, MobCategory.MONSTER)
                  .sized(.85F, 1.85F)
                  .clientTrackingRange(7)
                  .build(id("mini_chickenzilla").toString()));
  public static final RegistryObject<EntityType<Volley>> SHOT =
      ENTITIES.register(
          "volley",
          () ->
              EntityType.Builder.<Volley>of(Volley::new, MobCategory.MISC)
                  .sized(.35F, .35F)
                  .clientTrackingRange(12)
                  .updateInterval(2)
                  .build(id("volley").toString()));
  public static final RegistryObject<Item> EGG =
      ITEMS.register(
          "chickenzilla_spawn_egg",
          () -> new ForgeSpawnEggItem(BOSS, 0x39252a, 0xff721b, new Item.Properties()));
  public static final RegistryObject<Item> CHICKEN =
      ITEMS.register(
          "enchanted_chicken",
          () -> {
            FoodProperties.Builder food =
                new FoodProperties.Builder().nutrition(6).saturationMod(.6F).meat().alwaysEat();
            for (MobEffect effect :
                List.of(
                    MobEffects.MOVEMENT_SPEED,
                    MobEffects.DIG_SPEED,
                    MobEffects.DAMAGE_RESISTANCE,
                    MobEffects.JUMP,
                    MobEffects.DAMAGE_BOOST,
                    MobEffects.REGENERATION)) {
              food.effect(() -> new MobEffectInstance(effect, 12000, 3), 1F);
            }
            return new Item(new Item.Properties().food(food.build()).rarity(Rarity.EPIC)) {
              @Override
              public boolean isFoil(ItemStack stack) {
                return true;
              }
            };
          });

  private static RegistryObject<SoundEvent> sound(String name) {
    return SOUNDS.register(name, () -> SoundEvent.createVariableRangeEvent(id(name)));
  }

  static final RegistryObject<SoundEvent> BATTLE = sound("battle"),
      ALARM = sound("alarm"),
      CUTIN = sound("cutin"),
      BEAM = sound("beam"),
      ROAR = sound("roar"),
      CROW = sound("crow");
  static final ResourceKey<DamageType> RAY =
      ResourceKey.create(Registries.DAMAGE_TYPE, id("heat_ray"));
  static final int MOVIE_TICKS = 200;
  static final ForgeConfigSpec.IntValue WARNING, RANGE;
  static final ForgeConfigSpec.BooleanValue SHOW_MOVIE, UPGRADE_TIMING, GPU_SKINNING;

  static int warningLength(int configured, boolean upgrade) {
    // v1.0 saved 100 even if nobody edited the file. Preserve other custom values.
    return upgrade && configured == 100 ? MOVIE_TICKS : configured;
  }

  static final ForgeConfigSpec.ConfigValue<List<? extends String>> FOODS;
  private static final ForgeConfigSpec CONFIG;

  static {
    ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
    WARNING =
        b.comment("Heat ray telegraph. Use 200 ticks for the 10-second movie with sound.")
            .defineInRange("warningTicks", MOVIE_TICKS, 20, 1200);
    UPGRADE_TIMING =
        b.comment("Treat the old default of 100 ticks as 200. Set false to use 100 literally.")
            .define("upgradeLegacyTiming", true);
    SHOW_MOVIE =
        b.comment(
                "Client: play the cutscene and its soundtrack. The alarm and alert always remain.")
            .define("showCutscene", true);
    GPU_SKINNING =
        b.comment(
                "Client: accelerate Chickenzilla and Mini rendering on the GPU. Automatically falls back when shaders are active.")
            .define("gpuSkinning", true);
    RANGE =
        b.comment("Radius of the boss bar and battle music in blocks.")
            .defineInRange("barRadius", 224, 32, 512);
    FOODS =
        b.comment("Extra edible items allowed to heal, e.g. \"othermod:roast_fowl\".")
            .defineListAllowEmpty(
                List.of("chickenFoods"),
                List::of,
                s -> s instanceof String key && ResourceLocation.tryParse(key) != null);
    CONFIG = b.build();
  }

  public Chickenzilla() {
    GeckoLib.initialize();
    IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
    ENTITIES.register(bus);
    ITEMS.register(bus);
    SOUNDS.register(bus);
    bus.addListener(this::attributes);
    bus.addListener(this::tabs);
    ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, CONFIG);
    RaidNetwork.register();
  }

  private void attributes(EntityAttributeCreationEvent e) {
    e.put(BOSS.get(), Kaiju.attributes().build());
    e.put(MINI.get(), Mini.attributes().build());
  }

  private void tabs(BuildCreativeModeTabContentsEvent e) {
    if (e.getTabKey() == CreativeModeTabs.SPAWN_EGGS) e.accept(EGG.get());
    if (e.getTabKey() == CreativeModeTabs.FOOD_AND_DRINKS) e.accept(CHICKEN.get());
  }
}
