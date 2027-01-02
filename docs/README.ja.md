<p align="center">
  <img src="images/minclash.svg" width="88" height="88" alt="">
</p>
<h1 align="center">MinClash</h1>
<p align="center"><strong>root 化した Android 端末向けの透過プロキシクライアント</strong></p>

<p align="center">
  <a href="https://github.com/givsk983/MinClash/releases/latest"><img src="https://img.shields.io/github/v/release/givsk983/MinClash?color=21866e" alt="最新リリース"></a>
  <a href="https://github.com/givsk983/MinClash/releases"><img src="https://img.shields.io/github/downloads/givsk983/MinClash/total?color=21866e" alt="リリース添付ファイルの累計ダウンロード数"></a>
  <img src="https://img.shields.io/badge/Android-9%2B-34495e" alt="Android 9+">
  <img src="https://img.shields.io/badge/CPU-ARM64-34495e" alt="ARM64">
</p>

<p align="center">
  <a href="../README.md">简体中文</a> · <a href="README.en.md">English</a> · <strong>日本語</strong> · <a href="README.ko.md">한국어</a>
</p>
<p align="center">
  <a href="https://github.com/givsk983/MinClash/releases/latest"><strong>最新版をダウンロード</strong></a> ·
  <a href="guide.zh-CN.md">使い方（中国語）</a> ·
  <a href="../CHANGELOG.md">変更履歴（中国語）</a> ·
  <a href="https://github.com/givsk983/MinClash/issues">不具合の報告</a>
</p>

MinClash は TUN を使って端末の通信を振り分けます。ブラウザは指定のプロキシグループ経由、地図アプリは直接接続、その他のアプリはサブスクリプションのルールに従う、といった設定ができます。使用中のアプリの接続先は、通知のノード名をタップして変更できます。

<p align="center">
  <img src="images/overview.png" width="30%" alt="概要画面の初期設定">
  <img src="images/profiles.png" width="30%" alt="プロファイルとルーティングルール">
  <img src="images/settings.png" width="30%" alt="モジュールと接続の設定">
</p>
<p align="center"><sub>概要 · プロファイル · 設定（v4.5.1、中国語表示）</sub></p>

## 主な機能

- **プロファイル別のルール**　サブスクリプションやローカルの YAML ファイルごとに、アプリ、ドメイン、IP アドレスのルールを保存できます。サブスクリプションを更新しても自分のルールは残ります。
- **ノード選択**　ルール、グローバル、直接接続の 3 モードに対応。グループ内の遅延を一括測定し、遅延順の並べ替え、測定に失敗したノードの非表示、お気に入り登録ができます。
- **サブスクリプション管理**　毎日の自動更新、使用量の確認、期限の通知に対応。プロファイル、ルール、お気に入りをまとめて暗号化してバックアップできます。
- **通信量の確認**　現在の通信速度と遅延に加え、過去 7 日間の送受信量をアプリ別に確認できます。
- **ネットワーク設定**　IPv4 / IPv6 デュアルスタック、回線切り替え後の自動復旧、上流 DNS の指定、アプリ別の WebRTC ルールに対応。
- **プロキシ共有と通信漏れ防止**　テザリング中の端末とプロキシを共有したり、プロキシが使えないときに指定アプリの通信を遮断したりできます。この 2 つの機能は併用できません。

## 初回セットアップ

**Android 9 以降**、**ARM64**、TUN 対応カーネルを搭載した root 化済みの端末が必要です。

1. [Releases](https://github.com/givsk983/MinClash/releases/latest) から `MinClash.apk` をインストールし、root 権限を付与します。モジュールは APK に同梱されているため、ZIP のダウンロードは不要です。
2. 「設定 → 内蔵モジュール」（设置 → 内置模块）を開き、下表から環境に合う方法を選びます。
3. 「概要」（概览）で Clash / Mihomo 形式の HTTPS サブスクリプションを追加して有効にするか、ローカルの YAML を読み込みます。
4. 「启动 TUN」をタップします。接続後、「代理组与节点」でノードを選びます。

| root 環境 | インストール方法 |
| --- | --- |
| KernelSU、APatch、Magisk | 「安装内置模块」をタップし、インストール後に端末を再起動します。直接インストールできない場合は ZIP を書き出し、管理アプリからインストールします。 |
| SKRoot Lite、Pro、Skroot-Next | 許可済みの `su -c` のみ利用できる場合は、[単独モードの要件](guide.zh-CN.md#skroot-独立模式)を確認し、「SKRoot 独立安装」を選びます。再起動は不要です。アプリ別の通信漏れ防止と端末起動直後の保護は利用できません。 |

## よくある質問

**使用中のアプリだけ経路を変更するには？**

「设置 → 通知栏控制」で通知からの操作を有効にし、案内に従って他のアプリの上に表示する権限と使用状況へのアクセスを許可します。対象のアプリを開いた状態で通知のノード名をタップし、アプリ名とパッケージ名を確認します。直接接続またはプロキシグループを選び、「保存并应用」をタップします。変更は**ルールモードでの新しい接続**に適用されます。「跟随订阅规则」で個別設定を解除できます。

グループ全体のノードを切り替えるには、設定画面で「节点浮窗」を検索し、「节点浮窗使用『代理组与节点』」をオンにします。

**アプリ更新時にモジュールの再インストールは必要ですか？**

APK を上書きインストールしても既存のモジュールは保持され、再起動も不要です。モジュールの新機能や修正が必要な場合は「设置 → 内置模块」の案内に従って更新してください。

**Rust モジュールに切り替える際の注意点は？**

配布版のモジュールに含まれるのは Rust コアの meow-rs のみです。App 4.7.0 とモジュール 1.4.0 から、Go 版 Mihomo モジュール、アプリ別の TUN バイパス、TUN スタックの選択は削除されました。0.x またはデュアルコアのモジュールをお使いの場合は、Root マネージャーで新しいモジュールを導入して再起動してください。

## ドキュメント（中国語）

[インストールと使い方](guide.zh-CN.md#安装和使用) · [SKRoot](guide.zh-CN.md#skroot-独立模式) · [ソースからのビルド](guide.zh-CN.md#构建) · [テストと検証](guide.zh-CN.md#验证)

## 謝辞

[meow-rs](https://github.com/meow-rs/meow-rs) （Rust コア） · [Mihomo](https://github.com/MetaCubeX/mihomo) （旧バージョンのコア） · [SnakeYAML](https://bitbucket.org/snakeyaml/snakeyaml) （YAML パーサー）

[サードパーティ製コンポーネントとライセンス（中国語）](../THIRD_PARTY_NOTICES.md)
