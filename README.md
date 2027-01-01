<p align="center">
  <img src="docs/images/minclash.svg" width="88" height="88" alt="">
</p>
<h1 align="center">MinClash</h1>
<p align="center"><strong>为已 Root 的 Android 设备打造的透明代理客户端</strong></p>

<p align="center">
  <a href="https://github.com/givsk983/MinClash/releases/latest"><img src="https://img.shields.io/github/v/release/givsk983/MinClash?color=21866e" alt="最新版本"></a>
  <a href="https://github.com/givsk983/MinClash/releases"><img src="https://img.shields.io/github/downloads/givsk983/MinClash/total?color=21866e" alt="发布附件总下载量"></a>
  <img src="https://img.shields.io/badge/Android-9%2B-34495e" alt="Android 9+">
  <img src="https://img.shields.io/badge/CPU-ARM64-34495e" alt="ARM64">
</p>

<p align="center">
  <strong>简体中文</strong> · <a href="docs/README.en.md">English</a> · <a href="docs/README.ja.md">日本語</a> · <a href="docs/README.ko.md">한국어</a>
</p>
<p align="center">
  <a href="https://github.com/givsk983/MinClash/releases/latest"><strong>下载最新版</strong></a> ·
  <a href="docs/guide.zh-CN.md">使用指南</a> ·
  <a href="CHANGELOG.md">更新日志</a> ·
  <a href="https://github.com/givsk983/MinClash/issues">问题反馈</a>
</p>

MinClash 通过 TUN 接管设备流量。你可以让浏览器走指定代理组，让地图直连，其余应用继续跟随订阅规则。点通知栏里的节点名，就能为正在使用的应用切换出口。

<p align="center">
  <img src="docs/images/overview.png" width="30%" alt="概览页的首次连接引导">
  <img src="docs/images/profiles.png" width="30%" alt="配置页的订阅与分流规则">
  <img src="docs/images/settings.png" width="30%" alt="设置页的模块与连接选项">
</p>
<p align="center"><sub>概览 · 配置 · 设置（v4.5.1）</sub></p>

## 主要功能

- **应用、域名和 IP 分流**　每份订阅和本地 YAML 都能单独保存规则。更新同一订阅时，个人规则会保留。
- **模式与节点**　在规则、全局、直连三种模式间切换。可以整组测试延迟、按延迟排序、隐藏测试失败的节点或收藏常用节点。
- **订阅与备份**　支持每日自动更新、用量查询和到期提醒。配置、规则和收藏可以一起加密备份。
- **流量统计**　在概览查看实时网速和连接延迟，在流量详情查看近七天各应用的上传和下载量。
- **网络设置**　支持 IPv4 / IPv6 双栈、切网后自动恢复、自定义 DNS 上游和按应用设置 WebRTC 规则。
- **热点共享与防泄漏**　可以让连入手机热点的设备共用代理，也可以在代理不可用时阻止指定应用联网。这两项功能不能同时开启。
- **独立网络共享（实验功能）**　热点设备使用自己的配置和节点，手机不开代理也能用。可选已保存的订阅、本地配置或 YAML 文件。目前只支持 Wi-Fi 热点。

## 首次安装

需要已 Root 的 **ARM64** 设备，运行 **Android 9 或更高版本**，且系统内核支持 TUN。

1. 从 [Releases](https://github.com/givsk983/MinClash/releases/latest) 下载并安装 `MinClash.apk`，在 Root 管理器里授权。APK 已包含模块，无需单独下载 ZIP。
2. 打开「设置 → 内核与模块」，按下表选择安装方式。
3. 在「概览」添加并启用 Clash / Mihomo 格式的 HTTPS 订阅，或导入本地 YAML。
4. 点「启动 TUN」。连接后，打开「代理组与节点」选择节点。

| Root 环境 | 安装方式 |
| --- | --- |
| KernelSU、APatch、Magisk | 点「安装内置模块」，成功后重启手机。若无法直接安装，可导出 ZIP 交给管理器安装。 |
| SKRoot Lite、Pro、Skroot-Next | 仅提供已授权的 `su -c` 时，按[独立模式的使用条件](docs/guide.zh-CN.md#skroot-独立模式)选择「更多操作 → SKRoot 独立安装」。无需重启，不支持应用防泄漏或开机早期防护。 |

## 常见问题

**怎样只改当前应用的出口？**

在「设置 → 通知栏控制」开启控制通知，按提示授予悬浮窗和使用情况访问权限。使用目标应用时，点通知里的节点名，核对应用名和包名，点选直连或代理组即可保存。若需重建 TUN，会先提示确认。修改对**规则模式下的新连接**生效，选择「跟随订阅规则」即可撤销。

想切换整个代理组的节点，可以在设置首页搜索「节点浮窗」，开启「节点浮窗使用『代理组与节点』」。

**升级 App 需要重装模块吗？**

仅更新 App 时，覆盖安装 APK 即可。原模块会保留，无需重启。需要新版模块的功能或修复时，再按「设置 → 内核与模块」的提示更新。

4.6.9 内置 Rust 模块 1.3.12（修订 54），新增「代理中断时阻止热点直连」和实验功能「独立网络共享」，均默认关闭。已有兼容分离式引导时，在 App 内更新运行组件即可，无需重启手机。代理运行且未开启热点共享时，可选「更新并生效」，切换期间网络会短暂中断。选择「仅准备」可等到下次启动代理时再生效。通过校验的 1.3.3-test 可直接升级，安装后需手动重启一次。详见[更新记录](CHANGELOG.md)和[迁移与回退](docs/guide.zh-CN.md)。

**怎样同时用多个订阅？**

在「配置 → 管理订阅」给辅助订阅点「更多 → 单独更新，不切换」，再点当前主订阅的「参与混用」。打开「代理组与节点」按来源查看，或在应用、域名与 IP 分流中搜索原组名。主订阅仍负责默认规则与 DNS。混用需要正式 Rust 运行组件修订 45 和多订阅能力。

**换用 Rust 模块前要注意什么？**

发布版内置的模块只包含 Rust 内核 meow-rs。App 4.7.0 和模块 1.4.0 起移除了 Go Mihomo 模块、应用绕过 TUN 和 TUN 协议栈选择。仍在使用 0.x 或双内核模块的用户，请在 Root 管理器中刷入新的模块并重启。

## 详细文档

[安装与使用](docs/guide.zh-CN.md#安装和使用) · [SKRoot](docs/guide.zh-CN.md#skroot-独立模式) · [从源码构建](docs/guide.zh-CN.md#构建) · [测试与验证](docs/guide.zh-CN.md#验证)

## 致谢

[meow-rs](https://github.com/meow-rs/meow-rs) （Rust 内核） · [Mihomo](https://github.com/MetaCubeX/mihomo) （早期版本内核） · [SnakeYAML](https://bitbucket.org/snakeyaml/snakeyaml) （YAML 解析）

[第三方组件与许可](THIRD_PARTY_NOTICES.md)
