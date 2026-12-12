# MinClash

**简体中文** · [English](docs/README.en.md) · [日本語](docs/README.ja.md) · [한국어](docs/README.ko.md)

Android Root TUN 客户端，内置适用于 KernelSU、APatch 和 Magisk 的模块，另提供 SKRoot 独立模式。4.5.3 发布包使用 Rust 单内核（meow-rs），不含 Go Mihomo。

[下载最新版](https://github.com/givsk983/MinClash/releases/latest) · [更新记录](CHANGELOG.md)

## 设备要求

已 Root 的 ARM64 设备，Android 9 或更高版本，内核支持 TUN。

## 快速开始

1. 安装 `MinClash.apk`，在 Root 管理器中授权 MinClash 使用 `su`。
2. 首次使用时，在「设置 → 内置模块」安装模块，然后重启手机。
3. 添加 HTTPS 订阅或导入本地 YAML，然后在「概览」启动 TUN。

SKRoot Lite、Pro 和 Skroot-Next 用户可在提供 `su -c` 的环境中选择「设置 → 内置模块 → SKRoot 独立安装」，跳过第 2 步。该模式无需重启，不提供开机早期防泄漏。详见[使用条件](docs/guide.zh-CN.md#skroot-独立模式)。

支持按配置保存应用分流和自定义规则，以及备份与恢复。点通知栏的节点名可修改当前应用的分流出口。在设置首页搜索「节点浮窗」可切回代理组与节点选择。

[详细使用与构建说明（中文）](docs/guide.zh-CN.md)
