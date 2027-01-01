# 第三方组件

## Mihomo v1.19.33

项目基于上游固定提交 `3f27ef39f8c96bbfbc8b0b9bb10f5c9ef60149d8` 构建 Android ARM64 内核 `v1.19.33-minclash.18`。修改涵盖 Android 切网、TCP 保活、应用强制代理、防火墙管理与巡检、严格 DNS、流量摘要及应用流量，以及默认关闭的按应用 WebRTC 连接过滤。许可为 GNU General Public License v3，全文随内置模块以 `LICENSE-mihomo.txt` 提供。修改见 `mihomo-patches/`。构建同时在 `dist` 提供包含修改、测试、完整上游源码及官方 vendor 依赖的 `mihomo-v1.19.33-minclash.18-source.tar.gz`。

- [上游发布](https://github.com/MetaCubeX/mihomo/releases/tag/v1.19.33)
- [对应源码](https://github.com/MetaCubeX/mihomo/tree/v1.19.33)
- [源码归档](https://github.com/MetaCubeX/mihomo/archive/refs/tags/v1.19.33.tar.gz)

## meow-rs v0.34.2

`build_rust_core.py` 从 MinClash 维护的 fork [givsk983/meow-rs](https://github.com/givsk983/meow-rs) 的固定提交构建 Android Root 模块的 Rust 内核。该提交基于上游固定提交 `387a890e4ebf69fec304ca4bda21c833f37a811b`，Android 移植以独立提交保存。上游采用 MIT 许可，Root 模块内包含 `LICENSE-meow.txt`。

- [上游源码](https://github.com/meow-rs/meow-rs/tree/387a890e4ebf69fec304ca4bda21c833f37a811b)

## SnakeYAML 2.5

用于解析与规范化 YAML 配置，许可为 Apache License 2.0。许可全文随 APK 以 `assets/licenses/snakeyaml-LICENSE.txt` 提供。

- [上游项目](https://bitbucket.org/snakeyaml/snakeyaml)
- [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0.txt)
