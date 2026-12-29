# MinClash 4.6.6 外审复核

2026-12-29，按外审原编号。隔离导出 b3b3919，App 105、Rust 1.3.9 r51。核对本地 release-4.6.6 的 APK、完整分离包、运行包和核心源码包，摘要均匹配随包清单，内外运行包一致。没有向远端验证来源。除明确写明的主机复现及 M10 既有记录外，以下为源码判断。未做真机、真实上游、功耗或故障频率测量。建议均待实施或验证，未指定修复版本。

## 未发布候选的处理范围

以下进度更新于 2026-12-29。保留下面的原版结论作对照。候选为 App 4.6.6（105），Rust 1.3.10（62，r52），引导 API 1。证据见[兼容性矩阵](COMPATIBILITY.md#review-r52)。

- 运行组件 #1、#2、#4、#18。轮转、核心锁、日志追加共用目标平台标志。等网检查管理器目录，独立模式沿用模块目录。Netlink 在原期限内处理接收中断，完整丢弃中断快照后最多重读一次，未确认写入不重放。按相同规则的命中次数批量删除，读取 PID 身份失败时仅以 pidfd 已退出判定 gone。
- 引导 #3。确认已停止后独立执行两项清理，任一失败保留恢复材料。只换运行组件不会获得此变更。#17 沿用 M10。#5、#19 的旧 C 代码已由本轮之前的 Rust 实现替换。
- 核心 #6、#7、#21、#23。额外许可只由补拨持有，按上游复用条件归池。后台探测限时 2 秒，失败不延长降级，切网唤醒等待者。应用首拨、双栈竞速、DNS 总期限及 UDP 队列容量不变。接收侧在队列排空时归还突发名额。补齐非 Android 的 TCP DNS 分支。
- 私人 DNS #9、#10、#11、#20。命中现有归属时复用，缺失时仅当启用私人 DNS 且存在明确的私人出口保护 UID 才拒绝未知请求。这种情况下无法识别的普通应用也可能得到 SERVFAIL。保留主用户限制，次用户无法绑定时报告冲突。异常行不再破坏整个包名映射。TCP 空闲连接与活跃查询分别限额，处理瞬时错误，退出等待有界，解绑及销毁尽量完成。
- 热点 #16。缺少系统 timeout 时使用模块已选择的工具，容忍 dumpsys 中无关的异常字节，未知状态下次重查，只有加速原值备份额外同步落盘。防泄漏临时链只复用意外跳转之前的等价拒绝规则。
- App #13、#14、#15、#24–#29。保留通知进程，未导出的主进程 Provider 合并选择、记录待恢复项并完成待处理备份恢复。排除设备迁移和云备份。保存期间禁用手势关闭并在动画结束复核。绕过说明按选项区分。只取消旧首页测速，统一通知状态元数据。弹窗纳入生命周期管理，避免旧下标修改列表。模式滑块回到真实选择。窗口失焦暂停下雪，弱化页降低刷新频率。
- 保留边界。#8 和 #22 的 OPT 判断不成立。保留查询级私人 DoH 客户端，避免跨节点、跨策略复用，未放宽错误重试。#12 和 #23 的旧 Go 分支不属于 Rust 交付。未更改日志增长时延后截断的策略或移除直连代际校验。未据静态推测宣称生产故障、泄漏或每个 ROM 的行为已复现。

## 主机复现

- Windows 上以 Rust 1.99.1 编译 supervisor.rs 的 2024 edition 测试，41 项通过。指定 Android SDK 36 后，test_build、test_meow_patches、test_split 共 49 项，43 通过、6 跳过。未重跑完整 Shell 套件。新导出目录直接运行 dns_recovery_check.py 在第 7 行因 build 目录不存在失败。建目录后原用例通过。
- #2 在 Git Bash 单独加载 runtime.sh 的 native_uplink_wait，以 echo 代替 supervisor，指定标准 ip、minclash0、20882、不同的 MANAGER 和 MODDIR。boot 参数前实际为运行版本目录。tests/runtime-recovery-check.sh 的模拟检查跳过第 3 个参数。
- #3 仅提取 uninstall.sh 的 set -eu 和三条 control 调用，以函数记录动作。全部成功依次执行 stop、hotspot-off、protection-off。仅让第二步返回 1，脚本以 1 退出，第三步未执行。未操作防火墙。
- #6 在 dns_recovery_check.py 的临时副本使用原补丁和 Tokio 暂停时钟。并行 8 个原请求各耗时 4800 ms，补拨在 550 ms 后立即失败。第 600 ms 发第 9 个请求，原路径 1500 ms，补拨只需 20 ms。实测补拨 0 次，1500 ms 返回。前八个全部结束后同参数补拨 1 次，570 ms 返回。只影响额外机会，原查询仍能完成。

## 运行组件、引导与核心

| 编号 | 证据与影响边界 | 建议与回归入口 |
|---|---|---|
| 1 确认 | maintenance.rs:61 写入 0x20000。[ARM64 UAPI](https://github.com/torvalds/linux/blob/master/arch/arm64/include/uapi/asm/fcntl.h) 和本地 NDK 27 均定义 O_NOFOLLOW 为 0x8000。仍有文件类型、链接数检查，未证明目录可被非授权方写入。 | 用目标平台常量。验证普通文件、链接与轮转并发。r52 工作区 core_manager.rs 也有两处相同值。 |
| 2 确认 | split_package.py 只改 control.sh 的 enabled，resident.rs:88 在传入目录查标记。boot 无固定期限，另有父进程退出等终止条件。 | 分离包使用管理器目录，兼容独立安装。分别测离线禁用、移除、重连和退避。 |
| 3 确认 | hotspot.sh 恢复失败可转 error 并返回 1，触发上述早退。是否残留规则依现场初始状态而定。 | 独立尝试必要清理并汇总错误，失败保留恢复材料。隔离验证正常卸载与失败重试。 |
| 4 部分 | uplink_netlink.rs 检出 DUMP_INTR 会放弃本轮，dump 和 ACK 等待缺 EINTR 重试，毫秒取整可为零。未证实高频或必然 orphaned。 | 在原期限内重读完整快照，写入结果不明先核实状态。测分片、中断和正常 ACK。 |
| 5 部分 | control.sh:555 只在 supervisor 不可执行时走 C。wifi-handoff.h 按任一族判定，缺启动时间核对，但有 pidfd、标记和源接口检查。 | 用 handoff-fixture 对照分族出口和旧 PID。r52 已换 Rust，不能沿用 C 结论。 |
| 6 确认 | dns_recovery.rs 的许可覆盖了失败后的 first.await。见主机复现。 | 补拨结束即释放，保留总期限、原请求成功及并发上限。 |
| 7 部分 | android_direct.rs 的 800 ms 超时可更新静默证据。持续降级还需两前缀、近期 IPv4 成功且缺 IPv6 成功。普通拨号每八次有一次完整预算，不保证被提前拦截的 SYN 能进入。 | direct_lab 对照持续多前缀、单前缀、空闲过窗、慢成功及切网。 |
| 8 主要前提不成立 | 发布源码 direct.rs:510 已先 canonical_socket_addr，再选 socket 和启用 PKTINFO。另一分支 bind_udp_for_peer 也规范化地址。未证明实际存在混收路径。 | 对照 IPv4、IPv6、映射地址收包，先确认套接字族。 |
| 9 部分 | 发布源码 tun/udp.rs:360 在缺 UID 拒绝之前处理 DNS，重新查询归属。private_dns.rs:28 缺 UID 回到普通解析，TCP 也如此。普通路径可本地应答、命中缓存或使用配置上游，不能据此断定泄漏。 | 按 D06 分开测已保护、普通、未知 UID 及系统解析，核对实际出口和缓存，避免无差别阻断。 |
| 10 部分 | android_owner.rs 异常行中止本次包名映射，按 UID 的策略仍可独立生效。ResolverNetwork.java:125 未校验字段，共享 UID 覆盖名称，retainAll 可过滤次用户。D06 已限定主用户。 | 用畸形行、共享 UID、次用户和普通主用户核对状态与实际绑定数。 |
| 11 条件成立 | system_dns.rs 共用 64 许可，TCP 最长持有 12 秒，监听错误可结束任务，退出阶段 wait 无期限。未复现 Binder 挂死。 | 隔离测慢 TCP 下 UDP 可用性、瞬时错误及子进程退出。 |
| 12 另列 | Go 补丁存在空接口与旧失败记录分支，allSeen 还要求近期 IPv4 成功。Rust 1.3.9 不执行 Go 路径。 | 如维护旧核，单独测切网空窗、近期回包和证据过期。 |
| 16 部分 | hotspot_settings.rs 固定系统 timeout 或 toybox，严格 UTF-8，unknown 可缓存 30 秒，持久化未显式同步。未证明特定 Android 版本必然失败。 | H04 复测工具缺失、异常输出、瞬时失败恢复及原值保留。 |
| 17 已有记录 | M10 有正式包占位恢复复现。r51 清单只列到 1.3.6，涉及旧引导缺失等特殊恢复条件。r52 候选已补至 1.3.9。 | 参见 COMPATIBILITY.md 安装记录，保留混包拒绝和正常升级对照。 |
| 18 条件成立 | core_process.rs:219 读取记录失败可提前返回。policy_rule.rs:139 只记是否命中，批量删除无法表达重复数量。 | 隔离测并发退出、旧记录、重复同规则与同优先级异规则。 |
| 19 条件成立 | socket-request.c:199 只接受 EINPROGRESS，阻塞 stdout 的首次写入可能越过期限。 | 旧版测队列积压及慢读，r52 换 Rust 后单测。 |
| 20 确认控制流 | ResolverNetwork.close 单个解绑异常中断循环，但 finally 仍会尝试销毁网络。销毁异常可跳过缓存清理。 | 注入逐步异常，核实 netd 与缓存最终状态。 |
| 21 部分 | fresh 非 H2 流未归池，first 非 Io/Timeout 的结果直接返回。未证明应重试所有协议错误。 | 分别测 DoT、HTTP/1.1、H2 复用及有效错误响应。 |
| 22 混合 | 锁定的 hickory-proto 0.26.3 在 op/message.rs:477 将 OPT 单独存入 edns，清普通记录 TTL 不会清 OPT。SERVFAIL 复制整个查询，保留计数本身不说明长度不符。private_wire 每次新建客户端，慢查询可能补拨。 | 用 OPT、异常查询和慢代理核对报文与拨号次数。 |
| 23 混合 | android_udp.rs 下一次活动或 Drop 才释放额度。android_direct.rs 部分路径持锁读文件，更新会替换通知对象。生成代码 TCP 调用与 Android 条件存在不一致，未跨平台编译。Go 路径另列。 | 测突发后静置、等待中切网、非 Android TUN 构建及旧核拒绝路由。 |

## App

| 编号 | 证据与边界 | 建议与回归入口 |
|---|---|---|
| 13 高优先 | Manifest 的通知进程经 ProxyQuickControls、SelectorMemory 写主界面同名偏好，SubscriptionCatalog 也用该文件。[Android 不支持多进程共享](https://developer.android.com/reference/android/content/SharedPreferences)。旧值可能触发 ExperimentalFeatures.reconcile 清绕过，尚未实测丢失。 | 统一写入进程。双进程交错修改订阅、节点和开关，重启 App 后检查偏好、绕过及保护策略。 |
| 14 条件成立 | allowBackup=false 且无 dataExtractionRules。[Android 文档](https://developer.android.com/identity/data/autobackup)说明部分厂商仍允许换机，无法据此认定明文外泄。 | 明确迁移排除范围，以模拟数据验证设备迁移。 |
| 15 确认控制流 | BottomSheetHelper:317 直接 cancel，未尊重保存忙态。[Dialog.cancel](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/core/java/android/app/Dialog.java) 不检查 mCancelable。未逐窗复现吞错。 | 保存时禁用手势关闭，测保存失败、旋转和正常取消。 |
| 24 确认 | MainActivity:4079 传 target，OutletPickerDialog:175 两个空目标共用副标题。选择仍按索引区分。 | 按 bypassed 显示说明，核对保存结果。 |
| 25 部分 | MainActivity:1284 用代次丢弃旧结果，未取消已运行任务。Controller 只传 URL、超时和状态。发布核心 health.rs 非统一延迟用 GET 仅读状态行，统一延迟用 HEAD。NetworkCheck.sample 是另一条路径。 | 快速切页切网，测队列、外层超时和请求方法，不能推定完整下载脚本。 |
| 26 条件成立 | RuntimeStatusCache:69 在已知支持通知恢复时可能写入缺少 TEST_RUNTIME_INFO 的摘要，完整读取共用文件。 | 测试引导交替刷新，对照普通正式引导和强制刷新。 |
| 27 待复现 | 重命名复制当前列表后未判 indexOf 为负，ProtectionActivity 按旧下标删除。需先证明弹窗存活时条目可变，弹窗数量不能证明泄漏。 | 弹窗中刷新、旋转和退出，检查对象身份及错误提示。 |
| 28 待复现 | ProxyModeRow 拖动预览后同状态 render 可短路。仍需证明回调拒绝且未经历禁用或重绘。 | 测松手同时失去控制、请求失败、正常切换。 |
| 29 部分 | 两层 SnowfallView 在运行时逐帧刷新，换页调低强调度。未测 LTPO、功耗或回收异常。 | 同设备开关对照帧耗时、遮挡和后台停止。 |

低危项抽查见 SubscriptionRequests 无业务上限、ProxyQuickControls 组标签大小写、game_repairs 子串、HOLD 异常分支重复插入可能、轮转时文件增长推迟截断。其余低危推论未逐项复现，尤其不能据此断定规则注入、僵尸进程或实际数据损失。
