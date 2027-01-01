# MinClash 历史问题与回归清单

截至 2026-12-29，基于 Git 历史至 `b3b3919`、[更新记录](CHANGELOG.md)、[兼容性回归矩阵](tests/COMPATIBILITY.md)、专项文档、本轮反馈和未发布改动整理。相同问题按触发条件合并，保留重要复发版本。范围限于有记录可追溯的现象。未归档的私聊、设备日志和外部反馈不在覆盖范围内。

**使用方法**　先按症状查下表，再按编号搜索。每行最后一列给出复测动作或测试入口，文件名相对于 [tests](tests/)。版本默认指 App，模块单列或写在括号内，r 表示功能修订号。版本标示处理节点，首次发生版本不明时不推定受影响范围。

| 先看什么 | 查哪些编号 |
|---|---|
| 更新失败、校验拒绝、导入或恢复后规则变了 | S01–S15、C01–C08 |
| 保存后断流、应用出口不对、游戏或保护冲突、停 TUN 后受保护应用失败慢、开严格 DNS 后重启 TUN 没启动 | R01–R11、P01–P09 |
| 切网首包超时、部分图片打不开、发热或流量暴涨、亮屏后某应用经同一节点连续建连超时 | N01–N13、U01–U06 |
| 停在某个应用页面锁屏较久，解锁后该应用无网，划掉重开才恢复 | U07、A01、U06 |
| DNS、严格 DNS 下域名节点连不上、热点自动关闭、下游没网或可能绕过策略 | D01–D08、H01–H07、P04、P07 |
| 无法安装、反复提示重装、开机或回退异常、更新后要反复确认、开启保护后误报命令失败 | M01–M23 |
| 概览、测速、通知、统计、桌面入口与实际不符，或新用户找不到入口 | A01–A15 |

**状态**　「已修」有对应修复记录，限所列场景。「缓解」仍有外部依赖或复现边界。「限制」是必须保留的能力或安全边界。「候选」仅在本地改动或测试包中处理。「部分已修」有已发布处理和后续候选。「待查」尚无足够证据关闭。测试入口不代表已在每台手机执行。旧版行为以当时版本为准，现行要求见 [AGENTS.md](AGENTS.md)。

## 仍需跟进

| 编号与状态 | 已知证据 | 下一次如何确认 |
|---|---|---|
| S01 待查 | App 4.6.6、模块 1.3.3、Android API 37。配置页记有 HTTP 504，弹窗为 PROFILE_REJECTED。下载收到 504 会终止该次 HTTP 请求，该响应体不会送去校验。缺少操作时序和当次错误链。 | 分别记录自动更新、手动重试、切换已保存配置或改分流的时间。取当次脱敏校验日志，区分主订阅、依赖资源及进程退出。不能据此认定旧模块、系统版本或服务商配置有错。 |
| R01 候选 · 模块 1.3.10 r52 | [H10-05](tests/COMPATIBILITY.md#h09-d-与-h10-05) 修复前真机空操作 4/4 复用，同配置热重载 4/4 重连，增删规则 4/4 重连，响应均为 200。 | h13 已通过双栈隔离和真机 TCP 复用、定向撤销对照。真实双栈分族、成功换代理出口和受保护 App 仍待验收。 |
| A01 本次已定位 · h13 | 历史 Dozing 应用 UID 两域名 curl 7，Shell 和 Root 200。此次复现同一目标失败时厂商 REJECT 计数 0→1，仅唤醒后规则消失，请求 200。不能倒推全部旧样本。 | [H09-E](tests/COMPATIBILITY.md#h13-唤醒与候选回归) 两轮概览速率刷新、6/6 HTTPS 成功。遵守系统拒绝，不改模块。其他固件待验证。 |
| N01 待查 | [轻量模块实测](tests/COMPATIBILITY.md) 中 NX769J 的 Wi-Fi 直连 IPv6 在运行、停服、恢复时均超时，停服时有 SYN 无 SYN-ACK。另一次默认代理换节点可恢复 IPv6，固定地区组和直连仍未证实恢复。 | 换 Wi-Fi、蜂窝或设备，分别测直连、指定组、主组的 IPv4/IPv6 TCP、TLS 和 DNS。核对实际出口，不能仅看双栈地址。2027-01-01 补记：停 TUN 期间系统解析缓存了真实 AAAA，重启 TUN 后 `curl` 走缓存的 IPv6 直连失败（先约 5 秒超时，后快速失败），`curl -4` 正常，缓存过期前持续。 |
| N02 部分验收 | [切网任务 H05、H06、H09](docs/network-handoff.zh-CN.md) 已测同一 Wi-Fi 恢复和唤醒概览。蜂窝仅 IMS、Wi-Fi 缺 IPv6，真实切网、双卡、受保护 App 和代理逐族出口待测。 | [h13](tests/COMPATIBILITY.md#h13-唤醒与候选回归) 隔离双向 160/160。逐项记录系统路由、首个可用出口、首个成功请求、旧连接与 DNS。禁止用固定延时隐藏失败。 |
| D01 待查 | [私人出口 DNS 实测](docs/private-dns-validation.zh-CN.md) 首次保存曾报错，重新打开 App 后事务恢复。只有 Android 16 的实测记录。 | 首开、重开、重启后核对开关、隔离 UID 数、解析网络、服务器和实际请求。确认前不能依赖隔离。 |
| M22 候选 · 运行组件 1.3.15 r57 候选 | 同机两次切换完成后约 2 秒，`socket-request` 以 SIGABRT 退出，中止信息为 stderr Broken pipe。2027-01-01 在 1.3.15 r57 test3 上 `am force-stop` 时同样复现 2 次。详见 [M22](#root安装升级与进程生命周期)。 | 1.3.15 候选改为写 stderr 失败时静默退出。同机对照：stderr 管道已关闭时旧版中止留墓碑，新版退出码 1、无墓碑；App 强制停止场景待 test4 整体上机后复测。 |
| P07 候选 · 运行组件 1.4.0 r57 test7（meow fork `30529ff4`） | 2027-01-01 NX769J test5：节点全部为域名时开启严格 DNS，受保护应用 6/6 失败；打开「允许先查询代理服务器地址」后仍 6/6 失败，Root 请求也超时，内核 `/dns/query` 返回 500。停 TUN 直连对照：1.1.1.1、1.0.0.1、Cloudflare IPv6 DoH 均 8 秒超时，223.5.5.5 正常。test6 起引导同时直连配置中以 IP 填写的公网加密 DNS。详见 [P07](#防泄漏与后台限制)。 | test6、test7 同机同订阅：开引导后节点测速 3/3 成功（约 90～120 毫秒），`/dns/query` 200，0 次 DNS 超时；关引导时 3/3 约 60 毫秒被拒、`/dns/query` 500，不回退直连。Neon 经界面在 test6 复测：开引导后受保护应用 6/6 成功，关引导 4/4 快速失败。待测：Cloudflare 可达的网络、配置中没有 IP 形式加密 DNS 的订阅。 |
| M23 候选 · 分离式运行组件（App 4.7.0、运行组件 1.4.0 r57 test7） | 2027-01-01 NX769J test5：首次开启防泄漏保护实际已生效，页面却提示「设置已保存，但后续恢复未完成：模块命令执行失败」。test5 已复现原因：保护重启期间引导看门狗启动 `deploy.sh watch`，重启完成后独占 `update.lock` 约 1.3～1.5 秒（状态已是 running），App 恢复节点选择时经引导 `control.sh api` 取不到共享锁，静默退出。详见 [M23](#root安装升级与进程生命周期)。 | test6、test7：看门狗发现守护进程已恢复即让出（更新切换、验证阶段除外），同机重放 6 轮共享锁失败 0 次（test5 有 2 轮各 7 次）；引导与 App 短暂等锁，仍忙时提示「另一项模块操作仍在进行」；App 恢复节点选择最多重试 3 次。Neon 经界面在 test6 连续 3 次应用保护，均无误报。 |
| P08 候选 · 运行组件 1.4.0 r57 test8（保护规则） | 2027-01-01 NX769J：开启应用防泄漏保护后停 TUN，受保护应用约 7.3 秒后才失败（Neon 经界面发现，同机以 Root 复现）。约 5 秒花在解析：该 Wi-Fi 的第一个 DNS 服务器是 IPv6，在这个网络上超时，不受保护的 Root 也一样（[N01](#仍需跟进)）。其余时间来自保护规则：IPv6 连接每个地址约 1 秒才被拒，IPv4 约 2 毫秒。test8 对 TCP 改回重置，IPv6 也约 1 毫秒被拒。详见 [P08](#防泄漏与后台限制)。 | 其他机型与网络；只在 App 内更新运行组件时，开机早期阻断仍用旧规则，直到刷入完整包。 |
| P09 待查 · 运行组件 1.4.0 r57 test7、test8（严格 DNS） | 2027-01-01 NX769J：开启严格 DNS（同时保护一个应用）后重启，TUN 没有自动启动，3 次重启（test8 两次、test7 一次）都这样；只保护应用、不开严格 DNS 时 1 次重启正常。手动点启动可恢复。详见 [P09](#防泄漏与后台限制)。 | 在测试包里把引导启动失败的原因写入模块日志，再重启复现，取到失败的是哪一步。 |
| A14 待查 | 2026-12-31 反馈：通知栏「很多情况」不能针对当前应用切换节点，无场景、机型或截图。实现与可能的分支见 [A14](#概览测速通知与统计)。未改代码。 | 记录机型与系统、代理模式、浮窗标题、显示的应用名与包名、保存后的提示全文，是否从桌面、分屏、小窗或其他应用的登录页打开。确认分支后分项处理。 |
| N13 倾向节点入口 · 未修 | 2026-12-31 两次亮屏后 X 刷新停滞，经同一手动节点 110/110、55/55 次 TCP 建连超时，内核未重启。第二次故障中网关有回应，直连新连接确认双向收发，同期该节点新连接仍全部失败。详见 [N13](#网络切换与双栈)。 | 复发时临时把该分组切到入口独立的节点，或同步对照该节点、独立入口和直连的新建连接，确认是否仍是只针对该入口。2027-01-01 运行组件 1.4.0 test5 又见一例：内核运行约 16 分钟后，手动组所选节点新建 TCP 全部 `TCP candidate timed out`，直连正常，内核未重启；组延迟测试仅 1 个成员有结果。 |
| U07 待查 | 2026-12-31 反馈：停留在某应用页面锁屏较久，解锁后该应用没有网络，需从最近任务划掉重开才恢复。无应用名、锁屏时长、机型、版本或日志。详见 [U07](#udpquic-与后台连接)。未改代码。 | 先比对锁屏前后核心是否重启、`core.log` 有无重建记录，再按 U07 的取证步骤区分假设。 |
| M01 待查 | [分离式模块](docs/lightweight-module.zh-CN.md) 有真机及隔离验证，进程中断无法覆盖物理断电，模拟管理器无法覆盖所有固件。 | 分别补真实管理器、SKRoot、冷启动、断电恢复和损坏组件修复。核对配置、回滚槽、保护与自启。 |

### R01 的候选修复与验收边界

原重载路径会批量关闭受跟踪的 TCP 连接。按[差异判断](https://github.com/givsk983/meow-rs/blob/57aa17329d4788586a0d2357b53874ffac6dcc4a/crates/meow-api/src/android_reload.rs)及[内核补丁](https://github.com/givsk983/meow-rs/compare/8e4e948464656380f46f3a98cb168fc35d7708db...a84f56c61c24e4ca245e19e88b3f349451f400f4)，无外部动态来源且配置等价时保留连接。仅变更可精确识别的 PROCESS-NAME 规则时，按受影响的应用缩小关闭范围。提供者内容可能独立变化、其他配置字段改变或规则不能安全归属时，保留保守处理。不能直接取消全部连接撤销操作。运行组件 1.3.15 r57 候选改用 v0.34.2 后，上游新增的 TCP 换代会让按应用缩小范围的重载顺带作废其他应用正在建立的连接；fork 提交 [3d5b3012](https://github.com/givsk983/meow-rs/commit/3d5b3012cb5866e3046da0a4817450c407c5fce3) 改为只在全量重载时换代，按应用重载只持锁保证顺序，与 v0.30.0 行为一致。v0.34 起控制接口按路径重载只接受启动时的 `-f` 文件或 `-d` 目录内的文件，Rust 运行时为 `-d rust-trial -f rust-trial/profile.yaml`，[重载复用脚本](tests/android-reload-reuse.sh) 原传 `config.yaml` 被拒（HTTP 400），已改为传运行中的 `profile.yaml`，并兼容 `wlan1`。2027-01-01 真机 1.3.15 r57 上空闲与同配置重载 4 个阶段均 HTTP 200，第二个请求 `new=0`，重载应答 0.22～0.32 秒。剩余风险：App [LiveProfile.java](app/src/io/minclash/app/LiveProfile.java) 的 shell 回退仍传 `$DATA/live-runtime.*`，在 Rust 运行时会被拒并进入恢复流程；Rust 运行组件始终带原生 `live-profile`（传内容而非路径），只有其协议探测失败时才会走到回退，未改。

本地候选 h13 的 `build/h13/exits-reload.log` 第 69–80 行记录双栈隔离验证。相同配置及无关应用改动两组保留，要求关闭的三组执行关闭。仓库内可查[双栈保持与撤销用例](tests/traffic-check.sh)和 [TUN 探针](experiments/rust-core/examples/tun_probe.rs)。

[真机重载探针](tests/android-reload-reuse.sh)及应用 UID 对照中，同配置 8/8 复用，增删规则时无关 Root 连接 4/4 复用。临时拒绝规则生效时目标 UID 请求被拒，撤销后恢复。当前 Wi-Fi 缺 IPv6 默认路由，代理延迟探测失败。待可用双栈及代理恢复后逐族核对实际出口，另测受保护应用。此修复限运行组件的 TCP 热重载，未调整 UDP、引导或 App 的应用规则写入逻辑。

## 订阅、导入与反馈

| 编号 · 状态 · 处理节点 | 现象与原因 | 处理和防复发验证 |
|---|---|---|
| S02 候选 · 4.6.7 本地 | 502、503、504 被笼统提示检查链接，自动任务漏掉网关故障。 | 手动在原截止时间内补试一次，自动沿用约 15 秒的一次重试，有有效等待要求则不补试。持续失败保留原配置。[SubscriptionRequestsCheck.java](tests/SubscriptionRequestsCheck.java) 覆盖恢复、持续失败、鉴权和等待头。 |
| S03 候选 · 4.6.7 本地 | 旧失败与新操作同时显示，辅助订阅丢失失败阶段，迟到结果可能改写时间。 | 按订阅和尝试顺序记录成功、失败时间及安全反馈码，成功清除失败。旧记录无时间不补造。[SubscriptionUpdateStatusCheck.java](tests/SubscriptionUpdateStatusCheck.java) 对照乱序完成。 |
| S04 候选 · 4.5.9 至 4.6.8 | Rust 日志中的警告、节点名或多行原因干扰分类。没有新日志与有日志但未识别曾共用反馈码。 | 区分 PROFILE_NO_DETAIL、PROFILE_REJECTED、RESOURCE_HTTP、RULE_DOMAIN 等。识别提供者、规则集、CIDR、TUN、循环引用及无效/空域名规则（关联 S13）。[ProfileDiagnosticsCheck.java](tests/ProfileDiagnosticsCheck.java) 复测日志轮转、空日志、CRLF、敏感值及旧模块。 |
| S05 已修 · 0.0.6、0.3.0 | 网络、证书、授权、格式错误混为一谈。明文订阅和 HTTPS 降级可能暴露凭据。 | 分开提示 DNS、连接、TLS、401/403、404/410 与 YAML 错误。保留旧配置，公网更新使用 HTTPS，拒绝降级及重定向循环。[DownloadRequestCheck.java](tests/DownloadRequestCheck.java)。 |
| S06 已修 · 0.1.4、0.2.6 | 慢速正文、阻塞读取占住工作队列，取消后迟到结果仍可能提交。 | 下载与控制分离，60 秒总时限，提交前核对取消和代次。复测慢滴、断开、旋转、切换订阅后旧下载完成。[BackgroundWorkCheck.java](tests/BackgroundWorkCheck.java)。 |
| S07 已修 · 0.3.1、4.5.6 | 自动更新碰上切网，手动、用量、提醒并发请求又触发 429。 | 共享在途请求，取消只影响该等待者。重试前核对开关、地址和配置代次。429 按 Retry-After 在进程内限流，测试秒数、日期、非法值。 |
| S08 已修 · 0.1.8–0.2.6 | 刷用量误要求有效 YAML，旧请求覆盖较新额度，缓存失败连带阻止应用。 | 只读最终响应头，按 checkedAt 排序。缺字段时保留未知状态，刷新用量不替换配置。[SubscriptionUsageCheck.java](tests/SubscriptionUsageCheck.java)、[UsageOrderingCheck.java](tests/UsageOrderingCheck.java)。 |
| S09 缓解 · 0.2.1、4.5.6、4.6.4 | 续费后到期信息陈旧，提醒重复请求或受后台限制延迟。 | 有效期内优先用本地快照，过期或未知再查，支持手动刷新。[SubscriptionReminderCheck.java](tests/SubscriptionReminderCheck.java) 检查独立开关、通知权限、续费和重启。系统调度不保证准点。 |
| S10 已修 · 0.1.2、0.3.7–0.3.8 | 换订阅覆盖个人规则、已删除代理组仍被引用、离线无法切回旧配置。 | 每个订阅和本地文件独立保存，优先用已存副本，主动更新另行下载。预览删除项、失效出口和不可恢复节点，阻止冲突提交。[SubscriptionPreviewCheck.java](tests/SubscriptionPreviewCheck.java)。 |
| S11 缓解 · 4.6.0 | 混用订阅时同名节点、嵌套组、缓存和测速碰撞，辅助来源删除后规则悬空。 | 按来源隔离，重命名保留引用，缺出口先解决冲突。[SubscriptionMixCheck.java](tests/SubscriptionMixCheck.java) 与[多订阅验收](docs/multi-subscription.zh-CN.md)覆盖切主、关闭混用、失败回退，动态大订阅仍需实测。 |
| S12 已修 · 0.3.0、0.3.8–0.3.9 | Android 9–13 导入纯节点失败，主组为空、无默认规则。手改订阅 YAML 更新后消失。 | 本地导入预览自动补组、提供者和默认规则。订阅更新以源文件为准，需长期保留的改动使用个人规则。检查空组、仅提供者、超限与非法文件。 |
| S13 部分验收 · App 4.6.8 / 运行组件 1.3.11 r53 | 含中文等非 ASCII 或非法字符的死域名规则（如 `DOMAIN-SUFFIX` 含中文域名）在 Rust 运行组件 1.3.10 r52 及以前被拒载，日志报 `has a dead domain payload — it can never match a normalized host (strict mode)`，App 仅归入 `PROFILE_REJECTED`（关联 S04）。根因：`meow_patches.py` 对 `MINCLASH_MODULE_TRIAL=1` 强制启用规则 `strict`，将不会匹配任何规范化主机名的死域名也提升为硬错误。 | 运行组件在 [meow_patches.py](https://github.com/givsk983/MinClash/blob/376b88a63485ae23b83cf1c66baa4f092226fc02/meow_patches.py) 中区分默认 `Trial` 与配置显式 `strict: true`：仅对 `rules` 与 `sub-rules` 中非 `NOT` 位置的正向死域名规则降级为 `WARN` 并保留；解析失败、空域名全匹配、`NOT` 下的死域名与显式 `strict: true` 仍拒绝。App 在 [ProfileDiagnostics.java](app/src/io/minclash/app/ProfileDiagnostics.java) 增加 `RULE_DOMAIN` 诊断，老运行组件仍需更新组件后方可加载。主机单测、`ProfileDiagnosticsCheck` 与脚本入口见 [S13 回归记录](tests/COMPATIBILITY.md#rule-dead-domain-s13)；正式包内核真机隔离 [rust-profile-compat.sh](tests/rust-profile-compat.sh) 通过，真实订阅待验。2027-01-01 运行组件 1.3.15 r57 候选改用 meow-rs v0.34.2：上游 0.31.1 起未写 `strict` 时正向死域名只警告，取代原 `Trial`；fork 提交 [83ae51c4](https://github.com/givsk983/meow-rs/commit/83ae51c488ef8fb9c2124a5a658598e3ab1a9c2c) 继续拒绝 `NOT` 下的死域名，Android 模块下解析失败仍拒绝。主机单测通过，未上真机，见 [v0.34.2 升级记录](tests/COMPATIBILITY.md#meow-rs-v0342)。审查发现强制控制接口重载时，Android 模块强制的规则严格度会让写了 `strict: false` 的死域名也被拒绝；fork 提交 [4bf451f2](https://github.com/givsk983/meow-rs/commit/4bf451f2c5f3980c7c27554cdda5668933b18d18) 改为沿用原配置的死域名判断，主机单测 `minclash_override_carries_dead_domain_verdict` 覆盖。 |
| S14 候选 · 运行组件 1.3.15 r57 候选 | v0.34.2 候选中，`meow -t` 遇到无法解析或不支持的静态节点（SSR、TUIC v4、Hysteria 1、非 TCP/WS 的 VMess 等；TUIC v5 可用）直接判失败，整份订阅校验不过。根因：上游 #1047（`7798161f`）让 `-t` 对静态节点解析失败报错，而正式启动把这些名字绑定为不可用节点；App 的 [RustCompatibility.java](app/src/io/minclash/app/RustCompatibility.java) 依赖后一种行为。v0.30.0 没有这项检查，已发布版本不受影响。Neon 审查发现，未上真机。 | fork 提交 [43766d4b](https://github.com/givsk983/meow-rs/commit/43766d4b803eead9f78fa0197551a691c475c8a1) 在 Android 模块下让 `-t` 与启动一致，保留不可用占位，`strict: true` 仍拒绝。已通过 Android 类型检查。2027-01-01 真机隔离检查（`unshare -n` 中运行 test3 `meow -t`）中，含 SSR 与 Hysteria 1 的配置通过并保留 2 个不可用占位，`strict: true` 拒绝，手机当前真实订阅 `-t` 通过。回归：导入含 SSR 或 Hysteria 1 节点的订阅，确认校验通过、这些节点显示为不可用、其余节点可用。 |
| S15 候选 · 运行组件 1.3.15 r57 候选 | v0.34.2 新增顶层字段 `module`、`script`、`mitm`、`subscriptions`，App 会原样保留订阅里的未知顶层字段。其中 Surge 模块、脚本和 MITM 会在 App 规则之外改写流量，`subscriptions` 会让内核自行拉取 App 没检查过的配置；开了入站的 tailscale 节点会让 tailnet 流量绕过 TUN 规则。另外，老式 Clash Premium 订阅中的 `script:` 映射（如 `shortcuts`）在 v0.34.2 下不能按 Surge 脚本格式解析，整份配置会报解析错误，属上游行为，v0.30.0 会忽略该字段。 | fork 提交 [7be1b656](https://github.com/givsk983/meow-rs/commit/7be1b65691248d38a9e8843b41a4c0e97255c09f) 在 Android 模块下拒绝非空的这四个字段和开启 `inbound`、`advertise-exit-node` 或 `advertise-routes` 的 tailscale 节点；第二轮审查后 [82dedd64](https://github.com/givsk983/meow-rs/commit/82dedd64dbb472d796f2654640ad53bc73c81d5e) 补查内联提供者，远程提供者中的此类节点保留为不可用，`advertise-routes: null` 与空 `script` 不再误拒。2027-01-01 真机上 `module_trial` 单测 3/3 通过，隔离检查中模块、脚本、订阅、MITM、入站 tailscale（含内联提供者）均拒绝，空 `script`、仅出站的 tailscale 通过，未开启或缺少 DNS 拒绝，`system` 上游被忽略并记录警告。Clash Premium `script:` 解析失败未修：需要 App 在生成配置时删除这几个顶层字段，另议。下一步用含 `script:` 的旧订阅验证报错与反馈码。 |

## 配置事务、备份与兼容

| 编号 · 状态 · 处理节点 | 现象与原因 | 处理和防复发验证 |
|---|---|---|
| C01 已修 · 0.0.7、0.1.1、0.3.1 | 下载地理数据慢或新配置启动失败，直接覆盖导致原服务不可用。 | 先校验候选，区分数据下载、超时、工具缺失与拒绝。核对会话和控制接口后提交，失败尝试恢复原配置。[profile-replacement-check.sh](tests/profile-replacement-check.sh)。 |
| C02 已修 · 0.2.9 | 管道连续用 head 读两份配置预取丢字节，Android mksh 未传递 flock 描述符，短时锁竞争导致保存失败。 | 精确分段读取，核对锁传递，等锁后重验。[LiveRoutingCheck.java](tests/LiveRoutingCheck.java) 对照两份不同长度内容、截断及并发写。 |
| C03 已修 · 0.3.3、0.3.10 | App、通知和后台写入相互覆盖，校验占全局锁，内核已提交但 App 未落盘。 | 串行写入，锁外校验，锁内核对会话、配置和保护，原子替换。[ProfileApplyRecoveryCheck.java](tests/ProfileApplyRecoveryCheck.java)、[RoutingMutationsCheck.java](tests/RoutingMutationsCheck.java) 覆盖中断、外部修改与不明确回执。 |
| C04 已修 · 0.1.7、0.3.0 | 恢复中被杀、密码错误、预览后本机已变化可能造成半恢复。 | 预览后再核对，停止 TUN，保留回滚记录，重开恢复。[BackupArchiveCheck.java](tests/BackupArchiveCheck.java) 验证损坏、旧格式、加密、明文警示与失败不写入。 |
| C05 已修 · 0.3.7、0.3.9、0.3.13 | 旧备份遗漏分配置规则、私人节点或高级 DNS。 | 迁移后对比每份源、个人规则、解析模式、上游和域名策略。系统权限及本机保护独立核验，不能用恢复成功推断授权完成。 |
| C06 限制 · 4.5.2、4.5.9；4.7.0 候选 | Rust 单内核无法回退 Go。旧协议栈、PROCESS-PATH、部分节点或自定义 system 上游不可用。4.7.0 候选（模块 1.4.0 r57）起 App 和模块都不再支持 Go，Go 模块用户须刷入 Rust 模块。 | 按能力预检，区分跳过节点、不可用与整份拒绝，提供清理预览。4.7.0 起 App 一律按 meow 渲染和预检，旧 Go 片段写法的 DNS 出口在启动 TUN 前自动改写（仅限与 App 输出完全一致的配置）。[RustCompatibilityCheck.java](tests/RustCompatibilityCheck.java)、[rust-profile-compat.sh](tests/rust-profile-compat.sh) 对照旧配置和备份；旧 App 输出的对照见 [4.7.0 清理](tests/COMPATIBILITY.md#cleanup-470)。 |
| C07 候选 · 4.5.2 至本地；4.7.0 候选 | 恢复默认协议栈后旧值仍生效，升级预检可能漏掉旧 TUN 应用、UID 选择项或误拒空值。4.7.0 移除协议栈选择后，旧 App 写入的 `stack: mips` 可能让热更新误判为外部修改。 | 核对实际生成配置，接受兼容空值，冲突保留原配置。4.7.0 起生成配置不写 `stack`，读取旧设置时忽略协议栈；比对已安装配置时只放宽旧默认 `stack: mips` 一行，其他差异仍按外部修改处理。[UpgradePreflightCheck.java](tests/UpgradePreflightCheck.java)、[TunSettingsCheck.java](tests/TunSettingsCheck.java)、[RustCompatibilityCheck.java](tests/RustCompatibilityCheck.java) 检查迁移与默认值。2027-01-01 NX769J test5：装上 4.7.0 后旧配置无外部修改提示，改一条应用分流热重载（`core.pid` 不变）并去掉 `stack: mips`；TUN 设置只剩 MTU，1400 与 1500 均生效，越界值被拒，见 [4.7.0 清理](tests/COMPATIBILITY.md#cleanup-470)。 |
| C08 已修 · 4.0.0、4.5.4–4.5.5 | 大配置反复解析、嵌套组查找及高频刷新使预览和搜索变慢。 | 合并构图、索引查找和页面刷新。[ProfileIndexCheck.java](tests/ProfileIndexCheck.java) 检查重复名称、深层组、规则顺序及变更后索引失效。 |

## 应用分流、游戏与连接

| 编号 · 状态 · 处理节点 | 现象与原因 | 处理和防复发验证 |
|---|---|---|
| R02 已修 · 0.0.2–0.0.3、0.3.1 | 厂商权限使应用列表为空，旧 Android 读取 UID 失败，图标阻塞列表。 | 先走系统授权，用户选择后才使用 Root 补读。当前用户清单与图标分开缓存，安装变化后失效。[AndroidInventoryCheck.java](tests/AndroidInventoryCheck.java)。 |
| R03 已修 · 0.1.8、0.2.8、4.5.5 | 批量指定部分成功、旋转或从授权页返回丢失草稿。 | 整批校验再写，保留草稿、筛选、搜索和错误，退出确认。[AppRoutingCheck.java](tests/AppRoutingCheck.java)、[AppRefreshCheck.java](tests/AppRefreshCheck.java) 复测共享 UID、卸载重装。 |
| R04 已修 · 0.1.8–0.1.9、0.3.2 | 过滤后改错规则，域名与 IP 顺序变化，普通分流在全局模式下表现不同。 | 固定原始规则身份和顺序，分别验证域名、IPv4/IPv6 CIDR、拒绝、应用与订阅优先级。[PersonalRulesCheck.java](tests/PersonalRulesCheck.java)，区分规则模式与强制保护。 |
| R05 缓解 · 0.2.3、0.3.0、0.3.10 | 保存分流导致整机重连，旧连接继续使用旧策略。 | 源与会话匹配才热更新，保留模式和可恢复选择；改变 TUN 参数走重建。区分已保存、已热更、已重建。Rust 同配置重连另见 R01。 |
| R06 已修 · 0.3.9、4.6.4 | 断开旧连接时整秒时间戳误伤保存后同秒新连接。 | 仅处理归属和先后均可确认的连接。[LiveConnectionsCheck.java](tests/LiveConnectionsCheck.java) 复测同秒、跨秒、未知时间和新建连接。 |
| R07 已修 · 0.1.9、4.5.4 | 同包多用户串线，断开前的旧查询覆盖新快照，读取失败误显示零连接。 | 有 UID 时精确匹配，区分未连接、空列表与过期快照。[ConnectionSnapshotCheck.java](tests/ConnectionSnapshotCheck.java)、[ConnectionRefreshCheck.java](tests/ConnectionRefreshCheck.java) 覆盖数字与字符串、乱序和超时。 |
| R08 已移除 · 0.2.7、4.5.9；4.7.0 候选 | Mihomo 绕过 TUN 后仍拿到 Fake-IP，普通直连与绕过被混淆。 | 历史处理：绕过时使用真实 IP，变更重建 TUN，拒绝系统组件、共享 UID 和保护冲突，Rust 不展示旧绕过能力。4.7.0 候选整体移除「绕过 TUN」，旧保存和备份中的绕过名单读取时忽略，新备份写空名单保持旧版 App 可读；升级预检仍拦截含 `exclude-package` 的已安装配置。原 TunBypassCheck.java 随功能删除，回归改由 [UpgradePreflightCheck.java](tests/UpgradePreflightCheck.java)、[BackupArchiveCheck.java](tests/BackupArchiveCheck.java)、[ExperimentalFeaturesCheck.java](tests/ExperimentalFeaturesCheck.java) 覆盖。游戏直连改用游戏加速兼容（系统路由）。2027-01-01 NX769J test5：分流界面、开发中功能和设置搜索均无绕过入口，游戏加速兼容入口保留。 |
| R09 缓解 · 4.6.2 | 游戏加速器与 TUN 路由冲突，单独选择游戏可能遗漏加速服务。 | 仅主用户独立 UID，所有模式用 Android 路由，所有应用 DNS 返回真实 IP。[game-compat-check.sh](tests/game-compat-check.sh) 复测双栈、启停、保护冲突；各加速器仍需实测。 |
| R10 候选 · 1.3.10 模块 | 文本回退解析误匹配游戏规则优先级和跳转目标，同优先级陌生规则存在覆盖风险。 | 核对完整规则及两族，精确匹配后补齐和撤销，遇冲突保留记录。[route-transaction-check.sh](tests/route-transaction-check.sh)、[route-namespace-check.sh](tests/route-namespace-check.sh)。 |
| R11 限制 · 0.3.9、4.5.2 | 私人出口被停用、节点删除或跨配置引用失效，保护目标可能不可用。 | 区分私人节点与订阅组，核对内联集合、备份及重命名。[PrivateNodesCheck.java](tests/PrivateNodesCheck.java) 验证停用后受保护流量保持阻断，不能静默改直连。 |

## 防泄漏与后台限制

| 编号 · 状态 · 处理节点 | 现象与原因 | 处理和防复发验证 |
|---|---|---|
| P01 限制 · 0.2.5–0.2.8 | UID 共享、重装变号或超过 128 项导致策略不可安全应用。 | 核对每用户安装信息及共享关系，失败保留草稿。[ProtectionPolicyCheck.java](tests/ProtectionPolicyCheck.java) 验证批量上限、卸载、改 UID、旧模块能力。 |
| P02 已修 · 0.3.5–0.3.6 | TCP/UDP 归属不全，多个套接字共用端口时可能错误放行或误拦。 | 完整枚举并用系统表补证，按协议和目标核对。启用保护时无法确认则拒绝，日志限频。[rust-root-tun-protection.sh](tests/rust-root-tun-protection.sh) 对照共享和独占。 |
| P03 缓解 · 0.2.5、0.3.5、4.0.0 | 某地址族写规则失败、停服、崩溃或升级窗口可能失去阻断。 | 双栈分别安装和复核，保留成功部分，显式关闭后恢复。[protection-lifecycle-check.sh](tests/protection-lifecycle-check.sh) 覆盖切换与回退，真实冷启动、热点和故障组合仍需验证。 |
| P04 限制 · 0.2.5、0.3.5 | 严格 DNS 与系统私人 DNS、局部绕过或节点引导解析冲突。 | 指定代理及独立信任，直连引导需明确开启。[h13 本地 DoH](tests/COMPATIBILITY.md#h13-唤醒与候选回归) 三个目标均验证成功与拒绝。仍需验证 Android 严格策略成功、系统设置及双栈。引导上游在部分网络不可达见 [P07](#防泄漏与后台限制)。 |
| P05 已修 · 0.2.9–0.3.0 | 关闭开发中功能后保护或绕过仍可能残留。 | 验证用户明确关闭时联动清理、失败恢复以及重新开启后的状态。[ExperimentalFeaturesCheck.java](tests/ExperimentalFeaturesCheck.java)，不能把隐藏入口等同于策略已撤销。 |
| P06 限制 · 0.3.2、4.5.2 | WebRTC 限制影响点对点直播或通话，保存后旧会话未立即改变。 | 默认关闭，仅按选中应用测试，确认生效时机、其他应用与保活共用重连提示。不要推断所有应用自带协议都会受控。 |
| P07 候选 · 严格 DNS 引导（模块严格 DNS 起；2027-01-01 运行组件 1.4.0 r57 test5 真机发现，test6 候选修复），关联 [P04](#防泄漏与后台限制) | 影响节点地址全部为域名、且所在网络直连不到 Cloudflare 的用户。开启严格 DNS 后，meow fork 把 DNS 整体替换为经代理的 DoH，节点域名只能由「允许先查询代理服务器地址」的引导查询解析；引导列表固定为 `https://1.1.1.1`、`https://1.0.0.1` 和 Cloudflare IPv6 的 DoH（`module_trial.rs` 的 `DOH`），订阅自带的 `proxy-server-nameserver`（本例含 223.5.5.5）被替换。NX769J test5：未开引导时受保护应用 6/6 在 10–22 毫秒内被拒（符合预期）；开引导后仍 6/6 失败（1.8–5 秒），Root 请求 8 秒超时，`/dns/query` 返回 500，日志为 `query timed out after 5s`。停 TUN 后以 Root 直连对照：三个 Cloudflare DoH 均 8 秒超时，223.5.5.5 DoH 0.18 秒成功，证实引导上游在该网络不可达。关闭保护后立即恢复。与本轮 Go 清理无关，此前严格 DNS 未在此类网络真机验证。 | 处理（test6 起，未发布，沿用 1.4.0 r57）：fork [`bd3dc5e8`](https://github.com/givsk983/meow-rs/commit/bd3dc5e8c3b7f098b80c8e900ed78cbd03b33a86) 在允许引导时，把配置中以 IP 填写、直连的加密 DNS（https、tls、quic；优先 `proxy-server-nameserver`，其中没有可用项时取 `nameserver`，最多 4 个）与 Cloudflare 并列，解析器并发查询，先得到的答案生效。明文 DNS、以域名填写、指定经代理、本机、链路本地和 fake-ip 段地址不参与；模块给未写上游的配置补的默认值不算。Neon 审查发现引导在 DNS 解析器把 Mihomo 的 `#代理名` 改写成 `?proxy=` 之前读取配置，经代理的 `https://IP/…#代理名` 会被当成带 SNI 的直连上游，既绕过代理又以明文 SNI 发出组名。test7 的 [`30529ff4`](https://github.com/givsk983/meow-rs/commit/30529ff4689a498d173f0fb6284368c3b7c0d636) 改为除 `#DIRECT` 外带任何 `#` 片段的条目都不参与，同时排除私有、CGNAT 和 ULA 地址，配置里的 Cloudflare 条目不再占名额。App 保护页和指南的告知改为「Cloudflare 和配置中以 IP 地址填写的加密 DNS」。测试：fork 新增 3 项（含 `#代理名`、私有地址和名额用例），在真机上运行 meow-config 的 module_trial 6/6 通过（全量 941/942，唯一失败的 `ech_dns` 用例在 Android 上取不存在的 `lo0`，与本修复无关）。test6、test7 同机同订阅（64 个节点均为域名，节点 DNS 为 223.5.5.5 与 1.1.1.1 的 DoH）：开引导后节点测速 3/3 成功（约 90～120 毫秒），`/dns/query` 200，切换后 0 次 DNS 超时；关引导时测速 3/3 约 60 毫秒返回 503、`/dns/query` 500，不回退直连；恢复原策略后摘要不变。Neon 在 test6 经界面保护测试应用：开引导后 6/6 HTTP 200，关引导 4/4 在 9～13 毫秒内失败，向 8.8.8.8 的普通 DNS 查询被接管返回 fake-ip。剩余风险：配置中没有 IP 形式的加密 DNS 且 Cloudflare 直连不可达时仍无法解析域名节点，可在 DNS 设置的「节点域名 DNS 上游」填写；这些服务商能看到真实出口 IP 和节点域名。未在 Cloudflare 可达的网络复测，test7 未经界面复测（与 test6 的差别只在过滤条件）。回归：fork `module_trial` 测试、两种网络下的域名节点与 IP 节点、未开引导的拒绝路径、严格 DNS 对其他应用 53/853 的接管。 |
| P08 候选 · 停 TUN 后受保护应用失败偏慢（2027-01-01 运行组件 1.4.0 r57 test6 真机观察，test7 取证，test8 候选修复；更早版本未核对），关联 [P03](#防泄漏与后台限制)、[N01](#仍需跟进) | 影响开启应用防泄漏保护、停 TUN 时仍在联网的受保护应用，不影响防泄漏本身。Neon 在 NX769J test6 经界面开启保护（未开严格 DNS），首页停 TUN 后受保护的测试应用访问一个代理域名和一个直连域名，均被拒、0 泄漏，但约 7.3 秒后才以 rc=7（无法连接）失败。test7 同机复现（以 Root 提交只保护该应用的策略，以其 UID 加 inet 组请求，[取证记录](tests/COMPATIBILITY.md#p08-probe)）：IPv4 地址约 2 毫秒被拒，IPv6 地址固定约 1.0 秒被拒；域名先花 5.1～5.4 秒解析再连接，访问过的域名共 7.2～7.4 秒，与 Neon 一致，解析出多个 IPv6 地址的域名 9～13 秒。两部分原因：① 解析约 5 秒与保护无关。同时以不受保护的 Root 解析同样约 5.1～5.2 秒。系统解析器对该 Wi-Fi 的第一个 DNS 服务器是 IPv6 地址，统计 64 次中 19 次超时（单次超时 5 秒），IPv4 服务器 0 次超时。TUN 运行时 DNS 由内核接管，看不到此现象，属于该网络的 IPv6 问题（N01）。② 每个 IPv6 地址约 1 秒来自保护规则。`ip6tables -j REJECT` 默认回 ICMPv6 端口不可达，本机发出的连接在 `connect()` 仍持有套接字锁时收到这条报文，内核将其丢弃（`LockDroppedIcmps` 每次加 1），TCP 等 1 秒重发 SYN 后才拿到错误（`TCPSynRetrans` 每次加 1）。以不属于任何应用的临时 UID 加规则对照（测完删除，OUTPUT 链与测试前一致）：ICMP 拒绝时 IPv6 三次 1.00～1.03 秒；TCP 改用 `--reject-with tcp-reset` 后 IPv6、IPv4 均约 2 毫秒，无丢弃、无重发。test5 记为「立即被拒」的检查用的是 IPv4。 | 处理（test8 起，未发布，沿用 1.4.0 r57）：保护的 HOLD 与运行规则对 TCP 改回 `tcp-reset`，UDP 等其他协议仍回 ICMP，重置规则排在同一 UID 的普通拒绝之前；严格 DNS 对 TCP 53、853 的拒绝同样处理，拦截范围不变。改动在 [firewall.rs](module-src/protection/src/firewall.rs)：规则生成、HOLD 在有外来跳转时倒序插到顶部以保持顺序，HOLD 复用判断两边都忽略拒绝方式（两种方式都能拦住）。单测 9/9，新增规则顺序、全新 HOLD 追加顺序和复用用例。test8 同机复测（[记录](tests/COMPATIBILITY.md#cleanup-470-test8)）：停 TUN 后 IPv6 地址 1.2～1.4 毫秒被拒（修复前 1.0 秒），访问过的域名 5.18 秒（修复前 7.24 秒，剩下的全是解析），解析出多个 IPv6 地址的域名 5.1～5.2 秒（修复前 9～13 秒）；严格 DNS 下 TCP 853 的 IPv6 连接 1.3～1.6 毫秒被拒（test7 同条件 1.01～1.03 秒）；开机早期阻断（HOLD）中重置规则排在前面，开机后受保护应用的 IPv4、IPv6 连接均在 10 毫秒内被拒；保护就绪三项均为真，受保护应用经代理正常。解析的 5 秒属于网络问题，模块不处理。剩余风险：开机早期阻断由引导里的 `bootstrap/protection` 安装，只在 App 内更新运行组件时开机到 TUN 就绪前仍是旧的拒绝方式，需刷入完整包；只在一台手机、一个 Wi-Fi 上验证。回归：firewall.rs 单测、停 TUN 后各地址族的失败耗时、开机早期阻断、严格 DNS 对 53、853 的拒绝。 |
| P09 待查 · 开启严格 DNS 后重启，TUN 不自动启动（2027-01-01 运行组件 1.4.0 r57 test8 真机发现，test7 同样；更早版本未核对），关联 [P04](#防泄漏与后台限制)、[M23](#root安装升级与进程生命周期) | 影响开启了严格 DNS 的用户（该功能在「开发中功能」内）。已知现象：NX769J 开启严格 DNS 并保护一个测试应用后重启，开机约 16 秒运行规则装好、约 18 秒开机早期阻断撤下（记录到的两次），但内核始终没有启动，`supervised-boot` 没有写入，看门狗因此不会拉起；状态停在上一次关机时写下的 `waiting_network`，模块日志开机后没有任何新行。test8 两次、test7（修复 P08 之前的规则）一次，3/3 复现；只保护应用、不开严格 DNS 时 test8 重启 17.8 秒即运行，Neon 在 test5 也见过正常恢复。其间运行规则仍生效，受保护应用被拒，严格 DNS 的规则会拒绝所有不经 TUN 的 53 端口查询，整机解析都会失败，直到手动启动。手动点启动、或在运行中直接执行运行组件的 `boot`，都能成功。引导把开机启动的错误输出丢弃，目前没有失败原因。待证假设（未取证，不作结论）：开机时运行组件的 `protection activate` 先失败（装好运行规则后、撤下早期阻断前就退出，约 2.5 秒后由看门狗的 `protection-watch` 修复），`boot` 因此放弃启动内核；失败可能来自开机时 OUTPUT 链被其他组件插队导致优先级检查失败，或读取私人 DNS 设置超时（开机完成时实测 `settings` 130 毫秒，未见超时）。为什么只在严格 DNS 下发生尚不清楚。 | 下一步：在测试包里让引导把开机 `boot` 的错误输出写入模块日志，开机时同时记录 OUTPUT 链前两条，重启复现取证。确认原因后再改，修复后须复测严格 DNS 与只保护应用两种重启、手动启动与停止。未修复前，开启严格 DNS 的用户重启后需手动启动 TUN。 |

## 网络切换与双栈

参照[直连恢复对照](docs/direct-recovery.zh-CN.md)和[切网验收](docs/network-handoff.zh-CN.md)。测量时区分系统事件、策略路由命中、实际建连和首个有效响应。记录方向、地址族、UID、模式和网络，提前请求与路由恢复后请求分开统计。

| 编号 · 状态 · 处理节点 | 现象与原因 | 处理和防复发验证 |
|---|---|---|
| N03 已修 · 0.0.8、0.1.3、0.3.1–0.3.4 | 开机无网、划掉 App、双卡或同网卡换网后 TUN 仍指旧接口，靠固定冷却延迟恢复。 | 守护进程独立监听，按实际路由更新出口，确认必要路径缺失才重建。[boot-uplink-check.sh](tests/boot-uplink-check.sh)、[rust-handoff-check.sh](tests/rust-handoff-check.sh) 复测开机、离线与快速往返。 |
| N04 已修 · 0.3.11–0.3.13、4.0.0、模块 1.2.8 | 纯 IPv4 Wi-Fi 借用待机蜂窝 IPv6，IMS 或系统专用网络被误选为公网。 | 各族独立核对默认路由与策略，排除专用及待机网络。[wifi-ipv6-check.sh](tests/wifi-ipv6-check.sh) 对照双栈、纯 IPv4、默认规则缺失。 |
| N05 已修 · 模块 1.2.6–1.2.9 | 旧 IPv6 清理失败拖住 IPv4，退避期间原路由恢复却继续等待。 | 保留健康族，监听接口、地址、路由与策略变化，网络事件立即唤醒，监听不可用时定期复核。[resident-loop-check.sh](tests/resident-loop-check.sh)。 |
| N06 已修 · 4.5.3（模块 1.2.5） | 部分小米 Wi-Fi 清除 Rust 出站标记，流量重复进入 TUN，耗尽连接。 | 需含对应修复的运行组件。复测标记、真实出口、连接总数及长时间负载；区别 U04 的回包自收。 |
| N07 缓解 · 0.3.12、4.0.1、4.6.1、模块 1.3.8 | 双栈热点有 IPv6 路由但公网静默，图片头像慢。单个节点、目标或 TLS 失败不能证明整族故障。 | 同出口 IPv4 成功及跨 IPv6 前缀失败才调整。可并发的同域双栈提前尝试另一族。切网清证据，保留恢复机会。曾有约 5 秒个别超时，见直连对照。 |
| N08 限制 · 4.0.1、4.5.7、4.6.1 | 明确无路由仍等待，应用不能及时换族；提前请求也可能立即失败。 | 已确认直连和归属才快速反馈，区分 TCP、UDP、ICMP 与代理。H10-02 中 curl 35 对应无路由，其他场景仍需查日志。不能全局解释成 TLS 故障。 |
| N09 候选 · 模块 1.3.10 | 双栈一族明确无路由、另一族静默，在途请求错过新出口。 | 同 IP 和端口有后续成功证据才允许旧请求在原期限补拨一次。H10-04 受控旧版超过 3 秒，新版三轮 263–294 ms。单独无路由仍快速失败。 |
| N10 已修 · 模块 1.3.9 | 切回 Wi-Fi 后残留蜂窝连接，粗放清理会误断另一族和其他应用。 | 分族确认 Wi-Fi，就已标记且来源明确的蜂窝连接做清理。H04 核对健康长连、无标记流量及两族不同步。 |
| N11 已修 · 模块 1.3.9 | 读取路由快照不完整、事件监听退出、空闲巡检频繁派生进程。 | Netlink 读取失败整组回退系统 ip，常驻进程断开后接续已确认状态。[resident-check.sh](tests/resident-check.sh) 比较稳定空闲、监听受限、缺路由和规则冲突。 |
| N12 候选 · 模块 1.3.10 | Wi-Fi 重连连续收到仅 IPv4 快照，过早撤销 IPv6 接管，首批 DNS 绕过或超时。 | 离线和恢复初期保留接管，持续单栈再清理。H10-03/04 同机路由命中后及复测 40/40 成功，提前仍有无路由。[android-wifi-recovery.sh](tests/android-wifi-recovery.sh)。 |
| N13 倾向节点入口 · 2026-12-31 真机（App 4.6.12，运行组件 1.3.14 r56，引导 1.3.3 r45） | 亮屏后 X 长时间刷新不出帖子。两次样本中，X 所在手动组选中的 Trojan 节点 A（域名经 hosts 别名，非标准端口）新建 TCP 全部以 `TCP candidate timed out` 失败：第一次约 30 秒 110/110（四个分流组），第二次约 42 秒 55/55（均来自 X）。每次失败都是 5 秒拨号期限内 A 的所有候选地址无回应，无拒绝或无路由。源码确认：该文字在默认并发拨号下需要至少 3 个候选；内核对每个候选只调用一次 connect，不重试，不记忆失败地址；应用关闭或被杀不会中止拨号（`run_until_closed` 仅响应控制器删除与配置重载）。已排除：内核重启、规则或出口选错、Fake-IP 映射丢失（失败发生在拨节点真实地址这一步，与 Fake-IP 无关，因此本样本也不支持 U07 的假设 ①）、X 自身故障（第一次用户划掉重开后仍失败 23 次）、A 单个地址失效、节点解析拖慢（第二次每条拨号在分流后 0–3 ms 内即发起 connect，说明命中缓存）。支持只针对 A 入口或沿途线路的证据：第二次 23:51:52 网关 ARP 有回应，23:52:18 直连 T2:443 新连接事后确认上下行均有数据，随后 A 的 6 条新连接仍全部超时；无线收发速率全程不为零。约 55 次拨号、每次多个候选的连续静默失败，与同期直连成功并存，随机的本地丢包解释不了。第一次中，入口独立的 B 在 22:48:55 推定成功。直连 T1:63861 在两次中都超时，更像 T1 自身不可达，不宜作为本地故障证据。仍未证实：节点服务器侧丢弃，还是沿途线路干扰（需节点侧日志或入口握手抓包）；两次失败都在接入点漫游前后开始，这一时间关联的机制不明；第二次之前没有集中建连，入口限速不能作为共同原因。 | 不改模块：路径恢复后第一条新拨号即成功，内核没有拖慢恢复；缩短 5 秒期限只会更早报错。可改进的只有恢复瞬间仍在拨号中的少数连接（可仿照 N09 在同一服务器地址出现新成功时补拨一次），收益为每条最多 2–3 秒，须递增模块修订，等握手时间证据后再议。用户侧：A 的入口问题需向节点提供方反馈，或让 X 所在分组改用入口独立的节点；是否改为自动选择由用户决定，MinClash 保留手动选择。脱敏统计来自第三方转交的取证报告，原始日志未入库。复发时只需一项：故障持续期间切到入口独立的节点，或对 A、独立入口 B 和直连同步测新建连接。 |

## UDP、QUIC 与后台连接

| 编号 · 状态 · 处理节点 | 现象与原因 | 处理和防复发验证 |
|---|---|---|
| U01 已修 · 0.3.12–0.3.13 | 切网后无回包旧 UDP 会话卡死，全部重建又影响健康连接。 | 跟踪回包，对持续无响应者换出口；有回包保留原套接字。对照单向、双向、NAT 端口及离线恢复。 |
| U02 已修 · 模块 1.3.1 | 单包过大、临时发送缓冲不足导致整条会话失效。 | 保留原会话和端口，下一包恢复；明确无路由另行反馈。[rust-root-tun-check.sh](tests/rust-root-tun-check.sh) 核对健康包和超大包交错。 |
| U03 已修 · 模块 1.2.7、1.3.1 | 端口复用继承旧分流，逐包查归属造成高负载。 | 确认套接字更换才重新分流，共享恢复独占后复查；最多 32 个已排队包批量核对，不等待凑批。 |
| U04 已修 · 4.6.2（模块 1.3.5，r47） | 应用退出后端口复用，内核自收 TUN 回包，未识别流量暴涨、CPU 高和发热。 | 统计前按入接口过滤。隔离真机单次 1,200 字节旧计 10,800，新计 1,200。[udp_single_flow.c](tests/udp_single_flow.c) 复测双栈、自收、互投及合法重复包。 |
| U05 缓解 · 模块 1.3.2 | 单流高速突发丢包，诊断计数显示 lwIP 入口及会话入队失败。 | 有界缓冲、共享全局额度，可写时最多连续发 8 包。对照同速同长、序号缺口、调度迟滞和内存。隔离吞吐不能外推公网零丢包。 |
| U06 限制 · 0.1.10/11 测试、0.2.0、0.2.4 | 熄屏消息延迟可能来自 NAT 空闲、系统冻结或应用自身权限。 | TCP 保活按设备能力回退，保存与生效分开；不改全局参数，不作用于 UDP/QUIC。[TcpKeepAliveCheck.java](tests/TcpKeepAliveCheck.java)、[tcp-keepalive-check.sh](tests/tcp-keepalive-check.sh)，长锁屏送达率和耗电另测。 |
| U07 待查 · 2026-12-31 反馈（App 与运行组件版本未知） | 停留在某应用页面锁屏较久，解锁后该应用仍无网络，从最近任务划掉再打开才恢复。其他应用是否正常、MinClash 概览是否显示已连接、停启 TUN 是否有效均未知。区别于 A01：A01 的厂商 Dozing 拒绝规则在唤醒约 1 秒后消失，无需重启应用。待证假设（仅静态审查，未复现，未确认是哪一条）：① 锁屏期间核心被重启。[supervisor.rs](module-src/supervisor.rs) 在就绪后连续两次 route/controller 探测失败即判 `rebuild`，[control.sh](module/control.sh) 在必需的 TUN 路由缺失（如深度休眠时 Wi-Fi 断开重连）时同样重建，核心崩溃则按 `exited` 重启。meow 的 `store-fake-ip` 默认关闭，项目未开启，Fake-IP 映射只在内存中，重启即丢失。应用进程内缓存的旧 Fake-IP 再连时，可嗅探出 SNI/Host 的 TLS、HTTP 可借名字恢复，其余流量（自定义协议、非默认端口、嗅探关闭）在 `pre_handle_metadata` 判为无映射并丢弃，直到应用重启、重新解析。② 上游代理连接在休眠时静默失效，应用一侧终止在 TUN 用户态协议栈上，应用的 TCP 保活由本机栈应答，探测不到断线；核心的 TCP 空闲超时默认 600 秒，只依赖 TCP 保活、没有应用层心跳的应用会一直等。③ 应用自身在后台受限期间累积失败后进入长退避，或厂商冻结后未正确恢复，与 MinClash 无关。 | 下一步取证：记录应用名、锁屏时长、机型与系统、App 与运行组件修订、代理模式、DNS 模式（Fake-IP 或真实 IP）、嗅探开关。故障时先不划掉应用，依次确认：其他应用和浏览器是否可用；MinClash 概览是否已连接；`/data/adb/minclash/core.log` 锁屏期间有无「Rebuilding the connection because …」或核心退出记录（只取时间和原因，脱敏后记录）；锁屏前后核心会话或启动时间是否改变；切到「真实 IP」DNS 模式后能否复现。若 ① 成立，候选方向是让运行组件持久化 Fake-IP 映射（属于模块行为变化，须递增版本与修订号，并验证缓存目录、配置重载和共享实例），或减少锁屏期间的误重建；若 ② 成立，再评估缩短空闲超时或将上游失效传递到 TUN 一侧。关联 A01、U06、N03。N13 的两次样本中内核未重启，失败发生在拨节点真实地址的阶段，不支持假设 ①；N13 第一次样本里用户划掉 X 后仍失败 23 次，「划掉重开才恢复」的观察可能与出口自然恢复在时间上重合。 |

## DNS 与解析出口

| 编号 · 状态 · 处理节点 | 现象与原因 | 处理和防复发验证 |
|---|---|---|
| D02 已修 · 0.0.7、0.3.8 | 仅有本机 DNS 上游时导入后无法解析，缺省上游的查询出口不明确。 | 提供旧配置修复及查询出口选择。[DnsSettingsCheck.java](tests/DnsSettingsCheck.java) 区分缺省、显式上游、hosts、域名策略和节点解析。 |
| D03 已修 · 0.3.6、0.3.12 | 切网复用旧查询和上游连接，等待不可用族使部分应用持续超时。 | 复核普通、直连、节点和策略 DNS，重置失效路径，保留可用族。分别比较缓存命中、首次解析、Fake-IP 映射缺失和真实出站。 |
| D04 已修 · 4.5.2（模块 1.2.4） | 加密 DNS 上游的 #DIRECT 被当成 TLS 服务器名，代理节点域名解析超时。 | 区分路由标记与主机名。复测有无标记的 TLS、域名节点与 IP 节点，核对证书和实际出口。 |
| D05 已修 · 4.5.9 | Rust DNS 未走指定代理，含中文、空格、加号或百分号的出口名传递错误。 | 重新应用原出口并确认上下游，节点域名解析独立，严格 DNS 优先。[RustCompatibilityCheck.java](tests/RustCompatibilityCheck.java)；该项 App 修复沿用模块 1.3.2。 |
| D06 限制 · 4.6.1（模块 1.3.4） | 私人应用可能共用系统解析缓存。显式网络、进程缓存、应用自带加密 DNS 及共享 UID 无法保证按包隔离。 | Android 12+ 主用户，核对 private-system-dns 能力、IP 节点、无 dialer-proxy、与严格 DNS 互斥。按[验收步骤](docs/private-dns-validation.zh-CN.md)比较系统解析、UDP/TCP 53 和 DoH。 |
| D07 限制 · 0.3.8、4.5.9 | 更新后已保存 DNS 出口被删除，自动替换可能改变隐私策略。 | 在预览中显式处理缺失组；自动更新不得擅自切到直连。复测订阅更新、私人出口停用、跨版本恢复与严格 DNS。 |
| D08 已修 · 4.6.4 | 独立模式运行时因 DNS 状态误报组件需要修复。 | 分开判断运行态、组件完整性和解析能力。[skroot-standalone.sh](tests/skroot-standalone.sh)、[ModuleStatusCheck.java](tests/ModuleStatusCheck.java)，勿因瞬时 DNS 故障触发重装。 |

## 热点共享

| 编号 · 状态 · 处理节点 | 现象与原因 | 处理和防复发验证 |
|---|---|---|
| H01 已修 · 0.1.2–0.1.3 | 共享代理关闭时热点转发被送进 TUN，系统 dns_tether 收到 Fake-IP 导致下游断网。 | 恢复原生共享，仅让相应系统服务绕过，手机应用仍接管。[hotspot-forwarding-check.sh](tests/hotspot-forwarding-check.sh) 分别测手机、热点客户端和开关前后。 |
| H02 已修 · 4.5.6（模块 1.3.0） | 共享开启时 DNS 目标与本机或局域网地址冲突，请求到手机后无人应答。 | 检查本机和局域网路由，避开被占用目标。[hotspot-sharing-check.sh](tests/hotspot-sharing-check.sh) 对照地址重叠、不同下游接口和实际回包。 |
| H03 限制 · 0.1.3、4.5.6 | IPv6 NAT 表可读取但规则写入失败，可能绕过代理。 | 以实际写入为准；保留 IPv4 共享，拒绝热点 IPv6 转发。验证两族独立、停止清理与失败回滚。 |
| H04 缓解 · 0.1.3、模块 1.3.9 | 硬件加速或 BPF 绕过转发，停用后覆盖用户新设置。 | 备份、回读、检查实际加速状态，恢复失败保留备份，保留用户后改值。[hotspot-actions-check.sh](tests/hotspot-actions-check.sh) 覆盖重启和卸载。 |
| H05 缓解 · 模块 1.3.9、1.3.10 候选 | 上游暂失、下游重命名、探测失败或冲突导致重复撤销规则、状态与实际不符。 | 区分短暂探测失败和明确冲突，记录所管理规则，清理后复核。对照真实下游 DNS、收发计数、双卡和离线恢复。 |
| H06 部分验收 · 4.6.8 / 运行组件 1.3.11 r53 | 小米 Android 16，4.6.7、引导 1.3.3、运行组件 1.3.10 r52，TUN 开启且私人系统解析生效时，个人热点刚启用就关闭。共享代理关闭也复现。系统 dnsmasq 通配监听与 meow 回环 53 冲突，随后 netd 写入失败、DNS 转发报 121。关联 D06，区别于 H01 的下游断网。 | 运行组件将私人解析改为高端口，需支持 IPv4 回环 OUTPUT DNAT 与 REJECT，先核对规则再注册 UID。见[双启动顺序、隔离及待测项](tests/COMPATIBILITY.md#hotspot-h06)。真机 r53 已切换并释放 53，尚待真实热点和客户端验证。 |
| H07 缓解 · 1.3.10 r52 实测，App 4.6.9 / 运行组件 1.3.12 r54 | 共享代理开启，上游 Wi-Fi 断开再恢复，或在 Wi-Fi 与移动数据间切换时，热点客户端的少量 IPv4 流量短暂直连。NX769J 10 轮中 5 轮出现，每轮 1–19 包，约 0.6 秒以内。上游消失时撤除接管规则，系统恢复转发早于规则重装。内核异常退出后同样如此，3 轮强制结束内核约 1.3–2.2 秒恢复，其间最多 20 包直连，抓包确认 DNS 明文查询发往上游。停止 TUN 时持续直连属现有设计，没有阻断。 | 运行组件新增独立阻断，默认关闭，正式版 1.3.11 r53 不含此功能。App 4.6.9 在「连接与启动」提供开关，按状态中的 `hotspot_guard` 判断是否支持，不看修订号。未开启时仍会泄漏。同规则的原型 [guard.sh](experiments/network-sharing/guard.sh) 在 10 轮切网、停 TUN 和崩溃中均为 0 绕过。接入后的组件（合并 4.6.8 正式版前的本地 r53 测试包）在 NX769J 真实热点上复测 L2 到 L6 共 18 轮，阻断就位后均为 0 绕过，关闭阻断的对照 2 轮仍绕过 25、28 包，见[热点阻断](tests/COMPATIBILITY.md#hotspot-guard)。常驻监听存在时窗口较短但未消除，见 N11。复测用 [leak-check.sh](experiments/network-sharing/leak-check.sh)，数据和未测项见[泄漏测试](docs/network-sharing-leak-test.zh-CN.md)。IPv6 转发未测。 |

## Root、安装、升级与进程生命周期

以[分离式模块说明](docs/lightweight-module.zh-CN.md)和[兼容性矩阵](tests/COMPATIBILITY.md)核对引导、运行组件与当前运行修订。管理器安装使用完整 split 包，runtime 供兼容入口管理。仅在具体修复依赖引导或运行组件时说明对应更新要求。

| 编号 · 状态 · 处理节点 | 现象与原因 | 处理和防复发验证 |
|---|---|---|
| M02 已修 · 0.0.3、4.5.2、4.6.5 | App 升级或历史版本名变化引起重复更新提示，内置版本被误看成已运行版本。 | 模块 0.0.1/0.0.2 同为 r1；历史 3.0.0 为 r31，Rust 1.2.4 为 r35。按功能修订及能力核对，分开展示已安装、暂存、运行与引导。[ModuleUpdatePlanCheck.java](tests/ModuleUpdatePlanCheck.java)。 |
| M03 已修 · 0.0.1、模块 1.3.9 | BusyBox PID 误判、旧 PID 复用可能误停进程或误报就绪。 | 核对开机身份、PID 和启动时间，支持时用 pidfd。[pid-check.sh](tests/pid-check.sh) 对照残留记录、复用和退出竞态。 |
| M04 候选 · 模块 1.3.10 | 常驻进程与内核启动竞态，启动失败和运行崩溃混淆，残留就绪标记。损坏的 `core.pid` 曾阻止回收，见 [V3](#r52-复核表第一批运行组件)。 | 先登记身份再执行，控制套接字核对对端，清理后重试；主管退出保留已登记内核。[core-manager-check.sh](tests/core-manager-check.sh) 验证重连、异常退出与离线模式。 |
| M05 已修 · 4.5.2、4.6.6 | 控制请求偶发空响应导致误重启；首次启动、等待网络和停止状态混淆。 | 区分会话、控制接口和上游状态，限制重复检查。[runtime-status-check.sh](tests/runtime-status-check.sh)、[ModuleStatusCheck.java](tests/ModuleStatusCheck.java) 覆盖短暂失联与真实死亡。 |
| M06 已修 · 4.5.3、4.6.4 | SKRoot 独立安装与管理器路径混用，修订 45–48 无法直接更新。 | 按实际 Root 来源、su -c 和命令能力选入口，核对独立模式更新、停止及移除。不能将隔离结果推及所有真实管理器。 |
| M07 已修 · 4.6.0、4.6.3–4.6.5 | 整包迁移、旧测试引导或已有候选时可能误覆盖配置和回滚组件。 | 验证旧包清单与候选、单独处理已验证的 1.3.3-test。[split-client-check.sh](tests/split-client-check.sh)、[SplitPayloadCheck.java](tests/SplitPayloadCheck.java) 验证损坏、重复准备、迁移中改自启和保护。 |
| M08 已修 · 4.6.3（模块 1.3.6） | 首次添加订阅读不到保护策略，被报为 su 授权失败。 | 区分模块能力、策略缺失和 Root 拒绝。旧 1.3.3–1.3.5 分离引导有 App 兼容路径。[split-dispatch-check.sh](tests/split-dispatch-check.sh)。 |
| M09 已修 · 4.6.4（模块 1.3.7） | 离线验证后恢复网络时，候选正在启动却被判失败并回退。 | 完整引导区分等待网络、启动和失败。[runtime-recovery-check.sh](tests/runtime-recovery-check.sh) 验证重启接管、失败回滚及双版本无效。 |
| M10 部分已修 · 4.6.4 至 1.3.9；复发 1.3.10–1.3.13，App 4.6.11 预发布 / 模块 1.3.14 r56 | 管理器提前移入正式目录、未建目录、空占位或解压中断，引发误报未启用、安装失败或无法重装。复发：1.3.10 起发版未补已发布清单。首次安装 1.3.10–1.3.13 后未重启再装新版，报“Legacy files do not match a supported release”；模块目录只剩占位时报 A03，目录丢失后重装报 R02。2026-12-31 外部审查发现，主机复现。 | 既有 1.3.3–1.3.6 处理与本地 1.3.7–1.3.9 清单补齐分开核对。只接受可核验残留，保留未知文件和已暂存更新。[android-manager-check.sh](tests/android-manager-check.sh)、[android-reinstall-check.sh](tests/android-reinstall-check.sh)。1.3.14 在 `deploy.sh` 占位描述与 `production-paths.sh` 的 `released_manifest` 补齐 1.3.10–1.3.13（含预发布），值取自 GitHub 发布附件并对照各版 SHA256SUMS。[split-install-check.py](tests/split-install-check.py) 对 1.3.3–1.3.13 每个发布包加测未重启再装和占位或丢失目录重装，`test_split` 的发布清单检查扩到 4.6.0–4.6.10（需本地 `dist/release-4.6.*`）；1.3.13 发布包上两项均失败，1.3.14 测试包通过。每次发版须补入新版本（含预发布）。未在真机复测。 |
| M11 候选 · 4.6.7 本地 | 安装命令失败丢失退出码和日志尾部，暂存目录为空被误认成功。 | 核对本次安装记录和退出码，未确认时不自动重装。验证日志截断、旧回执、失败后手动重试。[RuntimeTaskCheck.java](tests/RuntimeTaskCheck.java)。 |
| M12 已修 · 0.1.1、0.1.4、0.3.13 | 签名不一致无法覆盖，旧编译类残留或通用 APK 与版本包错配。 | [构建脚本](build.py)校验签名、隔离编译输出，从已签名 APK 读取版本，比对包名、构建号、摘要及内嵌模块。保留已发布附件和历史测试包。 |
| M16 候选 · 引导 1.3.10 r52、App 4.6.7 本地 | 管理器暂存新整包、尚未重启时，停止 TUN 后无法再启动，在线更新运行组件也以 validation 失败。2026-12-29 NX769J（KernelSU）复现：暂存时活动目录的 `module.prop` 被改写为新包内容，`deploy.sh` 对 start、boot、update 等操作先用活动引导的 `files.sha256` 自检，`module.prop` 不符即退出。原会话不受影响，任何停止、崩溃后的重启都会失败，直到重启手机。在线更新另受 `can_prepare` 要求无暂存目录的限制，属预期。 | 现场把与清单一致的原 `module.prop` 写回后可启动，见[真机复核](tests/COMPATIBILITY.md#r52-复核表-nx769j-真机-app-复核)。r52 引导：非 prepare 操作中活动 `module.prop` 与暂存目录的普通文件逐字节一致时，自检跳过这一行，其余文件照常校验；这些操作不读取活动描述。状态输出 `staged_start=1`。App：分离式安装已暂存且没有该标记时，App 与磁贴停止前确认，需要重连的更改、热重载失败后的回滚和关闭实验功能前直接拒绝，避免先停后起失败。[split-install-check.py](tests/split-install-check.py) 覆盖完整、篡改无暂存、镜像、内容不同、符号链接和其他文件篡改，旧包下镜像用例失败；[ModuleStatusCheck](tests/ModuleStatusCheck.java) 覆盖标记判定。NX769J 旧引导上 App 与磁贴提示、取消保持运行、仍要停止后可再启动已核对。2026-12-29 刷入修复后的完整包并重启，再用 ksud 暂存仅改描述的测试包：KernelSU 确实把暂存描述复制到活动目录并加 `update` 标记；`deploy.sh start` 走放行分支，`control.sh` 连续停止、启动 4/4 成功，App 不再弹提示、停止后 3 秒再启动、直连 200。测试包暂存已撤销。同次首个停止后立即启动曾失败一次，原因未定，见 M17。崩溃后的自动重启不经 App，旧引导用户仍受影响。Magisk、SKRoot 是否同样镜像未核实。 |
| M17 候选 · 引导 1.3.10 r52、App 4.6.7 本地 | `control.sh start` 偶发立即返回 1、无输出、TUN 不启动。2026-12-29 NX769J 首次出现于停止后紧接启动；之后开机后首次停止、暂存后停止各 1 次均正常。根因：`deploy.sh` 对 start 等操作用 `flock -n` 独占 `runtime/update.lock`，拿不到即以 busy 静默退出；外层 `control.sh` 对除 status、status-notification、start、stop、boot、protection-watch、runtime-dir 以外的命令持共享锁。正式版 App 开启常驻通知时，通知进程约每 10.6 秒调用一次 `notification-heartbeat`，每次持锁约 0.45–0.58 秒，启动与其重叠的概率约 5%。用后台进程持共享锁 5 秒后启动，复现为 0.36 秒返回 1、无输出、保持停止，释放后重试成功。App 前台的非探测控制请求（选节点、断开连接等）同样持锁，可能有相同影响。 | 已排除 M16 自检与开机会话残留：同条件下直接 `deploy.sh start` 成功，开机后首次停启正常。r52 引导：`notification-heartbeat`、`notification-on`、`notification-off` 只写数据目录标记，不再持更新锁；`start`、`boot`、`watch`（非任务入口）对更新锁每 0.1 秒重试、最长约 8 秒（toybox flock 无超时参数），仍拿不到时输出原因和 `MINCLASH_BUSY`；更新任务和其余操作仍立即失败。App 把 `MINCLASH_BUSY` 显示为“另一项模块操作仍在进行，TUN 暂未启动。请稍后重试。”。[split-install-check.py](tests/split-install-check.py) 覆盖持锁全程（约 8 秒后报忙且未越过锁）、1 秒后释放（越过锁）、`cancel` 持锁立即失败，旧包下首例无输出失败；[ModuleStatusCheck](tests/ModuleStatusCheck.java) 覆盖提示。2026-12-29 NX769J 刷入修复后的完整包并重启后复测：持共享锁 5 秒时 `control.sh start` 等待后成功（5.68 秒，无输出，TUN 启动）；持独占锁时 `notification-heartbeat` 0.58 秒成功，`start` 11.8 秒后返回 1，输出原因和 `MINCLASH_BUSY`，状态保持停止，释放后重试成功；实验 App 在持独占锁时点启动，约 9 秒后显示上述提示，锁释放后再点启动成功、直连 200。真机上 80 次重试实际约 12 秒（每次另起 flock 进程），长于估算的 8 秒。旧引导用户在升级前仍受影响；App 前台其余持共享锁的控制请求仍可能让启动多等，但不再静默失败。 |
| M20 候选 · App 4.6.10 预发布（安装回执、状态识别、停止提醒）、模块 1.3.13 r55（引导自检）；App 4.6.11 预发布、模块 1.3.14 r56（镜像时间核对） | 2026-12-30 反馈：一名 KernelSU、一名 KernelSU Next 用户无法刷入模块，无截图、日志、管理器版本或安装入口。待证假设（静态比对上游源码，未上机）：KernelSU ≤ v1.0.5 与 KernelSU Next ≤ v1.1.1 的 overlayfs 版用 ext4 镜像暂存模块。`ksud` 把 `update_tmp.img` 挂到 `/data/adb/modules_update` 后运行安装脚本，返回即卸载并改名为 `modules_update.img`，重启才替换 `modules.img`。安装脚本另把新 `module.prop` 与 `update` 写进 `/data/adb/modules/minclash`。新版（KernelSU v2.0+、Next v3.0+、Next 旧 magic 版）直接用目录，NX769J 验收走的是这条路径。镜像模式下 `deploy.sh prepare` 能在镜像内完成，但 App「安装内置模块」随后的 `mc_receipt` 看不到暂存目录，转查活动目录：首次安装只有描述占位，升级时为旧 `install-id`，都判失败，提示“退出码 0，但未确认本次安装记录”。状态脚本随后也看不到待生效模块，首次安装报 `state=missing`，用户会反复重装。暂存后活动描述被改写而暂存目录不可见，`mirrored=0`，停止后再启动会像 M16 一样自检失败，直到重启。从管理器刷导出 ZIP 时该假设不解释失败，另需排查 M10、A02（旧模块已禁用或标记卸载）、旧 Go 或非 r40–r44 整包、`standalone` 残留和 V01 旧配置。 | 取证：管理器版本号（KernelSU Next 另需 magic/overlayfs 版本）、安装入口（App 或管理器）、App 错误全文或管理器日志末尾；`ls -la /data/adb/ksu/*.img /data/adb/modules_update`，`mount | grep -E 'modules(_update)?'`，`ls -la /data/adb/modules/minclash /data/adb/minclash/runtime`。若出现 `modules_update.img`、活动目录只有描述和 `update`、runtime 中已有对应 `prepare-*` 与 `latest-install`，即可确认，且此时重启应能接管。候选（仅 App）：`mc_receipt` 在目录回执失败且暂存目录不可见时，仅对 KernelSU 系列核对本次新写的 `modules_update.img`、`latest-install`／`next-install`、`prepare-<id>` 与已同步的描述，见[主机回归](tests/COMPATIBILITY.md#m20-image-receipt)，`tests/manager-receipt-check.py` 12/12，修改前脚本复现原提示。状态脚本 `MANAGER_STATUS` 同样在镜像存在、活动目录有 `update` 且分离式记录尚未接管时，从已同步描述报告待生效版本，App 显示已暂存并停止重复安装，分离式升级暂存后停止前确认；`tests/manager-status-check.py` 13/13，修改前脚本三个识别例失败。模块 1.3.13 r55：升级暂存时保存新包描述副本 `runtime/descriptor-<id>`，镜像存在、有 `update`、升级尚未接管且活动描述与副本一致时自检放行这一行；状态输出 `staged_image_start=1`，App 对镜像暂存据此决定停止前是否提醒。`split-install-check.py` 的 `image_mirror` 在本地 1.3.13 测试包通过、在 1.3.12 发布包失败，见[兼容性记录](tests/COMPATIBILITY.md#m20-image-receipt)。2026-12-31 外部审查（Gemini）指出回执、状态和自检均未核对镜像与本次准备记录的先后：之前装其他模块留下的镜像，或本次提交失败时保留的旧镜像，会让状态误报待生效、自检误放行。4.6.11 / 1.3.14 预发布要求 `prepare-<id>`（自检为 `descriptor-<id>`）不晚于镜像，依据是管理器在安装脚本返回后才卸载并提交镜像，该假设未上机核实；三项主机检查各加旧镜像用例，修改前失败、修改后通过。同一审查发现的已发布清单缺失见 M10。未在真实镜像模式设备、mksh 或 BusyBox 下验证。剩余：mksh 与 BusyBox 的 `-nt` 只比较整秒，旧镜像与本次安装同秒写入或时钟回拨时仍可能误判；运行组件在线回退到 r54 后在镜像模式刷入 1.3.12 完整包时缺少描述副本，App 不会在停止前提醒；从 1.3.12 及更早升级的那一次仍要重启才能再启动；镜像暂存期间在线准备运行组件和自动恢复不像目录暂存那样暂停；管理器刷 ZIP 失败的其他原因（A02、旧整包、V01 等）需用户日志。 |
| M21 部分验收 · App 4.6.12（111，仅 App） | 2026-12-31 反馈：升级 App 后在更新弹窗点「更新并生效」，提示完成后将自动生效，首页随后仍显示「点击立即生效」，点击后又弹一次确认。仅有文字描述，无日志。待证假设（静态审查，未上机复现，未确认是哪一条）：① 分离式引导 [deploy.sh](experiments/lightweight/deploy.sh) 对 update、apply 等任务以 `flock -n` 独占 `runtime/update.lock`，不等待（M17 后仅 start、boot、watch 等待）。App 与通知进程的只读探测（`Module.RUNTIME_DIR` 下的概览、统计、连接，通知约每 3 秒、流量卡约每 2 秒）每次持共享锁。自动切换在 App 刚完成轮询时提交，通知和流量卡仍在采样，撞锁即回执 failed/busy（「其他操作正在进行」），候选留在 prepared。外部审查（Gemini Neon，2026-12-31）另指出持锁更久的来源：UPDATE 提交按 `checkConnection=true` 执行，返回后首页立即发起 3 路 `Controller.overviewDelay` 测速，每路持共享锁 3.5 秒，失败复测 7.5 秒，正好落在准备完成、自动 APPLY 提交的时刻，比重试总退避还长（已由代码核实，持锁时长未实测）。② 自动生效窗口从提交回执起固定 60 秒，前台持续观察的慢准备超时后转为手动。[M18 隔离实测](tests/COMPATIBILITY.md#split-m18-m19)约 60.7 秒超时，即此路径。③ 提交前比较整条 SplitStatus，独立解析状态 `system_dns`（如 starting 变为 ready N）变化也会报「运行状态已变化」。三者转为手动后，首页提示条和设置按钮都会再要求确认一次。**真机证据（2410DPN6CC，HyperOS 3 / Android 16，分离引导 1.3.3 r45）**：模块任务记录显示，2026-12-30 App 4.6.9 下 UPDATE 18:42:47.6 准备完成，18:42:49.3 自动 APPLY 回执 failed/busy，18:42:58.4 再次提交 APPLY 才成功，假设 ① 得到证实。2026-12-31 改装 4.6.12 test2 后，UPDATE 18:24:36.3 提交、37.99 准备完成，41.53 自动提交 APPLY，首次即成功，50.7 完成，无 busy。但用户看到首页提示条在切换前后闪过要求操作的文字。原因（代码核实）：提交 APPLY 期间提示条显示「正在提交任务 · 立即应用候选组件」；APPLY 提交返回后，在下一次状态刷新前，提示条按旧快照显示「升级至修订 N · 下次启动代理时生效」；任务刚结束而快照仍为 prepared 时，还可能闪出「点击立即生效」。 | 仅 App 改动，引导仍立即失败，模块版本不变。引导在取得更新锁前不改状态，所以回执为 busy 时，同一次提交内先复核状态和可选操作不变，再换新任务号重试。最多 6 次，退避 0.3–1.5 秒，等 worker 越过 starting 后再判定。UPDATE 只读取一次内置载荷，重试时把被拒任务的上传目录改名给新任务号，改名失败才重传，最后一次被拒的目录也会清理。重试间状态变化直接提示「运行状态已变化」，中途出错时不再把最后一次 busy 回执当成最新结果提示。只有 APPLY 和 RESTORE 在提交后重新测速；有分离式任务在途或自动生效待执行时，首页自动测速推迟（手动测速不受影响，任务查询多次失败后恢复）。前台轮询看到准备仍在进行时，窗口顺延 60 秒，后台或进程重启仍按原边界失效。准备完成后 TUN 若短暂处于 starting、retrying、waiting_network 或核心未报告，在窗口内等待；热点共享和已停止代理仍立即停止。状态比较忽略 `system_dns`。首页提示条从「更新并生效」到任务结束只显示进度（准备中、正在切换、任务步骤），任务刚结束、状态尚未刷新时显示任务结果，期间点击只进入模块设置。同一候选已确认「更新并生效」时，10 分钟内从首页或设置点立即生效，不再二次确认；对该候选的 APPLY 提交失败后同意仍保留（首轮实现会被 APPLY 提交清除，审查发现后修正）。[ModuleStatusCheck](tests/ModuleStatusCheck.java) 覆盖窗口顺延、过期不复活、同意范围、APPLY 失败后保留同意、60 秒窗口与 10 分钟同意的先后、过渡状态（含 retrying）、热点停止、`system_dns` 和 busy 判定。重试循环本身依赖 Root 调用，主机未覆盖。2026-12-31 同机 test3 回退后重做一次：准备完成 3.4 秒后自动切换，首次成功，提示条只显示进度，无确认框（[真机记录](tests/COMPATIBILITY.md#split-m21)）。剩余风险：只测了一轮，这一轮没有撞锁，busy 重试本身未在真机上触发；其他机型、热点或保护开启时（含其间的重试）未测；未实测撞锁比例和重试耗时；让任务等待共享锁须改引导并重刷，另议。发布后复审（静态，未上机）另记两处：已在进行中的自动测速，第二段代理测速和 7.5 秒补测仍会在任务期间发出，可能持锁超过重试总退避 4.5 秒；设置页「内核与模块」未参考 `splitStatusStale`，备份完成路径的状态赋值也未清除该标记，切换完成后可能短暂露出旧按钮（提交时 `run()` 校验会拦下）。两处留待下一 App 版本处理。见 [M21 回归](tests/COMPATIBILITY.md#split-m21)。 |
| M22 候选 · 运行组件 1.3.14 r56 至 1.3.15 r57 候选（`bin/socket-request`） | 2026-12-31 同机两次切换完成后约 2 秒（18:24:52、18:34:39），`socket-request` 都以 SIGABRT 退出并留下墓碑，中止信息为 `failed printing to stderr: Broken pipe (os error 32)`。推测是 App 先结束了 su 客户端（取消测速或超时），子进程随后写 stderr 时管道已关闭，Rust 的 `eprintln!` 因此 panic。只影响这一次探测，未见功能影响，但会留下墓碑。另说明结束 su 客户端不会立即结束 root 子进程（关联 M21 持锁）。 | 2027-01-01 在运行组件 1.3.15 r57 test3 上复现：E6 测试中 `am force-stop` 截断父管道，留下 2 个相同中止信息的墓碑，`meow` 核心无异常，证实上述推测。1.3.15 候选（随同一待发布版本）把 [socket-request.rs](module-src/socket-request.rs) 的两处 `eprintln!` 改为忽略写入失败，出错仍以退出码 1 结束。同机对照已通过（见[真机记录](tests/COMPATIBILITY.md#meow-rs-v0342-device)）。复测：强制停止 App 或取消测速后检查 `/data/tombstones` 与 `logcat -b crash`。 |
| M23 候选 · 分离式运行组件（引导 1.3.3 r45 起；2027-01-01 App 4.7.0 候选、运行组件 1.4.0 r57 test5 真机发现，test6 候选修复） | 首次开启应用防泄漏保护后，保护已生效（策略保存、阻断规则挂载、内核重启、页面显示「保护已就绪」、受保护应用 6/6 正常），但页面同时提示「设置已保存，但后续恢复未完成：模块命令执行失败」。该文字表示 Root 命令非零退出且无任何输出，来自保护重启后恢复节点选择的步骤（`ProtectionActivity.applyToModule` → `Controller.restoreSelections`）。已知的静默退出点：App 的 `RUNTIME_DIR` 对 `runtime/update.lock` 执行 `flock -s -n`，失败即 `exit 1`；引导在 `switching`、`verifying` 阶段对 `runtime-dir` 直接 `exit 1`。根因（test5 复现）：保护经运行组件自身停止再启动内核，不写 `stop-request`。引导的 `service.sh` 每 3 秒检查一次，若恰在重启窗口内发现守护进程不在，就执行 `deploy.sh watch`：先轮询等待 `update.lock`（保护命令持有共享锁），保护命令一结束即取得独占锁，再做完整的包校验和状态检查。以 Root 重放 App 的保护提交（同一策略，不改设置）6 轮，每 100 毫秒采样：2 轮出现看门狗，重启完成后独占锁约 1.3～1.5 秒，其间状态已从 starting 变为 running，共享锁各失败 7 次。App 一检测到 running 就经引导 `control.sh api` 读取节点组，引导对该命令取共享锁用的是 `flock -s -n`，失败即无输出退出，正落在该窗口。Neon 另见刷机重启后刚进入 running 时 `runtime-dir` 短暂返回空（引导在 switching、verifying 阶段拒绝，阶段尚未确认）。 | 处理（test6 起，未发布，沿用 1.4.0 r57）：① `deploy.sh watch` 等锁期间和取得锁后先检查守护进程，已恢复就退出，不再持锁；只在 stable、confirmed、rollback、prepared 阶段这样做。Neon 审查发现 test6 未排除 switching、verifying：这两个阶段由看门狗续检离线候选或回滚中断的更新，候选运行时守护进程本就活着，提前退出会让更新停在验证中，test7 已改，并补了对应测试。守护进程真崩溃时照常拉起（以 SIGKILL 结束守护进程后，test6 6.1 秒、test7 7.3 秒恢复 running）。② 引导 `control.sh` 与 App 的 `RUNTIME_DIR` 取共享锁时每 0.2 秒重试，最多约 2.4 秒，仍忙则输出 `MINCLASH_BUSY`，App 提示「另一项模块操作仍在进行，请稍后重试」，只有启动命令提示「TUN 暂未启动」；引导在 switching、verifying 阶段拒绝的命令同样报忙。③ 保护页恢复节点选择失败时每隔 1 秒最多重试 3 次，覆盖未刷新引导（只在 App 内更新运行组件）时旧看门狗约 1.5 秒的占用，仍失败则提示「之前选择的节点未能恢复……请到代理页检查节点选择」。同机重放 6 轮（test6、test7 各一组）：每组 2 轮看门狗在重启窗口内启动，均在守护进程恢复时退出，共享锁失败 0 次，探针 150/150 成功，策略摘要不变。Neon 经界面在 test6 连续 3 次应用保护（开启、换出口、换回），均收敛到「保护已就绪」，无误报。回归：[split-watch-check.sh](tests/split-watch-check.sh)（含 verifying、switching 与进程记录缺失，对 test6 的 deploy.sh 失败，也在手机 mksh 下通过）、[split-dispatch-check.sh](tests/split-dispatch-check.sh) 新增等锁与报忙、[RuntimeLockCheck.java](tests/RuntimeLockCheck.java)（需 `flock`，在 CI 运行）。剩余风险：更新任务长时间持锁时，只读操作约 2.4 秒后才报忙；离线更新续检与中断回滚未在真机复测（需要已发布的旧包搭建实验环境），靠主机测试覆盖；看门狗的改动需刷入完整包并重启才生效。 |

### 回退与恢复的判断

| 编号 · 状态 · 处理节点 | 现象与原因 | 处理和防复发验证 |
|---|---|---|
| M13 缓解 · 4.6.0 起 | 切换、候选验证或故障回退时进程中断，界面丢失上一次任务，重复操作可能覆盖已准备的版本。 | 重新读取任务回执、活动版本、暂存和原配置，区分等待确认、取消、已回退与失败。按[中断验收](tests/COMPATIBILITY.md)复查恢复两次结果一致。物理断电另验。 |
| M14 限制 · 4.6.0 起 | 候选无法启动且旧组件损坏、首次安装没有旧版，不能承诺自动恢复。 | 核验旧组件及清单，优先回到可用版本。无可信回退时保持停止、保留配置并走显式修复。用[恢复测试](tests/runtime-recovery-check.sh)检查双槽失效、停用、自启和早期保护。 |
| M15 缓解 · 4.6.0 起 | 控制请求已返回但运行组件尚未切换，或只换运行组件、未换引导，重开页面误以为升级完成。 | 对照引导 API、运行修订、任务回执和实际会话。已停止时核对下次启动，在线失败时核对回退后代理、DNS、热点及保护。见[分离会话测试](tests/split-session-check.sh)。不承诺切换时旧连接无损。 |
| M18 部分验收 · App 4.6.8（关联 M15） | 分离式在线更新点「更新并生效」后，首次提交返回前旋转屏幕，或回执到达时 App 在后台。预期及时返回前台且条件仍满足时继续切换。静态审查 f2e48c3 发现 MainActivity.execute 只在可见时绑定交易号，旧实例销毁后直接返回，丢失切换意图。 | 提交线程在进程内按任务号保存一次性请求，前台复核回执与会话。超时、任务替换或进程重启后需手动确认。仅 App 修改，沿用分离式协议。[主机与隔离真机验证](tests/COMPATIBILITY.md#split-m18-m19)。 |
| M19 部分验收 · App 4.6.8（关联 M15） | 选择「准备回退」后首页应明确回退目标。静态审查 f2e48c3 发现 offline.sh 将上一版设为候选并写入 prepared，首页对所有候选均提示「新运行组件」，可能误认升级。 | 首页和立即应用确认框共用目标修订与方向提示，核对上一组件标识以区分同修订回退。仅 App 修改，沿用分离式状态字段。[主机与隔离真机验证](tests/COMPATIBILITY.md#split-m18-m19)。 |

## 概览、测速、通知与统计

| 编号 · 状态 · 处理节点 | 现象与原因 | 处理和防复发验证 |
|---|---|---|
| A02 已修 · 0.0.1、0.1.3、4.5.5 | 状态查询使按钮闪动，已停止页面漏掉后台启动，首次相同快照被当成切网。 | 合并刷新，按页面更新，核对通知、磁贴与概览一致。[AppRefreshCheck.java](tests/AppRefreshCheck.java)、[ModuleStatusCheck.java](tests/ModuleStatusCheck.java)。 |
| A03 已修 · 0.0.4–0.1.1、4.6.6 | 官网响应影响延迟，Android 正则兼容问题，切节点后显示旧结果。 | 区分主代理延迟、手机 HTTPS 和 DNS，Cloudflare 测静态资源响应头，首测 3.5 秒、复测 7.5 秒。[LatencyOverviewCheck.java](tests/LatencyOverviewCheck.java)、[ServiceProbeCheck.java](tests/ServiceProbeCheck.java)。 |
| A04 已修 · 0.1.6、4.5.5 | 批量测速阻塞控制，排序过滤后点错节点，进度刷新卡顿。 | 限并发，可取消，按节点身份选择，保留未测项和分订阅收藏，不自动切换。[NodePickerCheck.java](tests/NodePickerCheck.java)。 |
| A05 限制 · 4.5.7 基线 | 不同网络与同名节点的历史延迟不可直接比较。 | 按[节点质量记忆](docs/node-quality-memory.zh-CN.md)核对采样、过期和隔离。阶段 A 有 JVM 验证，推荐及自动选路不能当作已验收修复。 |
| A06 缓解 · 0.0.8–0.1.5 | 划掉任务、息屏、系统重建后通知消失或旧偏好复活，部分小米设备受自启动限制。 | 独立前台进程、跨进程原子偏好、短时重连保留通知；明确停用和系统强停应尊重。[NotificationLifecycleCheck.java](tests/NotificationLifecycleCheck.java)，验证自启动允许与拒绝。 |
| A07 限制 · 0.2.2、0.3.6、0.3.13 | 通知沉底、升级覆盖已定制渠道或刷新过密。 | 只迁移未被用户修改的默认渠道，静音、亮灭屏差异刷新，最终排序由系统决定。[NotificationChannelCheck.java](tests/NotificationChannelCheck.java)、[AndroidNotificationChannelsCheck.java](tests/AndroidNotificationChannelsCheck.java)。 |
| A08 缓解 · 0.0.9、0.3.1、4.5.3、4.6.4 | 无浮窗权限无法操作，前台识别错误导致给其他应用改出口。 | 核对使用情况权限、应用身份、共享 UID 和实际连接。应用分流与整组切换分开，需要重建时先确认。复测多窗口、无连接及授权返回。 |
| A09 已修 · 0.3.0–0.3.6 | 首次速率慢、重启计数归零、跨日采样或未知归属导致应用合计与总量不同。 | 区分瞬时速率、七天本地采样和订阅额度。[DailyTrafficCheck.java](tests/DailyTrafficCheck.java)、[AppDailyTrafficCheck.java](tests/AppDailyTrafficCheck.java)、[traffic-check.sh](tests/traffic-check.sh) 核对跨日、旧记录及计数回退。 |
| A10 缓解 · 0.0.7、0.2.1–0.2.2、4.6.6 | 搜索键盘不弹、提示常驻、大字号裁切、流量卡拦截上滑、底部入口遮挡。 | 复测输入法、点按与滑动、横屏、导航栏、TalkBack 和超时提示；多厂商无障碍与触控仍需真机抽查。 |
| A11 已修 · 0.1.4、0.2.6、4.5.5 | 空配置引导不清，旋转或后台返回时预览、下载进度和失败提示丢失。 | 保留待确认结果，区分空目录与读取失败，已有本地配置时避免误导添加订阅。[BackgroundWorkCheck.java](tests/BackgroundWorkCheck.java)。 |
| A12 限制 · 0.0.6、0.2.6、4.5.9 至本地 | 通用联网失败掩盖路由、代理、TLS 和厂商 UID 限制；直接分享日志可能泄露凭据。 | [IpFamilyDiagnosticCheck.java](tests/IpFamilyDiagnosticCheck.java)、[DiagnosticPrivacyCheck.java](tests/DiagnosticPrivacyCheck.java) 分层探测并校验脱敏。分享摘要与本地原始日志分开，拒绝规则不可擅自移除。 |
| A13 候选 · App 4.6.7 本地 | 无可用桌面别名时，图标设置误选默认图标并忽略点击。系统查询无入口，最初禁用原因未知。 | [LauncherIcon](app/src/io/minclash/app/LauncherIcon.java) 分离图像回退与入口选择，允许用户重选。无需更新模块。[JVM 和真机只读核对](tests/COMPATIBILITY.md#h13-唤醒与候选回归) 已通过。2026-12-29 覆盖安装后仍无入口，恢复 Graphite 默认状态后解析及冷启动成功，禁用原因未知。见[本机升级记录](tests/COMPATIBILITY.md#review-r52)，实际点击和桌面刷新待测。 |
| A14 待查 · App 4.6.11 | 2026-12-31 反馈：通知栏在「很多情况」下不能针对当前应用切换节点，无具体场景、机型或截图，未复现。已知实现（关联 A08）：浮窗按 UsageStats 最近一次 ACTIVITY_RESUMED 判定当前应用，只排除 `com.android.systemui` 和自身的 ProxyOverlayLauncher。保存的是应用分流规则，只在规则模式下对新连接生效，旧连接需手动断开。已绕过 TUN 的应用会被拒绝修改，需要重启 TUN 时须再确认。开启「节点浮窗使用『代理组与节点』」后，浮窗切换的是代理组节点，不针对当前应用。待证假设：桌面、分屏、小窗、画中画，或其他包的登录、支付、自定义标签页被当成当前应用；全局或直连模式下保存后看似无效；厂商 SystemUI 包名不同；共享 UID 应用无法单独分流。 | 未改代码。取证：机型与系统版本、代理模式、浮窗标题、显示的应用名和包名、保存后的提示全文，以及打开时目标应用是否在分屏或小窗、是否从桌面打开。必要时导出 `adb shell dumpsys usagestats` 中最近的 ACTIVITY_RESUMED 事件，脱敏后再看。确认分支后分项处理，识别错误与规则不生效分开编号。 |
| A15 候选 · 0.2.1 至 4.6.12 | 新用户不知道导入订阅后首页右上角会出现额度圆环（剩余流量百分比与到期倒计时，点按看详情）。圆环随启用的订阅自动显示，没有开关，唯一说明在「设置 → 常用 → 订阅显示与提醒」。根因：功能自 0.2.1 起无任何首次引导。 | App 候选：服务商首次返回剩余流量或到期时间、整个圆环都在屏幕上时，首页提示一次「右上角圆环显示订阅剩余流量和到期时间，点按查看详情」，圆环轻跳两下（系统关闭动画时不跳，跳动不被标题栏裁切）。显示前重新读取当前启用订阅的用量。正在显示其他提示、打开弹窗、执行操作或页面已滚走时不提示，等下次首页刷新、回到窗口、提示消失或圆环滚回屏幕后再判断，不轮询；离开首页或 App 后不再排程。用户已点按过圆环即视为知道，不再提示。本地配置、服务商只报已用流量时不提示，已有用户升级后也提示一次。仅 App 改动，无需更新模块。[SubscriptionReminderCheck.java](tests/SubscriptionReminderCheck.java) 覆盖触发条件与只提示一次。2027-01-01 在 NX769J（RedMagicOS 11，Android 16）覆盖安装测试包（`d4efb032d77c8ca6`）验证：升级用户首次提示一次、圆环跳动两次未被裁切、重开不再提示；滚离、切到其他页、切后台时不提示，回到首页或前台后提示一次；1 秒内点按圆环后不再提示；关闭系统动画时只提示不跳动。观察：覆盖安装或强制停止后首次冷启动，系统常驻通知的顶部横幅约 4 秒，可能遮住跳动中的圆环，通知稳定后的场景无遮挡，未改。TalkBack 朗读、与导入成功提示的先后未测。 |

## 4.6.6 发布包复核补记

2026-12-29，App 105、Rust 1.3.9 r51。下列编号仅在本节使用，沿用[逐项复核表](tests/REVIEW-4.6.6.md)的外审序号。原始证据保留如下，后续修复合入 App 105、Rust 1.3.10 r52 未发布候选。详见[候选处理范围](tests/REVIEW-4.6.6.md#未发布候选的处理范围)和[回归证据](tests/COMPATIBILITY.md#review-r52)。其余条件性风险及复测入口见该表。主机和 Android 隔离回归通过。同机 H01 对照中，h13 和修复候选各 320 次均首次成功，恢复 P95 分别为 24.20 和 24.00 ms。真实切网、通知并发、换机、卸载和外网私人 DNS 仍待验收。

| 外审编号 | 范围与证据 | 处理与验证 |
|---|---|---|
| #1 | ARM64 运行组件日志轮转传入的标志与 NDK 不符。未证实其他应用能修改目录。 | 按目标 ABI 取常量，同查候选锁文件。对照普通日志和链接。 |
| #2、#3 | 关联 N03、N05、H04。分离运行组件等网检查了错误目录。引导卸载遇到热点关闭失败跳过保护清理。主机模拟已复现。 | 分别修正等待目录和清理顺序。隔离复测禁用、正常联网、恢复失败和重试。 |
| #6 | 关联 D03。加密 DNS 补拨快速失败后仍占额度，八路并发影响下一次补拨。主机虚拟时间已复现。 | 补拨结束释放额度，保留原请求和总期限，按专项表复测。 |
| #9、#10 | 关联 D01、D06。私人 DNS 缺 UID 时进入普通解析，次用户 UID 可能被过滤。未确认实际出站。 | 分开核对归属、普通解析、系统解析及实际出口。 |
| #13、#15、#24、#25 | App 通知跨进程写偏好、保存中下滑、绕过副标题、测速方法差异。关联 A06、A10、A03，静态核实。 | 依专项表验证并发保存、错误显示、两种空目标与不同测速路径。 |

### r52 复核表第一批：运行组件

2026-12-28，按《修复方案（针对复核表 V1–V16）》第一批处理，并入未发布的 Rust 1.3.10 r52，不递增版本和功能修订。证据见[兼容性矩阵](tests/COMPATIBILITY.md#r52-复核表第一批运行组件)。主机单测通过。2026-12-29 在 NX769J 隔离环境复核通过，真机使用场景未运行。

| 复核编号 | 范围与证据 | 处理与验证 |
|---|---|---|
| V3（关联 M04） | `core.pid` 为空、截断或乱码时 `live()` 按硬错误处理，`retire` 拒绝清理，`start` 之后一直失败，旧脚本可自愈。静态核实，未见真机复现。 | 无法解析的记录视作旧记录，`retire` 删除记录、套接字、就绪标记和残留 `.core.pid.*.new`，返回 gone。`retire` 等锁最长约 10 秒，`start` 仍不等锁，未加 fsync。主机单测覆盖空文件、截断、乱码和旧 boot，[core-manager-check.sh](tests/core-manager-check.sh) 增加坏记录 → retire gone → start 成功。 |
| V1 | 清理重复 `dns`/`forward` 规则时把每条命中行都作为模板传入，按命中计数删除，N 条重复删除 N² 次。超出部分返回错误或误删同优先级规则未证实。 | 只传单条模板，由命中计数按内核实际条数删除，超过 8 条仍返回 busy。计数抽成 `policy::delete_counts` 并加主机单测。[route-namespace-check.sh](tests/route-namespace-check.sh) 配合 `tests/dup-rule-fixture.c` 构造 0、1、2、8、9 条重复和同优先级外部规则。 |
| V2 | `socket-request` 请求未发完对端就关闭时退出码为 0，调用方误判成功。 | 读到 EOF、未收到响应且请求被拒或仍有待发数据时返回 BrokenPipe。请求发送前对端关闭仍返回 0，与旧 C 版一致。判定逻辑主机单测。NX769J 上对端带未读数据关闭时内核返回 ConnectionReset，读空后关闭才走 EOF 分支返回 BrokenPipe，两者 CLI 都退出 1。设备用例据此改为接受两种错误，并只在对端收全请求时要求成功，100 次重复全部通过。 |
| V12 | `socket-request.rs` 在 macOS 主机无法编译。 | `cfg(unix)` 收窄为 Linux/Android，其他平台为空 main。macOS 上 `rustc --edition 2024 --test` 和普通编译通过。 |

### r52 复核表第二批：内核补丁

2026-12-28，并入未发布的 Rust 1.3.10 r52，不递增版本和功能修订。上游 meow-rs 按构建脚本锁定的提交和 SHA-256 对照。证据见[兼容性矩阵](tests/COMPATIBILITY.md#r52-复核表第二批内核补丁与第三批-app)。主机实验和 ARM64 完整构建通过，NX769J 隔离 traffic、exits、real-core 通过。2026-12-29 重启后在 NX769J 换上新运行组件，直连模式下 Wi-Fi 关开 5 轮全部通过，恢复后首个成功 0.16–0.92 秒，无额外等待，见[真机复核](tests/COMPATIBILITY.md#r52-复核表-nx769j-真机-app-复核)。当时 Wi-Fi 无 IPv6、蜂窝仅 IMS，V4 双栈补拨和 V5 慢旧连接替换的触发条件均未出现，仍待有 IPv6 的网络或可用蜂窝验证。

| 复核编号 | 范围与证据 | 处理与验证 |
|---|---|---|
| V5（关联 D03） | DoH 走 HTTP/2 时，550 ms 后的补拨即使成功，也不替换卡住的共享连接。旧连接延迟高于约 137 ms 时（如蜂窝切 Wi-Fi），之后每次查询多等约 550 ms 再加一次握手，直到 TCP 报错。 | 补拨成功、代次未变且没有进行中的拨号时，把共享槽换成新连接；已失效的拨号槽也可替换。进行中的查询仍持有旧连接。[dns_recovery_check.py](tests/dns_recovery_check.py) 增加 `doh-h2` 构建，覆盖 Ready、空槽、失效拨号、进行中拨号、补拨期间重置和连接池禁用；旧补丁下新用例失败。 |
| V4（关联 N09） | 双栈直连一族无路由后，二次补拨只在“仅剩 1 个等待且队列为空”时触发，2+1、1+2、2+2 组合完全不触发。广播缓冲 16 条，溢出 `Lagged` 后放弃等待。 | 守卫放宽为“仍有等待中的连接”。唤醒后把地址放回队首，允许超出两路并发一次，标志在判断前取出，不会被短路保留。`Lagged` 继续等待，缓冲扩到 64。[direct_lab.rs](tests/direct_lab.rs) 新增 1+1、2+1、1+2、2+2、100 条无关通知和单族无路由；旧补丁下 2+1 在 1000 ms 后失败，新补丁 120 ms 补拨成功。 |
| V10 | `android_udp.rs` 突发额度使用 Relaxed，理论上可能偶尔多拒一次突发名额。 | 改为 Acquire/Release/AcqRel，配套的 `direct` 写入改为 Release。无单独回归，随 ARM64 完整构建编译。 |

### r52 复核表第三批：App

2026-12-28，只改 App，不动模块版本、功能修订和模块更新提示。App 版本号原为已发布的 4.6.6（105），2026-12-29 定为待发布 4.6.7（106）；此前的本地构建与真机证据仍记为 105。证据见[兼容性矩阵](tests/COMPATIBILITY.md#r52-复核表第二批内核补丁与第三批-app)。主机 JVM 检查通过。2026-12-29 NX769J 并列安装实验包复核 V7、V14 通过，V6、V8 未在设备运行，见[真机复核](tests/COMPATIBILITY.md#r52-复核表-nx769j-真机-app-复核)。

| 复核编号 | 范围与证据 | 处理与验证 |
|---|---|---|
| V6 | 辅订阅“单独更新，不切换”在控制队列里下载，最长 60 秒期间磁贴和浮窗操作排队。节点恢复失败时配置已生效，却记为更新失败，用量缓存也被跳过。 | 下载移到 `BackgroundWork.DOWNLOADS` 的保留任务，结果回来后才交给控制队列应用。节点恢复失败时记成功、写入用量缓存，提示检查节点选择。下载期间配置变化时沿用原有的“请重试”拒绝。MainActivity 无主机测试，设备待验证（订阅过期，2026-12-29 未在真机运行以免覆盖现有配置）。 |
| V9 | 配置写着空的 `rules:`（YAML null）时，加了应用分流、自定义规则或绕过就保存失败。 | 按空列表处理。[PersonalRulesCheck](tests/PersonalRulesCheck.java) 覆盖 `rules:`、`rules: []` 和不写三种情况，旧代码下报“rules 必须是规则列表”。 |
| V7 | 停止时改的节点选择，经磁贴或开机启动后不恢复，要等打开 App。 | 磁贴启动后若已可控制立即恢复。磁贴和开机路径都安排一次性 [SelectionRestoreJob](app/src/io/minclash/app/SelectionRestoreJob.java)，最多等 30 秒，超时保留待恢复标记，交给 App。[SelectionRestoreJobCheck](tests/SelectionRestoreJobCheck.java) 用模拟时钟覆盖就绪、重试、超时和停止。NX769J：内核持久化为 01、记忆为 02 时，只点磁贴启动，7 秒内恢复为 02 并清除标记，未打开 App。磁贴内恢复失败转由 Job 补做的分支未在设备构造。 |
| V8 | 浮窗遇到节点恢复失败时丢失应用方式，不显示“断开旧连接”，文案可能不对。 | `SelectionRestoreFailure` 带上 RELOADED 或 RESTARTED，热重载提示改为“配置已应用”。`QuickResult` 增加警告标记，保留断开按钮但不自动关闭。[AppRoutingCheck](tests/AppRoutingCheck.java)、[LiveRoutingCheck](tests/LiveRoutingCheck.java) 覆盖。 |
| V15 | 订阅 `Content-Length` 超过 2 MiB 时提示成普通网络错误。 | 改抛 `Profile.TooLarge`，状态显示“订阅配置超过 2 MiB”。[SubscriptionRequestsCheck](tests/SubscriptionRequestsCheck.java) 覆盖。 |
| V16 | HTTP 429 冷却截止时间按系统时钟保存，回拨时钟会延长冷却，前调会提前结束。 | 截止时间改存 `System.nanoTime()`，只在解析 Retry-After 时使用系统时钟。SubscriptionRequestsCheck 覆盖回拨 1 小时和前调 2 分钟。 |
| V14 | 状态缓存失效时只尝试拿锁，正在读取时失效被跳过，读到的旧状态最多再用 1.25 秒。 | 失效时总写入按 `elapsedRealtime` 计时的跨进程标记。缓存记录读取开始时间，开始不晚于标记的读取既不提供也不写入。[RuntimeStatusCacheCheck](tests/RuntimeStatusCacheCheck.java) 覆盖判定。NX769J：App 前台时磁贴停止、启动，界面与模块状态在同一约 2 秒采样窗口内同步。 |

## 新增和关闭问题

1. 先搜索症状、反馈码和历史编号。同一原因复发时保留原证据并补版本差异；不同原因另分编号。表中 H 编号指热点，网络专项 Hxx/H10-xx 使用原文档链接区分。
2. 最小记录包含编号、状态、影响范围、触发步骤、预期与实测、已证实原因或待证假设、处理与回滚办法、修复版本、验证入口和未测范围。涉及模块时记录运行修订、引导与必要能力，只有 App 改动时注明。
3. 关闭前用原复现条件或能覆盖同一原因的回归验证，并检查邻近正常路径。无真机证据时注明 JVM、主机、模拟、命名空间或隔离真机范围；发布后同步实际版本。原始日志、订阅地址、密钥、节点身份、设备序列号不要写进仓库。
