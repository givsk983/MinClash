# MinClash Rust 出站原型

独立 Cargo 项目，使用 Rust 标准库实现免认证 SOCKS5 出站。调用方提供已连接代理的 TCP 套接字，为 UDP 提供按同一出站策略绑定的套接字。目标地址支持 IPv4 和 IPv6 字面量。当前实验范围为 TCP CONNECT 和 UDP ASSOCIATE。生产模块仍由项目根目录的构建脚本生成。

## 桌面验证

在本目录执行以下命令，最后两个参数分别为待测内核和刚编译的探针。Windows 下给探针路径添加 `.exe` 后缀。

```sh
cargo test --locked --offline
cargo build --locked --offline --example probe
python check.py /path/to/clash-rs target/debug/examples/probe
python check.py /path/to/mihomo target/debug/examples/probe
```

脚本在临时目录启动一个内核，查询控制接口，并用回环 TCP 和 UDP 服务核对双向载荷。TCP 用例覆盖客户端关闭写端后仍能接收回复。UDP 用例核对 DNS 格式报文的内容和来源地址，DNS 响应由探针生成。测试同时使用 IPv4 和 IPv6 回环，运行时需要两者都可用。

## Android 验证

探针的 Rust 目标为 `aarch64-linux-android`。配置 Cargo 的目标链接器为 Android NDK 的 `aarch64-linux-android28-clang`，目标链接参数沿用项目的 `-Wl,-z,max-page-size=16384`。

```sh
cargo build --locked --offline --target aarch64-linux-android --release --example probe
```

在手机上用普通 shell 的 `mktemp -d /data/local/tmp/minclash-rust.XXXXXXXX` 建立临时目录，放入待测内核（文件名 `core`）、编译的 `probe`、项目的 ARM64 `socket-request` 和 `android-check.sh`。给三个二进制添加执行权限，在该目录执行 `sh android-check.sh <空闲高位端口>`。脚本通过 Unix socket 查询控制接口。测试配置仅放行回环目的地址，TUN 关闭。运行结束后可移除本次临时目录。

## 验证 App 配置

将 `RenderProfile.java` 与当前 App 的 Java 源码、生成的 `R.java` 一起编译，使用相同的 Android SDK 和 SnakeYAML 依赖。用下面的入口把仓库的 `direct-smoke.yaml` 转为 App 实际交给内核的 YAML，再对同一文件执行配置校验。

```sh
java -cp "<classes 与运行依赖>" io.minclash.app.RenderProfile direct-smoke.yaml rendered.yaml
mihomo -t -d . -f rendered.yaml
clash-rs -t -d . -f rendered.yaml
clash-rs --strict-config -t -d . -f rendered.yaml
```

## ARM64 实测结果

同一台 NX769J 上的对照基于 MinClash 4.0.0 提交 `8e60664`。Go 内核从该提交和固定依赖构建；ClashRS 使用官方 ARM64 Linux musl 构建。[ClashRS v0.11.0 发布页](https://github.com/ibigbug/clash-rs/releases/tag/v0.11.0)

| 测试项目 | Mihomo v1.19.33-minclash.16 | ClashRS v0.11.0 |
| --- | --- | --- |
| IPv4、IPv6 回环 TCP 半关闭及 UDP DNS 报文往返 | 通过 | 通过 |
| Unix socket 的 `/version` 和 `/configs` | HTTP 200 | HTTP 200 |
| `/minclash/statistics` | HTTP 200 | HTTP 404 |
| App 渲染的默认配置 | 校验通过 | DNS 已启用但缺少显式 nameserver |

ClashRS 严格校验另报告无法识别 `tun.stack`、`auto-route`、`auto-detect-interface`、`strict-route`、`inet6-address` 及路由表和规则索引。

## Root TUN 与出口切换

实验用 Rust 的 `tun_fd` 打开独占、非持久的 `mcrtest0`，把文件描述符交给 ClashRS 的 `fd://3` 入口。测试脚本配置双栈地址、策略优先级 8800 和路由表 20882。实验流量进入 TUN，内核出站套接字用 mark 选择物理路由。两个出口都由独立网络命名空间内的 veth 模拟。对端回送请求标识和实际源地址，脚本同时检查内核路由和 TUN 双向包计数。

| 已有出口 A 时启动，再把系统首选出口切到 B | 新建 IPv4、IPv6 的 TCP 与 UDP | A 上已有的双栈 TCP |
| --- | --- | --- |
| NX769J，ARM64 官方 Linux musl 构建 | 4 秒观察期内四类新流量仍经 A | 继续收发 |
| AOSP API 35 模拟器，x86_64 官方 Linux musl 构建 | 同样复现，4 秒观察期内四类新流量仍经 A | 继续收发 |
| 同一模拟器，x86_64 Android 原生构建 | 3 轮共 12 项均首次尝试经 B 收到回复，4.2～11.4 毫秒 | 3 轮均继续收发 |

时间从系统确认两个地址族的路由替换开始，包含线程调度和端到端回包。切换后 A 仍可达，以区分旧连接存活和新连接选错出口。先启动内核、再提供首个出口的独立用例也通过。上游 Linux 后端会绑定选中的接口，Android 后端交由系统路由处理。[ClashRS v0.11.0 套接字实现](https://github.com/ibigbug/clash-rs/blob/v0.11.0/clash-lib/src/proxy/utils/platform/unix.rs)

在原生构建的三轮已联网启动用例中，临时拒绝 IPv6 目的路由时 IPv4 仍可收发。恢复路由后，IPv6 新连接首次尝试成功。IPv6 故障期间 UDP 都等到探针接收超时，TCP 有两次收到 EOF，一次超时。明确不可达的错误传播仍需要改进。本实验仅放行直连至本地对端，关闭 DNS 劫持。真实 Wi-Fi／蜂窝切换、代理与 DNS 出站、按应用保护以及 ARM64 原生构建的同机对照仍待验证。

### 复现原生构建与切换实验

使用 Rust 1.99.1、Android NDK 27.0.12077973、CMake 与 Python 3.12+。将对应 Android Rust 目标、Cargo、Rust 编译器和 CMake 加入构建环境。构建脚本校验 v0.11.0 源码归档、使用上游锁文件并启用 `tun,tproxy,ring`，输出到仓库的 `build/rust-core-prototype/`。该内核采用去符号的开发构建。[固定版本源码归档](https://codeload.github.com/ibigbug/clash-rs/tar.gz/refs/tags/v0.11.0)

从本目录运行。交叉编译探针时，按上文配置相同目标的 NDK 链接器。模拟器使用 `x86_64-linux-android` 替换相应目标。

```sh
python build_android_core.py --archive <v0.11.0.tar.gz> --ndk <ndk目录> --target aarch64-linux-android
cargo build --locked --offline --release --target aarch64-linux-android --examples
python android_tun_lab.py --serial <设备序列号> --core <原生内核> --core-sha256 <构建打印的哈希> --examples target/aarch64-linux-android/release/examples kernel warm warm warm early
```

`kernel` 测没有 TUN 的系统基线，`warm` 先建立出口，`early` 先启动内核。脚本使用 Root 私有临时目录，校验上传文件，退出时回收进程、命名空间和目录。若期望的新出口没有收到回包，测试会返回失败。
