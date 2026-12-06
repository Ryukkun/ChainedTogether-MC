# マイクラ移動挙動の網羅監査・バグ抽出＆改善提案書

> 本ドキュメントは、[minecraft-movement-physics.md](minecraft-movement-physics.md) のクライアント／サーバー バイトコード解析結果をもとに、Minecraft のあらゆる移動状況に対して現行コードの潜在バグ・不具合を洗い出し、改善方針を整理したものです。

---

## 1. 現行コードから検出されたバグ・問題点一覧（重要度順）

### 🔴 Critical（明確なバグ・プレイ不能レベル）

| # | 状況 | 現行コードの原因箇所 | 発生する現象・メカニズム |
| :-: | :--- | :--- | :--- |
| **C-1** | **水上ボート** | [ChainPhysicsTask.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsTask.kt#L212)<br>[ChainPhysicsCalculator.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsCalculator.kt#L130-L143) | 水上のボートは `boat.isOnGround == false` のため**「空中落下中」と誤認**される。毎 Tick `GRAVITY_PER_TICK = -0.05` が強制適用されて水中に沈み、`AbstractBoat` の `status` が `UNDER_WATER` になって `outOfControlTicks >= 60` で**強制降車 (`ejectPassengers`)**・浮力との喧嘩による上下バウンドが起きる。 |
| **C-2** | **水中（泳ぐ・浮く）＆ 溶岩** | [ChainPhysicsTask.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsTask.kt#L212)<br>[ChainPhysicsCalculator.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsCalculator.kt#L130-L143) | `isInWater` / `isInLava` / `isSwimming` の判定が一切ない。水中・溶岩内は `isOnGround == false` のため空中扱いされ、**バニラ水中重力（`-0.005`）の10倍の `-0.05` が毎 Tick かかり、海底・溶岩底へ強制的に引きずり込まれる**。 |
| **C-3** | **クリエイティブ飛行 (`isFlying`)** | [ChainPhysicsTask.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsTask.kt#L212)<br>[ChainPhysicsCalculator.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsCalculator.kt#L130-L143) | `affect-creative: true` だが `player.isFlying` を見ていないため、**空を飛んでいるクリエイティブプレイヤーに `-0.05` の重力がかかって勝手に落下し始める**。 |
| **C-4** | **2人乗り乗り物への二重 `setVelocity` 上書き** | [ChainPhysicsTask.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsTask.kt#L129-L135) | ボート・ラクダ等の2人乗り乗り物に A・B が同乗し、外に C がいる場合、`pendingPulls` がプレイヤーUUID単位のため、**同じ乗り物エンティティに対して 1 Tick に 2 回 `vehicle.velocity = ...` が呼ばれて後勝ちで上書き**される。 |

---

### 🟠 High（操作感の大きな悪化・挙動不審）

| # | 状況 | 現行コードの原因箇所 | 発生する現象・メカニズム |
| :-: | :--- | :--- | :--- |
| **H-1** | **引っ張り時の「縮む→進む→戻される」往復振動** | [ChainPhysicsCalculator.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsCalculator.kt#L45) | `d <= maxDistance` で完全 OFF、`d > maxDistance` で即 ON の不連続スイッチになっている。`CraftEntity.setVelocity` → `ServerEntity.sendChanges` → ネットワーク往復（Ping）→ クライアント次 Tick の遅延（最低2〜3 Tick）により、**過補正→縮む→介入OFF→前進→超過**の往復が発生する。 |
| **H-2** | **伸びた状態でのジャンプ・自由落下の不自然さ** | [ChainPhysicsCalculator.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsCalculator.kt#L12-L15)<br>[ChainPhysicsCalculator.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsCalculator.kt#L22-L25) | ① ジャンプした瞬間に `isOnGround` が `true → false` になり重みが `1.0 → 0.35` に1 Tickで急変し急に引き戻される。<br>② クライアントは `move()` の**後**に重力 `-0.08` と減衰 `0.91 / 0.98` を掛けるため、毎 Tick `setVelocity` するとバニラ重力が消え、現行の自前 `-0.05` では**低重力でフワフワ浮く**。 |
| **H-3** | **エリトラ滑空 (`isGliding`)・激流 (`isRiptiding`)** | [ChainPhysicsTask.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsTask.kt#L202-L220) | `isGliding` / `isRiptiding` 未考慮。滑空中に鎖が張ると `travelFallFlying()` の揚力計算が毎 Tick `setVelocity` で上書き破壊され、**空中で急失速して墜落**する。 |
| **H-4** | **トロッコ (`Minecart`) の脱線・振動** | [ChainPhysicsTask.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsTask.kt#L222-L231) | レール上を走るサーバー主導のトロッコに横・上方向の `setVelocity` を直接上書きするため、**脱線やパワードレールとの激しい振動**を引き起こす。 |
| **H-5** | **ハシゴ・ツタの登りにくさ** | [ChainPhysicsCalculator.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsCalculator.kt#L121-L129) | クライアントはツタ・ハシゴ登り時に `move()` 後 `y = 0.2` を次 Tick へ持ち越すが、伸び切り時に毎 Tick `setVelocity` で上書きされると `0.2` が潰れ、登れなくなる・ずり落ちる。 |

---

### 🟡 Medium（エッジケース・レアな不具合）

| # | 状況 | 現行コードの原因箇所 | 発生する現象・メカニズム |
| :-: | :--- | :--- | :--- |
| **M-1** | **同一ワールド内での長距離テレポート**（エンパ・コーラスフルーツ・`/tp`） | [PlayerLifecycleListener.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/listener/PlayerLifecycleListener.kt#L135) | 別ディメンション移動は全員追従 TP するが、同一ワールド内で 50〜100m 離れた場合の安全弁がなく、壁に叩きつけられながら延々と引きずられる。 |
| **M-2** | **ベッド就寝 (`isSleeping`)** | [ChainPhysicsTask.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsTask.kt#L158-L163) | 就寝中のプレイヤーにも `setVelocity` が送られ続ける。 |
| **M-3** | **右クリック引き寄せ (`ReelManager`) の乗り物・ベッド対象** | [ReelManager.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/manager/ReelManager.kt#L118-L135) | 相手がボートやトロッコに乗った状態でも引き寄せ対象になり、乗り物ごと空中へ引っ張り上げようとしてしまう。 |
| **M-4** | **氷・クモの巣・粉雪** | [ChainPhysicsCalculator.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsCalculator.kt#L125-L129) | 氷上の滑走が `0.65` で急停止し、クモの巣内（`!isOnGround`）で `-0.05` 重力がかかる。 |
| **M-5** | **乗り物乗車中のフラグ混在** | [ChainPhysicsTask.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsTask.kt#L216-L218) | `targetEntity` が乗り物なのに `player.isClimbing` / `player.isSneaking` をそのまま `PlayerPhysicsState` に詰めている。 |

---

## 2. 体系的な改善提案（3フェーズ構成）

すべてを一度に複雑にするのではなく、**「エンティティの移動モード（`MovementMedium`）を正確に分類する」**ことと、**「バニラと同じ物理定数・ソフト境界を使う」**ことで、シンプルかつバグの出ない構造にできます。

### Phase 1：移動媒体（`MovementMedium`）の導入と致命的バグの根絶【最優先】

現在の `isOnGround` / `isClimbing` の 2 値フラグをやめ、`PlayerPhysicsState` に**明確な移動モード enum** を持たせます：

```kotlin
enum class MovementMedium {
    GROUND,          // 通常地上（ブロック接地）
    AIR,             // 通常の空中（落下・ジャンプ中）
    CLIMBING,        // ハシゴ・ツタ・足場
    WATER,           // 水中・泳ぎ（isInWater）
    LAVA,            // 溶岩内（isInLava）
    FLYING,          // クリエイティブ飛行・エリトラ滑空（重力補償なし）
    BOAT,            // ボート（水上・陸上問わず Y 軸に一切触れない）
    MINECART,        // トロッコ（レール上の脱線を防ぐため水平減速/制限のみ or 降車）
    RIDDEN_LIVING    // 馬・ラクダ・ストライダー等の騎乗モブ
}
```

#### 各モードの具体的な扱い
1. **`BOAT`（ボート）**:
   * **Y 軸は絶対にいじらない**（`deltaY = 0`、重力補償なし、`boat.velocity.y` をそのまま維持）。これにより水没・強制降車・浮力ケンカが **100% 消滅**する。
   * 水上・陸上ともに `groundWeight` 相当の重みにし、水平方向（X, Z）の引き戻しだけを緩やかに適用する。
2. **`WATER` / `LAVA`（水中・溶岩）**:
   * バニラ解析結果に合わせて、水中は重力 `-0.005`（または Y 軸はプレイヤーの現在速度をほぼそのまま維持＋減衰 `0.80`）、溶岩は重力ほぼゼロ＋減衰 `0.50` にする。**海底・溶岩底へ沈められるバグを完全に解消**。
3. **`FLYING`（クリエイティブ飛行・エリトラ滑空）**:
   * 重力補償を **0.0** にし、鎖方向の引き戻しだけ行う（飛行中に勝手に落ちなくなる／エリトラ急失速を防ぐ）。
4. **`MINECART`（トロッコ）**:
   * 鎖が伸び切ったときは「トロッコの進行方向（レール軸）の速度を制限する」か、あるいは Y 軸に触れず水平のみ小さく戻す（脱線防止）。
5. **エンティティ単位の集約（2人乗り衝突防止）**:
   * `pendingPulls` のキーを「プレイヤー UUID」ではなく **「実際に速度を適用する `targetEntity.uniqueId`」** に統一し、同乗者2人分が同じボートに重複適用・上書きされるバグを防ぐ。
6. **就寝中 (`isSleeping`)・引き寄せ対象外**:
   * `isSleeping` のプレイヤーには物理引っ張りをスキップ。`ReelManager` でも `target.isInsideVehicle || target.isSleeping` は対象外にする。

---

### Phase 2：バニラ忠実な重力・空気抵抗 ＋ ソフト境界（往復＆ジャンプ不審の解消）

バイトコード解析で確定した **「`setVelocity` は前 Tick 末の重力 `-0.08` と減衰 `0.91 / 0.98` を上書き消去する」** 事実に基づき、以下を導入します：

1. **バニラ完全準拠の空中 1 Tick 予測**:
   * `AIR` モードで `setVelocity` を送るとき、鎖に垂直な成分（接線成分）には自前の `-0.05` ではなく、バニラ `travelInAir()` と完全一致する **`y = (v_y - 0.08) * 0.98`、水平 `× 0.91`** を適用する。
   * これにより、**鎖が張っている間も「自由落下」「ジャンプの放物線」がバニラとほぼ同じ感覚**になる。
2. **ジャンプ時の重み急変防止（コヨーテタイム / 緩やかな遷移）**:
   * 地面から離れた直後の `4〜5 ticks`（または上昇中 `v_y > 0.05`）は、`groundWeight` から `airWeight` へ一気に落とさず段階的に遷移させる。これにより**「伸びた状態でジャンプした瞬間に急に吹き飛ばされる」挙動が消える**。
3. **ソフトゾーンによる「縮む→進む→戻される」の解消**:
   * `maxDistance` の **90%（例: 7.2m）〜 100%（8.0m）** の区間で、**相手から遠ざかる方向（外向き）の速度成分だけを滑らかに削る（ブレーキをかける）**。
   * これにより、`8.0m` の境界にドンッと綺麗に止まり、ON/OFF スイッチによる跳ね返り往復が大幅に減る（Ping が高い環境でも過補正が起きにくくなる）。
4. **ハシゴ・ツタ (`CLIMBING`) の上昇保護**:
   * `CLIMBING` モードで上向きに登ろうとしているとき（`v_y > 0`）は、下向きに引き剥がす成分が強くない限り `y` を最低 `+0.15〜0.2` 付近で保護する。

---

### Phase 3：長距離テレポート安全弁（エンダーパール・コーラスフルーツ対策）

* 同一ワールド内で 2 人の距離が極端に離れた場合（例: `maxDistance * 3.0` = `24m` 以上、エンダーパールや `/tp` 直後など）は、延々と引きずり回さずに「TP した側の近くへ安全 TP（または警告付きで段階引き戻し）」するオプションを検討。

---

## 3. 推奨する進め方

いきなり全部盛り込むと検証が難しくなるため、以下の順番で進めるのが最も安全で確実です：

1. **まずは Phase 1（`MovementMedium` 導入：ボート・水中・溶岩・飛行・2人乗り・就寝のバグ修正）**
2. **次に Phase 2（バニラ準拠の重力 `-0.08` / `0.98` / `0.91` ＋ ジャンプ重み緩和 ＋ ソフトゾーンブレーキ）**
3. **必要に応じて Phase 3（同ワールド長距離 TP 対策）**
