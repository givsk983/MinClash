# 第三方组件

## meow-rs v0.34.2

`build_rust_core.py` 从 MinClash 维护的 fork [givsk983/meow-rs](https://github.com/givsk983/meow-rs) 的固定提交构建 Android Root 模块的 Rust 内核。该提交基于上游固定提交 `387a890e4ebf69fec304ca4bda21c833f37a811b`，Android 移植以独立提交保存。上游采用 MIT 许可，Root 模块内包含 `LICENSE-meow.txt`。

- [上游源码](https://github.com/meow-rs/meow-rs/tree/387a890e4ebf69fec304ca4bda21c833f37a811b)

## SnakeYAML 2.5

用于解析与规范化 YAML 配置，许可为 Apache License 2.0。许可全文随 APK 以 `assets/licenses/snakeyaml-LICENSE.txt` 提供。

- [上游项目](https://bitbucket.org/snakeyaml/snakeyaml)
- [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0.txt)

## 早期版本

模块 1.4.0 之前的 0.x 和双内核版 1.x 还包含基于 Mihomo v1.19.33 修改的 Go 内核，许可为 GNU General Public License v3，对应源码随当时的 Release 提供。模块 1.4.0 起不再包含 Mihomo。
