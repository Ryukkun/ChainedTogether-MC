# ChainedTogether-MC 実施計画書（改訂版）

## 1. アーキテクチャ & パッケージ構成
```text
src/main/kotlin/fox/ryukkun_/chainedTogetherMC/
├── ChainedTogetherMC.kt              # プラグインメインクラス（起動・終了処理、強制終了時のGameMode/Entity復元）
├── config/
│   ├── PluginConfig.kt               # BoostedYAML を用いた config.yml の型安全ラッパー
│   └── Messages.kt                   # Adventure MiniMessage を用いたメッセージ・UI構築
├── model/
│   ├── ChainTopology.kt              # トポロジー (CHAIN, RING, HUB) とリンクペア生成アルゴリズム
│   ├── ChainGroup.kt                 # グループ状態・メンバー順序・個別設定・死亡待機除外リンク計算
│   └── LinkPair.kt                   # 順序非依存のプレイヤーペア値オブジェクト (UUID, UUID)
├── manager/
│   ├── GroupManager.kt               # オンメモリでの複数グループ管理・プレイヤー逆引き辞書
│   ├── RequestManager.kt             # 連結リクエストの有効期限・承認/拒否管理
│   └── RespawnManager.kt             # 死亡後10秒待機・スペクテイター強制憑依(ride)・復帰位置決定・状態復元管理
├── physics/
│   ├── PhysicsParameters.kt          # 物理計算パラメータ & プレイヤー物理状態スナップショット
│   ├── ChainPhysicsCalculator.kt     # 純粋Kotlinの物理演算（Spring-Damper・重み配分・NaN/上限ガード）
│   └── ChainPhysicsTask.kt           # 毎tick実行タスク（オンライン/ワールド判定・Velocity/乗り物適用・ActionBar）
├── visual/
│   ├── ChainCurveCalculator.kt       # カテナリー曲線（放物線たるみ）座標列 & クォータニオン回転計算
│   └── ChainVisualManager.kt         # BlockDisplay プール管理・Transformation更新・PDCクリーンアップ
├── command/
│   └── ChainCommandRegistrar.kt      # Paper Native Brigadier API による /chain コマンド体系（遠距離TP合流対応）
└── listener/
    ├── PlayerLifecycleListener.kt    # Death / Respawn /Spectate固定 / Quit離脱 / WorldChange全員同時移動
    ├── TeleportAndMovementListener.kt# スペクテイター待機中の不正TP防止・乗り物安全降車
    ├── CombatListener.kt             # 同一グループ内のフレンドリーファイア（誤爆）防止
    └── EntityCleanupListener.kt      # チャンクロード時の孤立 BlockDisplay エンティティ自動削除
```

---

## 2. 事前バグ検証と防止設計（重点チェック項目）

ご指定いただいた新仕様において、Minecraft（PaperMC）の内部仕様上バグになりやすい以下の10項目を事前に特定し、対策を組み込みます。

| # | 想定されるバグ・問題 | 発生原因 | 実装する防止策 |
| :- | :--- | :--- | :--- |
| **1** | **`RING`（円状）トポロジーで2人の時に鎖が2本重複生成される** | 先頭と末尾を無条件に繋ぐと `[A, B]` で `A-B` と `B-A` が重複する | `RING` では人数が2人の場合は `A-B` の1本のみ、3人以上の場合に `last - first` を追加し、`distinct()` で重複を完全排除する。 |
| **2** | **死亡イベント直後に `spigot().respawn()` を呼ぶとインベントリや体力計算が壊れる** | `PlayerDeathEvent` の処理完了前に同一スタック内でリスポーン処理が割り込むため | `PlayerDeathEvent` 内では鎖の一時解除と死亡状態の記録のみを行い、**必ず 1 tick 後 (`runTask`)** に `spigot().respawn()` を実行して死亡画面をスキップする。 |
| **3** | **スペクテイター強制憑依 (`spectatorTarget`) が効かない／すぐ外れる** | ①対象と座標が離れているとクライアント側でエンティティが存在せず憑依に失敗する<br>②Shift（スニーク）入力で抜けられる | ①憑依前にまず対象メンバーの座標へ `teleport` し、チャンク・エンティティ読込後に `spectatorTarget` を設定する。<br>②Paperの `PlayerStopSpectatingEntityEvent` を捕捉し、10秒待機中かつ生存メンバーがいる間は `event.isCancelled = true` で離脱を完全ブロックする。<br>③毎tickの監視でも万が一 `spectatorTarget` が外れていたら再設定する。 |
| **4** | **スペクテイター憑依先のチームメイトが途中で死亡・ログアウトすると視点が宙に浮く** | 憑依先エンティティが死亡/消滅するため | 他のメンバーが死亡・ログアウトした際、現在10秒待機中のメンバー全員の憑依先を再評価し、別の生存メンバーがいれば即座にその人へ憑依先を切り替え、生存者が0人になったら `spectatorTarget = null`（自由移動可）に切り替える。 |
| **5** | **全員死亡中（自由スペクテイター中）に最初の1人が復活した際、残りの待機メンバーが置いていかれる** | 全滅判定が死亡時点のままだと、後から復活する人が合流できない | 最初の1人が10秒経過して自身の `spawnpoint` で復帰した瞬間、まだ待機中だった他のメンバーにとっては「生存メンバーが1人存在する」状態になるため、即座にその復活メンバーへ憑依させ、各自の10秒タイマー完了時にその近くで復帰させる。 |
| **6** | **10秒待機中（スペクテイター中）にログアウトやサーバー停止が起きると、次回ログイン時にスペクテイターのままになる** | プレイヤーの `GameMode.SPECTATOR` がプレイヤーデータにそのまま保存されるため | `PlayerQuitEvent` およびプラグインの `onDisable()` で、待機中プレイヤー全員の `spectatorTarget = null` と元の `GameMode`（`SURVIVAL` 等）を必ず復元してから終了させる。 |
| **7** | **ワールド移動の全員同時TPで無限ループ（StackOverflow / 多重TP）が発生する** | Aの移動でBをTP → Bの `PlayerChangedWorldEvent` が発火しまた全員をTP…となるため | `RespawnAndWorldTransferGuard`（転移中UUIDセット）を設け、プラグインによる追従TPで発生した `PlayerChangedWorldEvent` は無視する。 |
| **8** | **ネザーゲート移動で全員をTPさせた直後、仲間が即座に元のワールドへ送り返される** | ネザーゲートブロックの中にTPするため、ポータル接触判定が即座に発動する | 追従TPさせた全メンバーに `portalCooldown = 100`（5秒）を設定し、ゲートブロック内に出現しても逆流しないようにする。 |
| **9** | **ボート・馬・トロッコ乗車中のメンバーが強制TP（コマンド合流・ワールド移動）に失敗する** | Minecraftの仕様上、乗車中エンティティの別ワールド/長距離TPが拒否される場合がある | 強制TPの直前に必ず `player.leaveVehicle()` および `player.eject()` を実行してから安全にTPさせる。 |
| **10** | **遠距離から `/chain link` でTP合流した瞬間、相手が死亡待機中（スペクテイター）だった場合に落下・異常状態になる** | スペクテイターが壁の中や奈落上空にいる場合があるため | 連結対象のグループに生存メンバーがいる場合は生存メンバーの座標へTPし、もし相手が死亡待機中なら復帰するまで待つか安全座標へTPさせ、TP直後は `fallDistance = 0f` と物理猶予時間を付与する。 |

---

## 3. 段階的実装フェーズとコミット計画

### Phase 1: 基盤・設定管理・トポロジー (`CHAIN` / `RING` / `HUB`)・グループ管理の実装
1. `build.gradle.kts` に BoostedYAML・Shadowリロケーション・JUnit 5 を設定。
2. `src/main/resources/config.yml` の作成。
3. `LinkPair`, `ChainTopology`（`CHAIN`, `RING`, `HUB`）, `ChainGroup` の実装。
4. `PluginConfig`, `Messages`, `GroupManager`（オンメモリ管理）の実装。
5. `ChainTopologyTest`（特に `RING` の2人・3人・4人検証）と `ChainGroupTest` の単体テスト作成・実行。
- **Commit 1**: `feat: add configuration, group models, RING/CHAIN/HUB topology, and group manager`

### Phase 2: 物理演算エンジンの実装と単体テスト
1. `PhysicsParameters`, `ChainPhysicsCalculator` の実装（Spring-Damper・地上/ハシゴ/空中/スニーク重み配分・Velocity上限クランプ・ゼロ距離ガード）。
2. `ChainPhysicsTask` の実装（毎tick処理、乗り物対応、`fallDistance` 抑制、ActionBar張力ゲージ）。
3. `ChainPhysicsCalculatorTest` の単体テスト作成・実行。
- **Commit 2**: `feat: implement chain physics calculator, tick task, and unit tests`

### Phase 3: 視覚表現エンジン (`BlockDisplay`) の実装
1. `ChainCurveCalculator` の実装（放物線たるみ座標計算、クォータニオン回転、中心軸オフセット補正）。
2. `ChainVisualManager` の実装（`BlockDisplay` プール再利用、張力発光、PDCタグ刻印）。
3. `EntityCleanupListener` の実装（起動時・チャンクロード時の孤立鎖エンティティ削除）。
4. `ChainCurveCalculatorTest` の単体テスト作成・実行。
- **Commit 3**: `feat: implement BlockDisplay chain renderer and orphan entity cleanup`

### Phase 4: 死亡10秒待機・スペクテイター強制憑依・ワールド移動・ログアウト処理の実装
1. `RespawnManager` の実装：
   - 死亡時の鎖一時解除、1tick後の `spigot().respawn()` による死亡画面スキップ
   - 10秒カウントダウンタイマー、`GameMode.SPECTATOR` への切り替えと `spectatorTarget` 強制維持
   - 生存メンバー有無に応じた視点切り替え／自由移動切り替え
   - 10秒経過後の復帰座標決定（生存メンバーの近く or 自身の `respawnLocation` / `world.spawnLocation`）と鎖再接続
   - ログアウト時・サーバー停止時の確実な `GameMode` 復元
2. `PlayerLifecycleListener`, `TeleportAndMovementListener`, `CombatListener` の実装：
   - `PlayerStopSpectatingEntityEvent` による強制ride維持
   - `PlayerQuitEvent` によるグループ自動離脱
   - `PlayerChangedWorldEvent` によるグループ全員同時ワールド移動（無限ループ防止ガード & `portalCooldown` 付与）
- **Commit 4**: `feat: implement 10s spectator respawn system, logout leave, and group world transfer`

### Phase 5: 遠距離対応コマンド体系 & メインクラス統合の実装
1. `RequestManager` の実装。
2. `ChainCommandRegistrar` の実装（距離無制限の `/chain link`, `/chain accept` と成立時の安全自動TP、`deny`, `leave`, `info`, `admin` サブコマンド一式）。
3. `ChainedTogetherMC` メインクラスでの統合と `plugin.yml` の設定。
- **Commit 5**: `feat: implement /chain commands with auto-teleport and integrate plugin lifecycle`

### Phase 6: ビルド検証・テスト総点検
1. `./gradlew test` による全単体テストの実行・パス確認。
2. `./gradlew build` による ShadowJar ビルド成功・警告ゼロ確認。
- **Commit 6**: `test: verify full build and unit test suite`
