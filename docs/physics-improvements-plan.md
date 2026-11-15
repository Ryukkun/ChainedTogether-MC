# 鎖物理演算の改善（暴走防止 ＆ 自然な落下・振り子挙動）実施計画書

## 1. なぜ「暴走（異常加速）」が発生したのか（原因分析）
直前の修正では、前tickとの座標差分 $\vec{v}_{\text{true}} = \vec{P}(t) - \vec{P}(t-1)$ を毎tick計算し、それに引っ張り力 $\Delta \vec{v}$ を足して `setVelocity(v_true + delta)` を送信していました。
これには以下の**正帰還（ポジティブフィードバック）ループ**の問題がありました：

1. **速度の無限蓄積ループ**:
   - Tick 1 で `setVelocity(v + delta)` を送ると、クライアントが加速し、Tick 2 の座標差分 $\vec{v}_{\text{true}}$ はすでに `v + delta` に増えています。
   - Tick 2 でまだ距離が `max-distance` を超えていると、その増えた $\vec{v}_{\text{true}}$ にさらに `+ delta` を上乗せして `v + 2*delta` → `v + 3*delta` … と指数関数的に加速し、上限（`3.5` ブロック/tick＝時速250km相当）まで暴走して吹っ飛んでしまいます。
2. **すでに近づいている最中にも加速させ続けていた**:
   - 引っ張られて相手に向かって高速移動している最中も、距離が `8.0m` を切るまでは毎tickさらに加速ベクトルを加算し続けていたため、相手を猛スピードで追い越して反対側へ吹き飛ぶ（オーバーシュート発振）現象が起きていました。

---

## 2. 新しい物理モデル：「PBD 鎖軸速度射影法（Velocity Projection）」

暴走を**数学的に100%不可能**にしつつ、自由落下やジャンプの速度を自然に保つため、ゲーム物理エンジンでロープ・鎖の実装に用いられる **Position-Based Velocity Projection（鎖方向の速度射影＋垂直成分保存）** に刷新します。

### 2.1 アルゴリズムの仕組み

プレイヤーAからプレイヤーBへの単位方向ベクトルを $\hat{u} = (\vec{P}_B - \vec{P}_A) / d$、超過距離を $e = d - L_{\max}$ とします。

#### Step 1: 目標引き戻し速度 $v_{\text{pull}}$ の算出（加算ではなく「目標値」）
超過距離 $e$ と重み配分 $\text{share}_A$ から、鎖方向に必要な**目標引き戻し速さ** $v_{\text{pull}}$ を求めます：
$$v_{\text{pull}} = \min\left(v_{\max}, \; e \times k \times \text{share}_A\right)$$
（※前tickの速度に足し算するのではなく、「今この距離なら秒速何ブロックで引き寄せるべきか」という目標速さです。そのため何tick続いても絶対に暴走しません）

#### Step 2: すでに目標速度以上で近づいている場合は何もしない（パケット送信スキップ）
プレイヤーAの現在の実速度 $\vec{v}_{\text{true}}$ の鎖方向成分 $v_{\parallel} = \vec{v}_{\text{true}} \cdot \hat{u}$ を調べます。
- もし **$v_{\parallel} \ge v_{\text{pull}}$**（すでに必要な速さ以上で相手に向かって近づいている）なら、**`setVelocity` を一切呼ばずにスキップ**します。
- これにより、不要な速度上書きやオーバーシュート暴走が完全に消滅します。

#### Step 3: 鎖方向成分と「鎖に垂直な成分（落下・振り子）」の分離合成
プレイヤーの実速度 $\vec{v}_{\text{true}}$ を、**①鎖の向きの成分** と **②鎖と垂直な成分（接線成分 $\vec{v}_{\perp}$）** に分解します：
$$\vec{v}_{\perp} = \vec{v}_{\text{true}} - (\vec{v}_{\text{true}} \cdot \hat{u})\hat{u}$$

- **鎖と垂直なY成分（落下速度 $\vec{v}_{\perp, y}$）**:
  - 例えば2人が横に離れていて落下中（$\hat{u}$ が水平）のとき、落下速度 $v_y < 0$ は鎖と垂直（$\vec{v}_{\perp}$）なので**100%そのまま保持**されます。
  - さらに空中で `setVelocity` を呼ぶ際にクライアント側で1tick分の重力加算がリセットされるのを補うため、空中では重力補正（`-0.05`）を加えます。これにより横へ引っ張られながらも自然に落下します。
- **崖下での宙吊り（$\hat{u}$ が上下方向）**:
  - 上の人が崖の上にいて下の人が落ちた場合、落下速度 $v_y < 0$ は鎖の向き（$-\hat{u}$ 方向＝離れる方向）になるため、上の式によって**離れる方向の落下速度だけが綺麗に打ち消され**、上向きの引き戻し速度 $v_{\text{pull}}\hat{u}$ に置き換わります。また横方向の成分 $\vec{v}_{\perp}$ は残るため、自然な振り子のようにぶら下がります。
- **鎖と垂直な水平成分（$\vec{v}_{\perp, xz}$）**:
  - 横方向の慣性が無限に溜まらないよう減衰係数（`0.5`）を掛け、通常の歩行速度以下に制限します。

#### Step 4: 最終速度の適用
$$\vec{v}_{\text{new}} = \vec{v}_{\text{pull}} + \vec{v}_{\perp}^{\text{damped}}$$
上限 `max-pull-velocity`（デフォルトを `1.6` → `0.85` に適正化）でクランプして適用します。

---

## 3. 変更対象ファイルと手順
1. [PhysicsParameters.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/PhysicsParameters.kt) / [ChainPhysicsCalculator.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsCalculator.kt)
   - 加算方式（`deltaVelocity`）から、速度射影方式による目標速度算出（`targetVelocityA: Vec3?`, `targetVelocityB: Vec3?`、不要な場合は `null`）へ変更。
2. [ChainPhysicsTask.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsTask.kt)
   - 毎tickの座標差分から実速度を計測し、`targetVelocity != null` のプレイヤーにのみ目標速度を設定。
   - 空中での重力補償（`-0.05`）を適用し、落下中のスローモーション化を防止。
3. [config.yml](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/resources/config.yml) / [PluginConfig.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/main/kotlin/fox/ryukkun_/chainedTogetherMC/config/PluginConfig.kt)
   - `max-pull-velocity` のデフォルト値を `0.85` に調整。
4. [ChainPhysicsCalculatorTest.kt](file:///c:/Users/tkytw/IdeaProjects/ChainedTogether-MC/src/test/kotlin/fox/ryukkun_/chainedTogetherMC/physics/ChainPhysicsCalculatorTest.kt)
   - 「連続100tick実行しても速度が発散（暴走）しないこと」「横に引っ張られている最中も落下速度（$-Y$）が保持されること」「すでに近づいている時は介入しないこと」の単体テストを追加。
