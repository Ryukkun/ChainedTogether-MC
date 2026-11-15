# エラーメッセージ強化 実施計画書

## 1. 目的と現状の課題
現状のエラーメッセージは以下の課題がある：
1. **MiniMessage タグ解釈バグ**: `Messages.sendError` / `sendInfo` が生文字列を `MiniMessage.deserialize` に直接渡しているため、`</chain link <player>>` の `<player>` がタグとして消えたり、プレイヤー入力値によるタグ誤解釈（インジェクション）が起きる。
2. **エラー原因・対処法の不足**: 1行の簡潔すぎるエラーが多く、「なぜ失敗したか」「次にどのコマンドを打てばよいか」がプレイヤーに伝わりにくい。
3. **無言キャンセル・黙殺の解消**:
   - 不明なサブコマンド実行時にエラー指摘なしでヘルプのみ表示される。
   - 死亡待機中のスペクテイター視点離脱（Shift）や仲間への誤爆（PvP）が無言でキャンセルされる。
   - `config.yml` の不正値や `/chain admin reload` 時の構文エラーが実行者に通知されない。

---

## 2. 実装計画

### Step 1: `Messages.kt` の刷新（安全性向上 & エラーUI統一）
- `sendError(sender, title, detailHint = null)`:
  - `Component.text(...)` を使って生文字列を安全に描画し、`<player>` 等の山括弧がMiniMessageタグとして消えるバグを完全に排除する。
  - エラーアイコン (`✖`)・赤文字メッセージ・任意のヒント行（`↳ ヒント: ...`）を統一フォーマットで出力する。
  - `sender is Player` の場合、エラー音（`Sound.ENTITY_VILLAGER_NO`、音量・ピッチ控えめ）を再生する（連続エラー時のスパム防止付き）。
- `sendWarning(sender, message)` / `sendSuccess(sender, message)` / `sendInfo(sender, message)` も同様にタグ安全化する。

### Step 2: `PluginConfig.kt` の設定値バリデーション＆警告レポート
- `loadOrReload()` の戻り値として `List<String>`（設定警告メッセージ一覧）を返すようにする。
- 不正な `block-material`、`default-topology`、範囲外の数値が指定された場合、フォールバックしつつ分かりやすい警告メッセージを記録し、起動ログおよび `/chain admin reload` 実行者に通知する。
- YAMLパース例外等が発生した場合も分かりやすいエラーメッセージ付きで捕捉できるようにする。

### Step 3: `RequestManager.kt` のリクエスト重複・詳細情報対応
- `getPendingRequests(targetUuid)`（一覧取得）と `getRemainingSeconds(senderUuid, targetUuid)`（既存リクエストの残り秒数取得）を追加し、「既に送信済み（残り○秒）」「複数人から届いているため名前を指定してください」等の丁寧なエラー/案内を出せるようにする。

### Step 4: `ChainCommandExecutor.kt` の全コマンドエラー・ヒント強化
- **不明なサブコマンド**: `'xxx' は不明なコマンドです。/chain help で一覧を確認してください。`
- **`/chain link`**:
  - 引数不足時：使用例・具体例を表示
  - オフライン時：入力名の確認とオンラインプレイヤー指定を案内
  - 自分自身指定時：他プレイヤーを指定するよう案内
  - 自分または相手が復活待機中：残り待機秒数を表示して完了後に再試行を案内
  - 既にリクエスト送信済み：残り有効秒数を表示
  - 別グループ所属・満員時：現在のグループ名・人数・`/chain leave` による離脱方法を案内
- **`/chain accept` / `deny`**:
  - 複数リクエスト待ちで引数省略時：送信者一覧を表示して `/chain accept <名前>` を案内
  - 期限切れ・未着時：相手に `/chain link <あなたの名前>` を送ってもらうよう案内
- **`/chain leave`**:
  - 自己解除禁止時：サーバー設定で無効化されている旨と管理者への相談を案内
  - 未所属時：`/chain link` の使い方を案内
- **`/chain admin ...`**:
  - `create` / `add` / `remove` / `delete` / `set` の全引数バリデーションで、入力された不正値・有効な値の範囲/選択肢・正しい書式をすべて明示。
  - `reload` で例外発生時にスタックトレースをログ出力しつつ、実行者に具体的なエラー原因を赤字で通知。

### Step 5: イベントリスナーでのフィードバック追加
- `PlayerLifecycleListener`:
  - 死亡待機中に Shift でスペクテイター憑依を解除しようとした際、ActionBar で「復活待機中（残り○秒）はチーム視点から離れられません」と通知。
- `CombatListener`:
  - 同一グループ内での誤爆キャンセル時、クールダウン付き（例: 3秒に1回）で ActionBar に「同じ鎖グループの仲間には攻撃できません」と通知。

### Step 6: テスト追加・ビルド検証・コミット
- `Messages` のタグエスケープ安全性、`RequestManager` の残り時間/一覧取得、`PluginConfig` の不正値フォールバック警告に関する単体テストを追加。
- `./gradlew test` および `./gradlew build` で全パス確認後、コミットする。
