# ChainedTogether-MC 実施計画書

## 1. アーキテクチャ & パッケージ構成
Bukkit/Paper API に依存する層（Listener / Command / Task / Entity操作）と、純粋な計算・ドメイン層（PhysicsCalculator / Topology / GroupModel）を明確に分離し、単体テストでコアロジックのバグを事前に潰せる設計とする。

```text
src/main/kotlin/fox/ryukkun_/chainedTogetherMC/
├── ChainedTogetherMC.kt              # プラグインメインクラス（起動・終了処理、依存注入）
├── config/
│   ├── PluginConfig.kt               # BoostedYAML を用いた config.yml の型安全ラッパー
│   └── Messages.kt                   # Adventure MiniMessage を用いたメッセージ・UI構築
├── model/
│   ├── ChainTopology.kt              # トポロジー (CHAIN, HUB, MESH) とリンクペア生成アルゴリズム
│   ├── ChainGroup.kt                 # グループ状態・メンバー順序・個別設定・一時停止/猶予管理
│   └── LinkPair.kt                   # 順序非依存のプレイヤーペア値オブジェクト (UUID, UUID)
├── manager/
│   ├── GroupManager.kt               # 複数グループのCRUD、プレイヤー逆引き辞書、groups.yml 永続化
│   └── RequestManager.kt             # 非OP近接連結リクエストの有効期限・承認/拒否管理
├── physics/
│   ├── PhysicsParameters.kt          # 物理計算パラメータ & プレイヤー物理状態スナップショット
│   ├── ChainPhysicsCalculator.kt     # 純粋Kotlinの物理演算（Spring-Damper・重み配分・NaN/上限ガード）
│   └── ChainPhysicsTask.kt           # 毎tick実行タスク（オンライン/ワールド判定・Velocity/乗り物適用・ActionBar）
├── visual/
│   ├── ChainCurveCalculator.kt       # カテナリー曲線（放物線たるみ）座標列 & クォータニオン回転計算
│   └── ChainVisualManager.kt         # BlockDisplay プール管理・Transformation更新・PDCクリーンアップ
├── command/
│   └── ChainCommandRegistrar.kt      # Paper Native Brigadier API による /chain コマンド体系登録
└── listener/
    ├── PlayerLifecycleListener.kt    # Join / Quit / Death / Respawn / WorldChange / GameMode
    ├── TeleportAndMovementListener.kt# 長距離テレポート制御・エリトラ制限
    ├── CombatListener.kt             # 同一グループ内のフレンドリーファイア（誤爆）防止
    └── EntityCleanupListener.kt      # チャンクロード時の孤立 BlockDisplay エンティティ自動削除
```

---

## 2. 導入する外部パッケージ・ビルド構成 (`build.gradle.kts`)
- `dev.dejvokep:boosted-yaml:1.3.7`
  - 設定ファイル (`config.yml`) およびグループ永続化データ (`groups.yml`) の読み書き・マイグレーションに使用。
  - ShadowJar にて `fox.ryukkun_.chainedTogetherMC.libs.boostedyaml` へリロケートし、他プラグインとのクラス競合を防止。
- `org.junit.jupiter:junit-jupiter:5.11.4`
  - 物理計算（ゼロ距離時の `NaN` 防止、速度クランプ、スニーク・ハシゴ重み配分）、カテナリー曲線計算、トポロジー生成、オフラインバイパス連結の単体テストに使用。
- Paper API 26.3 標準同梱ライブラリ:
  - `io.papermc.paper.command.brigadier.*` (Brigadier Commands)
  - `net.kyori.adventure.*` (Adventure / MiniMessage)
  - `org.joml.*` (Vector3f / Quaternionf)

---

## 3. 段階的実装フェーズとコミット計画

各フェーズごとにコンパイル・単体テストを実行し、動作を確認した上で適切な粒度で Git コミットを行う。

### Phase 1: 基盤・設定管理・ドメインモデル・永続化の実装
1. `build.gradle.kts` に BoostedYAML・Shadowリロケーション・JUnit 5 を追加。
2. `src/main/resources/config.yml` の作成（全設定項目と丁寧な日本語コメント）。
3. `LinkPair`, `ChainTopology`, `ChainGroup` の実装。
4. `PluginConfig`, `Messages`, `GroupManager`（`groups.yml` 保存・読込含む）の実装。
5. `ChainTopologyTest`, `ChainGroupTest` の単体テスト作成・実行。
- **Commit 1**: `feat: add configuration, group models, topology, and YAML persistence`

### Phase 2: 物理演算エンジンの実装と単体テスト
1. `PhysicsParameters`（地上・ハシゴ・空中・スニーク状態を含むスナップショット）の定義。
2. `ChainPhysicsCalculator` の実装：
   - Spring-Damper による張力計算
   - 状態別重み（地上 / ハシゴ `isClimbing` / 空中 / スニーク）による引き寄せ比率配分
   - 宙吊り時の落下減衰計算
   - ゼロ距離ガード（`d < 1e-4` での `NaN` 防止）および `max-pull-velocity` 上限クランプ
3. `ChainPhysicsTask` の実装（毎tickのペア走査、乗り物 `player.vehicle` 対応、`fallDistance` 抑制、ActionBar張力ゲージ表示）。
4. `ChainPhysicsCalculatorTest` の単体テスト作成・実行。
- **Commit 2**: `feat: implement chain physics calculator, tick task, and unit tests`

### Phase 3: 視覚表現エンジン (`BlockDisplay`) の実装
1. `ChainCurveCalculator` の実装：
   - 2点間の距離と最大長に応じた放物線たるみ座標列の算出
   - 各セグメントの方向ベクトルから JOML `Quaternionf` 回転と中心軸補正オフセット $R \cdot (-t/2, 0, -t/2)$ の算出
2. `ChainVisualManager` の実装：
   - リンクペアごとの `BlockDisplay` インスタンス再利用プール
   - 張力警告時の発光色（Glow Color）制御
   - `isPersistent = false` + PDCタグ (`chainedtogether:chain_display`) 刻印
3. `EntityCleanupListener` の実装（起動時・チャンクロード時の残存エンティティ一掃）。
4. `ChainCurveCalculatorTest` の単体テスト作成・実行。
- **Commit 3**: `feat: implement BlockDisplay chain renderer and orphan entity cleanup`

### Phase 4: コマンド体系・非OP近接連結フローの実装
1. `RequestManager` の実装（招待の作成・30秒タイムアウト・承認/拒否・ログアウト時破棄）。
2. `ChainCommandRegistrar` の実装（Paper `LifecycleEvents.COMMANDS`）：
   - 一般コマンド: `/chain link <player>`, `/chain accept [player]`, `/chain deny [player]`, `/chain leave`, `/chain info`
   - 距離チェック・同一ワールドチェック・グループ合流ルール・クリック可能なチャットボタン
   - 管理者コマンド: `/chain admin <create|add|remove|delete|list|set|reload>`
3. `plugin.yml` の権限（`chainedtogether.use`, `chainedtogether.admin`）設定。
- **Commit 4**: `feat: implement /chain commands and non-OP proximity linking`

### Phase 5: エッジケース・イベントリスナー群と全体統合
1. `PlayerLifecycleListener` の実装：
   - 死亡時処理（`PAUSE` / `SHARED_DEATH` / `UNLINK`）と連鎖死亡ループ防止ガード
   - リスポーン時処理（仲間への安全テレポート or 復帰猶予時間付与）
   - ログアウト時の即時エンティティ破棄とオフラインバイパス連結、ログイン時の猶予時間・遠距離復帰処理
   - ワールド移動時の自動一時停止・再接続、ゲームモード（Spectator / Creative）対応
2. `TeleportAndMovementListener`（長距離テレポート時の `PAUSE` / `PULL_OTHERS` / `CANCEL`、エリトラ制御）の実装。
3. `CombatListener`（同一グループ内のフレンドリーファイア防止）の実装。
4. `ChainedTogetherMC` メインクラスでの全コンポーネント結線と `onDisable` 終了処理。
- **Commit 5**: `feat: implement lifecycle, teleport, and combat edge-case listeners`

### Phase 6: ビルド検証・テスト総点検
1. `./gradlew test` による全単体テストのパス確認。
2. `./gradlew shadowJar` / `./gradlew build` によるプラグインJAR生成と警告ゼロ確認。
- **Commit 6**: `test: verify full build and unit test suite`
