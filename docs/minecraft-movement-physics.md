# Minecraft 26.2 / 26.3 移動・物理・速度同期 仕様書（バイトコード解析結果）

> 解析対象:
> - クライアント: `%APPDATA%\.minecraft\versions\26.2\26.2.jar` (`LocalPlayer`, `Player`, `LivingEntity`, `Entity`, `AbstractBoat`, `ClientPacketListener`, `ClientboundSetEntityMotionPacket`)
> - サーバー: `run\versions\26.3\paper-26.3.jar` (`CraftEntity`, `ServerEntity`)

---

## 1. サーバー `setVelocity` → クライアント反映までの全フロー

### 1.1 サーバー側 (`CraftEntity.setVelocity` → `ServerEntity.sendChanges`)
1. プラグインが `entity.velocity = Vector(x, y, z)` を呼ぶと、`CraftEntity.setVelocity` が実行される：
   - `Projectile` / `Minecart` 以外で危険速度（`isUnsafeVelocity`）の場合は警告例外を記録。
   - `entity.setDeltaMovement(Vec3)` でサーバー側の `deltaMovement` を書き換える。
   - `entity.syncVelocity = true` フラグを立てる（**この時点ではまだパケットは送信されない**）。
2. サーバーの Tick 末に `ServerEntity.sendChanges()` が実行される：
   - `entity.syncVelocity == true` を検知。
   - `ServerPlayer` の場合、`PlayerVelocityEvent` を発火（キャンセルされなければ続行）。
   - `entity.syncVelocity = false` に戻し、`new ClientboundSetEntityMotionPacket(entity)` を `sendToTrackingPlayersAndSelf(...)` で送信する。
   - `ClientboundSetEntityMotionPacket` は `Vec3.LP_STREAM_CODEC`（低精度量子化フォーマット）でエンコードされる。

### 1.2 クライアント側 (`ClientPacketListener.handleSetEntityMotion`)
1. `PacketUtils.ensureRunningOnSameThread(...)` により、**クライアントのメインスレッド上で Tick 境界（パケット処理フェーズ）に実行**される。
2. `level.getEntity(packet.id())` を取得し、`entity.lerpMotion(packet.movement())` を呼ぶ。
3. `Entity.lerpMotion(Vec3)` の中身は **単純に `this.setDeltaMovement(vec3)` のみ**（補間ではなく即座に `deltaMovement` を置換する）。

---

## 2. クライアント側 `LocalPlayer` 1 Tick の実行順序

`LocalPlayer.tick()` の流れ：
1. **`super.tick()`（`AbstractClientPlayer.tick` → `Player.tick` → `LivingEntity.tick`）**
   - この中で `LivingEntity.aiStep()` が呼ばれる（実際の移動計算はすべてここで行われる）。
2. **入力状態送信**: 前 Tick と入力が変わっていれば `ServerboundPlayerInputPacket` を送信。
3. **位置パケット送信**:
   - **乗り物に乗っている場合 (`isPassenger()`)**:
     - `ServerboundMovePlayerPacket.Rot` を送信。
     - `rootVehicle.isLocalInstanceAuthoritative()`（ボートなど、自分が操縦者の場合）が `true` なら **`ServerboundMoveVehiclePacket.fromEntity(rootVehicle)`** を送信（クライアントが乗り物の座標を主導）。
   - **徒歩の場合**:
     - `LocalPlayer.sendPosition()` を呼び、`ServerboundMovePlayerPacket`（Pos / PosRot / Rot / StatusOnly）をサーバーへ送信。

---

## 3. `LivingEntity.aiStep()` 〜 `travelInAir()` の正確な計算式と順序

`LivingEntity.aiStep()` 内で毎 Tick 以下の順番に処理されます：

### Step 1: 入力とジャンプ (`aiStep`)
1. `applyInput()`: キー入力から `xxa`（左右）、`zza`（前後）、`jumping`、`shift` を取得。
2. **ジャンプ判定**:
   - `jumping == true` かつ `onGround() == true` かつ `noJumpDelay == 0` のとき `jumpFromGround()` を実行：
     - `deltaMovement.y = max(getJumpPower(), deltaMovement.y)`（標準 `getJumpPower() = 0.42f`）
     - スプリント中（`isSprinting()`）なら、向いている水平方向へ `(+sin * -0.2, 0, +cos * 0.2)` を加算。
     - `noJumpDelay = 10` をセット。

### Step 2: 移動ルーティング (`travel`)
1. `shouldTravelInFluid(fluidState)` が `true`（水中・溶岩内かつ流体上歩行不可） → `travelInFluid()`
2. `isFallFlying()`（エリトラ滑空） → `travelFallFlying()`
3. それ以外 → **`travelInAir()`**

### Step 3: `travelInAir()` の正確な順番（最重要）

```text
[Tick開始時の deltaMovement]  ← setVelocity パケットはこの値を書き換える
        │
        ▼
(1) 摩擦係数 friction を決定
    - onGround() == true : block.getFriction() * FRICTION_MODIFIER (通常ブロック 0.6f, 氷 0.98f, 青氷 0.989f, スライム 0.8f)
    - onGround() == false: 1.0f
        │
        ▼
(2) handleRelativeFrictionAndCalculateMovement(input, friction)
    ├─ 2a. moveRelative(getFrictionInfluencedSpeed(friction), input)
    │      - onGround & friction > 0.6 のとき等: speed * (0.21600002f / friction^3)（通常ブロック 0.6 では 1.0 * speed）
    │      - 空中: getFlyingSpeed()（通常 0.02f、スプリント 0.026f、クリエイティブ飛行時は abilities.flyingSpeed × 1 or 2）
    │      ※ ここでプレイヤーの WASD 入力加速が deltaMovement に加算される
    │
    ├─ 2b. handleOnClimbable(deltaMovement)  [onClimbable() のとき]
    │      - resetFallDistance()
    │      - x, z を [-0.15, +0.15] にクランプ
    │      - y を max(y, -0.15) にクランプ
    │      - 足場(SCAFFOLDING)以外でスニーク中 & y < 0 なら y = 0.0（ハシゴ停止）
    │
    ├─ 2c. move(MoverType.SELF, deltaMovement)  ★ここで実際に座標が動く！
    │      - ブロック衝突判定・ステップアップ・onGround / horizontalCollision 更新
    │
    └─ 2d. 登攀上昇補正: (horizontalCollision || jumping) かつ (onClimbable() || 粉雪歩行可) なら
           返り値 vec.y = 0.2
        │
        ▼
(3) 重力適用（move() の「後」に計算される！）
    - LEVITATION 効果あり: y += (0.05 * (amp + 1) - y) * 0.2
    - 通常: y -= getEffectiveGravity()
      ※ getEffectiveGravity() は標準 0.08（落下中で SLOW_FALLING ありなら min(gravity, 0.01)）
      ※ クライアント未ロードチャンク上では y = -0.1 (minYより上) または 0.0
        │
        ▼
(4) 空気抵抗・摩擦減衰（move() の「後」に計算される！）
    - shouldDiscardFriction() == true なら減衰なし
    - 通常:
      - airDrag = computeModifiedFriction(0.91f, AIR_DRAG_MODIFIER)   // 標準 0.91f
      - horizontalDrag = friction * airDrag                             // 地上(0.6): 0.546f / 空中(1.0): 0.91f
      - verticalDrag = omnidirectionalAirMover() ? airDrag : computeModifiedFriction(0.98f, AIR_DRAG_MODIFIER) // 標準 0.98f
      - deltaMovement = (x * horizontalDrag, y * verticalDrag, z * horizontalDrag)
        │
        ▼
[次 Tick へ持ち越される deltaMovement]
```

### なぜ毎 Tick `setVelocity` すると自由落下や空気抵抗が消えるのか
* `move()` で実際に座標が動くのは **(2c)** であり、重力（`-0.08`）と空気抵抗（`×0.91`, `×0.98`）が掛かるのはその後の **(3)(4)**。
* **(3)(4)** の結果は「次 Tick の **(2c)**」で初めて座標に反映される。
* そのため、サーバーが毎 Tick `setVelocity` を送り続けると、**前 Tick の (3)(4) で計算された重力・減衰が毎 Tick パケットで上書き消去**され、送った `v` がそのまま移動量になる（＝重力や空気抵抗をサーバー側で補わない限り、バニラの自由落下・減衰が効かなくなる）。

---

## 4. 水中・溶岩内の移動 (`LivingEntity.travelInFluid`)

1. `travelInWater`:
   - 水平減衰 `waterSlowDown`（スプリント時 `0.9f`、通常 `getWaterSlowDown()` = `0.8f`、水中歩行エンチャント `WATER_MOVEMENT_EFFICIENCY` により最大 `0.546f` 方向へ補間、イルカの好意 `0.96f`）。
   - `moveRelative(speed, input)`（基本 `0.02f`）→ `move(SELF, deltaMovement)`。
   - 移動後に `x *= waterSlowDown`, `y *= 0.8`, `z *= waterSlowDown` を適用。
   - `getFluidFallingAdjustedMovement`: スプリント中でなければ `y -= gravity / 16.0`（`0.08 / 16 = 0.005`、微小値クランプ `-0.003`）。
   - `Player.travel`: 泳ぎ（`isSwimming`）時は視線Y角に応じて上下移動速度を調整（`lookY < -0.2 ? 0.085 : 0.06`）。
2. `travelInLava`:
   - `moveRelative(0.02f, input)` → `move(SELF, deltaMovement)` → 浅い溶岩では `(0.5, 0.8, 0.5)` 倍、さらに `getFluidFallingAdjustedMovement`。

---

## 5. ボートの移動仕様 (`AbstractBoat`)

### 5.1 権限とパケット
* プレイヤーが操縦しているボートは `isLocalInstanceAuthoritative() == true` となり、**クライアント側で `AbstractBoat.tick()` が物理計算を回して `ServerboundMoveVehiclePacket` で座標をサーバーへ送る**。
* サーバーから `boat.velocity = v` を送ると、クライアントは `ClientboundSetEntityMotionPacket` を受信し `AbstractBoat.lerpMotion` → `setDeltaMovement(v)` で一旦反映する。

### 5.2 `AbstractBoat.tick()` の処理順
1. `status`（`IN_WATER`, `UNDER_FLOWING_WATER`, `UNDER_WATER`, `IN_AIR`, `ON_LAND`）を更新。
   - `UNDER_WATER` / `UNDER_FLOWING_WATER` が連続すると `outOfControlTicks` が増加し、サーバー側で **60 ticks 以上になると `ejectPassengers()`（強制降車）** が発動する。
2. `isLocalInstanceAuthoritative()` のとき：
   - **`floatBoat()`**:
     - デフォルト重力は `getDefaultGravity() = 0.04`（プレイヤーの半分）。
     - 状態別の水平ドラッグ（`invFriction`）：
       - `IN_WATER` / `UNDER_FLOWING_WATER` / `IN_AIR`: **`0.9f`**
       - `UNDER_WATER`: **`0.45f`**
       - `ON_LAND`: `landFriction`（地上摩擦）
     - `x *= invFriction`, `z *= invFriction`, `y += yd`（重力・微小沈降）。
     - 浮力 `buoyancy > 0`（`IN_WATER` 時など）の場合：`y = (y + buoyancy * (0.04 / 0.65)) * 0.75`。
   - **`controlBoat()`**（クライアントのみ）: パドル入力に応じて `deltaRotation` や前進・後退加速を加算し、`ServerboundPaddleBoatPacket` を送信。
   - **`move(MoverType.SELF, getDeltaMovement())`**: 実際にボートを移動。

### 5.3 鎖プラグインでボートがバグりやすい理由（解析からの結論）
1. **水上のボートは `isOnGround() == false`**：
   - `LivingEntity` 用の「空中なら重力 `-0.05` を足す」処理をボートにも適用すると、毎 Tick 水中へ押し沈められ、`status` が `UNDER_WATER` になり `outOfControlTicks >= 60` で強制降車や上下バウンドが起きる。
2. **操縦中はクライアントが `ServerboundMoveVehiclePacket` を毎 Tick 送ってくる**：
   - サーバー側で `boat.velocity` を更新しても、クライアントの `floatBoat()` + `controlBoat()` と競合しやすく、Y軸に触れると浮力計算が破綻する。水平方向（X, Z）のみに介入し、Y軸には触れないのが安全。

---

## 6. 鎖プラグイン実装への実践的まとめ

1. **軸方向（1次元）だけを見る設計が安全**：
   - `setVelocity` を送る場合でも、鎖が水平に張っているなら **Y成分はクライアント側の前 Tick 結果（または重力+0.98減衰を忠実に再現した値）を壊さない** ことが重要。
2. **毎 Tick `setVelocity` を送り続けない**：
   - `d <= maxDistance` で介入不要な Tick に `setVelocity` を送らなければ、バニラの `(move -> 重力-0.08 -> 減衰0.91/0.98)` がそのまま綺麗に機能する。
3. **ボート／水中は別枠で Y 軸を保護**：
   - `targetEntity is Boat` や `isInWater` の場合は重力補償を一切入れず、水上では地上相当の重み・水平のみの引き戻しにする。
