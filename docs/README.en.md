<p align="center">
  <img src="images/minclash.svg" width="88" height="88" alt="">
</p>
<h1 align="center">MinClash</h1>
<p align="center"><strong>A transparent proxy client for rooted Android devices</strong></p>

<p align="center">
  <a href="https://github.com/givsk983/MinClash/releases/latest"><img src="https://img.shields.io/github/v/release/givsk983/MinClash?color=21866e" alt="Latest release"></a>
  <a href="https://github.com/givsk983/MinClash/releases"><img src="https://img.shields.io/github/downloads/givsk983/MinClash/total?color=21866e" alt="Total release asset downloads"></a>
  <img src="https://img.shields.io/badge/Android-9%2B-34495e" alt="Android 9+">
  <img src="https://img.shields.io/badge/CPU-ARM64-34495e" alt="ARM64">
</p>

<p align="center">
  <a href="../README.md">简体中文</a> · <strong>English</strong> · <a href="README.ja.md">日本語</a> · <a href="README.ko.md">한국어</a>
</p>
<p align="center">
  <a href="https://github.com/givsk983/MinClash/releases/latest"><strong>Download</strong></a> ·
  <a href="guide.zh-CN.md">Guide (中文)</a> ·
  <a href="../CHANGELOG.md">Changelog (中文)</a> ·
  <a href="https://github.com/givsk983/MinClash/issues">Report an issue</a>
</p>

MinClash routes traffic through a TUN interface. Send your browser through a proxy group, let Maps connect directly, and leave other apps on your subscription’s rules. To change the route for the app you’re using, tap the node name in the notification.

<p align="center">
  <img src="images/overview.png" width="30%" alt="Overview with first-run setup">
  <img src="images/profiles.png" width="30%" alt="Profiles and routing rules">
  <img src="images/settings.png" width="30%" alt="Module and connection settings">
</p>
<p align="center"><sub>Overview · Profiles · Settings (v4.5.1, Chinese UI)</sub></p>

## Features

- **Per-profile routing** — Each subscription and local YAML file has its own rules for apps, domains and IP addresses. Your rules survive subscription updates.
- **Node selection** — Switch between Rule, Global and Direct modes. Test latency across a group, sort by latency, hide failed nodes or pin favorites.
- **Subscriptions** — Schedule daily updates, check usage and get expiry reminders. Back up profiles, rules and favorites in one encrypted file.
- **Traffic monitoring** — Check live speeds and latency, or review uploads and downloads by app over the past seven days.
- **Networking** — Use dual-stack IPv4/IPv6, automatic recovery after network changes, custom DNS upstreams and per-app WebRTC rules.
- **Hotspot sharing and leak protection** — Share the proxy with devices on your hotspot or block selected apps from connecting when their proxy is unavailable. You can enable only one of these features at a time.

## First-time setup

You need a rooted **ARM64** device running **Android 9 or later** with TUN support in the kernel.

1. Install `MinClash.apk` from [Releases](https://github.com/givsk983/MinClash/releases/latest) and grant root access. The APK includes the module, so you can skip the separate ZIP.
2. Open **Settings → Bundled module** (设置 → 内置模块) and choose the method below for your root environment.
3. On **Overview** (概览), add and enable an HTTPS subscription in Clash / Mihomo format or import a local YAML file.
4. Tap **Start TUN** (启动 TUN). Once connected, select a node under **Proxy groups and nodes** (代理组与节点).

| Root environment | Installation |
| --- | --- |
| KernelSU, APatch, Magisk | Tap **安装内置模块** and reboot after installation. If the app can’t install the module directly, export the ZIP and install it through your root manager. |
| SKRoot Lite, Pro, Skroot-Next | If you only have authorized `su -c` access, check the [standalone requirements](guide.zh-CN.md#skroot-独立模式) and select **SKRoot 独立安装**. No reboot is needed. Per-app leak protection and early boot protection are unavailable. |

## FAQ

**How do I change the route for just the current app?**

Enable notification controls under **设置 → 通知栏控制** and grant overlay and usage access when prompted. While using the target app, tap the node name in the notification. Check the app and package names, choose Direct or a proxy group, then tap **保存并应用**. The change applies to **new connections in Rule mode**. Choose **跟随订阅规则** to remove the override.

To switch nodes for the whole group, search Settings for **节点浮窗** and turn on **节点浮窗使用「代理组与节点」**.

**Do I need to reinstall the module after an app update?**

Installing the APK over your existing app keeps the installed module and requires no reboot. To get a specific module feature or fix, follow the update prompts under **设置 → 内置模块**.

**What should I check before switching to the Rust module?**

The bundled release module uses only the Rust core, meow-rs. Starting with App 4.7.0 and module 1.4.0, the Go Mihomo module, per-app TUN bypass and the TUN stack choice are removed. If you still use a 0.x or dual-core module, flash the new module in your root manager and reboot.

## Documentation in Chinese

[Setup and usage](guide.zh-CN.md#安装和使用) · [SKRoot](guide.zh-CN.md#skroot-独立模式) · [Build from source](guide.zh-CN.md#构建) · [Testing](guide.zh-CN.md#验证)

## Acknowledgments

[meow-rs](https://github.com/meow-rs/meow-rs) (Rust core) · [Mihomo](https://github.com/MetaCubeX/mihomo) (legacy core) · [SnakeYAML](https://bitbucket.org/snakeyaml/snakeyaml) (YAML parser)

[Third-party components and licenses (Chinese)](../THIRD_PARTY_NOTICES.md)
