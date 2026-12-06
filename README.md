# ChainedTogether-MC

Minecraft（PaperMC 26.3）向けに、ゲーム **Chained Together** のように複数プレイヤーを物理演算つきの鎖で連結して遊べるプラグインです。

## 主な機能

* **物理演算つきの鎖連結（2ステップ合力方式）**
  * 鎖の最大距離（デフォルト `8.0m`）を超えると、お互いの状態（地上・スニーク踏ん張り・ハシゴ/ツタ・空中・水中・溶岩・飛行・エリトラ・ボート・トロッコ）に応じた重み比で引き合います。
  * `Attribute.GRAVITY` および低速落下（`SLOW_FALLING`）に対応したバニラ準拠の空中・水中物理、90%〜100% のソフトゾーン減速、ジャンプ時のコヨーテタイム重み遷移、通信ジッター耐性を備えています。
* **3種類の連結トポロジー**
  * `CHAIN`: 直列連結（A — B — C — D）
  * `RING`: 円状連結（全員が両隣と連結）
  * `HUB`: リーダー中心連結（リーダーに全員が連結、リーダー移譲に自動追従）
* **3D 鎖の視覚表現（`BlockDisplay`）**
  * 余裕があるときは放物線状に垂れ下がり、張力が高まると発光色が変化（通常: 白 / 警告: オレンジ / 限界: 赤 / 引き上げ中: シアン）します。
  * ActionBar に張力ゲージを表示します（Component キャッシュ＆差分送信で軽量化済み）。
* **落ちた仲間の引き上げ（リール機能）**
  * 地面またはハシゴ上で **スニークしながら棒（`STICK`）を持って右クリック** すると、視線方向にいる落下中・下方の仲間を崖上へ引き上げられます（引き上げアイテムは設定で変更可能）。
* **Hypixel Party 風リーダー制度（`/chain party`）**
  * グループごとにリーダーが自動設定され、離脱・ログアウト時は次のメンバーへ自動引き継ぎされます。
  * リーダーはフレンドリーファイア・連帯責任・鎖の形状・最大距離などのグループ個別設定を変更できます。
* **死亡待機＆連帯責任モード**
  * 通常モード: 死亡後 10 秒間は生存メンバーの視点へ強制スペクテイター憑依（地下透視防止の暗転付き）し、復帰時に仲間の近くへ再接続します。全員死亡時は各自のベッドまたはオーバーワールド初期スポーンへ復帰します。
  * 連帯責任モード（`shared-death`）: 誰か1人が死亡すると、グループ全員も道連れで即死します。
* **フレンドリーファイア 3段階設定**
  * `off`（無効） / `knockback`（ノックバックのみ・ダメージ0） / `on`（あり）をグローバルまたはグループ単位で切り替えられます。
* **ディメンション移動の自動追従**
  * ネザー・エンド等へ誰か1人が移動すると、グループ全員が自動で一緒に移動します。

---

## 動作環境

* **サーバー**: PaperMC `26.3`（`api-version: 26.3`）
* **Java**: Java 25

---

## インストール方法

1. リリースまたはビルドで生成された **`ChainedTogether-MC-1.0.0-all.jar`** をサーバーの `plugins/` フォルダに配置します。
   * ⚠️ `ChainedTogether-MC-1.0.0.jar`（`-all` なし）には Kotlin 標準ライブラリが含まれていないため、**必ず `-all.jar` を使用してください**。
2. サーバーを起動すると `plugins/ChainedTogether-MC/config.yml` が自動生成されます。

---

## コマンド一覧

エイリアス: `/chain`, `/ct`, `/chainedtogether`

### 一般プレイヤー向け（権限: `chainedtogether.use` / デフォルト: 全員）

| コマンド | 説明 |
| :--- | :--- |
| `/chain link <player>` | 相手に鎖の連結リクエストを送信（承認時に相手側へ自動TP合流） |
| `/chain accept [player]` | 届いた連結リクエストを承認して連結 |
| `/chain deny [player]` | 届いた連結リクエストを拒否 |
| `/chain leave` | 現在のグループから離脱して鎖を外す（※落下中はデフォルト禁止） |
| `/chain info` | 現在のグループ情報（リーダー・形状・ルール・メンバー）を表示 |
| `/chain help` | コマンド一覧を表示 |

### パーティーリーダー向け（`/chain party` / `/chain p`）

| コマンド | 対象 | 説明 |
| :--- | :---: | :--- |
| `/chain party info` | 全員 | 現在のパーティー情報を表示 |
| `/chain party set <項目> <値>` | リーダー | グループ個別設定を変更（`friendly-fire`, `shared-death`, `topology`, `max-distance`） |
| `/chain party transfer <player>` | リーダー | リーダー権限を別メンバーへ譲渡（`HUB` モード時は中心も移動） |
| `/chain party kick <player>` | リーダー | 指定メンバーをパーティーから外す（※落下中はデフォルト禁止） |
| `/chain party disband` | リーダー | パーティーを解散して全員の鎖を解除（※誰かが落下中はデフォルト禁止） |

### 管理者向け（権限: `chainedtogether.admin` / デフォルト: OP）

| コマンド | 説明 |
| :--- | :--- |
| `/chain config` | 現在のグローバル設定一覧を表示 |
| `/chain config <項目> <値>` | グローバル設定をゲーム内から変更し、`config.yml` へ即時保存 |
| `/chain admin create <group> <p1> <p2> [p3...]` | 指定メンバーで強制的にグループを作成・合流 |
| `/chain admin add <group> <player>` | 既存グループへメンバーを追加 |
| `/chain admin remove <group> <player>` | グループからメンバーを強制除外 |
| `/chain admin delete <group>` | グループを強制解散 |
| `/chain admin list` | 全アクティブグループ一覧を表示 |
| `/chain admin set <group> <項目> <値>` | グループ個別設定を変更（`topology`, `max-distance`, `pull-strength`, `friendly-fire`, `shared-death`） |
| `/chain admin reload` | `config.yml` を再読み込み |

---

## 主な設定項目（`config.yml`）

```yaml
physics:
  max-distance: 8.0                 # 鎖の最大長（ブロック）
  pull-strength: 0.18               # 超過距離に対する引き戻し強度
  max-pull-velocity: 0.85           # 1tickあたりの最大引き戻し速度
  ground-weight: 1.0                # 地上の踏ん張り重み
  climbing-weight: 1.5              # ハシゴ・ツタ登攀時の重み
  air-weight: 0.35                  # 空中の重み
  sneak-anchor-enabled: true        # スニーク踏ん張りの有効化
  sneak-weight-multiplier: 2.5      # スニーク時の重み倍率
  pull-vehicles: true               # ボート・トロッコ・騎乗モブの牽引
  reel-enabled: true                # 引き上げ（リール）機能の有効化
  reel-item: STICK                  # 引き上げに使うアイテム
  reel-duration-ticks: 12           # 1クリックあたりの引き上げ持続時間
  reel-pull-speed: 0.50             # 引き上げ速度

visual:
  enabled: true                     # 鎖(BlockDisplay)の表示
  block-material: IRON_CHAIN        # 鎖のブロックマテリアル
  max-segments-per-link: 12         # 1リンクあたりの最大セグメント数
  tension-glow-enabled: true        # 張力に応じた発光色変化
  actionbar-enabled: true           # ActionBar張力ゲージ表示

groups:
  default-topology: CHAIN           # デフォルト形状 (CHAIN / RING / HUB)
  max-group-size: 8                 # 最大人数 (0以下で無制限)
  require-consent: true             # /chain link に承認を必須にするか
  allow-self-unlink: true           # /chain leave を許可するか

gameplay:
  respawn-wait-seconds: 10          # 死亡から復帰までの待機秒数
  grace-period-seconds: 3           # 復帰・TP直後の物理猶予秒数
  affect-creative: true             # クリエイティブにも鎖物理を適用するか
  friendly-fire: off                # off / knockback / on
  shared-death: false               # 連帯責任モード（1人死亡で全員即死）
  prevent-leave-while-falling: true # 落下中の離脱・キック・解散禁止
```

---

## ビルド方法（開発者向け）

```bash
# 単体テストの実行
./gradlew test

# 実行用 Fat JAR のビルド（build/libs/ChainedTogether-MC-1.0.0-all.jar）
./gradlew shadowJar

# Paper 26.3 テストサーバーの起動
./gradlew runServer
```
