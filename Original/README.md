# kaiju_rooster（怪獣ニワトリ）GeckoLibモデル

想定環境: Minecraft 1.20.1 / Forge / GeckoLib 4

## 中身

| ファイル | 内容 |
|---|---|
| `assets/yourmodid/geo/entity/kaiju_rooster.geo.json` | モデル（53ボーン、2,350キューブ、7,506面） |
| `assets/yourmodid/animations/entity/kaiju_rooster.animation.json` | アニメーション9種 |
| `assets/yourmodid/textures/entity/kaiju_rooster.png` | テクスチャ 2048×1024 |
| `assets/yourmodid/textures/entity/kaiju_rooster_glowmask.png` | 発光マップ（背びれ、胸の亀裂、目、トサカ先端） |
| `kaiju_rooster.bbmodel` | Blockbench編集用（テクスチャとアニメ入り、Bedrock形式） |

`yourmodid` はMODのIDに置き換えて、`src/main/resources/` にコピーしてください。
Blockbenchで直して書き出し直す場合は、GeckoLibプラグインで「GeckoLib Animated Model」に変換します。

## アニメーション

名前の先頭はすべて `animation.kaiju_rooster.` です。
「当たる時刻」は攻撃判定を入れる目安です（1秒 = 20tick）。

| 名前 | 長さ | 当たる時刻の目安 |
|---|---|---|
| idle | 4.0秒（ループ） | なし |
| walk | 2.0秒（ループ） | なし |
| roar（咆哮） | 3.5秒 | 22tickで鳴き声 |
| attack_peck（つつき） | 1.7秒 | 15tick |
| attack_claw（右爪） | 1.6秒 | 15tick |
| attack_tail（尻尾なぎ払い） | 2.6秒 | 20〜32tick |
| breath（ブレス） | 4.2秒 | 39〜69tickで発射 |
| stomp（踏みつけ） | 2.2秒 | 20tick |
| death | 4.0秒（最後の姿勢で停止） | なし |

ブレスの炎やパーティクルはモデルに含まれないので、コード側で出します。

## 組み込みコード（要点のみ、ビルドは未確認）

レンダラー:

```java
public class KaijuRoosterRenderer extends GeoEntityRenderer<KaijuRoosterEntity> {
    public KaijuRoosterRenderer(EntityRendererProvider.Context ctx) {
        super(ctx, new DefaultedEntityGeoModel<>(
                new ResourceLocation("yourmodid", "kaiju_rooster"), true)); // true = head tracking
        addRenderLayer(new AutoGlowingGeoLayer<>(this));                    // glowmask
        this.shadowRadius = 2.5F;
        // withScale(0.75F);  // smaller boss
    }

    @Override
    protected float getDeathMaxRotation(KaijuRoosterEntity e) {
        return 0F; // the death animation already falls over
    }
}
```

エンティティ（`implements GeoEntity` のクラス内）:

```java
private static final RawAnimation IDLE = RawAnimation.begin().thenLoop("animation.kaiju_rooster.idle");
private static final RawAnimation WALK = RawAnimation.begin().thenLoop("animation.kaiju_rooster.walk");
private static final RawAnimation DEATH = RawAnimation.begin().thenPlayAndHold("animation.kaiju_rooster.death");
private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);

@Override
public void registerControllers(AnimatableManager.ControllerRegistrar registrar) {
    registrar.add(new AnimationController<>(this, "main", 5, state -> {
        if (isDeadOrDying()) return state.setAndContinue(DEATH);
        return state.setAndContinue(state.isMoving() ? WALK : IDLE);
    }));
    AnimationController<KaijuRoosterEntity> action =
            new AnimationController<>(this, "action", 3, state -> PlayState.STOP);
    for (String n : new String[]{"roar", "attack_peck", "attack_claw", "attack_tail", "breath", "stomp"}) {
        action.triggerableAnim(n, RawAnimation.begin().thenPlay("animation.kaiju_rooster." + n));
    }
    registrar.add(action);
}

@Override
public AnimatableInstanceCache getAnimatableInstanceCache() {
    return cache;
}

// Server side: triggerAnim("action", "attack_peck");

@Override
protected void tickDeath() {
    if (++this.deathTime >= 90 && !level().isClientSide()) {
        remove(RemovalReason.KILLED);
    }
}

// Keep the model visible when the hitbox is off screen
@Override
public AABB getBoundingBoxForCulling() {
    return getBoundingBox().inflate(9.0);
}
```

## 大きさと負荷

- 高さ約9.3ブロック、鼻先から尾の先まで約13ブロックです。
- 当たり判定は `sized(3.5F, 8.0F)` くらいから調整してください。
- 1体ならボス向けの量ですが、複数同時に出すとFPSが落ちる可能性があります。
