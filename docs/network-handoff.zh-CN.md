# MinClash 网络无感切换工程

**当前进度**　截至 2026-12-29，H01～H04、H07、H08 已通过本轮隔离验收。H05、H06、H09 部分完成。见 [H01 双向计时](../tests/COMPATIBILITY.md#h01)、[H02 事件唤醒](../tests/COMPATIBILITY.md#h02) 和 [H03 至 H09 分项结果](../tests/COMPATIBILITY.md#h03-至-h09)。[H10-01](../tests/COMPATIBILITY.md#h10-01-双栈-wi-fi-恢复首批-dns-超时) 已修复并通过 H09-B 真机回归。尚未达到发布验收条件。

**本轮排查**　[H10-02](../tests/COMPATIBILITY.md#h10-02-提前请求与实际出口) 已在同机复现 curl 35，匹配内核无路由错误。IPv6 先可用并不意味着 IPv4 代理入口已可用。[H10-03](../tests/COMPATIBILITY.md#h10-03-重复快照与-dns-接管) 补上重复快照清理风险。[H10-04](../tests/COMPATIBILITY.md#h10-04-双栈直连在途拨号) 单独验证另一族静默时还在等待的旧请求。

**下一步**　[H10-05](../tests/COMPATIBILITY.md#h09-d-与-h10-05) h13 已验证同配置复用及定向撤销。待有双栈 Wi-Fi 和可用代理时逐族核对新出口，补受保护 App。H09-A 仍需要实际蜂窝默认出口。继续用 [切网探针](../tests/android-wifi-recovery.sh) 区分规则出现与出口可用。禁止为掩盖提前请求失败而增加固定等待。

**最新验收**　H10-04 已通过 Android 隔离回归和同机 Wi-Fi 复测。受控实验旧版在途请求超过 3 秒未收到回显，新版三轮用时 263～294 ms。最终包真机 10 轮 60 次请求无超时，路由命中后和复测 40/40 成功，5 次提前 curl 35 均对应明确无路由。[H09-E 后续验收](../tests/COMPATIBILITY.md#h13-唤醒与候选回归) 已确认两轮唤醒后概览速率刷新。脱敏日志用 `python tests/wifi_recovery_report.py build/h12/after.log` 检查。

**用户能感受到的结果**　Wi-Fi、蜂窝或代理出口改变时，新请求能尽早通过正确的出口收到回应。一个地址族失效，另一个仍能用。断网后恢复无需手动重启 TUN。受保护应用在切换期间始终遵守原策略。

“无感”以应用实际收到的响应和中断次数衡量。旧 IP 已经失效时，TCP 可能需要应用重连。本工程不承诺所有长连接跨网存活，不引入自动选节点、常驻外网测速或新的 App 开关。

## 1. 后续派单模板

> 阅读 AGENTS.md 和 docs/network-handoff.zh-CN.md，使用中等思考只推进「任务编号和场景」。先核对当前工作区及已有改动，保留其他工作。按任务卡实现并运行能执行的检查，记录实际命令、结果、未测项和下一步。缺设备时完成本地可验证部分，把设备验收留待补测。不要修改生产行为、版本或发布附件，不安装或切换手机网络。完成后停止，不自动进入下一项。

涉及修复时，改用第 6 节的修复模板。每轮先读对应任务、证据和相关文件，避免同时重写监听、拨号和 DNS。

### 按手头条件派单

| 当前条件 | 本轮可直接安排 | 交付后怎么接 |
| --- | --- | --- |
| 只有电脑 | H01 计时与本地样例 → H02 事件模拟 → H03 拨号模拟 | 每次只做一格中的一个编号。设备项保留待测。 |
| 有支持隔离的备用机，无 SIM | H01 双向跑数 → H03 单栈 → H04 旧连接 | 能复现就带失败样本转 H10。 |
| 有受控代理或 DNS 对端 | H05 固定节点换网，或 H06 旧池静默 | 再单独安排手动切点、私人 DNS、H07 保护。 |
| 有允许切网的双网真机 | H09-A 双向切换 → H09-B 离线恢复 | 按最慢或出错的一段回查 H02～H07。 |
| 已有可复现问题 | H10 修一处 → 原场景复测 → H08 回归 | 保留修复前后同口径记录。 |

任务涉及多种环境时，派单可写成“只做 H06 的旧池静默，限本地模拟”。如果缺少受控对端，先单独交付能验证出口的测试环境和自检，再安排切换测量。每次交接写出下一个具体场景。

## 2. 起点与边界

写作时主线提交为 `b3b3919`（App 4.6.6、Rust 1.3.9 r51）。工作区已有未发布的 Rust 1.3.10（构建 62、修订 52）及安装兼容改动。下表以这份工作区为准。执行时重查 [更新记录](../CHANGELOG.md)、`git status --short` 和实际运行组件 SHA-256，区分已发布版、本地基线和新候选。仅凭提交号无法还原未提交的 r52。

| 已有能力 | 阅读入口 | 还需要回答的问题 |
| --- | --- | --- |
| Netlink 监听、快照和失败回退 | [network_watch.rs](../module-src/network_watch.rs)、[resident.rs](../module-src/resident.rs) 的 `cycle` / `await_uplink`、[uplink_netlink.rs](../module-src/uplink_netlink.rs)、[runtime.sh](../module/runtime.sh) | 事件落在采样与等待之间、监听受限、快速切回时，何时重新评估？ |
| TUN 修复与直连网络标识 | [control.sh](../module/control.sh) 的 `publish_direct_network`、`ensure_tun_routes` 调用处，[android_direct.rs](https://github.com/givsk983/meow-rs/blob/2a71d428d8c321261aed73cc8f1564fc8759f17d/crates/meow-common/src/android_direct.rs) | 出口已变时，旧拨号结果是否污染当前网络？单栈是否被另一族拖住？ |
| 回到 Wi-Fi 时按地址族处理旧蜂窝连接 | [wifi_handoff.rs](../module-src/wifi_handoff.rs) 的 `via_wifi` / `marked_cell` / `handoff` | 当前会主动关闭符合条件的连接。哪些中断来自这次处理，哪些来自系统撤路？ |
| 直连双栈拨号、UDP 不可达反馈、加密 DNS 补拨 | [直连验证](direct-recovery.zh-CN.md)、[android_feedback.rs](https://github.com/givsk983/meow-rs/blob/2a71d428d8c321261aed73cc8f1564fc8759f17d/crates/meow-listener/src/tun/android_feedback.rs)、[DNS 客户端补拨](https://github.com/givsk983/meow-rs/blob/2a71d428d8c321261aed73cc8f1564fc8759f17d/crates/meow-dns/src/client.rs) | 明确不可达、静默丢包、旧连接池阻塞和上游本身慢能否分开？ |
| 控制接口、选点与应用分流 | [controller.rs](../module-src/controller.rs)、[minclash_api.rs](https://github.com/givsk983/meow-rs/blob/2a71d428d8c321261aed73cc8f1564fc8759f17d/crates/meow-api/src/minclash_api.rs)、[ProxyQuickControls.java](../app/src/io/minclash/app/ProxyQuickControls.java) | 控制操作成功之后，第一个新请求实际走哪个出口？ |

[r52 早期隔离记录](../tests/COMPATIBILITY.md)中，虚拟 A → B 的四种新流首次应答为 **3.880～10.206 ms**。H01 之前的探针在两条路由命令都返回后才启动计时，撤销 B 后另跑 baseline。H01 改用每个方向统一起点和各族独立确认时间，数据不能直接与早期记录比较。旧 TCP 留在 A 的场景使用两个仍存活的虚拟出口，未触发真实的蜂窝回 Wi-Fi 清理。上述数字不能代表手机切网耗时，也不能推出代理、DNS 或真实长连接已经通过。

### 全程遵守的约束

- 路由或有效探测已确认可用的出口立即接收新连接。网络事件触发重读，事件本身不足以证明可达。禁止增加固定冷却、连续成功次数或等待双栈同时就绪。
- IPv4、IPv6 分别判断。明确无路由及时返回，明确拒绝保持拒绝。暂时故障在原请求预算内重试，新信号到达即重评。UDP 回包、TCP 成功、DNS 应答分别记证据。
- 区分新流、仍健康的旧流、确已失效的旧流。正常切网不依赖重启核心、重建 TUN、清空全部连接或 DNS 缓存。必要的故障修复仍保留。主动关闭要能说明对象、原因和收益。
- 保持应用防泄漏、严格 DNS、私人出口、游戏分流和系统拒绝路由。代理失效不能擅自降为 DIRECT。禁止为跑通测试临时放宽策略。
- 文档和测试不改版本。同轮未发布修复沿用待发布编号，用文件名和摘要区分候选。若启动时 r52 已发布，按 [项目约定](../AGENTS.md) 重新判断版本，不预占 1.3.11。仅 App 改动不升模块。

## 3. 怎么量一次切换

### 统一口径

同一次实验使用同一设备上的同一单调时钟。跨进程先统一时钟来源，涉及休眠时用包含休眠时间的时钟。无法对齐时只给各段耗时。外部对端用请求编号关联，禁止拿两台设备的墙钟相减。

| 记号 | 采样点 |
| --- | --- |
| T0 | 发起切换前，或首次观测到非人为掉线。注明触发方式。 |
| Tr | 对当前地址族和目标策略，首次观察到预期出口的路由或有效探测。隔离测试可用该族改路由命令成功返回作近似，注明来源。选点实验单独记录策略生效时刻 Tp。 |
| Ts | 主管首次读到对应出口快照。缺观测时留空。系统可能在主管介入前已完成转发。 |
| Tl | 切换前最后一次成功的业务应答。 |
| Tf | 切换后**新发起**且经预期出口的首个有效业务应答，按路径、地址族和协议分别统计。 |

- 用户等待为 `Tf − T0`，连续探测的成功间隔为 `Tf − Tl`，路由可用后的恢复为 `Tf − Tr`，选点后为 `Tf − Tp`。间隔包含探测周期和正常往返耗时，同时报告稳定网络下的对照。缺少起点或终点写 `NA` 和原因，禁止以零替代。
- 并行区分 DIRECT TCP、DIRECT UDP、代理请求、DNS。每次新建业务连接，校验随机请求标识和对端看到的出口。旧连接另用固定套接字跨切换收发。DNS 使用受控的未缓存名称和上游收包记录，分别判断查询传输族与 A/AAAA 类型。假 IP 返回、控制接口成功和应用侧 TUN 握手都不能单独证明外部请求成功。
- 对每次尝试记录发起时间。切前发起、切后返回的旧请求不能计作新流。Tr 后发出却走旧路径的请求单列，即使下一次成功也保留。若首个应答早于采集到的 Tr，保留原始事件并标记采样误差，复核后再比较。
- 先做单轮复现，再按同设备、同配置、同目标交替跑基线与候选。建议隔离每方向各 20 轮，真机每方向各 5 轮起步。列出成功数/总数、超时、错误出口、连接中断、TUN 重建次数、成功样本中位数和最大值。满 20 个成功样本再附 P95，按升序取第 `ceil(0.95 × n)` 项。禁止合并方向或地址族掩盖失败。

建议原始数据每行记录一次尝试，时间单位统一为毫秒。允许已有输出保留微秒并在汇总时转换。原始文件留在本地 `build/`，仓库只收脱敏摘要。禁止记录订阅、密钥、真实域名、完整 IP、SSID 或设备序列号。

```text
run,variant,scenario,direction,family,path,protocol,flow,request_id,t0,tr,ts,tp,tl,send,reply,expected,observed,result,reason
```

## 4. 任务卡

默认顺序为 **H01 → H02 → H03**。H04～H08 共享 H01 的测量口径，可按复现线索单独安排。设备不足时先做本地和隔离用例。每张卡只交付一组证据，发现生产问题另开一次 H10。H09 可以提前用当前基线执行。

### [x] H01　补齐双向切换的计时与判定

已通过 [本地判定和 Android 隔离验收](../tests/COMPATIBILITY.md#h01)。单次往返入口为隔离环境内的 `helpers-tun roundtrip`，`--suite traffic` 连续执行 20 轮。原 `switch` 仍停在 B。

- 只看 [tun_probe.rs](../experiments/rust-core/examples/tun_probe.rs) 的 `switch`、`measure`、`first_reply` 和 [traffic-check.sh](../tests/traffic-check.sh)。保留现有命令和成功断言，优先加独立测试入口。
- 记录 A → B、B → A 的操作开始、各族路由确认、首发、首回、尝试数和旧出口次数。回程也要覆盖撤路动作。保证每个地址族可独立开始测量，不能等第二族完成才算第一族的起点。
- **验收**　两个方向各有 IPv4/IPv6 × TCP/UDP 四行，区分超时、错误出口、成功。为汇总判定加本地样例，覆盖旧回复、先走错再成功、全部超时。原有旧 TCP/UDP 断言仍执行。无设备时交付样例结果和编译结果，真机数据留空。

### [x] H02　验证事件唤醒和离线恢复

已通过 [Netlink 隔离验证和监听故障模拟](../tests/COMPATIBILITY.md#h02)。复现用 `--suite namespace` 和 `--suite integration`。

- 在 [supervisor.rs](../module-src/supervisor.rs)、[resident-loop-check.sh](../tests/resident-loop-check.sh)、[runtime-recovery-check.sh](../tests/runtime-recovery-check.sh) 中选最小可复现入口。覆盖 A → 空 → A、A → B → A、等待重试时新出口出现、事件监听不可用。模拟快照与等待之间到达的变更。
- **验收**　新出口打断旧等待，重复同一快照不会忙循环。监听受限时仍能按现有回退复查。记录 Ts、是否重建 TUN 及原因，区分健康运行、启动失败和核心已退出。若仅靠脚本模拟，注明未覆盖内核事件。

### [x] H03　验证单栈先恢复与明确不可达

两种切换顺序均通过。撤路后该族在 6.153～16.504 ms 内收到明确失败，健康族首试可用，UDP 静默对照只读超时。复现用 `--suite traffic` 和 `python -m tests.direct_lab`。

- 扩展 H01 的虚拟路由场景，先让 B 的 IPv4 生效，IPv6 留在 A、撤路、稍后恢复三种情况逐项测试，再对调地址族。用 [direct_lab.py](../tests/direct_lab.py) 单独模拟 IPv6 静默、明确不可达和切网后旧结果迟到。
- **验收**　可用族立即收发，明确无路由不耗尽静默预算，旧结果不覆盖新网络。双栈分离时允许 `direct-network` 为空，禁止据此判整机离线。UDP 静默不得伪造明确不可达。仅在隔离命名空间修改路由。

### [x] H04　核对回 Wi-Fi 时的连接中断

两个入口 × 三种 Wi-Fi 路由组合通过。既有连接和两次检查间建立的连接都按地址族处理。实机应用重连和流量成本仍需 H09-A 量化。

- 复用 [handoff-fixture.c](../tests/handoff-fixture.c) 与 [route-namespace-check.sh](../tests/route-namespace-check.sh)。对照虚拟双出口仍存活、旧路由消失、Wi-Fi 仅一族就绪。分别记录原套接字能否收发、是否触发 `shutdown`、新流出口及重连结果。
- **验收**　区分现有主动关闭策略与意外中断。无标记、非目标地址族、来源不明确和非目标进程不能被误关。检查在途拨号的下一轮复查。若考虑保留健康蜂窝流，同时量化持续消耗蜂窝流量和旧出口滞留的风险，单独提交策略建议。

### [ ] H05　验证代理新连接和手动切换

隔离双 SOCKS5 节点、分流组、模式切换及故障恢复通过。切换到 P2 后，已建立的双栈 TCP 在原套接字上继续经 P1 收发，新流走 P2。待补物理换网及真实订阅节点。

- 先用可区分的受控代理和回显对端，固定节点只换物理网络。再固定网络只换节点，模式和单应用分流各单独一轮。记录控制响应、策略生效、代理侧收包和业务首回。长连接复用单列。
- **验收**　新连接命中预期节点，未选应用继续原策略。节点不可用时受保护请求不得直连。无法观察真实代理出口时标为未验证。`--suite real-core` 的 REJECT 配置只能验证控制逻辑。

### [ ] H06　验证 DNS 切换

普通 DNS、严格 TLS 失败保护、私人 DNS 本机回环和补拨时限通过。已验证旧 A 晚于 B 返回后再次查询 B 的结果。Android 隔离环境同名 TXT 跨普通、严格、普通三次会话通过。主机代理 DoH 三个目标的受信与拒绝对照通过，待补设备端严格加密成功和同进程私人出口切换。

- 先跑 [dns_recovery_check.py](../tests/dns_recovery_check.py)，再用受控上游分别制造旧池静默、旧回复迟到、新连接成功。依次测普通 DNS、严格加密 DNS、[私人出口 DNS](private-dns-validation.zh-CN.md)。每轮只变一个条件。
- **验收**　分别记录 DNS 首回和随后业务首回。核对允许的上游、出口、TLS 校验及查询总预算。旧结果不得跨策略污染新查询。现有加密 DNS 的 550 ms 补拨和并发上限 8 先做对照，无实测依据不改。

### [x] H07　验证保护策略贯穿切换窗口

两个隔离会话合计核对 54 个受保护成功请求、24 个故障请求及 36 个普通对照。禁止直连观测为零。已覆盖严格 DNS 与 UID 保护同时开启、双栈全部撤路、恢复及代理端口拒绝。

- 在隔离环境用受保护和普通两个测试 UID 持续发出带编号的请求。先确认允许路径和可观测的禁止路径对照有效，再覆盖掉线、代理不可用、切换恢复。检查两族 TCP、UDP 和 DNS 的对端记录。游戏分流另测指定 UID 及撤销后行为。
- **验收**　禁止出口收到受保护流量的次数必须为零。无对端证据、测试源未发包或两组都不通，记为无法判断。越权流量立即阻断候选验收，保留脱敏证据。

### [x] H08　验证快速往返及稳定网络开销

已测同负载 4 秒窗口和离线定时复查，快速往返双栈 TCP/UDP 未丢回包。6 次受控事件后主管恢复定时等待，前后直接子进程集合一致。整机功耗需另做长时间对照。

- 复用已有探针比较稳定 A、A/B 快速往返、断网后恢复。观察事件次数、快照次数、子进程、CPU 时间、既有 TCP 中断与 UDP 丢包。无流量时单列监听开销。
- **验收**　最终出口与系统一致，无重复重建、残留等待进程或持续高频空转。固定同样本时长和业务负载，报告差值。短时 CPU 数据不能推导整机续航。

### [ ] H09　真机验收，每轮只测一组

B 已验证双栈 Wi-Fi 离线恢复。H10-01 的 10 轮中提前请求有 4 次 curl 35。缩短采样间隔后，H10-03 的 10 轮中提前请求有 10 次 curl 35，全部对应明确无路由。两组各自带标记路由命中后及复测均 40/40 成功。采样窗口不同，不合并比较。D 新流出口符合预期，旧连接重建见 H10-05，仍缺受保护 UID 和其他应用实测。E 已验证锁屏唤醒后的网络、核心会话与概览刷新。A、C 仍需具备相应网络条件。

在用户授权的测试机和网络范围内执行。记录原始网络、运行组件摘要、配置和保护状态，准备已验证的恢复路径。使用无线 ADB 时先解决切网失联风险。结束后恢复原设置并核对正常上网。缺 SIM、代理或对端时注明缺口，不能用模拟成绩代替。

| 组别 | 操作 | 重点观察 |
| --- | --- | --- |
| A | 双栈 Wi-Fi → 蜂窝 → 原 Wi-Fi | 每方向的直连、代理、DNS 中断间隔，旧 TCP/UDP 与新请求 |
| B | Wi-Fi 消失 → 暂时无网 → 恢复同一 Wi-Fi | 同接口重新可用、退避提前结束、是否需手动操作 |
| C | 双栈 → 仅 IPv4 或 IPv6 不通的热点 → 双栈 | 区分无路由和静默，恢复后 IPv6 是否重新可用 |
| D | 固定网络切节点、模式或应用规则，分别执行 | 新请求出口、其他应用、受保护 UID、旧连接处理 |
| E | 屏幕关闭期间掉线再恢复，唤醒后发起请求 | 数据恢复与 App 界面刷新分开记录，核对会话身份 |

**验收**　优先完成 A、B。每组附有效轮数、逐方向结果、失败样本及观察限制。发现断流先对照同设备同网络的既有基线，区分系统尚未提供路由、模块未响应、上游慢和应用尚未重试。

### [x] H10　按证据修复一个问题，可重复领取

H10-01 和 H10-03 覆盖离线、首个仅 Wi-Fi IPv4 快照和连续相同快照。对应旧包在 namespace 分别退出 86、89、90。H10-02 拆分提前失败与路由恢复后失败。H10-04 复现用 `python -m tests.direct_lab` 和 `--suite exits`，需重编 helpers-dns 和 helpers-tun。新故障另立编号。

先写能让旧行为失败的最小用例，固定输入与预期，再只改一条路径。Rust 内核改动提交到 [meow-rs fork](https://github.com/givsk983/meow-rs) 的 MinClash 分支，再更新 [build_rust_core.py](../build_rust_core.py) 的 `COMMIT` 与 `SOURCE_SHA256`，不能只改 `build/` 解包源码。

| 已观测症状 | 优先定位 |
| --- | --- |
| Tr 明显晚，普通对照也慢 | 系统路由和上游，先排除环境因素 |
| Tr 已到，Ts 经常落到下一次定时复查，业务也受影响 | 监听、采样与等待次序、回退路径 |
| Ts 正常，只有 DIRECT 某一族慢 | 网络标识、地址选择、拨号结果分类 |
| 直连正常，只有代理或 DNS 慢 | 分别核对代理会话复用、DNS 池和实际出口 |
| 新流正常，原连接大量断开 | 对照主动关闭、系统撤路和 TUN 重建记录 |

**验收**　相同用例修复前失败、修复后通过。复跑关联任务及反方向健康对照。列出移除本次改动的范围和已验证的回退组件。证据不足时交付复现缺口，无需强行调整参数。

## 5. 复现入口

从仓库根目录执行，按任务选择命令。先核对本机工具链，缺依赖记录具体原因。

**桌面**　PowerShell，Rust 支持 edition 2024，Python 和 Cargo 可用。两项 Python 测试依赖本地 Cargo 缓存，直连测试另需固定版本源码。

```powershell
New-Item -ItemType Directory -Force build | Out-Null
rustc --edition=2024 --test experiments/rust-core/examples/tun_probe.rs -o build/h01-tests.exe
if ($LASTEXITCODE -eq 0) { & .\build\h01-tests.exe }
rustc --edition=2024 --test module-src/supervisor.rs -o build/handoff-supervisor-tests.exe
if ($LASTEXITCODE -eq 0) { & .\build\handoff-supervisor-tests.exe }
python -m tests.direct_lab
python tests/dns_recovery_check.py
```

**Android 隔离**　使用独立 runtime ZIP，按可信构建清单填写摘要及设备编号。先核对设备支持独立网络命名空间，traffic 还需 veth 和 TUN。隔离失败要停止该用例，不能退回手机主网络。命令各自独立，按需运行。

先编译本轮需要的测试程序。以下命令在 PowerShell 中运行，需要 Rust 的 `aarch64-linux-android` 目标和 Android NDK。前两条 rustc 对应 traffic，最后一条对应 namespace 的附加用例。若编译失败，停在本地排查，避免沿用旧文件。

```powershell
New-Item -ItemType Directory -Force build | Out-Null
$clang = python -c "import build; print(build.ndk_clang())"
if ($LASTEXITCODE -ne 0) { throw '找不到 NDK clang' }
$flags = @('--edition=2024', '--target=aarch64-linux-android', '-O', '-C', "linker=$clang", '-C', 'link-arg=--target=aarch64-linux-android28', '-C', 'link-arg=-Wl,-z,max-page-size=16384')
rustc @flags experiments/rust-core/examples/tun_probe.rs -o build/helpers-tun
if ($LASTEXITCODE -ne 0) { throw 'helpers-tun 编译失败' }
rustc @flags tests/rust_root_tun_dns.rs -o build/helpers-dns
if ($LASTEXITCODE -ne 0) { throw 'helpers-dns 编译失败' }
& $clang --target=aarch64-linux-android28 '-Wl,-z,max-page-size=16384' -Wall -Wextra -Werror tests/handoff-fixture.c -o build/handoff-fixture
if ($LASTEXITCODE -ne 0) { throw 'handoff-fixture 编译失败' }
```

再从仓库根目录选择测试套件。

```powershell
$runtime = '<runtime.zip 路径>'
$digest = '<清单中的 64 位 SHA-256>'
$serial = '<测试设备编号>'
python tests/android-supervisor-isolated.py $runtime $digest --serial $serial --suite integration
python tests/android-supervisor-isolated.py $runtime $digest --serial $serial --suite namespace --handoff-fixture
python tests/android-supervisor-isolated.py $runtime $digest --serial $serial --suite traffic
python tests/android-supervisor-isolated.py $runtime $digest --serial $serial --suite exits
```

修改探针后必须重编。记录探针与运行组件各自摘要，避免旧探针通过而新断言没跑。已有对照见 [兼容性矩阵](../tests/COMPATIBILITY.md) 中的 handoff-fixture 和 helpers-b-test。

## 6. 交接与完成标准

**修复轮提示词**

> 按 docs/network-handoff.zh-CN.md 的 H10，只解决「填写上一轮复现编号和症状」。先复现，后做最小改动，保留现有未发布工作。跑相关回归及反方向对照，给出前后数据、未测风险和回退方式。没有复现证据就完善用例。不要顺带改其他路径或发布。

每轮在 [兼容性矩阵](../tests/COMPATIBILITY.md) 中追加一段可复查的记录，回填本页任务状态和记录链接。部分完成时保留未勾选状态，写明剩余验证。H10 按问题编号分别记录。

```text
任务 / 日期 / 已完成、部分完成或阻塞
基线与候选 / 提交及未提交差异 / 运行组件与探针摘要
设备与网络类型 / 保护设置 / 对照条件
变更文件 / 复现命令 / 实际执行结果
方向与协议 / 成功数和总数 / 中位数、P95 或最大值 / 超时和错误出口
旧连接中断 / TUN 重建 / 禁止出口观测 / 失败样本
未测项与原因 / 回退方式 / 下一轮只做哪一项
```

**完成判断**　按实际改动覆盖相关隔离测试和真机场景，至少核对 Wi-Fi 与蜂窝双向、离线恢复、直连双栈、代理、DNS 和防泄漏。候选必须解决已复现问题，健康对照无可重复退化，无新增错误出口、误关连接或无故重建。无法验证的关键场景保留为待验收。隔离测试的毫秒值不作为真机发布阈值。完成验收后单独决定版本与发布安排。
