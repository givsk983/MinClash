# 兼容性回归矩阵

<a id="routing-open-472"></a>
## 4.7.2 候选：打开分流规则（R12）

2027-01-02，本地改动，test2、test4 已装到 NX769J 看界面。只改 App，模块仍为 1.4.0（67，r57）。测试包 `MinClash-4.7.2-test2.apk`（4.7.2，114）SHA-256 前 16 位 `539f39b5b57fb03c`，同时包含 [A16](#start-refresh-472)，内嵌 4.7.0 发布的分离包 `bd114367c6e53f9e`，签名证书与项目发布证书一致。

| 检查 | 结果 |
|---|---|
| 复用判定 | [AppRefreshCheck.java](AppRefreshCheck.java) 新增用例：系统清单（序号 42 或开机以来无变化的 0）在包未变化时一天后仍复用，包有变化、手动或权限作废、切换 Root 时重读；Root 清单、空清单、取不到变更序号、厂商应用列表权限未授予的清单各只差一项，60 秒内复用，到期重读。分别把包变更判断改成恒为未变化、从「已核对」条件中去掉 Root 或权限一项，该检查均失败 |
| 真机 app_process | NX769J（RedMagicOS 11，Android 16），当前源码连同 [AndroidInventoryCheck.java](AndroidInventoryCheck.java) 编成 DEX，在 `/data/local/tmp` 临时目录以 Root 运行，首版 3/3 通过（首次 452–482 ms，复用 8 ms），按审查修正后重跑 3/3 通过：424 个应用，首次读取 453–468 ms，复用 9 ms；变更序号可读、权限无需申请，清单判为已核对、未过期，回到 App 时保留；作废和切换 Root 后重读。未安装 APK，未动 App 数据，临时目录已删除 |
| 真机界面 test2 | NX769J，Wi-Fi，Neon 截屏计时（步长约 0.2 秒），对照 4.7.1。冷启动后停在概览 6 秒再点：3/3 直接出列表（0.2–0.4 秒），停留期间可见概览预读。离开 App 再回来、停在概览 6 秒再点：3/3 先弹「正在读取应用和出口…」，1.5–1.9 秒出列表；4.7.1 同样 3/3 弹出，1.4–1.7 秒。当时这台手机没有给 App 开读取应用列表的权限（厂商的开关，`pm list permissions` 查不到对应权限，App 无法弹窗申请），普通查询读不到应用，偏好里已选择用 Root 读取，所以走 Root 补读（Neon 看到了 Root 查询进程，未保存记录）。Root 清单回到 App 时作废，之后又不在后台预读（审查修正 ③ 的设计），这种情形没有改善。冷启动后立刻点：短暂显示读取中，约 1.7 秒出列表，符合预期。配置页「管理分流规则」2/2 直接出列表（0.2–0.5 秒）。4.7.1 在 60 秒内未离开 App 再点也直接出列表（0.2–0.4 秒）。无崩溃和 ANR，设置文件校验和前后一致 |
| 真机界面 test4 | 同机，本机用 adb 操作，测试包 `MinClash-4.7.2-test4.apk`（`d3e3b7b05325cc3b`，test3 加列表左下角的读取方式）。test2 之后，用户已在系统设置里给 App 开了读取应用列表的权限；「权限」里仍显示「此系统未提供动态申请入口」，因为这个开关不是 App 能申请的权限。列表左下角显示「普通读取」，「应用」分类 76 个；点按打开「权限」，首行为「本次列表：普通读取（系统应用查询接口）」。回桌面 2–20 秒后再回来、停在概览 6 秒再点，3/3 直接出列表（点按后 0.5–0.8 秒的截屏已是列表），第一轮采样进程，约 5 秒内没有 Root 查询。App 自动改用普通读取，无需操作。同机以 Root 直接运行 App 的 Root 查询 3 次，每次 1.24–1.26 秒（425 个应用）。「Root 读取」标签未实际看到：test2 时走 Root，但那时还没有这个标签。设置文件校验和不变 |
| Root 补读提示 | test6、test7 加：Root 补读时左下角标签为琥珀色，列表上方加一行琥珀色提示，点按关闭列表（未应用的修改留在草稿里）并打开 MinClash 的系统应用详情页，回到 App 时沿用已有流程重读并重新打开列表；「权限」里按钮改名「去开启权限」。测试机已开应用列表权限，列表走系统读取，提示按设计不显示，已截屏确认。Root 补读时的实际显示未看到 |
| 真机界面 test5 | 同机，`MinClash-4.7.2-test5.apk`（`46f2eb0498fb16c1`）。test4 的「普通读取」「Root 读取」容易让人以为 Root 更高级，改为「系统读取」「Root 补读」，「权限」首行为「本次列表：系统读取（直接向系统查询，速度最快）」，Root 时写明较慢、允许读取应用列表后自动改回。截屏核对左下角和「权限」首行显示完整。设置文件校验和不变 |
| 分步计时 | 同机用临时探针（不入库）读取当前分流文件的副本，放在仅 Root 可读的临时目录，用后删除。196 KB 订阅、22 个出口、424 个应用：读文件 6–13 ms，解析出口首次 168 ms、之后 41–58 ms，列应用首次 461 ms、同进程再列 26–29 ms，合并排序约 10–25 ms，过期检查 0.4–0.5 ms |
| 主机 JVM | `python3 tests/ci_jvm_checks.py`：修正前后均 50/50 通过（RuntimeLockCheck 因本机无 flock 跳过），9 项需真机或分离产物的未运行 |
| 审查 | Neon（Gemini，只读）审查首版，提出 8 项。已改：① 打开时的复用判定要求清单「已核对」，Root、空或取不到序号的清单即使在 60 秒内也不能直接打开，概览还会每 30 秒重读一遍；改为打开按复用规则判断，只有回到 App 时才要求已核对。② 配置在读取中途保存后，点按仍复用这次读取，可能打开旧规则（首版共用队列先读完文件，放大了窗口）；读取记下文件代次，有变化不复用。后台读取只接住 Exception，改为 Throwable，避免读取卡住。③ 概览对 Root、空或不完整的清单会定期在后台重读（Root 每分钟起一次查询），厂商应用列表权限未授予时也会预读；改为这些清单不在后台重读，未授予权限时不预读。④ 厂商权限未授予时可能返回不全的非空列表，在系统设置里授权后回来不会重读；读取时记下权限状态，未授予的清单不算已核对。包变化重读后清空图标缓存。说明文字不再写「从系统设置返回后也会重新读取」。⑥ 补齐测试：每种未核对清单只差一项、序号 0。⑦ 30 秒后概览每次刷新都在主线程查一次文件和包变更；改为每 30 秒最多查一次。⑧ 问题库补全作废条件。未改：启动 TUN 后 20 秒快速刷新期间不暂停预读（共用队列只占 6–13 ms 读文件，且会与另一项未提交改动耦合）；⑤ 停用应用、切换桌面入口是否推进系统序号无法在不改用户设备的前提下验证，记为剩余风险 |

**未覆盖**：Root 补读的清单离开 App 再回来仍要现读（约 1.5–1.9 秒），未改善；「Root 补读」标签、提示的实际显示，以及开权限回来后是否改回系统读取（要撤销应用列表权限才能触发）；普通查询只读到部分应用时不会改用 Root，也没有手动入口；状态刷新排队的实际时长；安装、卸载或更新应用后系统序号是否变化、列表是否更新（依赖 `getChangedPackages`，未在真机触发）；停用应用或切换桌面入口是否推进序号；空清单路径（沿用 60 秒）。

<a id="start-refresh-472"></a>
## 4.7.2 候选：启动后的状态刷新（A16）

2027-01-02，本地改动。只改 App，模块仍为 1.4.0（67，r57）。测试包均为 4.7.2（114），以 `--module-zip` 内嵌 4.7.0 发布的分离包 `bd114367c6e53f9e`，签名证书与项目发布证书一致：

- `MinClash-4.7.2-test1.apk`，SHA-256 前 16 位 `103685c93bf2c226`：只含初版，不含审查后的修改和 [R12](#routing-open-472)，不要再用。
- `MinClash-4.7.2-test2.apk`，`539f39b5b57fb03c`：提交 `94c8f8b`，含审查后的修改和 R12，已上 NX769J。
- `MinClash-4.7.2-test3.apk`，`d6be21291401a28b`：test2 加下表「通知栏」行的修正。
- `MinClash-4.7.2-test4.apk`，`d3e3b7b05325cc3b`：test3 加分流规则左下角的读取方式，见 [R12](#routing-open-472)，A16 部分与 test3 相同。
- `MinClash-4.7.2-test5.apk`，`46f2eb0498fb16c1`：test4 的读取方式改名，A16 部分与 test3 相同。
- test6（未保留）：test5 加开启、停止时沿用首页状态，可用时长 10 秒，以及 Root 补读提示。
- `MinClash-4.7.2-test7.apk`，`3264f0031f65f82d`：test6 的可用时长改为 12 秒。

| 检查 | 结果 |
|---|---|
| 节奏判定 | [AppRefreshCheck.java](AppRefreshCheck.java) 新增用例：从首页启动后 starting 前 8 秒间隔 0.3 秒、之后到 20 秒为 1 秒，且优先于 1 秒快刷新和其他页面；到期后 starting 为 4 秒（快刷新时 1 秒），未从首页启动时为 4 秒；其余状态不跟随，1 秒快刷新、retrying 和 degraded 4 秒、waiting_network 8 秒、running 首页 8 秒、其他页 20 秒不变。临时去掉跟随分支、或去掉 8 秒后的放慢，该检查都会失败 |
| Neon 审查 | Gemini Neon（high）只读审查初版，确认线程、跳过第二次读状态和其他启动入口无问题，指出 3 处会出错的地方：通知栏可能在首页显示连接后仍停在「正在建立」最多约 9 秒（首页绕过缓存却不写回）；读取失败时按 0.3 秒重试并反复提示；窗口未在离开 starting、停止或未受理的点按后清除。均已改：新增 `RuntimeStatusCache.refresh`，失败和离开 starting 时清除窗口，忙时不开窗口。缓存写回和窗口清除没有 JVM 用例，靠代码审查 |
| 主机 JVM | `python3 tests/ci_jvm_checks.py`：test2、test3 构建前均 50/50 通过（RuntimeLockCheck 因本机无 flock 跳过），9 项需真机或分离产物的未运行 |
| 真机 test2 对照 4.7.1 | NX769J（Android 16），Wi-Fi，Neon 在手机上用同一毫秒时钟记录：首页停止 TUN 并等稳定，再点「启动 TUN」，4.7.1 3 轮、test2 4 轮。点按到首页显示「TUN 已连接」：4.7.1 6.82–7.12 秒（平均 6.99），test2 2.68–2.96 秒（平均 2.84）。模块 running 到首页：4.7.1 4.49–4.68 秒，test2 0.78–1.12 秒。点按到模块 starting：4.7.1 1.71–2.09 秒，test2 1.22–1.57 秒，进程采样可见启动前只剩一次状态读取，约省 0.4 秒。test2 在 starting 时的下一次读取于前一次开始后 647–731 ms 开始并读到 running，之后首页回到约 8.5 秒一次。截屏步长约 0.2 秒，通知读取步长 0.11–0.15 秒。无崩溃和 ANR，设置文件校验和前后一致 |
| 通知栏 | test2 四轮中通知栏都在首页之后 1.2–1.7 秒显示连接，没有审查指出的约 9 秒滞后。但相对模块 running，通知栏显示真实模式由 4.7.1 的 +1.27～1.42 秒变为 +2.2～2.6 秒。进程采样四轮一致：通知服务刚启动、第一次读状态还没完成时，首页已读到 running 并请求通知刷新；通知服务原来会丢弃进行中的这次读取，重读一遍状态（约 0.6 秒）和代理概要后才显示。两边同时读状态时，首页读取缓存失败，改为不存缓存直接读，通知这次的结果也不能存，所以随后的重读还要走一趟 Root。test3 改为：通知仍是启动占位「正在读取连接…」时，先显示这次读取，再立即重读；已显示过真实状态后仍先重读、不显示，以免显示刚被改掉的旧状态。[NotificationLifecycleCheck.java](NotificationLifecycleCheck.java) 覆盖这一判定，服务内的接线靠代码审查 |
| 开启、停止沿用首页状态 | [AppRefreshCheck.java](AppRefreshCheck.java) 新增用例：读到后 8.7 秒再加缓存的 1.25 秒仍可用，到 12 秒不可用；没有状态、读取时间未知或时间倒退时不可用。临时去掉这些条件，该检查失败。App 自己的改动使状态缓存作废时不沿用（`RuntimeStatusCache.changedSince`），这条没有 JVM 用例，靠代码审查。test7 构建前 `python3 tests/ci_jvm_checks.py` 50/50 通过 |
| 真机 test6、test7 | 本机用 adb 点首页按钮，手机上每 30 ms 采样一次模块状态文件和 App 进程发起的模块命令，点按时刻取手机毫秒时钟。test6 停止 3 轮：2 轮没有先读，点按到模块停止 0.41、0.44 秒；1 轮退回先读（1.27 秒），点按正落在首页下一次刷新之前，状态年龄超出 10 秒。改为 12 秒后 test7：停止 7 轮中 6 轮没有状态读取，0.37–0.51 秒（test3 为 0.7–0.8 秒）；另 1 轮在点按后 62 ms 已有一次状态读取，早于点按能触发的最早命令（其他轮 92 ms 起），是首页每约 8.5 秒一次的刷新撞上了，停止排在它后面，0.96 秒。开启 7 轮都没有先读，点按到 starting 1.08–1.22 秒，到 running 1.54–1.83 秒（test3 为 Neon 截屏计时，方法不同，不直接比较）。其中 6 轮采样覆盖点按前 20 秒，最近一次 App 读状态在点按前 2.2–7.7 秒。App 进程未重启，结束时 TUN 为运行中，设置文件校验和不变 |
| 真机 test3 | 同机同法 4 轮，安装包 SHA-256 与测试包一致。通知栏相对模块 running 显示真实模式 +1.11～1.38 秒（平均 1.28），回到 4.7.1 的水平（+1.27～1.42），比 test2 快约 1.1 秒，在首页之后 0.35–0.59 秒。点按到首页显示已连接 2.48–2.99 秒（平均 2.76），与 test2 相当。进程采样四轮一致：第一次读取显示后紧接着重读一次；通知只经历「占位→真实模式」两次变化，之后约 20 秒内没有跳动。首页停止 TUN 2 轮，另在 test2 上采 1 轮作对照：点按后 0.7–0.8 秒模块停止，1.1–1.4 秒首页和通知都更新，通知直接撤销，14 秒内没有闪回运行中，与 test2 相同。无崩溃和 ANR，设置文件校验和前后一致 |

**未覆盖**：启动失败、waiting_network、慢于 20 秒的启动（真机未自然遇到，未人为断网）；磁贴启动（测试机快捷设置里没有 MinClash 磁贴）和开机启动，设计上不加速；通知已显示真实状态后、读取中又收到刷新时先重读的分支（要切换模式或节点才能触发，真机未做，判定由 NotificationLifecycleCheck 覆盖）；TUN 正在启动时停止、通知面板正打开等情形下通知的表现；首页显示的状态已被 App 以外（磁贴、通知、adb）改掉时点按开关（设计上只重复一次已完成的命令，未实测）。

<a id="release-471"></a>
## 4.7.1 发布包复核

2027-01-02 发布。APK 由 main `8b9ee67`（PR #8 合并，CI 通过）以 `python3 build.py --release --module-zip` 构建，内嵌 4.7.0 发布的 1.4.0 分离包，未重新编译 Rust。io.minclash.app、4.7.1（113），签名证书与项目发布证书一致。

- **与 test2 的关系**：test2 之后 App、构建脚本和模块均未改动，发布 APK 解包后与真机核对的 test2 逐文件相同。
- **内嵌与描述**：内嵌模块与 4.7.0 分离包一致，内层运行组件与运行包一致，描述为 1.4.0（67，r57），引导 API 1。
- **模块与源码附件**：分离包、运行包和 meow-rs 源码与 4.7.0 的发布附件逐字节一致。

完整摘要见发布附件 `SHA256SUMS-4.7.1.txt`。

| 文件 | SHA-256 前 16 位 |
|---|---|
| MinClash.apk | `6f311e4079890409` |
| 1.4.0（67，r57）分离包 | `bd114367c6e53f9e` |
| 1.4.0 运行包 | `82664a9fd092625c` |
| meow-rs v0.34.2 fork 源码 | `0c8d730084a9fcfe` |

**验证来源**：App 改动（M25）的主机检查与真机核对见[内存对照与 4.7.1 test1、test2](#meow-size-470)，模块部分同 [4.7.0](#release-470)。发布 APK 本身没有再上机，它与 test2 内容相同。

**未覆盖**：内核有换出时的界面数值；离开详情页后停止读取未在真机核对；其余同 4.7.0。

<a id="release-470"></a>
## 4.7.0 发布包复核

2027-01-01 发布。`python3 build.py --release` 从 main `876b5ae` 构建，该提交与 PR #5 的 `cdcf765` 内容相同，CI 通过。构建重新编译了 meow fork `30529ff4`。APK 为 io.minclash.app、4.7.0（112），签名证书与项目发布证书一致。

- **分离包和运行包**：与真机验收的 test13 逐字节一致。
- **内嵌与描述**：APK 内嵌模块与独立分离包一致，内层运行组件与独立运行包一致。描述均为 1.4.0（67，r57），引导 API 1。
- **APK 与 test13 的差别**：只有 `module_release_notes.json` 不同，补了 M24 一句和「开机失败日志」几个字，其余文件逐字节相同。
- **源码附件**：即 fork 该提交的 GitHub 源码包，与 `build_rust_core.py` 的 `SOURCE_SHA256` 一致，只改了文件名。

完整摘要见发布附件 `SHA256SUMS-4.7.0.txt`。

| 文件 | SHA-256 前 16 位 |
|---|---|
| MinClash.apk | `4e7def56fb17446d` |
| 1.4.0（67，r57）分离包 | `bd114367c6e53f9e` |
| 1.4.0 运行包 | `82664a9fd092625c` |
| meow-rs v0.34.2 fork 源码 | `0c8d730084a9fcfe` |

**验证来源**
- 真机与界面验证：见 [test13](#cleanup-470-test13) 和 [test13 界面回归](#cleanup-470-test13-ui)。
- 从 4.6.12 升级：见 [test5](#cleanup-470)。

发布 APK 本身没有再上机，它与 test13 只差这段更新说明文字。

**未覆盖**：热点真实客户端、蜂窝切换、私人出口 DNS、其他机型，以及旧版 KernelSU 的镜像暂存。

<a id="meow-size-470"></a>
### 4.7.0 安装包和内核内存变大的来源（M25）

2027-01-01。体积为主机拆分，内存为同日真机只读测量。4.7.0 的 APK、分离包和运行包都比 4.6.12 大约 1.46 MB，多出的全部是 `bin/meow`：v0.30.0 为 15.34 MB，v0.34.2 为 18.27 MB，压缩后 7.68→9.14 MB。运行包里其余文件的大小不变。

**按段**：`.text` +1.78 MB，`.eh_frame` 与 `.eh_frame_hdr` +0.51 MB，`.rodata` +0.27 MB，`.rela.dyn` +0.21 MB，`.data.rel.ro` +0.14 MB。

**按符号**：用与发布相同的参数但不剥离符号，重新构建 fork `a84f56c6`（v0.30.0）和 `30529ff4`（v0.34.2）。剥离后大小与发布的 meow 相差 0.2% 以内。具名符号合计 13.32→15.20 MB。开启 LTO 后大量代码被内联，以下按符号路径归属，只是近似值。

| 来源 | 增加 |
|---|---|
| tailscale（出站、入站、用户态网络栈） | 约 220 KB |
| TCP 转发改写（`meow_tunnel` 的 tcp、relay） | 约 156 KB |
| MASQUE | 约 78 KB |
| VLESS 入站、mimic、XUDP | 约 69 KB |
| TUIC | 约 56 KB |
| XHTTP 与 XHTTP/H3 | 约 47 KB |
| mixed 入站 | 约 28 KB |
| 订阅模块与 HTTPS 解析（`surge_modules`、`meow-http`、`capture`、`fancy-regex`、`meow-module`）。模块下被 S15 拒绝，但仍编译在内 | 约 80 KB |
| mimalloc（C） | 约 57 KB |
| 网页面板下载 | 约 14 KB |
| 配置解析其余部分、DNS、控制接口 | 约 240 KB |
| 泛型和标准库实例化（`core`、`alloc`、`tokio`），无法归到具体功能 | 约 410 KB |

**依赖变化**：安卓目标的依赖树从 313 个增至 324 个。新增 `mimalloc`、`meow-module`、`meow-http`、`fancy-regex`、`zip` 系列和 `rustls-native-certs` 等，移除 `trust-dns`。`zip` 系列只用于网页面板下载，按符号统计几乎为零。QuickJS 没有编进安卓构建。

**内存**：主机装有 App 4.7.0 和运行组件 1.4.0 r57，内核约在开机 9 分钟后启动，已运行约 10 小时。配置约 192 KiB、规则 4297 行、无规则提供者，与 r52 [单内核内存基线](../docs/network-sharing-plan.zh-CN.md)（约 191 KiB、4283 行）基本相同。只读 `/proc/<pid>/status`、`smaps_rollup` 和 `smaps`，没有重启、改设置或刷机。App 显示的是 `VmRSS`。

| 项目 | r52（v0.30.0，运行约 3 小时） | r57（v0.34.2，运行约 10 小时） |
|---|---|---|
| 匿名内存：常驻 + 已换出 | 6.1 + 10.1 = 16.2 MiB | 14.8–15.6 + 0 MiB |
| 文件映射 PSS | 11.2 MiB | 13.2–14.2 MiB |
| RSS | 未记录 | 30.8–32.4 MiB |
| 启动以来 RSS 峰值 | 29.8 MiB | 34.8 MiB |

r57 按映射拆分（首次读取，单位 MiB）：meow 代码段常驻 10.0（映射 10.6，数分钟后回落到 9.1），只读数据 4.0（其中重定位后的私有页 0.9），`[anon:mimalloc]` 9.0，`[anon:scudo:*]` 2.2，线程栈 1.4，`[anon:.bss]` 1.4，共享库约 3.6（其中 `libc++_shared.so` 1.0 只有 meow 在用，其余多与系统进程共享，PSS 合计约 1.1）。清除访问标记后 2 分钟内被访问的：代码 3.4，mimalloc 1.8，scudo 0.6，其余不足 0.3。

采样时系统共有约 1.9 GiB 被换出，分布在 335 个进程，App 主进程被换出 11 MiB，模块 `service.sh` 0.1 MiB，meow 为 0。约 5 分钟采样期间系统换出计数不变，说明换出发生在更早。内核为 6.1，开启 MGLRU，meow 位于根内存组，`swappiness` 100。

**结论**：堆连同换出部分与旧内核相当，mimalloc 取代了大部分系统分配器的堆，但总量没有增加。代码页多 2–3 MiB，与程序变大相符。RSS 不含换出的页面，这组对照中显示差值主要对应两者当时的换出状态。用户升级前后没有 `/proc` 数据；v0.34.2 早期测试空闲约 15 分钟时 RSS 为 36.6–37.2 MB，高于本次；新内核在内存压力下是否同样被换出未验证，因此不能排除它实际常驻更多。峰值多出约 5 MiB，其中约 2 MiB 来自启动时的堆，原因未区分。

**未覆盖**：内存压力下新内核是否同样被换出；去掉 mimalloc 的对照构建；旧内核没有按映射拆分的记录，无法直接比较 mimalloc 与 scudo 的占用。

**App 4.7.1 test1**　内核内存改为 `VmRSS` 加 `VmSwap`，模块不变。`MinClash-4.7.1-test1.apk` 用已发布的 4.7.0 分离包（`bd114367c6e53f9e`）构建，与 4.7.0 APK 相比只有清单和代码不同，签名证书不变。主机 50/50 项 JVM 检查通过，含新增的 [CoreMemoryCheck.java](CoreMemoryCheck.java)。同机覆盖安装后内核进程未变。App 的读取脚本（含 PID、启动时间与开机标识校验）在手机上输出 `31972 0`，与同时读取的 `VmRSS`、`VmSwap` 一致，手机的 awk 为系统自带。解锁后流量详情显示 33.2 MiB，与同时读取的 `VmRSS` 34040 kB、`VmSwap` 0 一致，连续 3 次相同。按新进程跟踪 App 发起的 Root 命令约 75 秒：统计约每 2.2 秒一次，读取内存的命令在 15:42:17、15:42:47、15:43:18 各出现一次。未覆盖：内核换出为 0，有换出时的界面数值未验证；离开详情页后停止读取未在真机核对。

**App 4.7.1 test2**　按 Neon 审查把换出缓存拆成 `TrafficMonitor.SwapCache`，补齐缓存命中、过期、会话切换、失败回退和解析、awk 边界测试；awk 对缺失的 `VmSwap` 补 0，异常内容交给解析拒收；页面脚注说明内核内存包括被换出的部分。`MinClash-4.7.1-test2.apk` 同样用 4.7.0 分离包构建，签名证书不变，主机 50/50 项 JVM 检查通过。同机覆盖安装后内核进程未变。手机上系统 awk 与 KernelSU 自带 busybox awk 对实时状态都输出 `31072 0`，对缺少 `VmSwap` 行的状态都输出 `100 0`。解锁后流量详情连续 5 次读取，界面数值与前后读取的 `VmRSS` 一致（33.8–33.9 MiB，`VmSwap` 0），截图时内核回收后显示 31.8 MiB；脚注「内核内存包括被系统换出的部分」折成两行，无遮挡或截断。核对后熄屏。未覆盖：同 test1。

<a id="cleanup-470"></a>
## 4.7.0 清理候选（只对齐 meow）

2027-01-01，本地测试包 test5，未发布。App 4.7.0（112），模块 1.4.0（67，r57，与未发布的 1.3.15 同一待发布修订号）。改动见[更新记录](../CHANGELOG.md)。删除 Go 内核、双内核回退、应用级绕过 TUN（R08）和协议栈选择（C07），DNS 出口只写 `?proxy=`（C06）。网络共享的手机与共享两个 meow 实例、游戏加速兼容（按 UID 走系统路由）和旧 Rust 模块用的 LiveProfile Shell 回退保留。冻结的 1.3.2 恢复入口 `experiments/lightweight/legacy/control.sh` 有哈希固定，按设计保留其中的 Go 处理。

| 检查 | 结果 |
|---|---|
| 构建 | `python3 build.py` 通过。运行包 `a2331459f803cf03`，分离包 `7eb731514a592bd8`，APK 用发布密钥签名（证书 `8c7b06c0539fc7ca`），`b9431e4a14e50ba6`。`bin/meow`（`9bc08af7c14cfe8b`）、`socket-request`、`protection` 与 1.3.15 test4 逐字节相同，`live-profile` 改为 `eab2b984feab0e7d`。运行包内无 `bin/mihomo` |
| 旧配置识别 | 用改动前（`2341641`）编译的 App 类，为 4 个订阅名（含中文、空格和 YAML 特殊字符）各生成 Rust、Go、双内核和 MTU 1360 四种旧输出。新代码把 Rust 旧输出（含 `stack: mips`）认作 App 生成，可热重载、无需 DNS 迁移；Go 与双内核旧输出的 `#` 片段出口判为需要迁移并能改写成 `?proxy=`；MTU 保留 |
| JVM | 本机与 CI 均 48/48。TunSettingsCheck 改为只测 MTU：旧备份与旧状态中的 `stack` 被忽略，重新生成时去掉，`Controller.tunSettings` 不读 `stack`。TunBypassCheck 随功能删除 |
| Python 与 Shell | test_build、test_split、test_dual_core_memory、test_leak_check、test_share_guard、test_share_probe 通过，CI 81 项，跳过 13 项（需要本地已发布 ZIP 的发布包与迁移对照），本机同组只跳过 2 项。manager-receipt、manager-status 通过。control.sh 的 7 个主机套件在 dash、bash 下各自通过；split-dispatch、split-session 在 CI（Linux）通过，macOS 因 BSD sed 和缺少 `/usr/bin/sh` 无法运行 |
| Rust 助手 | 本机 supervisor 69/69、socket-request 3/3；CI live-profile 69/69、supervisor 69/69、socket-request 9/9、protection 7/7 |
| 真机隔离套件 | NX769J 上用 android-supervisor-isolated.py（无 su，私有临时目录和网络命名空间）运行 test5 运行包：real-core、baseline、runtime、integration、lifecycle、hotspot、routes 全部通过，resident-loop 的 disconnect、resume、restart、stop 四个场景均通过。首轮两项失败，都是测试脚本问题：resident-loop 改走 Rust 分支后读取 `FIRST_RULE`、`LAST_RULE`，测试未定义；real-core 的临时配置关闭了 DNS，而 fork 提交 `82dedd64` 起模块试运行要求 `dns.enable: true`（1.3.15 候选已如此，上轮未跑此套件）。临时配置改为只回答 `rcode://refused` 的本地 DNS，并去掉 `stack` |
| CI | [PR #5](https://github.com/givsk983/MinClash/pull/5) 首次运行时 hotspot-guard 在 Ubuntu 的 dash 下失败（该 dash 不设置 `LINENO`，`set -u` 下中止），改为缺省时显示 `?` 后 5 项任务全部通过 |
| 真机升级 | 测试前 App 4.6.12 与运行组件 1.3.15 r57 test4，配置由旧 App 生成并含 `stack: mips`。隔离检查：`rust-profile-compat.sh` 通过，当前真实配置 `-t` 通过。`adb install -r` 装 4.7.0 后数据保留，App 与模块同为 r57，不提示更新。旧配置无外部修改提示，增删一条应用分流两次热重载（`core.pid` 不变），保存后 `stack` 行消失。`ksud module install` 分离包并重启，引导与运行组件均为 1.4.0 r57，`GET /version` 为 v0.34.2，无 `bin/mihomo`，只有一个 meow 进程 |
| 真机界面 | TUN 设置只剩 MTU：1400、1500 均重启 TUN 生效（约 4～6 秒），`GET /configs` 报告相同 MTU，1000、9001 被拒。分流界面、开发中功能和设置搜索没有绕过或协议栈入口，搜索 MTU 能找到 TUN 设置。模块更新说明含 1.4.0 两条。游戏加速兼容入口保留 |
| 真机功能 | 0 panic、0 ERROR，无墓碑。cdnjs、百度各 5/5 HTTP 200，代理与直连域名均解析到 fake-ip。重载复用 4 个阶段均 200 且复用连接（原脚本未改）。增删分流期间 30/30 请求成功、0 次断连。Wi-Fi 关开 5/5 轮、30/30 探针成功，路由就绪后 0.22～0.41 秒恢复。空闲 930 秒 `core.pid` 不变，RSS 43.7→36.6 MB。重启后约 11.2 秒 running，11.5 秒首个请求成功。额度圆环首次提示正常。订阅更新因服务商返回 HTTP 400 未测 |
| 真机补测 | 防泄漏：受保护应用（以其 UID 加 inet 组发请求）运行中 6/6 成功，停 TUN 后立即被拒而 Root 直连正常，启动 TUN 4.2 秒恢复；重启后约 6.6 秒即由早期阻断拦截，TUN 就绪后恢复。首次开启保护时页面误报「模块命令执行失败」（[M23](../KNOWN_ISSUES.md)，test6 已修，见[下节](#cleanup-470-test6)）。严格 DNS：对 8.8.8.8 的 UDP、TCP 53 查询均被接管返回 fake-ip；但域名节点在「允许先查询代理服务器地址」开启后仍无法解析，原因是引导只用 Cloudflare DoH，而该网络直连不到（[P07](../KNOWN_ISSUES.md)，test6 已修，见[下节](#cleanup-470-test6)）。热点（无客户端）：共享代理开启后状态 `active_ipv4`，Wi-Fi 未断开，规则增加并在关热点后还原，0.54 秒恢复本机请求；独立网络共享拉起第二个 meow（`minclash1`），关热点后退出并清理规则。所有设置已恢复原值 |

方案与原始报告在本地 `build/device-test-1.4.0/`（未入库），由 Gemini Neon 执行，两个问题已复核。

未覆盖：订阅更新应用（服务商拒绝刷新）、严格 DNS 的正常解析路径（test6 以 Root 补测，见下节）、蜂窝切换（测试卡只有 IMS，没有可上网的蜂窝网络）、私人出口 DNS（节点全部使用域名地址，私人节点为空）、热点客户端的实际流量（没有第二台设备）、0.x 与双内核模块用户刷入 1.4.0 完整包的真机路径（测试机已是 Rust 分离包）、KernelSU 以外的管理器和其他机型。

<a id="cleanup-470-test6"></a>
### test6：严格 DNS 引导（P07）与保护误报（M23）

2027-01-01，本地测试包 test6，未发布，版本号不变：App 4.7.0（112），模块 1.4.0（67，r57）。meow fork 固定到 [`bd3dc5e8`](https://github.com/givsk983/meow-rs/commit/bd3dc5e8c3b7f098b80c8e900ed78cbd03b33a86)。问题与处理见 [P07](../KNOWN_ISSUES.md)、[M23](../KNOWN_ISSUES.md)。

| 检查 | 结果 |
|---|---|
| 构建 | 运行包 `29446e623154a05f`，分离包 `054e8b43f0fbc09a`，APK `82a93c46a944db55`（证书 `8c7b06c0539fc7ca`）。`bin/meow` 改为 `e8eab1f542571491`，`socket-request` 不变。模块更新说明里新增的一条在 test6 之后加入，只改 App 内文字 |
| fork 测试 | `module_trial` 新增 3 项：只保留直连、IP 形式的加密上游；节点域名 DNS 优先、常规 DNS 兜底、最多 4 个；与 Cloudflare 合并去重。在真机上运行 meow-config 测试：`module_trial` 6/6，全量 941/942，唯一失败的 `ech_dns::ipv6_named_zone_id_does_not_get_rejected` 在 Android 上取不存在的 `lo0`，与本修复无关 |
| JVM | 49/49。新增 RuntimeLockCheck（App 解析运行组件时短暂等锁、仍忙时报 `MINCLASH_BUSY`），本机没有 `flock` 时跳过，在 CI 运行 |
| Python 与 Shell | Python 81 项通过（本机跳过 2 项），manager-receipt 通过，fork 源码与共享文件校验通过。新增 split-watch-check.sh：本机借 `stat` 兼容层 4/4 通过，对改动前的 deploy.sh 失败。split-dispatch-check.sh 新增等锁与报忙。这两个套件与 split-session 一起在 CI（Linux）运行 |
| 真机隔离套件 | test6 运行包：real-core、baseline、runtime、integration、lifecycle、hotspot、routes 全部通过 |
| 真机升级 | 自 test5 安装：`adb install -r` 装 App，`ksud module install` 分离包并重启。开机后 running，`update_phase=confirmed`，运行组件 r57，运行中的 meow 为 test6 哈希 |
| M23 | 以 Root 重放 App 的保护提交（沿用已保存策略，不改设置），每轮按 App 的方式等到 running 后读取节点组 25 次，同时每 100 毫秒采样共享锁和看门狗。test5：6 轮中 2 轮看门狗在重启窗口内启动，保护命令结束后独占锁约 1.3～1.5 秒，其间状态已变为 running，共享锁各失败 7 次。test6：6 轮中 2 轮看门狗启动，均在守护进程恢复时退出，共享锁失败 0 次，探针 150/150 成功，策略摘要不变。以 SIGKILL 结束守护进程，看门狗 6.1 秒后恢复 running |
| P07 | 订阅 64 个节点均为域名，节点域名 DNS 为 223.5.5.5 与 1.1.1.1 的 DoH。以 Root 提交只含严格 DNS 的策略（无受保护应用，DNS 代理为主选择组）。开引导：主选择组测速 3/3 成功（约 90 毫秒），`/dns/query` 200（170 毫秒），切换后内核日志 0 次 DNS 超时。关引导：测速 3/3 约 60 毫秒返回 503，`/dns/query` 500，不回退直连。恢复原策略后摘要与测试前一致，20 个选择组仍指向节点 |

| 界面复测 | 经 App 界面操作，受保护应用为一个第三方测试应用。保护：开启 1 次、切换出口并换回 3 次，均停在「保护已就绪」，0 次误报，保护中代理、直连 6/6 成功。停 TUN 后代理、直连均被拒（0 泄漏），但每次约 7.3 秒才失败（原因见 [P08 取证](#p08-probe)）；点「启动 TUN」4.3 秒后恢复。严格 DNS：关引导时 4/4 约 10 毫秒失败；开引导后 6/6 成功，说明文字与新版一致，对 8.8.8.8 的普通 DNS 查询返回 fake-ip。停 TUN 期间系统缓存的真实地址，要到缓存过期后才回到 fake-ip（与 [N01](../KNOWN_ISSUES.md) 的缓存现象相同）。设置逐项恢复，策略摘要与测试前一致 |

未覆盖：Cloudflare 可达的网络；配置中没有 IP 形式加密 DNS 的订阅。审查后的修正见 [test7](#cleanup-470-test7)。

<a id="cleanup-470-test7"></a>
### test7：审查后的修正

2027-01-01，本地测试包 test7，未发布，版本号不变。Neon 审查 test6 的改动后提出的问题都已修正（详情见 [P07](../KNOWN_ISSUES.md)、[M23](../KNOWN_ISSUES.md)）：

- 配置里带 `#代理名` 的加密 DNS 原应经代理查询，引导却会直连它。现在除 `#DIRECT` 外，带 `#` 标记的上游一律不用。私有、运营商共享（100.64/10）和测试网段地址也不用。
- 看门狗看到守护进程在运行就退出，会跳过正在切换或验证的运行组件更新。现在只在 `stable`、`confirmed`、`rollback`、`prepared` 阶段才提前退出。
- 恢复节点选择经引导的 `control.sh api` 取共享锁。旧引导不等锁，原来只重试 1 秒不够，现在最多试 4 次，间隔 1 秒。
- 等锁改为每 0.2 秒一次，共 12 次。切换中、验证中的引导命令返回 `MINCLASH_BUSY`。

meow fork 固定到 [`30529ff4`](https://github.com/givsk983/meow-rs/commit/30529ff4689a498d173f0fb6284368c3b7c0d636)。

| 检查 | 结果 |
|---|---|
| 构建 | 运行包 `9c71ebc81b93fd88`，分离包 `24506ad687e55ce7`，APK `8f868fc799522dd4`（证书 `8c7b06c0539fc7ca`）。运行包相比 test6 只换了 `bin/meow`（`1227130693e5e98a`）。分离包里的 deploy.sh、control.sh 和 App 内的模块更新说明与提交内容一致 |
| fork 测试 | 在真机上运行 `module_trial` 6/6。新增用例覆盖 `#PROXY`、`#节点选择`、`#REJECT`、`#doh.pub`，以及 192.168、10、172.16、100.64、fd00 等地址，这些都不进引导 |
| JVM 与主机测试 | JVM 49/49，Python 81 项通过（本机跳过 2 项），manager-receipt 通过，fork 源码校验在 `30529ff4` 通过。split-watch-check.sh 扩展到 6 项（新增切换中、验证中仍会继续处理，以及进程状态缺失、僵尸进程），本机借 `stat` 兼容层 6/6，在手机 mksh 下 6/6。split-dispatch-check.sh 新增切换中报忙、解析运行目录报忙。RuntimeLockCheck 改用 `flock -o` |
| 真机隔离套件 | test7 运行包：real-core、baseline、runtime、integration、lifecycle、hotspot、routes 全部通过，日志无设备标识 |
| 真机升级 | 自 test6 安装：`adb install -r` 装 App，`ksud module install` 分离包并重启。开机后 running，`update_phase=confirmed`，运行中的 meow 为 test7 哈希 |
| M23 | 与 test6 相同的重放：6 轮中 2 轮看门狗在重启窗口内启动，共享锁失败 0 次，探针 150/150 成功。以 SIGKILL 结束守护进程，看门狗 7.3 秒后恢复 running |
| P07 | 与 test6 相同的策略。开引导：测速 3/3 成功（90～120 毫秒），`/dns/query` 200（160～170 毫秒），0 次 DNS 超时。关引导：约 60 毫秒返回 503，`/dns/query` 500。恢复后策略摘要与测试前一致 |

未覆盖：断网时中断的运行组件更新能否由看门狗接着完成，只有主机测试，未在真机上验证；test7 的界面复测；Cloudflare 可达的网络；配置中没有 IP 形式加密 DNS 的订阅。看门狗的改动在引导中，旧引导用户需在 Root 管理器刷入完整包并重启才会生效。

<a id="cleanup-470-test8"></a>
### test8：停 TUN 后快速失败（P08）

2027-01-01，本地测试包 test8，未发布，版本号不变。防泄漏规则对 TCP 改回重置，UDP 等仍回 ICMP；严格 DNS 对 TCP 53、853 的拒绝同样处理（[P08](../KNOWN_ISSUES.md)）。取证过程见[下节](#p08-probe)。

| 检查 | 结果 |
|---|---|
| 构建 | 运行包 `0aed41bb9b850584`，分离包 `eae92110aa24475c`，APK `7d20bb2f1e50e519`（证书 `8c7b06c0539fc7ca`）。运行包相比 test7 只换了 `bin/protection`（`e2fed5656d478e67`），分离包另换了引导里同一份 `bootstrap/protection` 及校验文件。模块更新说明在 test8 之后又改了一处文字，只改 App 内文字 |
| 主机测试 | protection crate 9/9（新增规则顺序、全新 HOLD 追加顺序和复用判断），JVM 49/49 |
| 真机升级 | 自 test7 安装：`adb install -r` 装 App，`ksud module install` 分离包并重启。开机后 running，`update_phase=confirmed`，运行组件里的 `protection` 为 test8 哈希 |
| 规则 | 保护一个测试应用后，IPv4、IPv6 运行规则各 2 条：先是 `! -o minclash0 -p tcp … --reject-with tcp-reset`，再是同一 UID 的普通拒绝。再开严格 DNS：TCP 853、TCP 53（不经 TUN）为重置，UDP 853、53 仍为 ICMP，共 6 条；保护就绪三项均为真 |
| P08 复测 | 与 test7 取证相同的步骤和域名列表。停 TUN 后：IPv4 地址 1.8 毫秒、IPv6 地址 1.2～1.4 毫秒被拒（test7 为 1.0 秒）；访问过的域名 5.18 秒（test7 为 7.24 秒），20 秒后命中缓存时 6 毫秒；新域名 5.03～5.23 秒（test7 为 5.05～13.3 秒），连接阶段均不超过 45 毫秒，余下是系统 DNS 等 IPv6 服务器超时，Root 解析同样约 5.1～5.2 秒。TUN 运行和重新启动后受保护应用经代理正常 |
| 严格 DNS | 以 Root 连接 TCP 853：IPv4 2.6 毫秒，两个 IPv6 地址 1.3～1.6 毫秒被拒（test7 同条件 0.9 毫秒与 1.01～1.03 秒）。受保护应用经代理 204，新域名解析为 fake-ip |
| 开机早期阻断 | 开启严格 DNS 并保护测试应用后重启，开机 6.9 秒起即可观察：HOLD 共 6 条，第一条 UID 规则为 TCP 重置；受保护应用的 IPv4、IPv6 连接均在 10 毫秒内被拒。约 16 秒装好运行规则，约 18 秒撤下 HOLD（这次内核没有自动启动，见下一行） |
| 重启 | 只保护应用（不开严格 DNS）重启：17.8 秒 running。开启严格 DNS 重启：内核没有自动启动，test8 两次、换回 test7 一次均如此，手动启动正常，记为 [P09](../KNOWN_ISSUES.md)，与本次规则改动无关 |
| 真机隔离套件 | test8 运行包：real-core、baseline、runtime、integration、lifecycle、hotspot、routes 全部通过，日志无设备标识 |
| 恢复 | 恢复原策略，摘要 `79eaa7ad51d0`，无残留规则，临时文件已删除 |

未覆盖：其他机型与网络；只在 App 内更新运行组件（开机早期阻断仍用引导里的旧规则）；经界面复测。

<a id="cleanup-470-test9"></a>
### test9：按审查调整 HOLD 插入顺序（P08）

2027-01-01，本地测试包 test9，未发布，版本号不变。Neon 审查 test8 后，HOLD 改为先补齐缺失的普通拒绝、再补重置，都按倒序插到链首（[P08](../KNOWN_ISSUES.md)）。

| 检查 | 结果 |
|---|---|
| 构建 | 运行包 `f4163821c6452acf`，分离包 `643e47de284466a6`，APK `5c81d57962a6d718`（证书 `8c7b06c0539fc7ca`）。相比 test8 只换了 `protection`（`5b753e97f9a21af9`，运行组件与引导两份相同）及校验文件 |
| 主机测试 | protection crate 11/11。新增的模拟 iptables 用例覆盖 HOLD 加启用全流程、旧版 HOLD 升级、重置装不上时的兜底，后两项对 test8 的实现失败 |
| 真机升级 | 自 test8：`adb install -r` 装 App，`ksud module install` 分离包并重启，开机后 running、`update_phase=confirmed`，两份 `protection` 均为 test9 哈希 |
| P08 复测 | 保护一个测试应用，运行规则顺序同 test8。停 TUN 后 IPv4、IPv6 地址均约 0.8 毫秒被拒；域名 5.11～5.13 秒，余下是系统 DNS 等 IPv6 服务器超时，Root 解析同样约 5.2 秒。TUN 运行和重新启动后受保护应用经代理正常 |
| 开机早期阻断 | 只保护应用时重启：开机 6.8 秒即可观察，IPv4、IPv6 的 HOLD 均为重置在前、普通拒绝在后，其间受保护应用 0.6 毫秒被拒；15.8 秒装好运行规则，16.5 秒撤下 HOLD，18.3 秒 running。启动时 HOLD 短暂重新挂上，28 秒时已撤下，受保护应用经代理 204 |
| 严格 DNS | 运行规则 6 条，顺序同 test8，保护就绪三项均为真。TCP 853 的 IPv4、IPv6 连接 0.7～1.0 毫秒被拒，受保护应用经代理 204，新域名解析为 fake-ip。未在严格 DNS 下重启（[P09](../KNOWN_ISSUES.md)） |
| 真机隔离套件 | test9 运行包：real-core、baseline、runtime、integration、lifecycle、hotspot、routes 全部通过，日志无设备标识 |
| 恢复 | 恢复原策略，摘要 `79eaa7ad51d0`，无残留规则，临时文件已删除 |

<a id="cleanup-470-test10"></a>
### test10：开机恢复保护重试（P09）

2027-01-01，本地测试包 test10，未发布，版本号不变。运行组件 `boot` 恢复防泄漏规则失败时重试，最多 10 次、间隔 1 秒，每次先重新挂上 HOLD；原因与取证见[下节](#p09-diag)和 [P09](../KNOWN_ISSUES.md)。

| 检查 | 结果 |
|---|---|
| 构建 | 运行包 `04c38447cac9ff22`，分离包 `fbc7dfd321e8ef37`，APK `58e26e0873deeb49`（证书 `8c7b06c0539fc7ca`）。运行包相比 test9 只改了 `control.sh`、`protection.sh` 及校验文件，`protection` 与引导副本均不变（`5b753e97f9a21af9`）；引导 `service.sh` 与 test9 相同，不含诊断代码。模块更新说明在 test10 之后加了一句，只改 App 内文字 |
| 主机测试 | protection-lifecycle-check.sh 在 dash、bash 下通过：一次成功不写日志；前两次失败、第三次成功并记日志；HOLD 或启用持续失败时重试 10 次、每次之间等待并报告原错误。hotspot-guard-check.sh 补上新函数的桩。control.sh 的 7 个主机套件在 dash、bash 下通过，Python 81 项通过（本机跳过 2 项）；split-dispatch、split-session、split-watch 在 macOS 上改动前后同样失败（BSD sed、`/usr/bin/sh`），在 CI（Linux）运行 |
| 真机升级 | 自 test10-diag：`adb install -r` 装 App，`ksud module install` 分离包并重启，引导换回正式的 `service.sh` |
| 严格 DNS 重启 | 严格 DNS 加保护一个测试应用，重启 4 次。安装后的第一次开机由引导以 `start` 启动新运行组件，不经 `boot`，当时 `start` 只恢复一次保护，恰好没撞上（Neon 审查指出，test11 修正）；其余 3 次模块日志均为第 1 次「protection firewall has lost priority or is held」、约 2 秒后第 2 次成功。4 次都在开机 20.2～22.3 秒 running，`supervised-boot` 为本次开机，IPv4、IPv6 的 OUTPUT 均为保护锚点在最前、HOLD 已撤、运行规则 6 条，`protection-degraded` 不存在 |
| 只保护应用重启 | 1 次：第 1 次同样失败、第 2 次成功，23.5 秒 running，运行规则 2 条 |
| 关闭保护重启 | 恢复原策略（无受保护应用）后 1 次：17.6 秒 running，无保护规则 |
| P08 | 严格 DNS 加保护时停 TUN，受保护应用的 IPv4、IPv6 地址 1.2～1.5 毫秒被拒，重新启动 4.6 秒 running |
| 厂商链 | `zte_fw_o` 只跳到按应用限制联网的两条链（当时为空），`zte_fw_gms` 只有 RETURN，`oem_out` 只跳到一条空链，没有放行规则 |
| 真机隔离套件 | test10 运行包：real-core、baseline、runtime、integration、lifecycle、hotspot、routes 全部通过，日志无设备标识 |
| 恢复 | 恢复原策略，摘要 `79eaa7ad51d0`，无残留规则，诊断文件与临时文件已删除 |

未覆盖：其他机型的厂商防火墙；只在 App 内更新运行组件后重启（改动在运行组件，预期同样生效）；经界面复测。

<a id="cleanup-470-test11"></a>
### test11：按审查只重试竞态（P09）

2027-01-01，本地测试包 test11，未发布，版本号不变。Neon 审查 test10 后：只重试三种防火墙竞态错误，其他错误第一次就失败；输掉竞态后立即把 HOLD 放回最前；运行组件的 `start` 与 `boot` 共用同一重试（[P09](../KNOWN_ISSUES.md)）。

| 检查 | 结果 |
|---|---|
| 构建 | 运行包 `7a1d0b001e196fa3`，分离包 `fb6b837eaa31f626`，APK `b051d053260288b4`（证书 `8c7b06c0539fc7ca`）。运行包相比 test10 只改了 `control.sh`、`protection.sh` 及校验文件，引导不变 |
| 主机测试 | protection-lifecycle-check.sh、hotspot-guard-check.sh 在 dash、bash 下通过，新增用例见 [P09](../KNOWN_ISSUES.md)。在临时副本里逐一试了 7 种错误改法（重试所有错误、不补挂 HOLD、`start` 只试一次、不丢弃标准输出、等待 60 秒、11 次、`boot` 失败后继续），都被测试发现。control.sh 的 7 个主机套件在 dash、bash 下通过，Python 81 项通过（本机跳过 2 项） |
| 刷包后首次开机 | 先开严格 DNS 加保护一个测试应用，再 `adb install -r` 装 App、`ksud module install` 分离包并重启。首次开机经 `start` 一次成功，23.4 秒 running，之后 `phase=confirmed`，运行组件为 test11，没有回滚 |
| 严格 DNS 重启 | 再重启 3 次：第 1 次两次报「protection firewall has lost priority or is held」、一次报「protection HOLD must precede activation」，均约 2 秒后第 2 次成功；20.3～21.4 秒 running，`supervised-boot` 为本次开机，运行规则 6 条，HOLD 已撤 |
| 手动启动竞态 | 停 TUN 后新建一条空的测试链，每 0.2 秒把它插到 OUTPUT 最前、共 10 次，其间启动 TUN：模块日志第 1 次优先级检查失败、第 2 次成功，启动 3.1 秒返回。之后测试链全部删除，保护就绪三项均为真 |
| 永久错误 | 严格 DNS 下临时把私人 DNS 默认模式改为自动后启动：第一次就失败，报私人 DNS 冲突和原提示，无重试行，整条命令 2.3 秒；其间受保护应用 1.2 毫秒被拒。改回原值后启动正常 |
| 关闭保护重启 | 恢复原策略后 1 次：18.4 秒 running，无保护规则，`phase=confirmed` |
| 真机隔离套件 | test11 运行包：real-core、baseline、runtime、integration、lifecycle、hotspot、routes 全部通过，日志无设备标识 |
| 恢复 | 恢复原策略，摘要 `79eaa7ad51d0`，私人 DNS 设置与测试前相同，无残留规则和测试链，临时文件已删除 |

未覆盖：刷包后首次开机撞上竞态（这次没撞上，只有主机测试）；其他机型的厂商防火墙；经界面复测。

<a id="cleanup-470-test12"></a>
### test12：开机失败写入模块日志

2027-01-01，本地测试包 test12，未发布，版本号不变。引导 `service.sh` 把开机的 `run takeover`、第二次开机早期阻断和 `run boot` 包在 `step` 里：失败时把命令、退出码和错误输出的最后 20 行写入模块日志，成功时不写，开机流程不变（[P09](../KNOWN_ISSUES.md) 剩余风险）。

| 检查 | 结果 |
|---|---|
| 构建 | 运行包与 test11 逐字节相同（`7a1d0b001e196fa3`），分离包 `391d90194b02dac5`，APK `3f38ff848579f2ed`（证书 `8c7b06c0539fc7ca`）。只改了引导 `service.sh` 及校验文件 |
| 主机测试 | 新增 split-service-check.sh（CI 用 bash）：成功不写日志、标准输出不变；失败记下命令、退出码和错误末尾，退出码原样返回；长错误只留最后 20 行；`set -e` 下失败仍会停。不写日志、吞掉退出码、不截断这 3 种错误改法都会让它失败 |
| 正常开机 | 原策略下刷入重启：18.9 秒 running，`phase=confirmed`，模块日志无「Boot step」行，临时错误文件已删 |
| 开机失败 | 严格 DNS 加保护一个测试应用，并打开系统私人 DNS（`private_dns_mode` 改为自动）后重启：模块日志记下「Could not restore the application protection: 严格 DNS 需要先在系统设置中关闭私人 DNS。」和「Boot step "run boot" failed (exit 1): 严格 DNS 需要先在系统设置中关闭私人 DNS。 无法恢复防泄漏规则。」，只试一次；TUN 未启动，HOLD 6 条，受保护应用 0.8 毫秒被拒。先试的 `private_dns_default_mode` 开机时被系统改回关闭，没有造成冲突，那次开机撞上竞态、第 2 次成功 |
| 恢复 | 删除 `private_dns_mode`（回到未设置），启动 TUN，恢复原策略 |

删除私人 DNS 设置后立即启动，第一次报「操作进行中」，记为 [M24](../KNOWN_ISSUES.md)，见 [test13](#cleanup-470-test13)。

<a id="cleanup-470-test13"></a>
### test13：启动等锁（M24）

2027-01-01，本地测试包 test13，未发布，版本号不变。运行组件的 `start` 与 `boot`、`stop` 一样，模块动作锁被占时最多等约 3 秒（[M24](../KNOWN_ISSUES.md)）。

| 检查 | 结果 |
|---|---|
| 构建 | 运行包 `82664a9fd092625c`，分离包 `bd114367c6e53f9e`，APK `50329bf2c2a6a697`（证书 `8c7b06c0539fc7ca`）。运行包相比 test12 只改了 `control.sh` 及校验文件，引导 `service.sh` 与 test12 相同。模块更新说明里 M24 和开机失败日志两处文字在 test13 之后加入，只改 App 内文字 |
| 主机测试 | hotspot-guard-check.sh 新增：`start` 等锁，锁一直被占时报原提示、不启动；对 test12 的 control.sh 失败。control.sh 的 7 个主机套件在 dash、bash 下通过，split-service 通过 |
| 复现（test12） | 严格 DNS 加保护一个测试应用，TUN 停止时打开私人 DNS，8 秒后保护降级；删除设置后立即以 Root 启动：第一次「Another MinClash operation is in progress or flock is unavailable.」，1 秒后第二次成功 |
| 复测（test13） | 同样步骤 3 轮，第一次启动均成功，随后 running |
| 刷包后首次开机 | 保持严格 DNS 加保护刷入 test13：23.1 秒 running，`phase=confirmed`，运行组件为 test13 |
| 关闭保护重启 | 恢复原策略后 1 次：18.3 秒 running，无保护规则 |
| 真机隔离套件 | test13 运行包：real-core、baseline、runtime、integration、lifecycle、hotspot、routes 全部通过，日志无设备标识 |
| 恢复 | 恢复原策略，摘要 `79eaa7ad51d0`，私人 DNS 设置与测试前相同（未设置，默认关闭），无残留规则，临时文件已删除 |

未覆盖：看门狗修复超过 3 秒的情况。经界面复测见下节。

<a id="cleanup-470-test13-ui"></a>
### test13 界面回归

2027-01-01，Neon 在同一台手机上按方案经 App 界面操作 test13（方案与原始报告在本地 `build/device-test-1.4.0/test13/`，未入库）。受保护的是一个第三方测试应用，以其 UID 加 inet 组发请求。

| 检查 | 结果 |
|---|---|
| 版本与说明 | 模块 1.4.0 r57，内核「Rust 内核 · meow-rs」，不提示更新或重装。模块更新说明含 P07、M23、P08、P09 的内容；M24 一句是在 test13 之后加入的，这个包里没有 |
| 保护开启与切换（M23） | 开启 1 次、切换出口往返 6 次，均停在「保护已就绪」，0 次误报；受保护应用访问两个地址各 3/3 成功，运行规则各 2 条 |
| 停 TUN（P08） | 受保护应用 IPv4 地址 0.74 毫秒、IPv6 地址 0.99 毫秒、域名 5.19 秒失败（退出码 7），0 泄漏；Root 直连成功。点启动 3.1 秒 running，3.8 秒受保护应用恢复 |
| 开启保护重启（P09） | 只保护应用重启 2 次、严格 DNS 重启 1 次，均自动 running（18.4～20.4 秒），其中 2 次模块日志为第 1 次失败、第 2 次成功 |
| 严格 DNS（P07） | 开启严格 DNS 和「允许先查询代理服务器地址」后无「未就绪」，主选择组测速 3/3 成功（86～101 毫秒），运行规则各 6 条；关闭后仍「保护已就绪」 |
| 私人 DNS 冲突后启动（M24） | 3 轮：冲突时页面提示「严格 DNS 未就绪 · 请关闭系统『私人 DNS』」，受保护应用被拦；删除设置后立即点启动，3/3 一次成功（5.5～6.4 秒 running），0 次「另一项模块操作仍在进行」 |
| 日常操作 | 切换节点并换回、按应用分流增删两次热更新（`core.pid` 不变）、连续停启 TUN 3 轮（停 0.9～1.2 秒，启动 3.1～3.4 秒 running），均无错误提示 |
| 订阅更新 | 服务商返回 HTTP 400，页面如实提示，不计失败 |
| 恢复 | 保护关闭、受保护应用为 0、开发中功能关闭，策略摘要 `79eaa7ad51d0`，私人 DNS 未设置、默认关闭，无残留规则和临时文件，TUN 运行 |

未覆盖：从 4.6.12 升级（测试机已是 4.7.0，降级需卸载，test5 已测）；其他机型。

<a id="p09-diag"></a>
### P09：开启保护后重启，TUN 没有自动启动

2027-01-01，同一台手机。诊断包 test10-diag：运行包与 test9 相同（`f4163821c6452acf`），分离包 `547d1e1fa04ea289`、APK `f5fb2ef73376c889` 只在引导 `service.sh` 里加了记录，把开机 `run boot` 前后的状态、`protection-degraded`、私人 DNS 设置、OUTPUT 链前几条跳转、HOLD 与运行规则条数，以及 `run boot` 的错误输出和退出码写入单独的诊断文件，不改流程。测完刷入 test10 替换，诊断文件已删除。

| 时点（开机后） | 记录 |
|---|---|
| 约 13.5 秒，`run boot` 前 | 状态 `waiting_network`（上次关机时写下），`protection-degraded` 存在，私人 DNS 关闭。OUTPUT：HOLD、`zte_fw_gms`、HOLD（HOLD 跳转出现两次）；HOLD 6 条，运行规则 0 条 |
| `run boot` | 错误输出「protection firewall has lost priority or is held」「无法恢复防泄漏规则。」，退出码 1 |
| 约 16.5 秒，`run boot` 后 | IPv4 OUTPUT：`zte_fw_o`、HOLD、保护锚点；IPv6 OUTPUT：`zte_fw_o`、保护锚点、HOLD。HOLD 与运行规则各 6 条，`supervised-boot` 为空，内核未启动 |
| 对照：关闭保护重启 | `run boot` 退出码 0，15.4 秒进入启动 |

<a id="p08-probe"></a>
### P08：停 TUN 后受保护应用失败偏慢

2027-01-01，同一台手机，test7 运行组件。以 Root 提交只保护一个第三方测试应用的策略（不开严格 DNS），以该应用的 UID 加 inet 组运行 curl。每个阶段各测一次，域名每次用未访问过的，同时以 Root 解析作对照。测完恢复原策略，摘要与测试前一致，无残留规则，临时文件已删除。

| 阶段 | IPv4 地址 | IPv6 地址 | 访问过的域名 | 新域名 | Root 解析新域名 |
|---|---|---|---|---|---|
| TUN 运行 | 0.41 秒成功 | 经 TUN，TLS 失败（IPv6 上游问题，与阻断无关） | 0.52 秒成功 | 0.41 秒成功 | 6 毫秒 |
| 停 TUN 后立即 | 2 毫秒被拒 | 1.01 秒被拒 | 解析 5.19 秒，共 7.24 秒被拒 | 解析 5.09 秒，共 13.3 秒被拒 | 5.24 秒 |
| 停 TUN 20 秒后 | 2 毫秒被拒 | 1.02 秒被拒 | 解析 5.36 秒，共 7.39 秒被拒 | 解析 5.23 秒，共 9.3 秒被拒 | 5.10 秒 |
| 重新启动 TUN | 0.42 秒成功 | 同运行时 | 0.83 秒成功 | 1.21 秒成功 | 6 毫秒 |

系统解析器的 Wi-Fi DNS 统计：IPv6 服务器 64 次中 19 次超时，IPv4 服务器 38 次全部成功，单次超时 5 秒。

拒绝方式对照：以不属于任何应用的临时 UID 在 OUTPUT 首位加规则，测完删除，OUTPUT 链与测试前一致。

| 规则 | IPv6 三次 | IPv4 两次 | 内核计数 |
|---|---|---|---|
| `-j REJECT`（ICMP 端口不可达） | 1.03、1.00、1.01 秒 | 1.5、2.0 毫秒 | 每次 `LockDroppedIcmps` 加 1，IPv6 每次 `TCPSynRetrans` 加 1 |
| TCP 用 `--reject-with tcp-reset`，其他用 ICMP | 2.1、2.1、1.5 毫秒 | 1.2、1.9 毫秒 | 无丢弃、无重发 |

结论见 [P08](../KNOWN_ISSUES.md)。UDP 对照所用的 `nc` 未能退出，被手动结束，未得到结果。

<a id="release-4612"></a>
## 4.6.12 发布包复核

2026-12-31 发布。APK 即同机验收的 test3 构建：`python3 build.py --release --module-zip` 内嵌 4.6.11 发布的 1.3.14 分离包，未重新编译 Rust。io.minclash.app、4.6.12（111），签名证书与项目发布证书一致。test3 之后只改了文档。模块分离包、运行包和 meow-rs 源码与 4.6.11 的发布附件逐字节一致。

| 文件 | SHA-256 前 16 位 |
|---|---|
| MinClash.apk | `5aeb6ea493e5644c` |
| 1.3.14（66，r56）分离包 | `7058c56d78d13037` |
| 1.3.14 运行包 | `c6a8514e9c830785` |
| meow-rs 0.30.0 补丁后源码 | `26a41c27455a6f6c` |

App 部分（M21）的主机检查与真机验收见 [M21](#split-m21)。1.3.14 引导修复（M10、M20）的验证范围与 4.6.11 相同，仍未在旧版 KernelSU 真机上验证。

<a id="release-4611"></a>
## 4.6.11 预发布包复核

2026-12-31，`python3 build.py --release` 构建，与 4.6.10 相同，复用 4.6.9 发布包中的 `bin/meow`、`libc++_shared.so` 和许可证（meow-rs 源码、补丁和辅助程序自 4.6.9 起未改）。APK 为 io.minclash.app、4.6.11（110），签名证书与项目发布证书一致。内嵌完整模块与独立分离包一致，内层运行组件与独立运行包一致，描述均为 1.3.14（66，r56）。与 1.3.13 相比，分离包改动为 `deploy.sh`、`paths.sh`、描述、摘要和内层运行包，`paths.sh` 与 `production-paths.sh` 一致；运行包只改了描述和摘要，`bin/meow` 逐字节相同。APK 内的安装脚本和状态脚本含本轮镜像时间核对。源码归档与 1.3.12、1.3.13 逐字节相同，仅改名。完整摘要见发布附件 `SHA256SUMS-4.6.11.txt`。

| 文件 | SHA-256 前 16 位 |
|---|---|
| MinClash.apk | `b78127c75b09c4f3` |
| 1.3.14（66，r56）分离包 | `7058c56d78d13037` |
| 1.3.14 运行包 | `c6a8514e9c830785` |
| meow-rs 0.30.0 补丁后源码 | `26a41c27455a6f6c` |

[split-install-check.py](split-install-check.py) 对发布分离包 31 项全部通过，含 1.3.3–1.3.13 每个发布包的未重启再装和占位或丢失目录重装。以下主机检查最初在本地测试包上完成：测试包按 4.6.10 发布的 1.3.13 分离包，替换本树引导脚本和 1.3.14 描述后重算清单（SHA-256 `49da2434454e62b5`），不可发布。

- **已发布清单（M10 复发）**：从 GitHub 下载 4.6.0–4.6.10 的分离包，与各版 SHA256SUMS 核对一致，从中取 1.3.10–1.3.13 的模块描述摘要、运行包摘要和内层 `runtime.sha256` 摘要补入。[split-install-check.py](split-install-check.py) 对 1.3.3–1.3.13 每个发布包新增“首次安装未重启再装”，并把占位和丢失目录重装扩到全部发布包，1.3.14 测试包全部通过。同脚本对 1.3.13 发布包：未重启再装 1.3.10–1.3.12 时报 “Legacy files do not match a supported release”，占位目录重装报 A03。`python -m unittest tests.test_split tests.test_build` 46 项通过、2 项因缺少 4.5.x 历史整包跳过，发布清单检查覆盖 4.6.0–4.6.10。
- **镜像时间核对（M20）**：见 [M20](#m20-image-receipt)。
- Java 检查：ModuleStatusCheck、ModuleReleaseNotesCheck、ModuleUpdatePlanCheck、UpgradePreflightCheck、ShareCheck、RuntimeTaskCheck 通过。SplitPayloadCheck 未运行。

未做真机测试。

## 4.6.10 预发布包复核

2026-12-31，`python3 build.py --release` 构建。本机缺少可用的 Android CMake 交叉编译环境，boring-sys 无法编译，因此先确认 meow-rs 源码、补丁和辅助程序自 4.6.9 起未改动，再复用 4.6.9 发布包中的 `bin/meow`、`libc++_shared.so` 和许可证（对照 `SHA256SUMS-4.6.9.txt` 校验），其余部分照常构建。APK 为 io.minclash.app、4.6.10（109），签名证书与项目发布证书一致。内嵌完整模块与独立分离包一致，内层运行组件与独立运行包一致，模块描述与运行描述均为 1.3.13（65，r55）。与 1.3.12 相比，运行包只改了描述和摘要。分离包改动为引导、`deploy.sh`、`paths.sh`、`control.sh`、描述、摘要和内层运行包。源码归档与 1.3.12 逐字节相同，仅改名。完整摘要见发布附件 `SHA256SUMS-4.6.10.txt`。

| 文件 | SHA-256 前 16 位 |
|---|---|
| MinClash.apk | `5251f169be58e74b` |
| 1.3.13（65，r55）分离包 | `8139604e4c34f406` |
| 1.3.13 运行包 | `3e4ab3868507ee99` |
| meow-rs 0.30.0 补丁后源码 | `26a41c27455a6f6c` |

主机检查：[manager-receipt-check.py](manager-receipt-check.py) 12/12、[manager-status-check.py](manager-status-check.py) 13/13（bash、/bin/sh、dash），ModuleStatusCheck、ModuleReleaseNotesCheck、ModuleUpdatePlanCheck、UpgradePreflightCheck、ShareCheck、RuntimeTaskCheck 通过。Python 单测 46 项通过、6 项因缺少历史模块跳过。[split-install-check.py](split-install-check.py) 对发布分离包全部通过，含镜像自检。SplitPayloadCheck 未运行。**未做任何真机测试**，包括镜像模式设备、新版 KernelSU、Magisk 和 APatch 回归，mksh 和 BusyBox 也未测试，见 [M20](#m20-image-receipt)。

## 4.6.9 发布包复核

2026-12-30，使用 `python3 build.py --release` 构建。APK 为 io.minclash.app、4.6.9（108），签名证书与项目发布证书一致。内嵌完整模块、独立分离包、运行组件、内置更新记录和补丁后源码归档相互核对一致。完整摘要见发布附件 `SHA256SUMS-4.6.9.txt`。运行包与下文共享功能真机测试所用的 `a81d0aca4ae8b33d` 逐字节相同。

| 文件 | SHA-256 前 16 位 |
|---|---|
| MinClash.apk | `30d750c5f102e606` |
| 1.3.12（64，r54）分离包 | `163d4a1e4d5ce9fe` |
| 1.3.12 运行包 | `a81d0aca4ae8b33d` |
| meow-rs 0.30.0 补丁后源码 | `26a41c27455a6f6c` |

主机 Java 检查 51/51 通过。Python 单测 85 项中 79 项通过，6 项因缺少历史模块跳过。hotspot-guard、protection-lifecycle 和 hotspot-forwarding 检查通过。hotspot-sharing-check.sh 依赖 macOS 自带 Bash 不支持的 `coproc`，本轮未运行。

**升级测试**　NX769J，引导 1.3.10。先装回官方 4.6.8 和官方运行包 r53，再覆盖安装本次 APK，在弹窗中点「更新并生效」。App 自动准备并切换到 r54，状态 confirmed，无需重启。更新前共享页面提示组件不支持。升级前后订阅、规则数据和本机配置文件不变，手机可联网。随后导入文件、开关独立共享，以及开关热点阻断均正常，关闭后规则清除，本机内核未更换。没有客户端接入。未测量切换时的断网时长，也未测试在 Root 管理器中刷入完整包及首次安装。

## 4.6.8 发布包复核

2026-12-29，使用 `python3 build.py --release` 构建。APK 为 io.minclash.app、4.6.8（107），v3 签名证书 SHA-256 与项目发布证书一致。内嵌完整模块与独立分离包一致，内层运行组件与独立运行包一致。验证引导和运行组件清单、ARM64 架构、内置更新记录及补丁后源码归档。完整摘要见发布附件 `SHA256SUMS-4.6.8.txt`。

| 文件 | SHA-256 前 16 位 |
|---|---|
| MinClash.apk | `17caac28eb4cc1db` |
| 1.3.11（63，r53）分离包 | `ba741ae0f49e14e0` |
| 1.3.11 运行包 | `8a9ec3471732bfec` |
| meow-rs 0.30.0 补丁后源码 | `939614bd239776db` |

补齐 4.5.5–4.5.7、4.5.9 和 4.6.0–4.6.3 历史模块后，Python 测试 50/50 通过。ModuleStatusCheck、ModuleUpdatePlanCheck、RuntimeTaskCheck、ProfileDiagnosticsCheck、ModuleReleaseNotesCheck、ResolverNetworkCheck 和 private_dns_order.py 通过。下方分别记录隔离 App、正式包内核与热点验证范围。本轮未覆盖安装正式 APK 或刷入模块。

<a id="split-m21"></a>
## M21 · 更新并生效退回手动

App 4.6.12（111）本地测试包，仅 App 变更，模块和引导未改。2026-12-31 在 JDK 21、Android 36 平台包上编译全部 App Java 源码通过。

测试包用 `python3 build.py --release --module-zip` 构建，内嵌 4.6.11 发布的 1.3.14（66，r56）分离包，未重新编译 Rust。APK 为 io.minclash.app、4.6.12（111），签名证书与项目发布证书一致，可覆盖安装 4.6.11。本地文件名为 `dist/MinClash-4.6.12-test.apk`。

| 文件 | SHA-256 前 16 位 |
|---|---|
| MinClash-4.6.12-test.apk | `6ece45888349d13a` |
| MinClash-4.6.12-test2.apk（含外部审查修正，同为 4.6.12（111）） | `f455d94f8fcba9d0` |
| MinClash-4.6.12-test3.apk（首页提示条进度统一，同为 4.6.12（111）） | `5aeb6ea493e5644c` |
| 内嵌 1.3.14 分离包（与发布附件一致） | `7058c56d78d13037` |

主机 [ModuleStatusCheck](ModuleStatusCheck.java) 新增以下检查：前台观察到准备仍在进行时窗口顺延，只认同一任务号，过期后不会恢复。同意范围限同一候选、10 分钟内，仅准备、失败回执和之后的新提交都会清除。准备完成时 TUN 处于 starting、waiting_network 或核心未报告，判为等待；热点共享仍判停止。`system_dns` 不同不影响状态比较，交易号或运行状态不同仍视为已变化。busy 判定仅限 failed/busy。原有 M18 用例全部保留。RuntimeTaskCheck 通过。其余主机 Java 检查的结果与改动前一致，部分检查因本机缺 org.json 或 `build/split-test` 夹具在改动前后都不能运行。

**外部审查（第二轮改动）**　2026-12-31 交 Gemini Neon（high）只读审查提交 a291b4c。核实无误的项：引导在取得 update.lock 前不改状态、离开 starting 即已持锁、`discardUpload` 不会删除仍在使用的文件、`sameUpdateState` 的 26 个字段顺序正确、`run()` 在工作线程上执行、WAIT 最长等到 60 秒。已修正以下问题：对已同意候选的 APPLY 提交会清除同意；UPDATE 提交后首页 3 路测速长时间持共享锁；最后一次被拒的上传目录未清理；重试间状态变化被报告为 busy；`settle()` 遇到一次查询失败就停止等待；提交期间和 TUN 重连等待期间首页提示条不准确；CHANGELOG 与同意期限描述矛盾。新增 ModuleStatusCheck 用例，ModuleStatusCheck 与 RuntimeTaskCheck 通过。

**真机记录（2410DPN6CC，HyperOS 3 / Android 16，分离引导 1.3.3 r45，运行组件 1.3.12 r54 → 1.3.14 r56）**　读取 `runtime/tasks/*/{lock,progress,parent}` 的时间和状态，未改动设备上的任何文件。

| 时间 | App | 记录 |
|---|---|---|
| 2026-12-30 18:42 | 4.6.9 | UPDATE 47.6 准备完成；自动 APPLY 49.3 提交、49.5 failed/busy；58.4 再提交 APPLY，07.7 完成。即 M21 假设 ①。 |
| 2026-12-31 18:24 | 4.6.12 test2 | UPDATE 36.3 提交、37.99 准备完成；自动 APPLY 41.53 提交，首次成功，50.7 完成。用户看到首页提示条一闪，未点击。 |
| 2026-12-31 18:33 | 4.6.12 test3 | 准备回退 57.7 提交、59.1 完成；手动立即回退 08.9 提交、17.7 完成，退回 r54。 |
| 2026-12-31 18:34 | 4.6.12 test3 | UPDATE 23.9 提交、25.49 准备完成；自动 APPLY 28.93 提交，首次成功，38.0 完成，状态 confirmed、r56。用户确认提示条未再闪出需要操作的文字，未出现确认框。上传目录无残留。 |

test2 的提示条闪烁已在 test3 修正，见 M21。test3 只做了这一轮，没有遇到撞锁，所以 busy 重试本身没有在真机上触发过。同机 18:24:52 和 18:34:39 `socket-request` 的 SIGABRT 见 M22，两次切换后各出现一次。

**行为变化**　[M18 隔离实测](#split-m18-m19)中「首次回执为 running，约 60.7 秒超时后保留手动入口」一条，现改为：App 在前台持续看到 running 时继续等待，收到 prepared 后自动生效。后台超过 60 秒或进程重启仍需手动。

未覆盖：真机上撞锁的实际比例，busy 重试的次数和耗时，开启热点或保护时的重试，以及慢速存储上的完整准备时长。真机验证时可在通知栏控制开启、首页流量卡可见的状态下，连续做「更新并生效」，记录每次的任务回执和是否出现确认框。

<a id="m20-image-receipt"></a>
## M20 · 镜像模式 KernelSU 的安装确认

App 4.6.10（109）预发布：安装回执与状态识别；模块 1.3.13（构建 65、修订 55）引导自检。依据为上游源码静态比对：KernelSU v1.0.5、KernelSU Next v1.1.1 `ksud_overlayfs` 在 `/data/adb/modules_update` 挂载 `update_tmp.img` 后运行安装脚本，返回前卸载并改名为 `/data/adb/ksu/modules_update.img`，安装脚本另把描述和 `update` 写入 `/data/adb/modules/minclash`。KernelSU v2.0+、Next v3.0+ 与 Next 旧 magic 版使用普通目录，回执路径不变。

新回执在目录回执失败、暂存目录不可见时才启用，且仅限 KernelSU 系列。需同时满足：镜像为普通文件且不早于本次 ZIP；活动目录的描述与 ZIP 一致、有 `update` 且无 `disable`／`remove`；`latest-install` 相对安装前变化（首次安装），或 `next-install` 相对安装前变化且其上一记录等于 `latest-install`（升级）；对应 `prepare-<id>` 不早于 ZIP，交易号与内置运行组件一致，且不同于原活动目录的 `install-id`。

**主机**　`python tests/manager-receipt-check.py` 以临时根目录替换 `/data/adb`，运行真实 `mc_install` 与模拟管理器，在 macOS bash、`/bin/sh`、dash 下 12/12 通过：目录暂存、镜像首次安装、镜像升级、镜像重复暂存通过；旧镜像与旧记录、`next-install` 未接续、候选不符、描述未同步、模块已禁用、镜像为符号链接、非 KernelSU 管理器被拒；安装命令非零退出但回执有效时仍报失败并提示勿重复安装。换回修改前脚本，镜像三项通过例与非零退出例失败，失败文本与用户提示一致。

**状态识别**　`Module.MANAGER_STATUS` 在暂存目录不存在时，若活动目录为 `/data/adb/modules/minclash`、有普通文件 `modules_update.img` 与 `update`、描述为 `id=minclash`，则从已同步的描述读出待生效版本。分离式描述还须有未接管的记录：`next-install` 的上一记录等于 `latest-install`（升级），或尚无 `state` 时取 `latest-install`（首次安装），且对应 `prepare-<id>` 的交易号一致。非分离式旧包与目录模式相同，不要求记录。App 界面沿用原有待生效分支：显示已暂存、停止安装入口。分离式升级暂存时，若引导未输出对应能力（目录暂存看 `staged_start`，镜像暂存看 `staged_image_start`），停止前确认（M16 同类）。

`python tests/manager-status-check.py <SplitClientScripts 导出的 MANAGER_STATUS.sh>` 先确认从 Module.java 提取的脚本与 javac 编译后导出的一致，再在 bash、`/bin/sh`、dash 下各 13/13 通过：目录暂存、镜像首次安装（同时报告缺少引导）、镜像升级、镜像中的旧整包被识别；不完整暂存目录、已接管、无镜像、无 `update`、首次安装已有 `state`、缺少或不符的 `prepare`、镜像为符号链接、独立安装目录均不报告。换回修改前的 Module.java，三个识别例失败。2026-12-30 在 JDK 21、Android 36 平台包上编译全部 App 源码通过，ModuleStatusCheck 通过。

**引导自检（模块 1.3.13 r55）**　`deploy.sh prepare` 在升级（写 `next-install`）时把新包 `module.prop` 原样保存为 `runtime/descriptor-<id>`。非 prepare 操作的自检在暂存目录不存在时，若 `paths.sh` 中的 `staged_image`（正式为 `/data/adb/ksu/modules_update.img`）为普通文件、活动目录有 `update`、`next-install` 的上一记录等于 `latest-install`，且活动描述与 `descriptor-<id>` 逐字节一致，才跳过 `module.prop` 一行，其余文件照常校验。状态输出新增 `staged_image_start=1`。App 的 `MANAGER_STATUS` 对镜像暂存另输出 `pending_image=1`，此时以 `staged_image_start` 代替 `staged_start` 判断停止前是否提醒；单独的 `pending_image` 不会让旧整包被当作分离式。

本地测试包：取 4.6.9 发布的 `MinClash-Root-arm64-v1.3.12-rust-split.zip`（SHA-256 `163d4a1e…a4fc`，与发布 SHA256SUMS 一致），按 `split_package.production_script` 替换本树引导脚本、写入 1.3.13 描述和运行组件描述并重算清单，`verify_outer` 通过，SHA-256 `1b324416…bbbec`，运行组件二进制逐字节不变。未用正式构建流程产出，不可发布。

`tests/split-install-check.py` 新增 `image_mirror`。macOS 上以临时 `stat -c` 转换脚本运行：本地 1.3.13 包全部通过，含暂存记录副本、无镜像拒绝、镜像暂存放行、无 `update`、副本不符、暂存目录可见、镜像为符号链接、已接管、其他引导文件被改拒绝；同脚本对 1.3.12 发布包在“prepare 记录新包描述”一步失败。`python -m unittest tests.test_split tests.test_build` 46 项通过、6 项因本机缺少历史发布包跳过。ModuleStatusCheck 新增镜像暂存四项断言，与 ModuleReleaseNotesCheck、ModuleUpdatePlanCheck、UpgradePreflightCheck、ShareCheck、RuntimeTaskCheck 均通过（后三项需在 android.jar 前加入 org.json 实现）；SplitPayloadCheck 需本地 `build/split-test` 未运行。`tests/manager-status-check.py` 13/13，并检查 `pending_image`。

**4.6.11 / 1.3.14 r56 候选：镜像时间核对**　2026-12-31 外部审查（Gemini）指出旧镜像会被当作本次暂存。回执另要求 `prepare-<id>` 不晚于镜像，状态识别同样要求 `prepare-<staged>` 不晚于镜像，引导自检 `image_mirror` 要求 `descriptor-<id>` 不晚于镜像。依据是管理器在安装脚本返回后才卸载并提交镜像，镜像的修改时间不早于安装期间写下的记录，该假设未上机核实。新增用例：回执“镜像早于本次准备”被拒，manager-receipt-check 13/13；状态识别首次安装、升级两种旧镜像不报告，manager-status-check 15/15，与 javac 导出脚本一致；`image_mirror` 旧镜像拒绝、重新提交后放行。三项均在 bash、`/bin/sh`、dash 下通过，换回修改前脚本或 1.3.13 发布包时新增用例失败。

未覆盖：真实 KernelSU v1.0.5／Next v1.1.1 overlayfs 设备、Android mksh 与 BusyBox ash 下的执行、[隔离真机安装测试](android-reinstall-check.sh) 的镜像场景、镜像模式下的界面。仅当活动引导为 1.3.13 且新包同样写入描述副本时放行；从 1.3.12 及更早升级的那一次仍要重启后才能再启动 TUN，崩溃后的自动重启在此期间不受保护。镜像暂存期间引导看不到待装包，`offline.sh` 仍允许在线准备运行组件、守护进程的自动恢复照常运行，与目录暂存时的暂停不同，见 [M20](../KNOWN_ISSUES.md)。

<a id="split-m18-m19"></a>
## M18、M19 · 分离式运行组件的前台恢复与回退提示

App 4.6.8（107）候选，仅 App 变更。2026-12-29 在 JDK 21、Android 36 平台包上编译全部 App Java 源码通过。主机 [ModuleStatusCheck](ModuleStatusCheck.java) 验证提交回执与前台决策分离、一次性消费、60 秒边界、任务替换、仅准备、异常回执、热点与停机阻断，以及升级、降级和同修订候选标识。ModuleUpdatePlanCheck、RuntimeTaskCheck、ProfileDiagnosticsCheck 通过。

**NX769J · Android 16 / API 36，隔离 App 实测**　并列安装临时调试包，使用本轮 MainActivity、SplitActions 和 SplitStatus。仅在临时副本加入事件记录和界面驱动，替换 Module.runRootBytes 为受控状态与任务回执，内嵌测试载荷。页面实际执行更新按钮点击、摘要校验、任务号保存、回执解析、轮询、生命周期恢复和生效请求。测试中的一次生效指发出一次 APPLY，未执行真实 Root 部署或切断当前 TUN。

| 条件 | 观察 |
|---|---|
| UPDATE 首次响应延迟约 2.6 秒，期间竖屏转横屏、另一次主动重建 Activity | 两次均在响应之前重建并恢复实例状态，返回 prepared 后分别约 51、46 ms 发出一次 APPLY，未重复提交。 |
| 首次响应前进入后台，期间锁屏，解锁回前台 | 后台收到 prepared 未提交 APPLY，约 22 秒后恢复前台，重新查询后提交一次。 |
| 仅准备、提交时热点已开启而随后关闭、准备后开启热点、准备后停止代理、模块交易号被替换 | 五例均无 APPLY。热点保持开启提示先关闭，停止代理提示下次启动生效。 |
| 首次回执为 running，延迟完成 | 实际等待约 60.7 秒，出现一次超时提示。约 62.7 秒收到 prepared，保留手动入口，无 APPLY。 |
| 从 r53 准备回退到 r52；回退后从 r52 再准备 r53，候选标识与上一组件相同 | 首页和确认框分别显示“回退至修订 52”“立即回退至修订 52”，再升级显示“升级至修订 53”。 |

未覆盖真实管理器部署、在线切换后的流量、实际回退、进程被系统回收和取消后的界面。临时包已卸载。测试前后正式版均为 running、confirmed，运行 r53，上一组件 r52，未更改正式版、引导或运行组件。

<a id="rule-dead-domain-s13"></a>

## S13 · 死域名规则在默认运行模式下拒载

**候选验证，2026-12-29**　沿用未发布的 App 4.6.8（107）与运行组件 1.3.11（63，r53）。

| 层次 | 入口和结果 |
|---|---|
| 补丁与脚本 | `python3 -m unittest tests/test_meow_patches.py`（4/4 通过）；`meow_patches.apply` 应用到固定源码 `8e4e948464656380f46f3a98cb168fc35d7708db` 通过；`sh -n tests/rust-profile-compat.sh` 语法通过。 |
| 主机 Rust 单测 | `cargo test --offline -p meow-config --lib -- rule_parser sub_rules_parser` 24/24 通过。新增 `minclash_trial_rule_strictness` 与 `minclash_trial_sub_rules_strictness` 覆盖：`rules` 与 `sub-rules` 中正向死域名（含中文非 ASCII、尾随点、空通配符、非法字符、`AND`/`OR`/条件 `SUB-RULE` 正向腿）在 `Trial` 下记录警告并保留、在显式 `strict: true` 下拒绝；`NOT` 下死域名（含双重 `NOT` 和 `AND`/`OR`/条件 `SUB-RULE` 嵌套 `NOT`）、空域名全匹配（`DOMAIN`/`DOMAIN-SUFFIX`/`DOMAIN-KEYWORD`/`DOMAIN-REGEX`）及解析失败规则在 `Trial` 下仍拒绝。 |
| Android 交叉检查 | `cargo check --offline --target aarch64-linux-android -p meow-config` 通过（0 警告），覆盖 `#[cfg(target_os = "android")]` 下的 `module_trial::enabled()` 路径。 |
| App 诊断回归 | [ProfileDiagnosticsCheck.java](ProfileDiagnosticsCheck.java) 在 JDK 21 + Android 36 平台包下编译并运行通过，覆盖 `RULE_DOMAIN` 对死域名与空域名匹配条件的分类及隐私脱敏。 |

**发布包内核隔离真机验证**　NX769J、API 36，从正式运行包提取 meow（SHA-256 前 16 位 `3562dcc32310dd23`）、libc++_shared.so 与 socket-request，在独立网络命名空间运行 [rust-profile-compat.sh](rust-profile-compat.sh) 通过。合成配置的正向死域名加载并警告，显式严格、取反及空关键字用例拒绝。加密 DNS #DIRECT、内联提供者校验、100 次控制探测与热重载通过。临时目录已清理，原代理保持运行。尚未用真实含无效规则的订阅走完整导入和启动流程。

<a id="hotspot-h06"></a>

## H06 · 个人热点启动后自动关闭

**原版真机，2026-12-29**　小米 Android 16，HyperOS 3，App 4.6.7（106），分离引导 1.3.3，运行组件 1.3.10（62，r52）。Wi-Fi 上游、TUN 运行、私人应用系统解析 ready、共享代理关闭。用户两次点开个人热点，均出现下游进入 TETHERED 后设置 DNS 转发失败（121）、接口错误 5、热点自动关闭。第二次实时日志依次出现 dnsmasq 监听地址已占用、启动失败、netd 写管道失败。主网络中仅 meow 在随机 IPv4 回环地址同时监听 UDP/TCP 53，未见 67 端口占用。无须客户端接入即可复现。

**候选组件隔离验证**　[HotspotDnsNamespace.java](HotspotDnsNamespace.java) 与 [ResolverNetwork.java](../module-src/ResolverNetwork.java) 一起用 `build.session_dex` 编译。在该手机新建 `/data/local/tmp/h06.XXXXXXXX` 临时目录，放入只读 DEX。外层记录网络命名空间 ID，`unshare -n` 后确认与外层、PID 1 不同且路由表为空，才启用 lo 并添加 127.42.0.54/32。通过 CLASSPATH 指向 DEX，用 `app_process /system/bin io.minclash.app.HotspotDnsNamespace` 传入外层网络命名空间 ID 和临时目录。退出复核两表 OUTPUT 并清理测试文件。

| 项目 | 结果 |
|---|---|
| 模拟旧监听，启动手机自带 dnsmasq 2.51 | 仅绑定回环 UDP/TCP 53 即复现 Address already in use |
| 先启动私人解析，再启动通配监听，及相反顺序 | 生产 Mapping 和 iptables 调用配合两个本地 DNS 应答器，两种顺序下 UDP/TCP 53 均收到各自预设答案 |
| 单独撤去两条 DNAT 规则 | 私人 UDP、TCP 均被拒绝，普通 DNS 仍能查询。测试接受本机 OUTPUT 拒绝返回的 EPERM |
| 正常退出 | 专用映射记录消失，nat 与 filter 的 OUTPUT 均只剩默认策略，原私人测试地址重新由通配服务应答 |

Windows Git Bash 下另通过 [hotspot-forwarding-check.sh](hotspot-forwarding-check.sh)、[hotspot-actions-check.sh](hotspot-actions-check.sh) 和 [hotspot-sharing-check.sh](hotspot-sharing-check.sh)。后两项使用本轮由 `module-src/supervisor.rs` 编译的主机程序，模拟原生 DNS 绕行、保护互斥、双栈转发、接口变化、碰撞与加速设置恢复。

**主机与构建**　[ResolverNetworkCheck.java](ResolverNetworkCheck.java) 覆盖规则范围、部分写入、回读缺失、冲突、清理重试、非法记录及 UID 归属。[private_dns_order.py](private_dns_order.py) 核对生成源码和私人解析顺序。Python 单测 50 项通过。离线构建 ARM64 Rust，内外包校验及 APK 内嵌一致性通过，APK 签名指纹与发布证书一致。App 4.6.8（107）、模块 1.3.11（63，r53）仅为本地候选。APK、完整包、运行包 SHA-256 前 16 位依次为 `d4a94d3d7b59854a`、`cd4c27b3237081e0`、`e51819d1e2157f61`。

**后续真机安装**　同机覆盖安装 4.6.8。重复准备时事务已变化，确认已准备组件摘要匹配后通过 apply 切换，任务 done、状态 confirmed，r53 running，previous 为 r52。系统解析 ready 16，meow 的 TCP 与 UDP 均在同一回环高端口，53 已释放。

**待测边界**　隔离实验不注册真实 netId 和 UID，未用候选核心接入真实热点。需在两种启动顺序下确认热点保持开启、私人和普通应用系统解析分离、客户端 DNS 与双向流量、共享代理开关及 TUN 停启清理。若外部同时清空转换和阻断规则，仍有落到通配 DNS 的风险。强杀辅助进程后下一次可回收记录的规则，未验证旧 netId 和 UID 清理，不凭编号接管现有网络。

<a id="hotspot-guard"></a>

## H07 · 热点共享失效阻断

App 4.6.9（108）、运行组件 1.3.12（64，r54）。正式版 1.3.11 r53 不含此功能。下列结果来自 2026-12-29 合并 4.6.8 正式版之前的本地测试包，当时沿用 4.6.8 和 r53 编号，发布包只确认了真实热点上规则能就绪和清除，未重跑客户端泄漏测试。规则在 [hotspot_guard.rs](../module-src/hotspot_guard.rs)，生命周期在 `module/hotspot.sh`。默认关闭。

| 项目 | 结果 |
|---|---|
| Rust 单测，macOS | 62 项通过，新增 5 项。覆盖与接管链的先后、规则被改后修复、单族失败、上游接口排除、撤除后还原 |
| [hotspot-guard-check.sh](hotspot-guard-check.sh) | sh、dash、bash 及手机自带 shell 通过。覆盖默认关闭、断网与会话清理不撤阻断、开机恢复、接管清理失败时仍撤阻断、开启失败回退 |
| 手机隔离回归，shell 用户 | hotspot-actions、hotspot-sharing、hotspot-forwarding、resident、resident-loop、runtime-recovery、runtime-status、core-manager、route-transaction、boot-uplink 通过 |
| ARM64 程序写真实防火墙，热点关闭 | NX769J。有默认路由的 wlan0 被排除，wlan2 双栈就绪，删除跳转后约 0.1 秒修复，健康复核约 0.1 秒，撤除后无残留。规则与原型一致 |
| 在线更新，NX769J | 引导 1.3.10 下由 r52 切到本地测试包（摘要前缀 `caf7a91783380412`），约 21 秒，状态 confirmed，r52 保留为回退版本。未重启 |
| 真实热点 L2 到 L6，NX769J 作主机，另一台手机作客户端 | 18 轮，阻断就位后 IPv4 均为 0 绕过，也没有测试域名直接发往上游。关闭阻断的 L6 对照 2 轮绕过 25、28 包。见[接入模块后的结果](../docs/network-sharing-leak-test.zh-CN.md#接入模块后的结果) |

**App 开关**　[ModuleStatusCheck](ModuleStatusCheck.java) 覆盖旧组件不显示支持、仅凭修订号不算支持、默认关闭、就绪与断网提示、单族或异常状态不显示为已保护、失败原因提示。设置搜索检查和调试签名 APK 构建通过，主机手机的真实状态输出解析正确。

正式签名包从 4.6.6 覆盖安装到 NX769J，数据保留。在界面上依次验证：默认关闭；先开阻断时提示需打开共享代理；开共享后显示尚未生效；打开系统热点后显示已就绪，双栈规则存在；停止 TUN 后规则保留，概览和开关下方均提示热点设备已断网；重启 TUN 后恢复就绪；关闭阻断后规则清空，共享代理继续运行。此轮没有客户端接入，未验证旧组件上的灰显、失败提示和其他机型布局。按代码判断，阻断就绪后即使系统热点已关闭，停止 TUN 仍会显示“已断网”，未实测。

**行为**　记住见过的下游接口名，热点关闭或内核停止期间规则仍在。每 15 秒复核一次，出现新下游时立即安装。关闭共享代理或关闭阻断时撤除。规则不跨重启，开机后由运行组件恢复。

**待测边界**　IPv6 转发、USB 共享、系统重建防火墙、重启后恢复及切到移动数据未在真实热点上测过。首次使用的接口名在内核停止期间出现时，要等内核恢复后才会加入阻断。开机到运行组件启动之间没有阻断。切换到不支持阻断的旧组件前需先关闭共享代理，否则规则会保留到重启。

## 双内核实例参数

2026-12-30，运行组件 1.3.12（64，r54）候选，未发布，尚无用户入口。取值与边界见[规划 5.2.1](../docs/network-sharing-plan.zh-CN.md)。

| 项目 | 结果 |
|---|---|
| `minclash_instance.rs` 单测，macOS | 4 项通过。覆盖不传参数沿用本机取值、未知名称拒绝、共享内核拒绝本机专用设置、两组资源不重叠 |
| `python3 -m unittest discover -s tests` | 85 项，6 项跳过，其余通过 |
| `python3 -m tests.direct_lab` | 16 项通过 |
| ARM64 内核完整编译 | 通过，SHA-256 前 16 位 `c2a0591be3932730` |
| [share-instance-check.sh](share-instance-check.sh)，NX769J 独立网络与挂载命名空间 | 6 轮通过，每轮约 3.5 秒。两边配置互不接受，共享内核重载本机配置被拒且原 TUN 不变。每轮对两个内核各正常停止一次、强杀一次，停止一方的网卡消失，另一方的网卡、地址和控制接口保持可用，重启后恢复并存 |
| 本机回归，同一内核，NX769J 隔离网络 | rust-profile-compat、real-core、traffic、exits、handoff 通过，其中 exits 与 handoff 以单独运行的结果为准 |
| 测试前后的手机状态 | 正在使用的内核进程号、双栈策略规则和表 20882 均未变化，临时文件已删除 |

**并行干扰**　首次把 traffic、exits、handoff 同时运行时，exits、handoff 各失败一次，单独重跑均通过。随后同时运行两个旧内核和两个新内核的 exits，共 3 轮，旧内核 6 次失败 3 次，新内核 6 次全过，说明失败并非本次改动引入。日志可见单次 300 ms 的 UDP 请求超时，以及与系统争用 `xtables.lock`。最早两次失败停在内核启动后，没有错误输出，具体原因未确认。这些套件应逐个运行。

**带流量测试**　2026-12-30，同一内核，NX769J 隔离网络。[dual-core-traffic-check.sh](dual-core-traffic-check.sh) 用三个网络命名空间模拟热点设备、手机和上游，每轮约 36 秒。热点设备与本机同时跑固定长连接下载、双栈 TCP 和 UDP 收发、连续新建连接，以及域名解析后连接，见 [dual_core_flow.rs](dual_core_flow.rs)。

| 项目 | 结果 |
|---|---|
| 各走各的节点 | 只跑一方流量时，只有该方节点的计数增长，另一方 TUN 增量低于 5000 字节，没有二次代理 |
| 重载、正常停止、强杀并重启本机内核 | 共 10 轮，热点设备 7 类流量均无失败，长连接未断 |
| 重载、正常停止、强杀并重启共享内核 | 同样 10 轮，本机 7 类流量均无失败 |
| 反向对照 | 被停止一方的 3 条长连接每轮都断开，恢复后可用，说明探针能发现中断 |
| 共享内核保持停止 | 最终脚本 2 轮，热点设备没有流量从上游直接发出，进入本机 TUN 的只有 488 和 640 字节 |
| 沿用现有 DNS 目标 `198.18.0.2`（`OLD_DNS=1`） | 稳定复现。共享内核停止时，热点设备的查询由本机内核应答，得到 `198.18.0.4`。改用 `198.19.0.2` 并在表 20883 加不可达路由后不再出现 |

两轮定稿中，受保护一方小包收发的最大间隔不超过 42 ms，新建连接不超过 79 ms，与无人停止时相当。

**未解决**　共享内核停止期间，热点设备要等超时，收不到不可达通知。部分通知会被本机 8801 规则送入 `minclash0`，补回程规则后 IPv4 仍未送达，原因未明。

**待测边界**　路由和防火墙规则由脚本按现有接管规则搭建，不是由运行组件安装。没有经过系统热点自身的转发链、真实 Wi-Fi 客户端、上游切换和长时间运行，未测 IPv6 DNS 重定向和 TCP DNS。新内核未安装，共享监听进程和真实热点尚未接入。

## 共享管理进程

2026-12-30，运行组件 1.3.12（64，r54）候选，未发布。已接入 `control.sh`，见[接入模块](#接入模块)，App 尚无入口。程序在 [share.rs](../module-src/share.rs)，接管目标在 [target.rs](../module-src/target.rs)。

| 项目 | 结果 |
|---|---|
| Rust 单测，macOS | 69 项通过，新增 7 项。覆盖上游短失不算热点关闭、确认退出才停、内核与管理进程的重试间隔、只接管已关闭加速的转发、不接管他人路由、地址和网卡冲突 |
| [share-supervisor-check.sh](share-supervisor-check.sh)，NX769J 隔离网络，真实内核与防火墙 | 通过，约 1 分钟，见下表。接入模块后加入加速设置和自动拉起，复跑 1 轮通过 |
| [dual-core-traffic-check.sh](dual-core-traffic-check.sh) | 网络搭建部分抽到 [share-lab.sh](share-lab.sh) 后复跑 1 轮通过 |
| 本机回归，同一 `live-profile`，NX769J | real-core、namespace、integration、baseline 四套及 hotspot-guard-check（macOS）通过。隔离测试中，本机接管仍使用 `minclash0`、表 20882 和 `198.18.0.2` |

| 场景 | 结果 |
|---|---|
| 没有热点时开启 | 显示等待，不启动内核，无接管规则 |
| 热点出现 | 约 1 秒接管，阻断先于接管就绪 |
| 本机内核启动、强杀、重启，系统转发规则消失 3 秒，共享管理进程被强杀后自动拉起 | 同一次 9 秒流量内依次发生，热点设备零失败，共享内核进程未更换 |
| 共享内核被强杀 | 约 0.4 秒恢复接管。客户端小包中断约 0.6–0.7 秒，下载约 1.3 秒。中断期间域名查询没有落到本机内核 |
| 接管规则被删 | 约 0.5 秒修复 |
| 热点关闭 | 约 2.5 秒释放内核和接管规则，其中 2 秒用于确认。阻断保留，重新打开后恢复 |
| 关闭阻断且内核无法启动 | 撤除全部接管和阻断规则，回到原生热点 |
| 系统报告热点加速仍在工作 | 撤除接管并说明原因，阻断保留，加速关闭后自动恢复 |
| 198.19 地址被占用 | 报告冲突且不启动，占用解除后自动恢复 |
| 关闭共享 | 不到 1 秒，规则、路由和防火墙与开启前逐行一致，本机流量和规则不受影响 |
| 本机热点代理已开启，或本机设有应用保护 | 拒绝开启 |

**测试中修正**　共享内核曾继承管理进程屏蔽的停止信号，正常停止要等 8 秒后强杀，已改为启动前解除。状态查询曾在内核刚崩溃时仍显示已接管，现改为启动中。

**IPv6**　NX769J 内核没有 IPv6 NAT，只能验证 `active_ipv4`。热点设备的 IPv6 被拒绝且没有从上游发出，客户端约 1 秒后收到失败。双栈接管未测。

### 接入模块

2026-12-30，同一候选。`control.sh` 新增 `share-on`、`share-off`、`share-guard-on`、`share-guard-off`，`status` 新增 `share` 开头的各项。配置暂由手工放入 `share/config.yaml`，须含共享 TUN 段。从未开启时不创建目录，不启动进程，原有行为不变。

[share-module-check.sh](share-module-check.sh) 在 NX769J 的独立网络和挂载命名空间中运行打包后的脚本与程序。真实安装目录被空目录遮住，系统的加速设置命令换成替身。定稿 1 轮通过，约 1 分钟。

| 场景 | 结果 |
|---|---|
| 没有配置或配置无效 | 拒绝开启，不留开关，不改加速设置 |
| 与热点共享代理、应用防泄漏保护互斥 | 两个方向都已测。先开任一方，再开另一方会被拒绝并说明原因。只存有未启用的保护设置时允许开启，保护设置损坏时拒绝 |
| 本机启动、运行、停止 | 共享内核进程不变，流量正常，本机不会提前恢复加速设置 |
| 阻断开关 | 默认开启，切换立即生效，不重启内核 |
| 运行中切换组件版本 | 停旧版时暂停共享，新版启动后恢复，内核改用新版程序。切换期间用户主动停止本机时，不暂停共享 |
| 所有共享进程丢失后开机入口运行，且本机没有配置、未开自启 | 共享自行恢复 |
| 模块被停用 | 共享进程约 15 秒内自行退出并清理 |
| 卸载流程只调用 `hotspot-off` | 规则、路由、防火墙和加速设置与开启前逐行一致 |
| 原生程序文件丢失后 `hotspot-off`，管理进程在或不在两种情况 | 均能清理干净 |

[split-session-check.sh](split-session-check.sh) 新增一项，热点共享代理或独立网络共享开启时拒绝在线切换，且不停止原组件。换回旧脚本时该项失败。此拦截在引导中，旧引导不认识共享开关，由运行组件按上表暂停和恢复。

本机回归用同一运行包重跑，real-core、namespace、integration、baseline 四套通过，主机 `test_build`、`test_split`、`test_share_guard` 共 52 项通过（6 项跳过）。

### 共享配置与 App 页面

2026-12-30，同一候选。`control.sh` 新增 `share-import`，`status` 新增 `share_profile` 和 `share_blocking`。App 新增「独立网络共享」页面。

[share-import-check.sh](share-import-check.sh) 在 NX769J 的独立网络和挂载命名空间中运行，1 轮通过，约 40 秒。配置中含两个节点，按各节点代理的流量判断实际出口。

| 场景 | 结果 |
|---|---|
| 从未使用时导入损坏配置、本机配置、长度不符的数据 | 均拒绝，不留文件 |
| 导入有效配置，含 App 实际生成的配置 | 通过真实内核校验并保存，不会自行开启共享 |
| 共享中导入损坏配置 | 拒绝，原配置和内核进程不变 |
| 共享中选择另一个节点 | 流量只走新节点。内核崩溃或重新导入后仍是所选节点 |
| 共享中更换配置 | 约 1 秒完成，管理进程不变，阻断规则一直在 |
| 正在反复启动失败时换入有效配置 | 3 秒内恢复，不等上一份配置的重试间隔 |

重跑 [share-module-check.sh](share-module-check.sh) 和 [share-supervisor-check.sh](share-supervisor-check.sh) 均通过。

[ShareCheck.java](ShareCheck.java) 覆盖状态解析、各故障原因的提示、旧组件不显示支持、与应用防泄漏互斥、共享期间不提供在线切换，以及复制的配置使用共享专用网卡和路由值、不带手机的应用分流、不改动原配置。主机 Java 检查、`test_build`、`test_split`、`test_share_guard` 和调试签名 APK 构建通过。

**导入文件与自动更新**　2026-12-30，仅 App 改动，运行组件不变。ShareCheck.java 新增覆盖：更新记录的保存与读取、12 小时到期判断、只跟随手机新保存的内容、本地配置和文件不自动更新、失败时保留原记录、失败原因不含订阅链接，以及只有节点的 YAML 文件能生成共享配置。

2026-12-30，NX769J 安装正式签名测试包，用 `cmd wifi start-softap` 打开热点，没有客户端接入。更新内容来自本机回环地址上的测试订阅，每日任务由 `cmd jobscheduler run -f` 触发，到期通过改早记录中的检查时间模拟。

| 操作 | 结果 |
|---|---|
| 导入语法错误或 IP 网段无效的文件 | 拒绝并说明原因，原配置不变 |
| 共享开启时导入有效文件 | 共享内核换成新配置，手机配置列表不变 |
| 选择只保存、从未启用过的订阅 | 直接下载给热点使用，手机不切换 |
| 立即更新，内容相同 | 只更新检查时间，共享内核进程不变 |
| 立即更新或每日任务，内容有变化 | 换入新内容 |
| 12 小时内再次触发每日任务 | 不请求服务器 |
| 每日任务遇到 HTTP 503 | 保留原内容，页面显示原因，15 分钟后的重试任务已安排。手动触发重试后恢复 |
| 每日任务下载到损坏内容 | 保留原内容并记录原因 |
| 在配置页单独更新同一份订阅 | 约 3 秒后热点同步，没有第二次下载 |
| 共享关闭时 | 不请求服务器。重新开启且记录过期时补查一次 |
| 关闭自动更新 | 任务取消，手机更新后不同步 |
| 订阅从配置页删除 | 不再请求服务器，保留原内容并提示 |

全程本机内核进程未更换，测试后手机的配置内容与测试前一致。真实机场订阅的成功更新、系统自行调度的每日任务，以及手机当前订阅更新后的同步未测。内核会接受引用了不存在代理组的规则，据源码会拒绝命中的连接，不会改为直连，未用流量验证。

**客户端在线时更新与断网恢复**　2026-12-30，NX769J 开热点（`cmd wifi start-softap`），上游为 Wi-Fi，移动数据关闭。PLC110 作客户端，用 client_probe 持续访问两个网址，新连接和保持的连接各一组，记录最长无成功响应时间。配置来自真实订阅，每次改动一条规则。

| 操作 | 次数 | 最长无响应 |
|---|---|---|
| 不做操作 | 1 | 0.8 至 2.0 秒 |
| 立即更新，内容相同 | 1 | 1.0 至 1.8 秒，共享内核未重启，无失败请求 |
| 立即更新，内容有变化 | 2 | 2.6 至 4.0 秒 |
| 手机单独更新同一份订阅后自动同步 | 1 | 3.8 至 4.7 秒 |
| 主机 Wi-Fi 关闭再打开，约 6.6 秒后重新取得地址 | 2 | 7.1 至 8.3 秒，共享内核未重启 |

Wi-Fi 恢复后，客户端约 0.5 至 1.7 秒恢复。抽查时客户端连接都在共享内核中，本机内核中没有。两组 Wi-Fi 测试前后及测试结束时，系统直连转发计数均为 0。本机内核进程未更换。Wi-Fi 与移动数据互换、在两个 Wi-Fi 之间切换和 IPv6 客户端未测。

**页面真机检查**　2026-12-30，NX769J 安装正式签名的 4.6.9 测试包，在线更新到运行包 `a81d0aca4ae8b33d`（1.3.12，r54），上游为 Wi-Fi，PLC110 作热点客户端。更新后重跑 share-import-check.sh 和 share-module-check.sh 均通过。

| 操作 | 结果 |
|---|---|
| 从配置列表选择并复制 | 约 1 秒完成，显示名称和时间 |
| 开关共享、开关阻断、关闭阻断前的确认 | 页面与模块状态一致，取消后不改变 |
| 共享开启时，在「连接与启动」打开热点共享代理 | 被拒绝并说明原因，开关保持关闭 |
| 热点已开时开启共享 | 数秒内显示已接管，并列出代理组和节点 |
| 客户端联网 | 连接都在共享内核中，本机内核中没有，直连计数不变 |
| 在页面把主代理组由 HK 换为 JP | 客户端新连接走日本节点，本机仍为 HK |
| 客户端在线时重新复制配置 | 最长约 4 秒无响应，之后恢复，节点选择保留，直连计数不变 |
| 关闭共享 | 规则和加速设置恢复，本机内核进程未更换 |

首次导入后留下一个临时日志，已修复并在 share-import-check.sh 中加入检查。

未测：页面浅色主题和大字体，手机中只有一份订阅，没有在真机上换成另一份不同的配置，大型订阅，配置依赖的规则数据需要联网下载时的导入。

### 真实热点

2026-12-30，主机 NX769J 经在线更新装入运行包 `b9dde4d4b2d2c7a4`（1.3.12，r54），App 未更换，上游为 5 GHz Wi-Fi。客户端 PLC110 停掉自己的代理和移动数据后连接主机热点。热点由 `cmd wifi start-softap` 打开。共享配置由本机配置改出，两边节点和规则相同。直连包数取自系统转发计数，连续访问用 [client_probe.rs](client_probe.rs)，单次超时为 2 秒。

| 操作 | 结果 |
|---|---|
| 对照，只开普通热点 | 直连 74 包，域名未接管，说明方法能测出直连 |
| 热点已开时开启共享 | 约 3.8 秒接管，含约 1.8 秒校验配置和启动。接管后直连 0 包，域名全部由共享内核应答 |
| 流量归属 | 客户端连接都在共享内核中，本机内核中没有 |
| 停止再启动本机代理，2 轮 | 共享内核未更换，两条长连接和下载均未断，直连 0 包。各有 1 次新连接超时，无操作的对照轮同样有 1 次 |
| 强杀共享内核 | 约 1.1 秒恢复，客户端最长 2.2–3.3 秒无响应，直连 0 包 |
| 强杀管理进程 | 约 0.04 秒拉起，流量未见中断 |
| 关闭再打开热点，2 轮 | 关闭后约 2.9 秒释放，打开后约 0.9 秒接管，重连期间直连 0 包 |
| 主机 Wi-Fi 断开约 8 秒后连回同一网络 | 共享内核未更换，断网期间直连 0 包，上游恢复后约 1–2 秒恢复访问 |
| 共享开启时开热点共享代理 | 被拒绝并说明原因 |
| 关闭共享 | 约 1.6 秒，客户端恢复原生联网，没有遗留共享规则，加速设置与开启前一致 |
| 内存，PSS | 共享内核 17 MB，本机内核 16 MB，看护进程约 0.6 MB |

**安装前修正**　该主机存有一份未启用的应用保护设置，原先只看文件是否存在，会误拒绝开启共享。现与热点共享代理一致，交由保护程序判断是否启用。

**待测边界**　未经真实热点验证 IPv6，上游没有给客户端提供 IPv6。未测系统界面打开的热点、Wi-Fi 与蜂窝互切、换到另一个 Wi-Fi、USB 共享、长时间运行和耗电。真机上没有实际停用或卸载模块，也没有在共享开启时更新组件，重启见下节。换网后的旧连接、USB 与 Wi-Fi 分类、仅本地热点的真机识别尚未处理。旧引导下若切回不支持共享的旧组件，共享会停止，热点设备恢复原生联网，加速设置保持关闭，直到换回新组件后关闭共享。安装包更新后首次启动新组件的路径只用命令模拟过。

### 共享开启时重启手机

2026-12-30，NX769J，运行包 `a81d0aca4ae8b33d`，重启 1 次，本机设为开机自启。开机后用脚本反复请求打开热点，约每 0.2 秒记录一次状态。没有客户端接入。时间从系统内核启动算起。

| 时间 | 观察 |
|---|---|
| 22.3 秒 | 首次记录到系统启动完成 |
| 24.6 秒 | 共享管理进程自动启动，本机管理进程约 25.0 秒启动 |
| 29.75 秒 | 首次记录到系统允许热点转发，同一次采样中阻断规则已就绪 |
| 30.4 秒 | 共享接管完成，本机 TUN 也已建立 |

开关保持开启，共享和本机代理均自动恢复，上游可联网。关闭共享后规则清空，加速设置与测试前一致。

**边界**　系统启动完成到共享管理进程启动约有 2 秒没有阻断。这台手机重启后没有自动打开热点，要在这段时间内手动打开才会受影响，此情形未测。采样间隔约 0.2 秒，更短的间隙看不到。没有客户端，不能证明重启后首次连接没有直连包。

<a id="review-r52"></a>

## 4.6.6 本地候选外审修复回归

2026-12-29，App 105（初次构建未启用 --release，复核指纹与发布证书一致），Rust 1.3.10（62，r52），引导 API 1。详见[修复范围及保留边界](REVIEW-4.6.6.md#未发布候选的处理范围)。本地目录 `dist/local-4.6.6-review-r52` 的 SHA256SUMS.txt 记录全量摘要。APK、完整包、运行包 SHA-256 前 16 位依次为 `77cb2f9c10f68322`、`83b1091e984db008`、`fad18e1b1bd788d0`。已核对 APK 签名、内外运行包和核心一致性。初测未安装，后续本机部署见下。

| 层次 | 入口和结果 |
| --- | --- |
| 主机 | Rust 管理器 53、保护 7、udp_burst 6、rust_root_tun_dns 2、direct_lab 15 项通过。JVM 主机检查 47 项通过。Python test_build、test_meow_patches、test_split 共 50 项通过，无跳过。 |
| DNS | dns_recovery_check.py 使用虚拟时间，连续 8 次失败后第 9 次新拨号在 575 ms 内发起，原复现为 1500 ms。检查连接池复用及代际。private_dns_scope.py 使用替身验证两组各 7 个归属分支，private_dns_order 和 private_dns_lab 本机回环覆盖普通、指定出口、503 和严格模式。 |
| 脚本 | Git Bash 模拟 boot-uplink、runtime-recovery、rust-handoff、route-transaction、uninstall-cleanup 均通过。未真实卸载。卸载清理变更随完整包交付。 |
| Android 隔离 | android-supervisor-isolated.py 的 integration 12 组、namespace 加 --handoff-fixture、real-core、traffic、exits 均通过。首次 traffic 在传包阶段超时，仅将 adb push 上限从 30 秒改为 120 秒后重跑。 |
| 唤醒与恢复 | H02 路由变更到快照 40–50 ms，10 秒重试预算内两个等待者在路由事件后约 30 ms 返回。H04 仅处理指定标记的连接。H10-04 同端点重新可达时新请求 10 ms、原在途请求 289 ms，两者均为本候选。 |
| 正常路径 | 实际核心在独立网络命名空间完成双栈 TCP/UDP、Fake-IP、游戏 DNS、按 UID 绕过及撤销、HEAD 后普通 GET、严格 DNS 失败及恢复。完整 traffic 的 H01 首次尝试 160/160 成功，恢复中位数 13.59 ms，P95 为 24.33 ms。 |

### 2026-12-29 正式签名本机升级

使用 --release 和原完整包重新构建，APK 摘要前缀 14b312bcdc3dfef3，证书与仓库固定指纹和手机原包一致。覆盖安装后复核实际 APK 摘要。A13 再现无入口，Graphite 被禁用且无其他已启用别名，初始禁用原因未知。仅将 Graphite 恢复默认状态后可解析并冷启动 MainActivity，未验证桌面刷新和手工选图标。

1.3.8 引导下从 h13 切到新运行组件，任务 confirmed，实际进程路径、回退指针、控制器和双栈 TUN 正常。KernelSU 完整包安装后核对待生效引导 1.3.10、卸载脚本、next-install 与当前状态摘要及已展开的运行清单。原 App files、shared_prefs 中的文件及模块配置、模式、保护策略在复核时逐项一致。手机命令行 HTTPS 返回 204。未重启，未验证新引导开机及真实切网。未发布。

### H01 同机对照

使用 --suite handoff 和同一套合成对端，按 A/B 两个方向、IPv4/IPv6 和 TCP/UDP 各测 20 次。基线为本地 h13 r52 运行包（摘要前缀 `9e65f3568fde2952`），与正式 r51 区分。按路由完成至首个正确回复的 recovery_us 统计，P95 取升序第 ⌈0.95 × N⌉ 项。完整 traffic 的数据单列，不并入对照。

| 顺序 | 成功 | 中位数 ms | P95 ms | 最大 ms |
| --- | --- | --- | --- | --- |
| 1 h13 | 160/160 | 14.80 | 24.35 | 30.63 |
| 2 候选 | 160/160 | 13.38 | 25.14 | 29.34 |
| 3 候选 | 160/160 | 10.68 | 22.91 | 28.04 |
| 4 h13 | 160/160 | 14.24 | 23.47 | 29.95 |
| h13 合计 | 320/320 | 14.34 | 24.20 | 30.63 |
| 候选合计 | 320/320 | 12.21 | 24.00 | 29.34 |

四轮均一次成功，errors、timeouts、old_path、unknown_path、stale 均为 0。候选首轮 P95 比第一轮基线高 0.79 ms，合并后未见持续变慢。

未覆盖真实 Wi-Fi 与蜂窝切换、运营商及外网私人 DNS、厂商换机、通知与主进程交错操作、弹窗手势和动画功耗、刷入与重启。独立命名空间结果只反映合成流量，无法推断实际射频和公网时延。启用私人 DNS 且配置私人出口保护 UID 时，无法确认归属的普通应用也可能收到 SERVFAIL，仍需真机核对。

## 4.6.6 发布包审核复核

2026-12-29，见[29 项核对和主机复现条件](REVIEW-4.6.6.md)。基线为 b3b3919 和本地正式包。Rust 41 项通过，Python 43 项通过、6 项跳过。等网传参、卸载错误分支和 DNS 补拨使用主机模拟，未在手机上操作，不能代替 r52 验收。

## 轻量模块隔离测试

| 入口 | 已覆盖范围 | 待验证 |
| --- | --- | --- |
| NX769J / wlan0 | 加密 DNS 和 IPv4 HTTPS 通过。运行、停服、恢复三轮 IPv6 TCP 均超时，停服时 wlan0 发出 SYN 未见 SYN-ACK | [换 Wi-Fi 或设备交叉定位](../docs/lightweight-module.zh-CN.md)，未测蜂窝切换 |
| --client | 三种迁移状态的控制脚本、热重载、测速、内存、通知状态和启停 | 完整界面与系统通知 |
| --recovery | 禁用、模拟跨重启、自启偏好、双版本失效及显式恢复 | 物理断电及真实故障开机 |
| NX769J / KernelSU | 1.2.9 在线准备、替换暂存、重启后自动接管至运行修订 44、另行维护引导并保留事务及配置 | 其他管理器、更多固件和物理断电 |
| android-split-live.py | 真实双栈 TUN、代理、DNS、连续两次更新、手选组、停止后应用、离线恢复、失败回退、卸载保留配置 | 物理 Wi-Fi 与移动网络切换 |
| --migration | 1.3.2 迁移、准备后修改保护和自启、损坏候选、早期阻断及恢复 | 真实开机时序 |
| Lab 界面 | 授权后准备回退，强停并重开查询上次任务，再取消，核心会话保持 | 原应用同签名升级、损坏组件修复界面 |
| --interrupt | 切换、故障回退与验证阶段终止独立工作进程，两次恢复检查 | 设备突然断电 |
| --protection | 受保护 UID 在切换与回退期间无禁止直连，停止与重新启动、严格 DNS、原生热重载 | 真实热点、严格 DNS 与全部故障点组合 |
| --skroot | 临时命名空间使用内层包安装、更新、热重载和移除 | 真实 SKRoot 管理器 |
| ModuleUpdatePlanCheck、ModuleStatusCheck | 兼容、待生效、重启与重连判断、分层修订 | 实际管理器状态和界面 |
| test_split.py、SplitPayloadCheck | 临时目录 A/B、完整性、更新中断、文件锁、清理、APK 内层摘要与分项说明 | 真实掉电、服务切换和 Root 部署 |
| SessionCheckTest | 仅恢复可见有效手选节点、严格 DNS 及策略状态判定 | Android 辅助 DEX、实际流量、开机恢复 |
| split-session-check.sh | 模拟运行中切换、启动失败回退、离线后确认 | 实际 TUN、会话接管、双栈出口和保护 |
| split-dispatch-check.sh | Git Bash 模拟运行目录、早期保护调用、首次安装、状态字段和事务限制 | 开机时序、真实保护和卸载 |
| android-split-files.py、pid-check.sh | NX769J 临时目录部署 A/B、新装、锁冲突、安装标识、缺件、重复接管、助手协议与策略读取、禁用和删除标记、PID 复用和启动标识 | 实际管理器暂存、内核配置、会话切换及恢复 |
| android-split-files.py 文件事务 | 独立收包、取消、失败抑制、重试、替换前后退出、移走收包目录后准备回退 | 活进程接管、独立常驻任务、实际设备重启 |
| android-split-files.py --tasks、RuntimeTaskCheck | NX769J 独立 Root 文件任务、发起 su 退出、丢失回执、按 ID 查询、并发互斥、提交前后中断、恢复与实际回执解析 | 其他管理器、真实运行会话、系统开机和 App 实机交互 |

[实施记录和复现命令](../docs/lightweight-module.zh-CN.md#9-本地实施记录)列出本地依赖和未验收场景。缺少历史 ZIP 时，发布包用例跳过，脱敏测试仍可执行。

## 自动化检查

### 持续集成（CI）

[.github/workflows/ci.yml](../.github/workflows/ci.yml) 在推送 main、PR 和手动触发时运行，只做主机检查，不打包 APK、不编译 meow-rs，也不连接设备。

| 任务 | 内容 |
|---|---|
| meow-rs fork source | [ci_meow_source_check.py](ci_meow_source_check.py) 按 `build_rust_core.py` 的固定提交和摘要下载 fork 源码，核对与模块共享的保护策略文件，再用 `rustc --test` 运行读取 fork 文件的 socket_table、udp_burst、udp_ingress。2027-01-01 起替代原补丁套用检查。 |
| Rust helpers unit tests | 在 Linux 上用 `rustc --edition=2024 --test` 编译运行 `socket-request`、`live-profile`、`supervisor`，再对 `protection` 执行 `cargo test --locked`。 |
| Module shell scripts | `module/*.sh`、`module.prop`、引导与试运行脚本不得含 CRLF；模块与引导脚本须通过 `bash --posix -n` 和 `dash -n`，`tests/*.sh` 须通过 `bash -n`。[ci_module_shell.sh](ci_module_shell.sh) 在 dash 与 bash 下各跑一遍 control.sh 的主机套件（配置替换、保护生命周期、TCP 保活、热点转发、游戏兼容、热点阻断、引导卸载），再用 bash 跑分离式引导的 split-dispatch 与 split-session。4.7.0 候选起。 |
| App compile and JVM checks | 安装 Android Platform 36 与 Build Tools 36.0.0，按 build.py 用 aapt2 生成 R.java，javac 以 Java 17 编译全部 App 源码。[ci_jvm_checks.py](ci_jvm_checks.py) 逐个编译运行 48 个主机 JVM 检查，SnakeYAML 2.5 与 org.json 20240303 按 SHA-256 固定。需要设备的 Android*Check，以及依赖 experiments/ 源码或分离包产物的 4 个检查列为未运行。编译出的 App 导出 MANAGER_STATUS.sh，交给 manager-status-check.py。4.7.0 候选起。 |
| Packaging and split runtime tests | test_build、test_split、test_dual_core_memory（手机与共享两个 meow 实例）、test_leak_check、test_share_guard、test_share_probe，以及安装回执检查 manager-receipt-check.py（M20）。4.7.0 候选起。 |

2026-12-31 本机（macOS、rustc 1.100.0）预检：补丁脚本通过，人为改掉一处上游锚点后按预期报错。`socket-request` 3/3、`supervisor` 69/69、`protection` 7/7 通过。`live-profile` 依赖仅在 Linux 和 Android 启用的代码，本机只对 `aarch64-linux-android` 做了类型检查，三个入口均无错误。脚本换行和语法检查通过。

2027-01-01 [PR #1](https://github.com/givsk983/MinClash/pull/1) 首次运行（ubuntu-latest x86_64，rustc 1.101.0），三项全部通过。`socket-request` 9/9（含 6 项仅在 Linux 启用的原生测试），`live-profile` 69/69，`supervisor` 69/69，`protection` 7/7。

4.7.0 候选前未覆盖 Java 检查和打包测试，见[4.7.0 清理](#cleanup-470)。仍未覆盖：APK 打包与签名、meow-rs 编译与单测、需要原生路由助手、Root、设备或网络命名空间的脚本（在真机上用 android-supervisor-isolated.py 运行），以及全部真机场景。

### meow-rs 改用 fork 构建

2027-01-01 起，`build_rust_core.py` 从 [givsk983/meow-rs](https://github.com/givsk983/meow-rs) 分支 `minclash/v0.30.0` 的固定提交 `a84f56c6`（源码包 SHA-256 前 16 位 `aedc5e5532cbbcf9`）构建，不再运行补丁脚本。该分支在上游 v0.30.0（`8e4e9484`）上保存 16 个 Android 移植提交，由原 `meow_patches.py` 逐步导出。原脚本、`meow-patches/` 与 `test_meow_patches.py` 已删除，留在 Git 历史。模块内核输入不变，不递增模块版本和修订号。

| 检查 | 结果 |
|---|---|
| fork 分支与原管线 | 逐文件比对原源码加 `meow_patches.apply` 的输出，本地分支、GitHub 下载的源码包和 `build/meow-source` 均一致，无换行符改动 |
| 共享保护策略 | fork 的 `protection_policy.rs` 与 `module-src/protection/src/policy.rs` 一致。人为改动模块一侧后，`ci_meow_source_check.py` 按预期报错 |
| 改读 fork 的测试 | socket_table 8/8、udp_burst 6/6、udp_ingress 3/3、direct_lab 16/16（基线改取上游原始源码），private_dns_order、private_dns_scope、dns_recovery_check（默认与 doh-h2）通过 |
| 未通过，与本次无关 | udp_lab 的 pktinfo 用例在 macOS 上失败（接口名 `lo` 不存在），改动前同样失败。private_dns_lab 因主机缺 cmake 无法编译 boring-sys |
| 其他 | test_build、test_split 改动前后结果相同（OK，2 项跳过） |

未运行完整 ARM64 内核构建（主机缺 cmake）。源码与原管线逐字节一致，编译输入不变。修改内核时：提交到 fork 分支并推送，再更新 `build_rust_core.py` 的 `COMMIT` 与 `SOURCE_SHA256`。改动 `module-src/protection/src/policy.rs` 时须同步 fork，否则构建和 CI 报错。

<a id="meow-rs-v0342"></a>

### meow-rs 升级到 v0.34.2（运行组件 1.3.15 r57 候选）

2027-01-01，本地测试包，未发布，未上真机。fork 新分支 `minclash/v0.34.2` 先把原 16 个 Android 提交变基到上游 v0.34.2（`387a890e`），得到 [`2a71d428`](https://github.com/givsk983/meow-rs/tree/2a71d428d8c321261aed73cc8f1564fc8759f17d)（test1）。第一轮审查后追加 5 个修复提交到 [`57aa1732`](https://github.com/givsk983/meow-rs/tree/57aa17329d4788586a0d2357b53874ffac6dcc4a)（test2），第二轮审查后再追加 2 个，当前固定提交 [`51f3bd6d`](https://github.com/givsk983/meow-rs/tree/51f3bd6dbe587734dcedad24a5bedd36f8f1f4c6)（源码包 SHA-256 前 16 位 `a32b4660ef069700`，test3），[全部差异](https://github.com/givsk983/meow-rs/compare/387a890e4ebf69fec304ca4bda21c833f37a811b...51f3bd6dbe587734dcedad24a5bedd36f8f1f4c6)。旧分支 `minclash/v0.30.0` 保留不动。模块递增到 1.3.15（67，r57），能力列表不变。

变基时按上游新结构改写的部分：

| 内容 | 处理 |
|---|---|
| S13 死域名 | 上游 0.31.1 起未写 `strict` 时正向死域名只警告，取代原 `Trial` 分级。fork 提交 [`83ae51c4`](https://github.com/givsk983/meow-rs/commit/83ae51c488ef8fb9c2124a5a658598e3ab1a9c2c) 把 `NOT` 下的死域名归入空载荷一类继续拒绝。Android 模块下规则解析失败仍拒绝（`effective_rule_strict`），显式 `strict: true` 时死域名拒绝 |
| 内联提供者 | 上游已原生支持 `type: inline`，删去原 Android 专用实现。`payload` 改为类型化字段，`module_trial.rs` 改读该字段，否则 App 生成的内联提供者会全部被拒。内联提供者载入失败在 Android 模块下仍视为错误 |
| DIRECT UDP | 上游改为单地址和多候选两种套接字，绑定后的套接字不再 `connect()`。入口接口过滤覆盖三个建套接字处和三条收包路径。TUN 快速发送改为向固定地址 `try_send_to`，并执行上游的本机目标检查，多候选会话走异步发送 |
| 其他 | 控制接口拆分后，延迟探测、配置重载、按应用保留连接移到 `routes/delay.rs`、`routes/config_reload.rs`。严格 DNS 的引导豁免改挂到上游新的代拨查询入口 |

Neon 审查 test1 后追加的修复（test2）：

| 问题 | 处理 |
|---|---|
| `-t` 拒绝不支持的静态节点（[S14](../KNOWN_ISSUES.md)） | 上游 #1047 起 `-t` 对静态节点解析失败报错，App 导入的订阅常含 SSR、Hysteria 1、TUIC v4 等节点，整份订阅会校验失败。[`43766d4b`](https://github.com/givsk983/meow-rs/commit/43766d4b803eead9f78fa0197551a691c475c8a1) 在 Android 模块下与启动一致，保留不可用占位，`strict: true` 仍拒绝 |
| 新顶层字段（[S15](../KNOWN_ISSUES.md)） | [`7be1b656`](https://github.com/givsk983/meow-rs/commit/7be1b65691248d38a9e8843b41a4c0e97255c09f) 拒绝非空的 `module`、`script`、`mitm`、`subscriptions`，以及开启 `inbound`、`advertise-exit-node` 或 `advertise-routes` 的 tailscale 节点。老式 Clash Premium `script:` 映射在上游解析阶段即报错，未处理。第二轮审查后 [`82dedd64`](https://github.com/givsk983/meow-rs/commit/82dedd64dbb472d796f2654640ad53bc73c81d5e) 补查内联提供者，远程提供者中的此类节点保留为不可用，`advertise-routes: null` 与空 `script` 不再误拒 |
| `system` DNS 与关闭 DNS | 同一提交忽略 `system`、`system://`、`dhcp://system` 上游（Android 上 discover 为空，v0.30.0 对后两者直接报错、对 `system` 当作主机名），整组清空时用模块默认上游。未开启 DNS（缺少 `dns` 或 `enable` 不为 true）会退到经 TUN 查询的 Android 系统解析器，模块下拒绝，严格 DNS 自行替换时除外（[`82dedd64`](https://github.com/givsk983/meow-rs/commit/82dedd64dbb472d796f2654640ad53bc73c81d5e)）；App 总写 `enable: true` |
| 强制重载的死域名判断（S13） | [`4bf451f2`](https://github.com/givsk983/meow-rs/commit/4bf451f2c5f3980c7c27554cdda5668933b18d18) 让 `RuleAdmissionOverride` 带上原配置的死域名判断，`strict: false` 不再因 Android 强制的规则严格度变成致命 |
| 按应用重载与 TCP 换代（R01） | [`3d5b3012`](https://github.com/givsk983/meow-rs/commit/3d5b3012cb5866e3046da0a4817450c407c5fce3) 只在全量重载推进 `tcp_generation`，按应用重载只持写锁保证顺序，不作废其他应用正在建立的连接，与 v0.30.0 一致 |
| 本机来源判断 | v0.34 新增外来来源检查，TUN 流量源地址不是 TUN 地址时拦截直连本机、链路本地等地址。[`57aa1732`](https://github.com/givsk983/meow-rs/commit/57aa17329d4788586a0d2357b53874ffac6dcc4a) 在查到所属 UID 时标为本机来源；第二轮审查指出 UDP 归属可能靠通配端口匹配到热点转发包，[`51f3bd6d`](https://github.com/givsk983/meow-rs/commit/51f3bd6dbe587734dcedad24a5bedd36f8f1f4c6) 改为只认 TCP 四元组精确匹配，UDP 仍按 TUN 地址判断。默认 `find-process-mode` 会查归属 |
| 关闭后的 UDP 快速发送 | 同一提交让 `CountedPacketConn::minclash_try_write` 在控制接口关闭连接后返回 ConnectionAborted，与异步和轮询发送一致 |
| 未采纳 | 多候选直连 UDP 快速发送：只影响性能，硬加会绕开首包换地址逻辑。按路径重载加 2 MiB 上限：启动读同一文件无此上限，会造成能启动却不能重载 |

| 检查 | 结果 |
|---|---|
| ARM64 构建 | test4（仅 `socket-request` 修 M22，meow 与 test3 相同）：运行包 `c1aed0884c8ed9a2`，分离包 `4b6ace9b5c5fb479`，APK 用发布密钥签名（`5970a4da9f7884de`），`socket-request` `57c579b5f8168439`。test3：`python3 build.py` 通过，`bin/meow` SHA-256 前 16 位 `9bc08af7c14cfe8b`，16 KB 页对齐。运行包 `2d09b9a1fef47155`，分离包 `17f0faef84d46246`，APK 误用构建脚本在缺少密钥时自动生成的密钥签名（`d89bcdce22d79ffc`，不能覆盖已装 App），真机测试改用发布密钥重新构建的 `76ab243fd41b13fd`；test1、test2 的 APK 同样误用该密钥。test2 为 `4807496ebf89067d`／`ecce30e52570fce6`／`1583ae604fe97b2a`／`1ed8df09dc402994`。test1 为 `68cd7de39bee8321`／`3b21ada816c46ab9`／`1598626c639fdb61`／`322bb11af1b5ff4b`。v0.30.0 基线用同一主机重建通过（本机已装 cmake） |
| 源码一致 | GitHub 源码包与本地分支逐文件一致，共享保护策略文件一致 |
| meow-rs 主机单测 | test2：meow-config 936（新增死域名覆盖用例）、meow-tunnel 382、meow-api 64、meow-listener、meow-common 全部通过。meow-config 集成测试 `dns_response_rules` 的一项在调试版默认 2 MiB 测试线程栈上溢出，原版 v0.34.2 不溢出、`2a71d428` 已溢出，说明来自 Android 移植提交；加大栈或 release 编译均通过，正式包不受影响，栈深来源待查。`relay_owned_tcp_phase2_idle_timeout_does_not_overshoot` 单独运行时在原版上同样失败，属本机环境。test1：meow-config 935、meow-tunnel 382、meow-api 64、meow-listener 139、meow-common 223、meow-proxy 1226（跳过 1 项）全部通过。meow-dns 430 通过、2 项失败，与跳过的 meow-proxy 用例一样在原版 v0.34.2 上同样失败或卡住，属本机系统解析环境 |
| Android 类型检查 | `cargo check --target aarch64-linux-android -p meow-app` 通过，test2 另编译 meow-config 的 Android 单测（含 `module_trial` 新用例，无设备未运行）。警告与 v0.30.0 基线相同，另有上游 `filter_excluded` 未使用 1 项 |
| MinClash 主机检查 | test3 复跑同一组检查全部通过（direct_lab 本次 16/16），meow-config、meow-api、meow-listener 主机单测与 Android 类型检查、Android 单测编译通过。test2 复跑：源码包校验、socket_table、udp_burst、udp_ingress、private_dns_lab、private_dns_order、private_dns_scope、dns_recovery_check（默认与 doh-h2）通过，udp_lab `--android` 交叉编译通过。direct_lab 16 项中 `recovery_starts_beyond_two_pending_and_survives_lag` 并行运行时偶发失败（1/15，单独运行 0/12），该实验用到的源文件与 test1 完全相同。test1：socket_table 8/8、udp_burst 6/6、udp_ingress 3/3、direct_lab 16/16、private_dns_lab、private_dns_order、private_dns_scope、dns_recovery_check（默认与 doh-h2）通过。test_build、test_split 46 项通过（2 项跳过）。udp_lab 结构检查随上游改为 3 处，pktinfo 仍因 macOS 无 `lo` 失败（改动前相同），`--android` 交叉编译通过 |

<a id="meow-rs-v0342-device"></a>

**真机验证（test3）**　2027-01-01，NX769J（RedMagicOS 11，Android 16，KernelSU），测试前为 App 4.6.12 与模块 1.3.10 r52，规则模式，订阅全部为 trojan 节点。方案与原始报告在本地 `build/device-test-1.3.15/`（未入库），由 Gemini Neon 执行，关键项已复核。

| 项目 | 结果 |
|---|---|
| 隔离检查 | `unshare -n` 中：`module_trial` 单测 3/3，meow-config Android 单测全量 938/939（唯一失败 `ech_dns::tests::ipv6_named_zone_id_does_not_get_rejected` 依赖具名网卡，隔离环境只有 `lo`）；`rust-profile-compat.sh` 通过；新增 20 项配置检查（S13、S14、S15、tailscale、DNS）全部符合预期，Clash Premium `script:` 映射按已知情况报解析错误；手机当前真实订阅 `-t` 通过，0 个 ERROR |
| 升级 | App 内「更新并生效」约 13.1 秒恢复 TUN 已连接，无需重启，运行组件 1.3.15 r57，`GET /version` 为 v0.34.2，重开 App 不再提示更新。引导部分仍为 1.3.10 r52 |
| 日志与稳定 | 0 panic、0 ERROR，`meow` 无墓碑；空闲 953 秒 `core.pid` 不变，RSS 43.7→37.2 MB，平均 CPU 0.45% |
| 流量与 DNS | cdnjs、百度各 5/5 HTTP 200，耗时与升级前同量级；代理和直连域名均解析到 fake-ip 并连通。配置关闭了 IPv6 DNS（`dns.ipv6: false`，无 `fake-ip-range6`），域名 AAAA 为空应答，`curl -6` 域名失败属配置预期；指定 IPv6 地址访问经代理 HTTP 200 |
| 订阅与分流 | 更新当前订阅 4.2 秒出预览，应用不超过 5.2 秒，无 PROFILE_REJECTED；增删一条应用分流（保存约 6.8 秒）期间 45/45 个并发请求 HTTP 200、0 次断连 |
| 重载复用（R01） | 修正后的 [android-reload-reuse.sh](android-reload-reuse.sh) 4 个阶段均 HTTP 200，重载后复用连接（`new=0`），重载应答 0.22～0.32 秒。原脚本传 `config.yaml`，被 v0.34 的路径限制拒绝（HTTP 400），且只认 `wlan0` |
| Wi-Fi 切换 | [android-wifi-recovery.sh](android-wifi-recovery.sh) 5/5 轮通过，30/30 探针 HTTP 200，路由就绪后 0.20～0.42 秒恢复，`core.pid` 不变 |
| 重启自启 | 设备可连后约 11.2 秒核心启动，13.6 秒 running，约 14 秒首个直连与代理请求 HTTP 200 |
| M22 | 强制停止 App 时 `socket-request` 两次 SIGABRT（stderr Broken pipe），与 1.3.14 记录一致，`meow` 正常。test4 修复后在同机对照：让 stderr 管道读端先退出再访问不存在的套接字，test3 版中止并留下同样中止信息的墓碑，test4 版退出码 1、无墓碑。test4 未整体上机，运行中的仍是 test3 运行组件 |

未覆盖：严格 DNS、私人出口 DNS、热点共享、受保护应用与防泄漏、蜂窝与双卡切换、QUIC/UDP 应用实测、KernelSU 以外的管理器和其他机型，以及含 SSR、Hysteria 1 节点或 Clash Premium `script:` 的真实订阅（仅在隔离检查中构造验证）。上游 0.31 至 0.34 的新功能（XHTTP、`fake-ip-filter-mode: rule` 等）未单独验证。

### H10-02 提前请求与实际出口

2026-12-28，NX769J，原 r52 测试包 `7343960dca5b`，当前工作区基于 `b3b3919`。上轮 4 次 curl 35 的原始记录只有 curl 和较慢的 ip 采样，没有逐条内核日志。以下结论依据同机复现。

[真机脚本](android-wifi-recovery.sh) 增加可选 [带标记路由探针](marked-route-watch.c)。每约 5 ms 新建两个 UDP 套接字，保留 Android 原标记并加上 0x1000000，分别对 IPv4、IPv6 做 connect，仅读取路由结果，不发数据报。它反映测试目的地的内核选路，不保证具体 TCP 对端可达。另用 ip monitor 记录 wlan0 默认路由，在设备上筛选两个测试域名的内核日志，不输出节点、地址或其他域名。epoch_ms 和核心 UTC 可直接对齐，boot_ms 对应 uptime，ip -ts 使用设备本地时区。事件回调、日志和采样都有误差，时间差为观察值。

原包首次 5 轮仅跟踪路由事件，30 次 HTTP 200。随后 3 组有探针的测试完成 5、5、4 轮，末组第 5 轮只留下开网记录，无法判定，不计入统计。14 轮中 11 次提前请求 curl 35，全部匹配同域名的 Network is unreachable，直连 5 次、代理 6 次，错误日志比首次测到标记 IPv4 可用早约 5～182 ms。IPv6 此时已有路径。不能把默认策略规则出现、IPv6 可用或核心 running 视为 IPv4 也可用。明确无路由仍立即失败，未加固定等待，也未将代理降级为直连。

**隔离对照**　`--suite exits` 中保留 IPv6 撤掉 IPv4，普通直连 IPv6 TCP/UDP 立即可用，IPv4 返回明确失败。受保护 UID 依赖 IPv4 的 P1，两族的 6 项请求均失败，未到达回显端。恢复 IPv4 后 6 项全部经代理。反向只撤 IPv6 时，直连 IPv4 可用，P1 仍能服务两个目标地址族。控制实验检验的是代理第一跳依赖，未采集用户订阅节点地址。

**另案**　带探针首组第 5 轮，百度提前请求 curl 28，DNS 已完成（36.839 ms），核心 07:41:14.269 UTC 命中 DIRECT，07:41:19.271 超时。带标记路由恢复后同域名新请求成功。尚无该次解析候选及逐个拨号时序，不能据此断言是哪一族静默。下一步用受控双栈目标分别模拟单族静默和另一族稍后恢复，保留安全策略和原请求总预算。

### H10-03 重复快照与 DNS 接管

原包带探针第二组第 2 轮，IPv4 默认路由早于 IPv6 约 184 ms。两条测试 AAAA 查询从 wlan0 发出，约 5 秒后从 minclash0 重发。标记命中后和复测 4 次 curl 28，DNS 均未完成。前后抽样都看到 TUN IPv6 路由，当轮未捕获直接删除事件。隔离环境可稳定复现相同风险，依次输入双栈、空、两次仅 Wi-Fi IPv4，旧包第二次删除接管并退出 90。先前 H10-01 的 10 轮观察不能覆盖这一情形。

[路由同步](../experiments/rust-core/module-trial.sh) 从完全离线后的首次仅 Wi-Fi IPv4 快照开始，记录一次整数 uptime 加 2 秒的清理门限，重复事件不续期。约 1～2 秒后首次巡检仍为单栈则清理。仅推迟删除已有接管，未创建新的 IPv6 出口。双栈或其他接口到达立即退出该状态。没有 sleep、额外轮询或新连接等待。原生和 shell 共用同一判断。单栈保持期内的 IPv6 无路由由核心处理。

**连续快照候选**　`46a1cf7b5ad577ab97499e605d884e662a8ae80794f173d4a3f81df2c6ef43b6`。namespace、exits、traffic、integration 及 shell 回退均通过。模拟时钟验证第 1 秒保留、第 2 秒清理，未安装时不新增，双栈恢复后不沿用旧门限。两组各 5 轮实机回归，10 轮启动时都在 Dozing。共 60 次请求，50 次 HTTP 200，0 次超时。规则刚出现时 10/20 成功，另外 10 次 curl 35 全部对应内核无路由，早于 IPv4 标记探针首次成功约 10～89 ms。命中后 20/20、复测 20/20，最大 DNS 用时分别为 56.360、28.227 ms，最大首字节 1345.393、1208.336 ms。观测到测试域名 80 条 IPv6 UDP DNS 请求均从 minclash0 发出，wlan0 为 0。未观察到核心身份改变。当前探针更早发起请求，不能与 H10-01 的提前失败比例直接比较。

本地 `build/h11/before.log`、`build/h11/after.log` 为脱敏逐次记录。复测使用工程文档第 5 节的 NDK clang，按 handoff-fixture 同样的参数编译 tests/marked-route-watch.c，SHA-256 为 `5ab83e8cd3fad7f8460688068b7e7bb3c23b4894d782e578e241cdf0e4cbd0b8`。在测试机临时目录放入已验证的可执行探针，通过 USB 传入环境变量 MARKED_WATCH 指向其绝对路径，再执行 `sh -s -- --wifi-cycle --trace` 并将 tests/android-wifi-recovery.sh 作为标准输入。未指定探针时保留低频采样。每轮检查早期请求的日志，脚本成功退出仍可能包含提前请求的快速失败。

### H13 唤醒与候选回归

2026-12-29，App 4.6.6（105）与 Rust 1.3.10 r52，未发布。本轮使用已在专用机运行的 h13，未安装新 APK、刷模块或重启。与下节 H10-05 相同的核心、运行包和回退槽。

**H09-E / A01**　从无凭据锁屏唤醒，滑回最近任务中的已装 MinClash 概览。通过只读 UiAutomation 按包名过滤，仅核对状态和速率字段变化。连续两轮，每轮约 850 ms 采样五次，分别 5、4 个有效页面样本，另一次尚无节点。9/9 显示 TUN 已连接，两轮均观察到上下行速率字段刷新。应用 UID、Shell、Root 并发对同一百度 IPv4 HTTPS 地址发 HEAD，6/6 HTTP 200，首字节 198～243 ms。此处验证已装 App 恢复，未用新 APK 覆盖安装。

息屏独立对照。Dozing 时应用 UID curl 7，同期 Shell、Root 200。再次单发应用 UID 请求，前后只读比对 `iptables -nvxL zte_fw_data_align_out`，对应 REJECT 计数 0→1。仅唤醒、不解锁，1 秒后该规则消失，同一 UID 请求 200。未更改防火墙或电源策略。只归因本次样本。原配置、保护、模式、令牌摘要和核心会话、TUN 接口身份均未变，最终恢复锁屏，Wi-Fi、移动数据开启，热点关闭。

**H06 / P04**　主机运行 `python -m tests.private_dns_lab`，临时证书、回环代理及本地 HTTPS 应答器覆盖严格 DNS 配置的两个 IPv4 和一个 IPv6 地址标识。逐个核对代理目标、端口、TLS 和 DNS 回包。未信任证书时 3/3 失败，单独信任测试根后 3/3 收到预期 A 应答。普通、私人 A、私人 B、HTTP 503、严格 DoH 的服务端请求计数为 3、7、3、1、3。未修改系统信任。使用实际 DnsClient 和模拟代理，未走 Android 严格策略装载或物理 IPv6。沿用 h13 exits 的失败关闭证据，设备端严格加密成功仍待测。

**A13**　备用机的默认 LauncherGraphite 被禁用，其余四项为清单默认禁用，系统查询 MAIN/LAUNCHER 返回空。图标设置原先回退到石墨灰并忽略再次点击。候选将展示用图标与可选入口分离。LauncherIconCheck 覆盖默认、缺失、全禁用及五种显式选择。AndroidLauncherCheck 用最终 APK 在临时目录只读核对系统状态，返回 missing=true。未修改真实桌面入口，实际点击与桌面刷新仍待安装验证。

**回归范围**　Python unittest discover 49/49，JVM 48 个入口成功（含生成脚本、69 条历史任务回执及包校验）。最终 APK 在备用机临时目录通过 AndroidLauncherCheck、UpgradePreflightCheck、AndroidRoutingCheck、AndroidInventoryCheck，未运行需要独立安装的通知与优化 Instrumentation。android-supervisor-isolated.py 的 integration、namespace（含 handoff-fixture）、real-core、traffic、preflight 均退出 0，H01 双向双栈 TCP/UDP 160/160 成功。已完成的 exits 见下节，未重复计数。

**外部条件**　wlan1 无全局 IPv6，蜂窝为 IMS 且没有 INTERNET 能力，未断开 Wi-Fi。缺受控双栈热点和客户端，未动实际热点。保护列表仍为空，未新增受保护 App。沿用前轮代理探测 504 的记录。H09-A、C、D 的物理双向、逐族真实代理出口和受保护 App 仍待测。

**交付**　`dist/local-4.6.6-h13-r52/` 中 SHA256SUMS.txt 记录全部摘要。APK SHA-256 为 `7b9b3a49af34470c3f3bac17cf3645a6ff1b8090d71e41ad5f8c7a2bd06edec0`，外包为 `f4198e919526e0ef050bfc0a4c3b4cc7d71c0f85a813ab9e007a28de1dd92435`。v3 签名证书符合项目发布证书，内嵌模块、运行包与各自导出文件逐字节一致，核心与真机相符。

### H09-D 与 H10-05

2026-12-28，部分完成。NX769J、USB Root、双栈 wlan0、b3b3919 加本地未发布 1.3.10 H12，核心 SHA-256 为 `5559a898649958a63a35fd0b1f09f050ce86974bbccc080320cccc32d1411c94`。通过 control.sh、控制套接字和 curl 测试。每次控制返回后约 10～30 ms 发起首个新请求。下表为切换后样本，不含基线。百度 HEAD 与 cdnjs.cloudflare.com/cdn-cgi/trace GET 对照核心日志，仅比较出口 IP 是否相同。首字节从 curl 发起计时。

| 操作 | 控制耗时 | 新请求 HTTP 200 | 出口及首字节 |
| --- | --- | --- | --- |
| 规则→全局→规则→直连→规则 | 380～410 ms | 8/8 | 百度依次为 A、直连、直连、直连，回显依次为 A、A、直连、A。最大 918 ms |
| 同组 Trojan A→B→A 两轮 | 370～420 ms | 8/8 | 百度始终直连，回显 B、A、B、A。去程最大 893 ms，回程最大 525 ms |
| 临时 PROCESS-NAME 指向 B，再撤销 | 360、320 ms | 4/4 | 应用 UID 由 A 到 B 再回 A，切换后 482、360 ms。Root 始终 A，1692、647 ms |

模式和节点各 4/4 对 HEAD 的第二次均复用 TCP。节点首轮试跑对 trace 使用 HEAD 返回 404，表中采用改用 jQuery 静态资源重测的两轮。应用测试在亮屏未解锁状态用 BusyBox setuidgid 10528:3003 发起，持 action.lock 通过 PUT /configs 加载临时规则并恢复原文件，未修改持久配置。只验证 UID 匹配，未操作 App 界面。设备保护列表为空，严格 DNS 关闭，缺受保护 UID、另一实际应用和 UDP 对照，未连续监测切换窗口泄漏。

**H10-05 可复现**　对同一 jQuery 资源用 curl 每 3 秒发一次 HEAD，在两次之间操作。应用 UID 与 Root 同测，空操作两轮 4/4 复用，重载相同配置两轮 4/4 重新连接，增删规则各一轮共 4/4 重新连接，均返回 200。一次长测试中 curl 退出 7，未纳入，逐轮唤醒后完成上述对照。另在 Dozing 且不改规则时应用 UID 两域名均 curl 7，Shell 和 Root 均 200，亮屏应用 UID 成功，原因未定。

独立复测仅限运行配置与磁盘一致的专用测试机，重载可能中断其他流量。Git Bash 运行 `adb -s "$serial" shell sh -s -- --reload-same-profile < tests/android-reload-reuse.sh`，脚本 SHA-256 为 `e0bec2bb518d97c9f5e189aec30d34cef40f8d0a7d32dbf350b5dc51e94638bf`。仅统计首个请求在操作前完成、控制返回在第二次发起前且两个 HTTP 200 的样本。Root 第二次请求空操作 new=0 两次，首字节 246、128 ms，同配置重载 new=1 两次，400、458 ms。下一轮定位连接关闭来源，区分必须撤销的旧策略连接与未受影响的连接。

原节点、规则模式和息屏已恢复，22 个选择组无差异。配置、保护文件和模式摘要一致，核心 PID 18924、启动计数 15842193、TUN ifindex 38 不变，running、wlan0，Wi-Fi 和移动数据开启，热点关闭。无生产改动或版本变化。

#### H10-05 候选 h13 复测

Rust 1.3.10 r52，未发布。运行组件 SHA-256 为 `9e65f3568fde29523450dfc92bad50bb588700cc90e04ba7815016adb27b99bb`，核心为 `552e10005785cc956767deed377b1bd4b34006c3542f503b355616fec47f00e3`。旧版 PUT /configs 在交换路由表时批量撤销 TCP，旧版隔离日志记录 connections_dropped=2、ConnectionReset、退出 53。新版保留代际检查，仅对无动态来源且其他字段等价的配置缩小撤销范围。强制更新、一般路由变化及无法安全分类的差异仍走原路径。

- Android 隔离。沿用本轮已完成的 `android-supervisor-isolated.py --suite exits` 结果。IPv4、IPv6 各五组，保持两组、撤销三组，10/10 符合预期。应用规则变更后新流由 P2 回显，受保护 UID 保持 P1。H07 代理失败阻断、严格 DNS 和 H10-04 对照通过。
- 真机 wlan0。按上方独立探针，重载后 Root 第二次请求 2/2 复用，首字节 199、212 ms。亮屏应用 UID 加 Root 同测，空操作 4/4 复用，同配置 4/4 复用（90～133 ms）。增删应用规则时 Root 2/2 复用，目标 UID 2/2 重连，均 HTTP 200。未指定地址族，切换后的远端出口回显未取得完整记录。
- 续测 wlan1。仍为同一核心会话和 TUN 接口。持有 action.lock，以应用 UID 与 Root 各发一对 IPv4 百度 HEAD，间隔 3 秒，约 1.4 秒时通过控制套接字 PUT /configs 加载原配置或首条加 PROCESS-NAME,io.minclash.app,REJECT 的临时副本。空操作、同配置各 2/2 复用，同配置首字节 35、44 ms。添加及撤销时 Root 2/2 复用，目标应用分别为 200→拒绝、拒绝→200，核心命中 REJECT，撤销后首字节 233 ms。没有将预期拒绝计作成功建连。恢复原配置后选择组零差异，配置、模式、保护及待处理令牌摘要不变，confirmed、running、rule，热点关闭，恢复息屏，直连 200。previous 仍为 h12，可用模块回退。
- 限制。wlan1 无全局 IPv6 地址及 IPv6 默认路由，强制 IPv6 查询失败。原代理访问回显站点超时或重置，五个已选节点对百度的延迟接口均返回 504。不能据此判定节点故障。保护列表为空，未新增保护策略。应用 UID 探针未覆盖实际 App 界面、受保护 App 或真实双栈逐族出口。后续在双栈 Wi-Fi 和可用代理上按相同请求对分别强制 IPv4、IPv6，核对出口回显及未选应用。

### H10-04 双栈直连在途拨号

复现 H10-02 另案的一种可行机制。不能反推当时外网对端的所有地址和状态。[直连实验](direct_lab.rs) 以暂停时钟令一族静默，另一族先无路由、180 ms 后恢复。两种顺序均出现同一现象，后发请求在第 220 ms 成功，旧请求耗尽 5000 ms。Android 双命名空间实验将 race.test 的 A 和 AAAA 指向隔离对端本地地址，保留 DNS，先撤 IPv4 默认路由，确认 IPv6 SYN 被丢弃，再恢复 IPv4 并对相同目标新建连接。旧核心新流 9 ms 收到回显，旧流读取超时，exits 退出 51。

[内核补丁](https://github.com/givsk983/MinClash/blob/376b88a63485ae23b83cf1c66baa4f092226fc02/meow_patches.py) 仅给 TUN DIRECT 双栈并发拨号一次补拨机会。候选明确无路由、原有其他候选仍在拨号且队列已发尽时，后续 DIRECT 连接成功可唤醒同一公开 IP 和端口。补拨仍走原来的连接逻辑，保留系统判定、原请求期限及最多两条在途拨号。没有其他候选时直接返回。成功通知只在进程内传递，队列有界，丢失通知沿用原处理。权限拒绝、拒绝连接、不同目标、代理均不触发。未改变 UDP 或已完成的失败请求。

**实测**　`python -m tests.direct_lab` 先失败（5000 ms，期望 260 ms），修复后 15/15 通过。IPv4、IPv6 两种顺序原请求均在第 260 ms 完成，后发请求第 220 ms 完成，单独无路由为 0 ms。另验不同端口、拒绝连接、权限错误、非 DIRECT 和重复成功信号。时间均来自模拟时钟。使用固定版本源代码运行 `python build_rust_core.py --offline`，Android 实机隔离 `--suite exits` 三轮都通过，旧连接分别耗时 280、263、294 ms，新连接分别耗时 6、7、11 ms。计时从各自发起请求开始，包含测试 DNS 和回显。未对外网原请求逐个候选地址做跟踪，受控测试不能证明外网当次也是这种组合。

**构建标识**　1.3.10 build 62 revision 52 本地测试版，未发布。相对 H10-03 的运行包仅改变 bin/meow 和校验清单。已核对完整包内的 runtime.zip 与测试包逐字节相同。H10 编号表示任务，h11、h12 仅为本地测试目录。

| 文件 | SHA-256 |
| --- | --- |
| build/h12/runtime.zip | `e61101bc7d8fbbb3056573008821d32c30fcc8ca70fee40fcb4300be6a1a9bf9` |
| build/h12/MinClash-Root-arm64-v1.3.10-rust-split-h12-test.zip | `83b6f3491af1744d0a6bccb5cfaa698704bad4e54c5e31ecaa9e6f1bfa7ae3db` |
| bin/meow | `5559a898649958a63a35fd0b1f09f050ce86974bbccc080320cccc32d1411c94` |
| helpers-tun | `b7d4faa570c22ec5238d22ee2126051fa5be37f0176829b3b16b770ae56fbe32` |
| helpers-dns | `f5567611b10b4ed48378a8f59958c7d4b262974c83839d586ea731b5fd865561` |

**最终回归**　上述运行包通过 `--suite real-core`、`--suite traffic`、`--suite namespace --handoff-fixture`、`--suite integration`（12 项）和三次 `--suite exits`。H08 两个 4 秒窗口每族 TCP 10/10、UDP 100/100，切换时 IPv4 30 次、IPv6 31 次经 B。两个窗口核心消耗 110、111 ticks。旧连接复用、受保护 UID 无直连、同名严格 DNS 失败关闭均通过。测试工具另有 2 项 DNS 单测通过。

真机仍用规则模式，按 H10-03 的探针流程跑两组各 5 轮。以 `python tests/wifi_recovery_report.py build/h12/after.log` 复核原始记录。报告要求 5 轮成组、请求完整、两个名称都在 TUN 观测到、无 wlan0 同名 IPv6 DNS 请求。提前 curl 35 必须在其请求时段内找到唯一的同名无路由日志，时间早于带标记 IPv4 首次成功。出现其他错误需单独核查。

| 阶段 | HTTP 200 | 超时 | curl 35 | 成功请求最大首字节 |
| --- | ---: | ---: | ---: | ---: |
| 默认策略规则出现 | 15/20 | 0 | 5 | 659.128 ms |
| 标记 IPv4 路由命中 | 20/20 | 0 | 0 | 592.136 ms |
| 延后复测 | 20/20 | 0 | 0 | 604.533 ms |

第 4、8 轮两项及第 10 轮百度请求提前失败，均有明确无路由记录，早于标记 IPv4 首次成功 10.5～120.2 ms。80 条可识别的测试 IPv6 DNS 请求均走 TUN。没有确认这 10 轮外网流量中发生了多少次补拨，补拨有效性以受控实验为准。不能把不同轮次的提前失败比例变化归因于补拨。

**H09-E 网络部分**　10 轮开始前均为 Dozing，各轮核心身份未变。最后一轮结束后单独在锁屏状态唤醒，约 40 ms 后发起请求，两个 HTTP 200，首字节分别 374.946、470.598 ms。唤醒前后核心身份相同，随后恢复 Dozing。未解锁，未测 App 界面刷新。手机最后为 confirmed、running、rule、wlan0，Wi-Fi 和移动数据开启、热点关闭，实际运行的核心摘要与上表一致。配置和保护摘要未变，临时探针已清理，原 r51 仍为 previous，可使用模块自带回退。H09-A 仍无可用蜂窝默认出口，H09-C 需可控单栈热点，H09-D 尚未切换手机真实策略。

### H10-01 双栈 Wi-Fi 恢复首批 DNS 超时

2026-12-28，NX769J，USB root，规则模式、热点关闭。基于 `b3b3919` 和本地待发布改动，沿用 1.3.10 r52。仅用模块自带更新流程切换运行组件。测试只切换 Wi-Fi，移动数据开关一直开启，断开后未见蜂窝默认出口。没有修改手机配置、保护规则、订阅或信任库。

**复现**　r51 运行组件 `2dc5cd91a452`。关闭 Wi-Fi 约 1 秒，确认无默认出口，再开启。首次观察到 wlan0 策略规则时并发请求百度首页和 Cloudflare CDN，约 550 ms 后再次并发，每次限时 3 秒。首轮 4 个均成功，第 2～5 轮共 16 个 curl 28，域名解析均未完成。追加抓包 3 轮中有 2 轮失败，两轮各有 4 个测试域名的 A/AAAA 查询经 IPv6 从 wlan0 发出，约 5 秒后经 minclash0 重发获答。抓包只统计两个测试名称的 UDP 53，不能推断其他域名或协议。

**第一版**　仅在完全离线时保留已有 IPv6 接管路由。Android namespace 旧包先报 86，新包通过。运行组件 `5124784a7d41` 的 3 轮抓包、5 轮原流程未见 DNS 超时，后者有 5 个首请求返回 curl 35。另测 5 轮观察到策略规则已经出现，但带 0x1000000 标记的 IPv4 路由查询还未命中 wlan0，核心有 ENETUNREACH。故把规则出现和出口可用分开计时，保留提前请求的失败记录。

**补充复现**　再跑 5 轮，同时测规则出现、标记路由命中、延后复测三个时点。第 3～5 轮离线时 TUN IPv6 默认路由尚在，恢复首次采样却已消失，随后重建。30 次请求中 14 次 DNS 超时，另有 4 次提前请求 curl 35。离线后插入仅 IPv4 的 Wi-Fi 快照，第一版在 namespace 报 89。单看离线快照不足以覆盖此问题。

**第二版**　[模块路由](../experiments/rust-core/module-trial.sh) 和 [原生同步](../module-src/routing.rs) 在完全离线和恢复首帧仅有 Wi-Fi IPv4 时，保留已有 IPv6 接管，不凭空新增。IPv4 和明确可用的 IPv6 当次生效。后续仍仅 IPv4 则正常清理。没有新增等待、修改系统拒绝路由或替换出口。真实路由就绪前的明确无路由仍快速失败。

**复测命令**　需已授权可断网的 USB root NX769J、可恢复的双栈 Wi-Fi、无热点、无可用蜂窝默认路由。Git Bash 下从仓库根运行 `adb -s SERIAL shell sh -s -- --wifi-cycle --trace < tests/android-wifi-recovery.sh`。使用 LF 文件。省略 --trace 时只测请求与路由。探针按系统 uptime 记录时刻，tcpdump 为设备墙钟。实际执行通过 adb shell 传入相同脚本正文及参数。带标记路由使用 1.1.1.1 做 IPv4 路由查询，不发往该地址，不代表每个目标的端到端连通性。

**最终真机结果**　第二版两组各 5 轮。每个时点各 2 个 HTTPS HEAD，成功要求 curl 0 且 HTTP 200。开网至标记命中、规则至标记命中均为首次采样差值，单位 ms，包含命令开销。DNS 列为可识别的两个测试域名 IPv6 UDP 53 查询数。

| 轮次 | 开网至标记命中 | 规则至标记命中 | 提前成功 | 命中后成功 | 复测成功 | TUN DNS |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 2130 | 70 | 2 | 2 | 2 | 8 |
| 2 | 1910 | 90 | 2 | 2 | 2 | 8 |
| 3 | 2100 | 160 | 2 | 2 | 2 | 10 |
| 4 | 2060 | 80 | 2 | 2 | 2 | 8 |
| 5 | 2100 | 80 | 2 | 2 | 2 | 10 |
| 6 | 2120 | 170 | 1 | 2 | 2 | 8 |
| 7 | 2010 | 70 | 2 | 2 | 2 | 10 |
| 8 | 2110 | 200 | 1 | 2 | 2 | 10 |
| 9 | 2280 | 370 | 0 | 2 | 2 | 8 |
| 10 | 2080 | 90 | 2 | 2 | 2 | 10 |

60 次中 56 次 HTTP 200，0 次 curl 28。第 6、8 轮 CDN 和第 9 轮两个提前请求在观测到标记命中之前返回 curl 35，耗时约 40～130 ms，均完成 DNS 和本地 TCP，不能仅凭采样将每个错误归因到同一目的路由。标记命中后首试及延后复测各 20/20，最大 DNS 时间分别为 25.348、30.346 ms，最大首字节时间 455.494、465.731 ms。共观测 90 条 TUN 查询，wlan0 同口径为 0。所有轮次离线及恢复采样均保留 TUN IPv6 默认路由，核心身份未变。每轮切换前均观察到 Dozing，未唤醒手机测试 App。

**构建与回退**　用 manager-test 的已校验 r52 组件复用原核心及 Resolver DEX，重新构建 live-profile、替换 rust-trial.sh、重算内部与外层清单，verify_runtime 和 verify_outer 均通过。中间版已通过标准流程回退 r51，再热更新至最终版。结束时 confirmed、running、rule，实际 meow 路径指向最终版本，previous 为原 r51，可通过模块运行组件回退功能恢复。配置与保护文件摘要前后相同，Wi-Fi、移动数据均开启，热点关闭，两项 HTTPS 复核均为 200。未发布。逐次脱敏记录在本地 `build/h10/measurements.log` 和 `build/h10b/measurements.log`。

| 文件 | SHA-256 |
| --- | --- |
| build/h10b/runtime.zip | `7343960dca5b1e0599580c3a2b5e27006031a2cce30821596736f436655cae77` |
| MinClash-Root-arm64-v1.3.10-rust-split-h10b-test.zip | `7b5b133749aab1c479afd6a9ab3d267e3b51924563d84349a0a6e9ee9dc86d8e` |
| helpers-tun | `c14bea72d8c70990339f0e37f0c9794ebb1a12c3c999bac6d526d01f49275927` |
| helpers-dns | `e81c9384c629f72a482ef0fa2b45dcf299f5df34421eb6036c3460b0e87772a8` |
| handoff-fixture | `a8af7716e9d161f028db53605eee0eb1b2190a4b6ce6c07cb5472eda08257189` |

**最终包回归**　按工程文档第 5 节运行 `python tests/android-supervisor-isolated.py`，指定上表 runtime、摘要和设备编号。四组均退出 0。主机 `rustc --edition=2024 --test` 分别编译运行 module-src/supervisor.rs 和 tests/rust_root_tun_dns.rs，52/52、2/2 通过。Git Bash 下 `tests/rust-handoff-check.sh module/control.sh build/h02-supervisor.exe` 另验 shell 回退。

- `--suite namespace --handoff-fixture` 覆盖 H10 两个失败样本、单栈清理和恢复、H04 两个入口的六种核对。
- `--suite exits` 在 P1 建立 IPv4、IPv6 两个 TCP 长连接，切换到 P2 后验证新流，再用原套接字回显，P1 下载至少增加 18 字节，P2 同期不变。H06 使用同一工作目录和同名同 ID 的 boundary.test TXT。普通会话收到明文对端答案，严格会话和部分恢复期间均失败关闭，明文计数不增长，切回普通会话后重新收到答案。每步都覆盖双栈 UDP/TCP。此处策略改变会重启隔离核心，未测同进程私有缓存。H07 保护与普通 UID 对照通过。
- `--suite traffic` 单栈先恢复、双向切换、UDP 静默、游戏 DNS 和 UID 旁路通过。H08 稳态及切换各 4 秒，每组每族 TCP 10/10、UDP 100/100，切换组两族各 30 次经 B。
- `--suite integration` 12 项脚本通过，包括路由事务、热点、游戏、常驻进程、离线恢复和启动出口。

**下一步**　H09-A 需有蜂窝默认出口，H09-C 需受控单栈热点。H09-D 尚未切换手机真实代理策略。若带标记路由已可用仍见 curl 35，另查目标地址族与拨号错误。当前处理只保留已有接管，未验证离线前已为单栈或连续多次仅 IPv4 快照后才恢复 IPv6 的情况。

### H03 至 H09

2026-12-28，NX769J。H03～H08 使用 H01 的 1.3.10 r52 manager-test 运行组件和临时目录，测试基于 `b3b3919` 加现有未发布改动。H09 使用手机原有的 **1.3.9 r51**，由实际运行槽的 runtime.prop 确认。没有安装候选、改动订阅或更改生产版本。

**复现入口**　按 [工程文档第 5 节](../docs/network-handoff.zh-CN.md) 重编三个测试程序，在仓库根目录运行。设备测试要求独立网络命名空间、veth、TUN，exits 另需设备端 curl 支持 Unix 套接字。测试使用两枚有联网权限的系统应用 UID，仅给临时套接字设置归属，不启动相应应用。

```powershell
$runtime = 'build/MinClash-Root-arm64-v1.3.10-rust-runtime-manager-test.zip'
$digest = '8f6d1ac14b01efed106177fac7b6fc2bde81cd87ae46f3e457680de70d8ad905'
$serial = '<设备编号>'
python -m tests.direct_lab
python tests/dns_recovery_check.py
python -m tests.private_dns_lab
python tests/android-supervisor-isolated.py $runtime $digest --serial $serial --suite traffic
python tests/android-supervisor-isolated.py $runtime $digest --serial $serial --suite namespace --handoff-fixture
python tests/android-supervisor-isolated.py $runtime $digest --serial $serial --suite exits
```

Windows Rust 1.99.1，Android arm64 API 28。私人 DNS 实验使用本机 OpenSSL、缓存的 Cargo 依赖、CMake、`build/noasm.cmake`、`build/rust-mihomo/libclang/clang/native` 和 `build/pdns-src/target`。仅在临时测试客户端加入回环服务的测试证书。探针最终 SHA-256 如下。

| 文件 | SHA-256 |
| --- | --- |
| helpers-tun | `4c8b844299c96f3591b7a0c2a6ea02885fad5f573b436a84784feba277ceb338` |
| helpers-dns | `e81c9384c629f72a482ef0fa2b45dcf299f5df34421eb6036c3460b0e87772a8` |
| handoff-fixture | `a8af7716e9d161f028db53605eee0eb1b2190a4b6ce6c07cb5472eda08257189` |

本地 `build/h03-h09-observations.log` 保存分组记录和真机第 4、5 轮采样，`build/h07-h08-combined.log` 保存后续组合复测。下表 H05、H06 的时间取自前者。

#### H03 单栈先恢复

[traffic-check.sh](traffic-check.sh) 在同一真实 TUN 会话中切换两个虚拟出口。第一轮 IPv4 先切至 B，IPv6 先留 A、再删除其默认路由、最后恢复到 B。返回双栈 A 后对调地址族。每一步用 [tun_probe.rs](../experiments/rust-core/examples/tun_probe.rs) 并发新建四条流，以请求标识和回显对端看到的来源判断实际出口。以下是最终一次复测的毫秒数，从探针启动四项任务前计时，包含线程调度。每格仅一条新流。

| IPv4 / IPv6 路由 | IPv4 TCP | IPv4 UDP | IPv6 TCP | IPv6 UDP |
| --- | ---: | ---: | ---: | ---: |
| B / A | B 12.320 | B 14.546 | A 13.032 | A 18.344 |
| B / 无 | B 23.872 | B 12.331 | 重置 16.504 | 拒绝 12.129 |
| B / B | B 26.615 | B 17.660 | B 16.139 | B 16.578 |
| A / B | A 19.585 | A 14.437 | B 13.021 | B 23.299 |
| 无 / B | 重置 11.238 | 拒绝 6.153 | B 13.327 | B 6.751 |
| B / B | B 22.175 | B 13.456 | B 21.120 | B 13.996 |

两次撤路均在 300 ms 单次读取超时前返回明确错误，健康族首试成功。另让对端接收四个 UDP 请求但不回包，发送方均只读超时，未收到合成错误。每步核实 Netlink 快照仍非空，使用生产发布函数在测试目录检查 `direct-network`，分族或缺一路时清空，双栈同出口后恢复。此项核对发布结果，不声称测试内核读取了生产目录中的标识。

桌面探针 4 项、DNS 报文 2 项、direct_lab 13 项均通过。Tokio 模拟中 IPv6 单前缀静默可持续 5000 ms，明确无路由或拒绝耗时 0 ms。第 10 ms 换网，新拨号第 40 ms 完成，旧网络成功和旧静默结果均未覆盖新状态。H01 的 20 轮双向共 160 条新流复测均首试通过。

#### H04 旧蜂窝连接

[handoff-fixture.c](handoff-fixture.c) 用虚拟 wlan0 和 rmnet0 绑定源地址，TCP 对端为本机回环。保留蜂窝备用路由时分别只让 Wi-Fi 的 IPv4、IPv6 优先，撤除蜂窝默认路由后再让 Wi-Fi 双栈可用。常驻入口和独立入口共 6 组都通过。第一次检查前及两次检查之间新建的目标连接均能先写入，检查后只在 Wi-Fi 已接管的地址族返回 EPIPE。另一个进程的同标记连接、无标记连接、Wi-Fi 源及其他来源仍能写入。复查由测试显式调用，未测实际两轮巡检的时间间隔。

这说明当前逻辑会主动结束仍可写的目标蜂窝连接。现有策略保持不变。H01 和 H03 提供新流出口对照，未测物理蜂窝旧流继续消耗的数据量或应用重连间隔。

#### H05 代理和应用分流

exits 在隔离对端启动两套真实 SOCKS5 服务。初始 P1，单独将 IPv4 默认出口改到 B 后仍经 P1。切回 A 后选择 P2。每次核对控制接口读回、带标识的回显和两台代理的下载计数，只有目标代理计数增长。普通 UID 起初直连，单独把它的应用分流组改为 P1，受保护 UID 仍走 P2。切至直连模式后普通 UID 恢复直连，受保护 UID 仍经 P2。

| 操作 | 控制返回 | 读回确认 | 首个有效回显 | 代理计数核对完毕 |
| --- | ---: | ---: | ---: | ---: |
| 选 P1 | 20 | 50 | 120 | 240 |
| P1 → P2 | 20 | 50 | 140 | 270 |
| 普通 UID 单独选 P1 | 30 | 50 | 140 | 300 |
| 不可用节点 → P1 | 30 | 50 | 120 | 240 |

单位 ms，以发起 PUT 前的 uptime 为零点，包含读状态、计数查询和启动探针，时间分辨率 10 ms。每行一轮，首回为新建 IPv4 无连接 UDP 的有效回显。另测双栈 TCP 和已连接 UDP。未测真实订阅节点、代理长连接复用或物理蜂窝出口。

#### H06 普通、严格和私人 DNS

切换前后使用不同 TXT 名称。对照依次为 IPv4 UDP、IPv4 TCP、IPv6 UDP、IPv6 TCP。换网前四次有效应答耗时 2.926、206.539、4.178、208.227 ms，换网后为 1.918、42.223、2.210、200.777 ms。四项完成后到下一次代理业务首回分别约 130、170 ms，包含控制动作。每组内部复用同一个查询名，不能推断每次都访问外部上游。

严格 DNS 使用独立会话和只接收 TLS 起始报文的测试端。确认有 TLS 连接，握手失败、代理不可用时四种组合都返回拒绝或失败，普通 DNS 服务收包数未增长。此项只验失败保护。Tokio 暂停时钟的 7 个池化请求用例通过，包括原池延迟 4800 ms、补拨 100 ms 时约 650 ms 返回，以及 300 ms 总预算先到期。

私人 DNS 回环实验中，两条出口查询同名、同类型、同事务 ID。上游 A 暂缓回复，客户端先验证 B，再释放 A，最后重新查询 B，答案依次为 B、A、B。普通、私人 A、私人 B、HTTP 503 服务分别收 3、7、3、1 次请求。实际调用 private_wire，但使用回环代理替身，未覆盖 Android 运行中的策略缓存或严格 TLS 成功路径。

#### H07 保护和故障恢复

对端按编号记录实际来源。普通 UID 的 18 个对照请求均从 A 到达。受保护 UID 在切换窗口发出 48 个不同编号的请求，全部收到代理回显，未在 A/B 直连入口出现。测试对端单独拒绝 P2 端口的 TCP/UDP，随后恢复该端口，再选无人监听的节点。两种故障下受保护 UID 共 12 个请求均失败，禁止直连计数 0，普通 UID 仍有回包。恢复 P2 和重新选 P1 均可收发。游戏 UID 绕行、其他 UID 拒绝及撤销后恢复拒绝另由 traffic 覆盖。

第二会话同时打开严格 DNS 和 UID 保护。初测发现测试代理组沿用上一会话保存的 P1，显式将普通对照组还原 DIRECT 并核对后重跑。删除两族默认路由，确认 Netlink 快照为空。恢复路由后再切到不可用节点并切回 P2。两段故障共 12 个受保护请求失败，恢复后的 6 个编号请求收到代理回显，普通组在有网时 18 个直连对照成功。16 项严格 DNS 故障查询按预期拒绝或失败。两个会话的受保护编号均未在直连路径出现，普通 DNS 计数在严格阶段未增长。完全无路由时双方都不能联网，该窗口本身不能证明保护策略有效。

#### H08 快速往返和开销

同一隔离核心分别测 4 秒空闲、稳定 A 和 4 轮 A → B → A。两组有流量窗口每族使用一条 TCP 和一个已连接 UDP 套接字，每 40 ms 发一个 UDP 编号，每十次同步交换一次 TCP。两个窗口各自均收到双栈 TCP 20/20、UDP 200/200。快速往返期间 IPv4 有 30 个、IPv6 有 31 个 UDP 回包经 B，旧 TCP 均留在 A。最终两族新流和快照都回到 A。没有重建核心或 TUN。

最终运行的核心用户态加内核态 CPU 计数分别为 1、93、96 tick，切换比稳定多 3 tick。前一次为 1、113、120 tick。未计驱动、路由命令、测试对端和主管，样本量不足以判断功耗差异。namespace 另测 6 次路由变化各读取一次新快照，离线静置约 3 秒后仅一次定时复查。通过 ps 对照主管 Shell 的直接子进程，排除采样命令后前后集合一致。没有对整个进程树做持续唤醒计数。

#### H09 真机离线恢复

USB ADB，规则模式，热点关闭。手机原运行组件标识前缀 `2dc5cd91a452`，运行中核心 SHA-256 前缀 `4a050793675a`。原 Wi-Fi 和移动数据均开启，切换仅操作 Wi-Fi，设备端退出陷阱负责恢复。每轮前后核对核心身份、状态与网络开关。手机有 SIM，但关闭 Wi-Fi 后未确认可用蜂窝默认出口，因此 **H09-A 未验收**。不得把离线恢复计为蜂窝切换成功。

在手机上并发使用项目自带百度首页和 Cloudflare CDN 测速地址的 HTTPS HEAD 请求，不跟随重定向。用 uptime 记录打开 Wi-Fi 和首次观察到 wlan0 默认策略规则的时刻。以下为五轮 H09-B 探索记录，首回取 curl 的 time_starttransfer，单位秒。前两轮每个请求上限 3 秒，后三轮 1.5 秒。不同条件不合算百分位。

| 轮次 | 启用 Wi-Fi 至观察到默认规则 | 百度首回 | Cloudflare 首回 | 结果 |
| --- | ---: | ---: | ---: | --- |
| 1 | 2.07 | 0.218 | 0.399 | 均 200 |
| 2 | 1.88 | NA | NA | 两请求约 3 秒结束，HTTP 000，无完成解析时间。约 10 秒后复查均 200。未记录这轮退出码，无法确认根因。 |
| 3 | 2.05 | 0.206 | 0.394 | 连续 5 对均 200 |
| 4 | 2.10 | 0.197 | 0.332 | 离线请求退出码 6，恢复后连续 5 对均 200 |
| 5 | 2.10 | 0.309 | 0.502 | 离线请求退出码 6，恢复后连续 5 对均 200 |

后三轮发起首对请求时状态文件仍显示 waiting_network，下一轮采样显示 running。五轮核心身份均保持，未手动重启服务。最终 wlan0、Wi-Fi 和移动数据开关及 running 状态恢复。真实出口未由远端对照确认。H09-C、D、E 待补。H10 暂无可稳定复现的生产故障，下一步在相同运行组件上保留失败退出码，同时采集系统网络验证、DNS 查询和控制请求时间线，定位第 2 轮偶发失败。

### H02

**2026-12-28 · 事件唤醒与离线恢复通过。** 主线 `b3b3919` 加原工作区未发布改动，运行组件沿用 H01 的 1.3.10 r52 manager-test。只改 [网络命名空间测试](route-namespace-check.sh)、[回退测试](runtime-recovery-check.sh) 和记录。已核对运行组件 SHA-256，见下方命令。

**真实内核事件**　NX769J 系统 sh，临时网络命名空间内使用两个 dummy 接口。真实 Rust 常驻进程与模拟核心保持同一会话。在上一份快照读完、发送 `observe ok` 前修改 IPv4 默认路由，要求 1 秒内收到 wake，随后必须拿到符合预期的原生快照。任何一次退回 ip 文本读取均不算通过。

| 场景 | 观测结果 |
| --- | --- |
| 空 → A → 空 → A → B → A → 空 | 两轮顺序均正确。最终一轮以第一次操作开始为零点，T0 依次为 0、40、80、120、160、200 ms，Ts 依次为 40、80、120、160、200、240 ms。每次变更都在下一次快照可见。 |
| 退避期间出现新出口 | 同时运行 5 秒截止的 await-uplink 和退避 10 秒的 recover-core，约 0.2 秒后加默认路由。从开始加路由到两个进程成功返回约 20 ms，均早于原截止时间。 |
| 同一出口未变 | 用当前非空快照等待到 uptime 整秒值加 2 的截止点，返回码 2，未提前返回。 |

T0 在发起路由命令前读取，Ts 用 Shell 收完常驻进程下一份快照的时刻近似。时钟来自同机 `/proc/uptime`，刻度 10 ms，含命令执行、调度和进程通信。这里只验证事件唤醒，未测业务首回。模拟核心持续存活，事件测试没有启动实际 TUN。

**受控故障与生命周期**　以下模拟分别在 Windows Git Bash 和 Android 系统 sh 通过。

- 强制原生等待不可用、监听助手退出 1，沿用生产 `wait_retry_uplink` 和 `supervisor_sleep`，用虚拟时钟替代实际睡眠。A → B 在第 1 秒返回，A → 空 → A 在第 2 秒返回。A 不变只在第 0、1、2、3 秒各读取一次，按预算结束，未忙循环或留下等待 PID。未在手机上改变 Netlink 权限。
- 主管脚本模拟健康运行时切网、离线和恢复，状态回到 running，期间无重建。瞬时路由故障复核成功仍保留会话。相同策略下连续两次修复失败才进入相应用例的清理重建。
- 启动阶段和运行中退出分开校验。模拟 rust-auto 启动 45 秒未就绪走兼容回退。已就绪后核心退出走清理再重试，连续崩溃的等待上限 60 秒。Android 集成另用临时核心验证退出、常驻进程失联、重新接管和清理，无重叠启动。

**复现**　Rust 1.99.1，Windows 本地 52/52 单测、Git Bash 回退脚本、Android namespace 和 integration 全部 12 组集成脚本通过。以下以工具链已在 PATH 为例。

```powershell
rustc --edition=2024 --test module-src/supervisor.rs -o build/h02-supervisor-tests.exe
& .\build\h02-supervisor-tests.exe
rustc --edition=2024 module-src/supervisor.rs -o build/h02-supervisor.exe
bash tests/runtime-recovery-check.sh module/control.sh build/h02-supervisor.exe
$runtime = 'build/MinClash-Root-arm64-v1.3.10-rust-runtime-manager-test.zip'
$digest = '8f6d1ac14b01efed106177fac7b6fc2bde81cd87ae46f3e457680de70d8ad905'
$serial = '<设备编号>'
python tests/android-supervisor-isolated.py $runtime $digest --serial $serial --suite namespace
python tests/android-supervisor-isolated.py $runtime $digest --serial $serial --suite integration
```

**范围与下一步**　未安装模块、改变主网络、修改生产行为或版本，无需设备回退。未验证物理 Wi-Fi／蜂窝、真实受限权限固件或整机业务恢复。尚未进入 H03，建议下一轮先测两族默认路由分离时各自的新流出口。

### H01

**2026-12-28 · 双向切换计时与判定通过。** 见 [工程任务卡](../docs/network-handoff.zh-CN.md)。主线 `b3b3919` 加原工作区待发布改动。仅更新 [tun_probe.rs](../experiments/rust-core/examples/tun_probe.rs) 和 [traffic-check.sh](traffic-check.sh) 的测试逻辑及相关文档。使用现有 1.3.10 r52 manager-test 运行组件，未改生产代码和版本。

**计时方法**　每个方向在创建两个路由线程前记录同一个单调时钟起点 T0。A → B 添加优先路由，B → A 删除该路由。每族的 Tr 取对应 `ip route` 命令成功返回时刻，立即并行发起 TCP 和 UDP。每次尝试用新套接字和独立请求标识，记录尝试开始、调用业务写入前的时间和结果时间。TCP 首发在建连后。Tf 要求标识及对端看到的出口均匹配。汇总保留旧出口、未知出口、旧回复、超时和其他错误次数。缺失的时间写 NA。微秒字段分别截断，作差时可能相差 1 µs。

**实测**　NX769J 系统 sh，两个独立网络命名空间，虚拟双栈 veth、真实 TUN 和受控 DIRECT 回显对端。先跑一次往返确认断言，再在同一 TUN 会话内跑 20 轮，表中只计后者。单位为毫秒，Tr 和首发均相对 T0。最后两列按中位数 / P95 / 最大值排列，P95 取每组升序第 19 个。恢复时间逐次计算后汇总。

| 方向 | 新流 | 成功 | Tr 中位 | 首发中位 | Tf − T0 | Tf − Tr |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| A → B | IPv4 TCP | 20/20 | 18.774 | 20.618 | 32.971 / 46.908 / 47.279 | 16.797 / 26.629 / 27.367 |
| A → B | IPv4 UDP | 20/20 | 18.774 | 19.780 | 29.794 / 44.013 / 44.723 | 10.967 / 23.946 / 24.436 |
| A → B | IPv6 TCP | 20/20 | 19.914 | 20.985 | 32.362 / 41.691 / 47.575 | 12.617 / 23.942 / 26.468 |
| A → B | IPv6 UDP | 20/20 | 19.914 | 20.696 | 26.894 / 48.281 / 48.946 | 9.386 / 27.459 / 27.839 |
| B → A | IPv4 TCP | 20/20 | 18.115 | 19.947 | 30.210 / 39.618 / 43.728 | 13.514 / 19.660 / 23.697 |
| B → A | IPv4 UDP | 20/20 | 18.115 | 19.258 | 25.662 / 38.044 / 39.015 | 10.061 / 17.618 / 19.056 |
| B → A | IPv6 TCP | 20/20 | 18.209 | 19.957 | 28.818 / 35.103 / 35.711 | 10.242 / 15.361 / 17.506 |
| B → A | IPv6 UDP | 20/20 | 18.209 | 19.444 | 27.248 / 35.439 / 39.271 | 10.779 / 16.062 / 19.314 |

- 核对 20 轮 × 两方向 × 两族 × 两协议，160 组各有唯一汇总行，首试全部通过。旧出口、未知出口、旧回复、超时及其他错误均为 0。40 次单向切换中有 9 次一族已首发，另一族路由命令尚未返回。
- 每轮 A → B 后沿用原套接字。40 条既有 TCP 均在 A 收发，40 个既有 UDP 均从 B 收到回复。回程测新流，未对旧连接做第二次断言。切换段未重建 TUN。脚本后续另行启动的游戏分流用例不计入切换段。
- 稳定 A 的 TUN 对照在循环前和循环后各测一次。按 IPv4 TCP、IPv4 UDP、IPv6 TCP、IPv6 UDP 排列，首回分别为 6.163、5.233、6.187、4.210 ms 和 22.178、11.305、16.920、11.724 ms。对照自身存在波动。原有按应用拒绝、双栈 DNS、游戏分流及撤销断言也通过。
- 本机脱敏原始记录位于 `build/h01-r52-20.log`，包含轮次、尝试、汇总和旧连接记录。每轮用 `H01-run` 分隔，按 `direction family protocol` 分组，汇总只读取以 `H01 ` 开头的行。

**复现**　Windows Rust 1.99.1，工具链位于 `build/rustup/toolchains/1.99.1-x86_64-pc-windows-msvc/bin`。使用 `build/network-switch/android-ndk-r27` 和 [工程文档第 5 节](../docs/network-handoff.zh-CN.md) 的编译参数。两个 arm64/API 28 探针先输出为 `build/helpers-tun-h01`、`build/helpers-dns-h01`，校验后复制到驱动读取的无后缀路径，旧文件已留副本。下列命令以工具链在 PATH 中为例，序列号已脱敏。

```powershell
rustc --edition=2024 --test experiments/rust-core/examples/tun_probe.rs -o build/h01-tests.exe
& .\build\h01-tests.exe
bash -n tests/traffic-check.sh
python tests/android-supervisor-isolated.py build/MinClash-Root-arm64-v1.3.10-rust-runtime-manager-test.zip 8f6d1ac14b01efed106177fac7b6fc2bde81cd87ae46f3e457680de70d8ad905 --serial '<设备编号>' --suite traffic
```

本地判定 4/4 通过，覆盖旧回复、双向先错后对、连续超时和未知来源。Git Bash 语法检查及 Android 两探针编译通过。上述命令中将 `<设备编号>` 替换为实际值。运行组件 SHA-256 见命令，两个探针 SHA-256 如下。

| 文件 | SHA-256 |
| --- | --- |
| helpers-tun | `c2bbb1782fb55f5843399d380126877f143ee01e5079bf2644b61681c45663b1` |
| helpers-dns | `1f23ae170c4f14d59e153f45e8480642d7371844fb892ddf71387e30afefc5e1` |

**边界与下一步**　计时包含路由命令、线程调度和回显开销，未测物理 Wi-Fi／蜂窝、主管观察时间、真实应用连续断流、代理、切换中 DNS 或保护策略。未安装模块、切换手机主网络或发布，无需设备回退。后续 A → 空 → A 和新出口打断重试的结果见 [H02](#h02)。

### 主管与脚本检查

从修订 51 起，以下四组测试需要把 Rust 辅助程序路径作为第二个参数传入。Android 上可以直接使用同版运行组件的 `bin/live-profile`。桌面端在仓库根目录执行以下命令，Windows 下为可执行文件加上 `.exe` 后缀。

```sh
mkdir -p build
rustc --edition=2024 --test module-src/supervisor.rs -o build/supervisor-tests
build/supervisor-tests
rustc --edition=2024 module-src/supervisor.rs -o build/supervisor
for name in boot-uplink-check runtime-recovery-check rust-handoff-check hotspot-sharing-check; do
    bash "tests/$name.sh" module/control.sh build/supervisor || exit 1
done
```

### 常驻巡检隔离验证

用 Android 普通 shell 创建 `mktemp -d /data/local/tmp/minclash-supervisor.XXXXXXXX`，把同版的 `bin/live-profile`、`bin/socket-request`、`control.sh`、`runtime.sh` 和仓库里的 `tests/resident-check.sh`、`tests/resident-loop-check.sh` 平铺在该目录。进入目录并给两个二进制执行权限，依次执行 `sh resident-check.sh start` 和 `sh resident-loop-check.sh start`。结束后清理本次文件。前者只读当前网络，后者用临时 PID 文件和 sleep 模拟内核。应检查过期记录拒绝、健康到复查再到重建、取消、断连前后状态接续、停止清理和锁释放。

NX769J 使用系统 sh 实测。单次采集对照使用相同的 Rust 出口选择逻辑，分别输入系统 ip 的四份结果和原生 Netlink 结果。双栈 Wi-Fi 下连续 5 次快照一致，各 20 次的采集均值约为 124 和 14 毫秒，包含辅助程序启动时间。实际切网恢复、Root 管理器 BusyBox 及长时间耗电仍需单独验证。

### 运行状态和路由恢复（修订 51）

将同版的 `live-profile`、`control.sh`、`runtime.sh`、`experiments/rust-core/module-trial.sh` 和 `tests/runtime-status-check.sh` 平铺到独立临时目录，进入该目录执行 `sh runtime-status-check.sh`。该测试使用当前测试进程的身份和模拟 ip 输出，对照 Rust 与缺少辅助程序时的 Shell 状态结果、修复顺序和已占用优先级。游戏分流在仓库根目录用 `sh tests/game-compat-check.sh module/control.sh build/supervisor` 验证，将第二个参数换为不存在的文件复测回退。

### manager-resume 总清单解压前的安装中断

最新调试 APK 为 `build/manager-resume-r52-debug/MinClash-4.6.6.apk`，SHA-256 为 `5002d8ed86759963816d0975320cd2cc2447356831ae2854be70c4ea107f5742`。App 105、完整模块和 runtime 的版本不变，ZIP 仍为 manager-test。详见同目录 SHA256SUMS.txt。

旧候选在 1.3.9 解压第 5 项 bootstrap/b.sha256 后中断时，无法通过安装预检。新候选以 1.3.7 至 1.3.9 正式包的前 5 项和前 6 项清单摘要核验总清单缺失时的完整文件。系统 sh 和 BusyBox 在三版的前 6 个文件边界均通过，混用新版 deploy.sh、隐藏文件和修改清单均拒绝。文件本身写入一半或不能验证的残留仍会拦截，不主动删除。44 项 JVM 检查与脚本导出、两组备用机私有命名空间安装测试通过，配置和回滚保留。未调用真实管理器安装命令。

### manager-retry 中断重试复核

本轮 App 候选为 `build/manager-retry-r52-debug/MinClash-4.6.6.apk`，调试签名，SHA-256 为 `8484b33049e75afadb0b22be8d4aa03fb8e7aee6601cee6ddf51c2979d9e4dc0`。完整模块和运行组件沿用下节的 manager-test。已核对 APK 内嵌 ZIP、版本说明、签名与两层摘要，清单位于 `build/manager-retry-r52-debug/SHA256SUMS.txt`。

- 在备用机私有挂载和网络命名空间模拟旧 1.3.9 解压到最后一项前中断。旧候选的 CHECK_STAGE 在调用管理器之前拦截。新 App 将 4.6.4 至 4.6.6 正式包清单的 SHA-256 固定到预检脚本，核对残留的全部文件属于同一个受支持版本。App 不删除暂存文件。缺少可信旧清单且无法按当前包验证时仍拒绝重试。
- 最终候选编译类通过 44 项 JVM 检查及脚本导出。使用 `build/manager-retry-tests/CHECK_STAGE.sh` 执行下节两组 Android 隔离测试。r49、r50、r51 的解压中断重试、配置保留与取消回退通过。已完成安装、额外隐藏文件、停用和移除标记、修改清单或描述均未被放行。安装结果复核也会拒绝指向不存在文件的停用或移除链接。
- 真实管理器权限环境、原设备日志与界面仍待确认。调试包不能覆盖不同签名的正式版。

### manager-test 安装兼容验收

App 4.6.6（105，调试签名），完整模块 1.3.10（62，修订 52，引导 API 1）。本轮修正在完整安装包和 App 内，runtime 与 helpers-b 逐字节相同。旧候选保留。App 内嵌模块、独立外包、运行组件、版本说明及摘要已核对。校验清单位于 `build/manager-r52-debug/SHA256SUMS.txt`。

| 文件 | SHA-256 |
| --- | --- |
| build/manager-r52-debug/MinClash-4.6.6.apk | `2b334c2faf6953e1b14b6909b2cbda15dc21e8916daaf458b375e64c912befcd` |
| build/MinClash-Root-arm64-v1.3.10-rust-split-manager-test.zip | `6eeb114c23b623332e6baead2054cb4594857533ef5433060388a4a9fbfefaea` |
| build/MinClash-Root-arm64-v1.3.10-rust-runtime-manager-test.zip | `8f6d1ac14b01efed106177fac7b6fc2bde81cd87ae46f3e457680de70d8ad905` |

**复现与修复**

- 反馈截图仅到 split-production 文件行，没有退出码。无法据此确认用户的管理器或实际失败阶段。使用旧候选与 4.6.6 正式包重现 A03，旧模块被移除且只剩正式版描述、update 和 skip_mount 时，原安装器不识别 1.3.7 至 1.3.9。已从 4.6.4 至 4.6.6 正式 APK 与独立 ZIP 比对提取精确摘要，不按版本号放宽验证。引导缺失时仍验证安装记录、运行文件、保护策略与回滚目标。
- 在备用机模拟管理器解压后静默返回 23，修复前日志只到 split-production。现在 App 保留末尾 8 KiB 供 Root 命令读取，并将退出码放在末尾，界面仍沿用错误文本长度限制。管理器已完成迁移但返回失败时仍显示失败和已核实的记录，不自动重试。仅在暂存目录消失或确实为空时才允许检查正式目录里的新记录。

**测试与边界**

- 在 NX769J 上执行 `python tests/android-reinstall-check.py <APK> <APK的SHA256> build/manager-acceptance/CHECK_STAGE.sh --serial <设备>`，另加 `--diagnostics` 运行诊断矩阵。CHECK_STAGE.sh 来自候选编译类 SplitClientScripts。测试只在私有挂载和网络命名空间运行，验证挂载身份后使用临时 /data/adb。加载 APK 内 root-env.sh、manager_install.sh 和模块 ZIP，管理器命令固定为测试替身。
- 系统 sh 的 r51、BusyBox 的 r49 和 r50 均通过。覆盖 Magisk 和 KernelSU 两种命令参数、无旧目录与旧描述占位、无效配置 V01 拒绝、有效配置暂存、重复安装拦截、接管及取消后恢复旧组件。逐字节检查配置与保护策略。管理器身份探测另测 Magisk、KernelSU、SukiSU、APatch、冲突和无效 BusyBox。静默退出 23、长日志退出 17、成功但没有记录、提前移动后空目录、隐藏残留、过期记录和有效记录后退出 19 均通过。
- 本地 37 项 test_split.py 通过。split-install-check.py 全部通过，覆盖 1.3.3 至 1.3.9 正式包的引导缺失场景、Nova 无正式目录、旧测试包升级、旧版迁移和保留活动目录的安装。split-session-check.sh 模拟首次受保护启动、启动失败回滚、离线恢复与失去监督进程。ModuleStatusCheck、ModuleReleaseNotesCheck、ModuleUpdatePlanCheck、UpgradePreflightCheck 通过。
- 未调用真实管理器安装命令，未刷写、重启、修改现有配置或发布。未在反馈设备、真实 Magisk 或 SukiSU 安装器上验证。若仍失败，需要完整日志末尾、管理器版本和退出码。

### helpers-b 阶段升级预检验收

该阶段本地候选为 `build/helpers-b-preflight-debug/MinClash-4.6.6.apk`（App 105，调试证书），取代下节的 compat-debug 作为本轮验收包。旧文件保留。模块及运行组件均为 1.3.10、构建 62、功能修订 52、bootstrap API 1，没有因 App 预检修正变更模块修订。

| 验收对象 | 结果 |
| --- | --- |
| 升级预检 | 原 compat-debug 会拒绝合法 `stack: null`。最终版通过 UpgradePreflightCheck。Android 端 `--suite preflight` 直接以包内 meow 校验合成配置，允许省略 stack、mips、未加引号的空 stack 和 UID。拒绝带引号的 UID 字符串 "null"、空列表、空包名选择项和非默认栈。错误提示不暴露包名。 |
| 保存与迁移 | JVM 回归覆盖 v1、v2、v3 分流状态迁移与再次保存，使用同一 mips、MTU 1360 重新渲染后字节相同。Android 端在临时目录验证真实 AtomicFile、订阅与本地配置隔离、切换和快照恢复。 |
| JVM 与 Shell | 最终候选编译类运行 44/44，包括 42 个回归入口、SplitClientScripts 脚本导出和新增 UpgradePreflightCheck。RuntimeTaskCheck 读取 69 条留存回执。ProfileDiagnosticsCheck 额外通过 Git sh 验证 stdin、状态和旧日志隔离。上阶段 3 个专项 TunSettingsCheck、TunBypassCheck、RustCompatibilityCheck 已通过，本轮未重跑。 |
| Android | NX769J 临时目录用 app_process 直接加载最终 APK 和测试 DEX。UpgradePreflightCheck、AndroidRoutingCheck、AndroidInventoryCheck 通过。未安装 APK，未替换已装模块。没有已配置的 AVD，未运行需要安装的 AndroidOptimizationCheck、AndroidNotificationChannelsCheck 或真实升级界面。 |
| 包一致性 | 调试 APK 签名验证通过。核对内置版本说明和 App 展示的运行组件版本、修订号及摘要前缀，逐字节核对 APK 内嵌外包和独立运行组件。以原始中间包和同一 session.dex 重新执行生产拆包构建，两个 ZIP 均完全一致。control.sh 仅在拆包时按既有逻辑加入管理器路径。 |
| 既有覆盖 | 下节的 helpers-b 真机数据面、隔离控制及负载测试沿用同一模块。未实测物理切网、实体热点、长时间耗电和峰值吞吐。 |

最终 SHA-256 清单保存在 `build/helpers-b-preflight-debug/SHA256SUMS.txt`，相对仓库根目录校验。

```text
126b9e4f5e688365ada21bd2c0eb5b009246395c3d5021d790509cdb9c25e3c9  build/helpers-b-preflight-debug/MinClash-4.6.6.apk
ad1a06db0b001746e7294e6159facd96e3c94896b98280a047511d43919343f1  build/MinClash-Root-arm64-v1.3.10-rust-split-helpers-b-test.zip
8f6d1ac14b01efed106177fac7b6fc2bde81cd87ae46f3e457680de70d8ad905  build/MinClash-Root-arm64-v1.3.10-rust-runtime-helpers-b-test.zip
```

### 1.3.10 r52 helpers-b-test 双栈流量与升级兼容

NX769J，使用下面同一份 helpers-b 运行组件。通过 `tests/android-supervisor-isolated.py <runtime.zip> <sha256> --serial <设备> --suite traffic` 启动，要求两个可隔离的网络命名空间、veth 和 TUN 权限。将 `experiments/rust-core/examples/tun_probe.rs` 与 `tests/rust_root_tun_dns.rs` 用 rustc 2024 edition、-O、aarch64-linux-android/API 28 编译成 `build/helpers-tun` 和 `build/helpers-dns`。仅创建临时配置和虚拟对端。套接字 UID 选自两个不同的具备联网权限的系统应用，先验证两者都能到达虚拟对端。应用本身没有启动，未加载订阅。

- 走包内 rust-trial.sh 校验。允许省略 stack 和 mips，拒绝 mixed、system、gvisor、数组形式的 stack、include-uid、exclude-uid、include-package、exclude-package（含空列表、标量）。不把这些设置自动改成默认值。旧 App 的升级预检曾放行 include-uid，新增 TunBypassCheck 在修复前复现。修复后 TunBypassCheck、TunSettingsCheck、RustCompatibilityCheck 均通过。
- 使用 MTU 1360、mips、包内 meow 和模块路由逻辑，PROCESS-NAME 只拒绝匹配的套接字，另一 UID 仍可收发。使用 MATCH,REJECT 和游戏规则时只允许指定 UID 绕行，撤销后恢复拒绝。均测 IPv4/IPv6 TCP、已连接和未连接 UDP。
- 普通模式下，IPv4/IPv6 经 UDP、TCP 查询 A 均返回指定假 IP 地址池。启用游戏兼容后，四种组合均收到本地 DNS 对端的真实 A 和 AAAA 测试地址。另有 2 项 DNS 报文单测通过。
- 虚拟双栈出口 A → B → A，B 成为优先默认路由后四种新流首轮均到达 B，计时从内核确认改路由后开始，首个应答 3.880 至 10.206 ms。既有双栈 TCP 保留在 A，原 UDP 套接字在 B 收到应答。撤销 B 后新流回到 A。未涉及物理 Wi-Fi、蜂窝或热点客户端。
- 本地调试包 `build/helpers-b-compat-debug/MinClash-4.6.6.apk` SHA-256 为 `eda1dce984a64c70a5a34979d6a42536023245bdb521fdad1179b12f9b3124c1`。调试签名验证通过，嵌入 ZIP 与 helpers-b 外包逐字节相同。未安装、未验证安装界面。App 预检修改没有改变模块版本或内容。

#### 受控 UDP 上行负载

同一机型同一组件，在增加第二条虚拟出口和精确包名匹配测试前完成。命令追加 `--control-load`，需下节的 socket-request-bench 和用 NDK clang --target=aarch64-linux-android28 -O2 -DUDP_CONTROL_LOAD 编译的 `tests/udp_single_flow.c`，后者输出 `build/udp-control-load`。C 发包器仅用于测试。单条 IPv4 UDP 流，每包 1200 字节，10000 包/秒，每轮 3 秒。idle 为不加探测，probes 在一个常驻进程中请求 35 次 /version，每次完成后间隔 100 ms。探测窗约 3.58 秒，覆盖发包时段。使用 /proc 统计 meow CPU，助手 CPU 单独按已回收子进程统计。

两组各收齐 90000 包，均达到给定的 96 Mbps。meow 每轮平均 CPU 时间分别为 3656.7 和 3653.3 ms，多线程可超过单核墙钟时间。差异小于轮间波动。探测组助手每轮平均使用 40.22 ms CPU。样本无法推断最大吞吐、实际待机耗电或旧版整机收益。

```text
LOAD idle
UDP tag=1 dir=up pps=10000 sec=3 sent=30000 recv=30000 mbps=96.000 loss=0.000 cpu_ms=3660 cpu_pct=122.00 us_per_pkt=122.000 p50_us=2270 p95_us=4910 p99_us=6700
LOAD probes
UDP tag=1 dir=up pps=10000 sec=3 sent=30000 recv=30000 mbps=96.000 loss=0.000 cpu_ms=3630 cpu_pct=121.00 us_per_pkt=121.000 p50_us=2350 p95_us=4720 p99_us=7570
PROBES count=35 elapsed_us=3591077 helper_cpu_us=44121
LOAD probes
UDP tag=1 dir=up pps=10000 sec=3 sent=30000 recv=30000 mbps=96.000 loss=0.000 cpu_ms=3770 cpu_pct=125.67 us_per_pkt=125.667 p50_us=2270 p95_us=4040 p99_us=5790
PROBES count=35 elapsed_us=3583833 helper_cpu_us=40158
LOAD idle
UDP tag=1 dir=up pps=10000 sec=3 sent=30000 recv=30000 mbps=96.000 loss=0.000 cpu_ms=3670 cpu_pct=122.33 us_per_pkt=122.333 p50_us=2280 p95_us=4290 p99_us=5600
LOAD idle
UDP tag=1 dir=up pps=10000 sec=3 sent=30000 recv=30000 mbps=96.000 loss=0.000 cpu_ms=3640 cpu_pct=121.33 us_per_pkt=121.333 p50_us=2230 p95_us=3930 p99_us=8100
LOAD probes
UDP tag=1 dir=up pps=10000 sec=3 sent=30000 recv=30000 mbps=96.000 loss=0.000 cpu_ms=3560 cpu_pct=118.67 us_per_pkt=118.667 p50_us=2290 p95_us=4970 p99_us=7260
PROBES count=35 elapsed_us=3578955 helper_cpu_us=36382
```

### 1.3.10 r52 helpers-b-test 原生助手与直连出口

- 保留首轮 helpers-test。候选包 `MinClash-Root-arm64-v1.3.10-rust-split-helpers-b-test.zip` SHA-256 为 `ad1a06db0b001746e7294e6159facd96e3c94896b98280a047511d43919343f1`，内含运行组件 SHA-256 为 `8f6d1ac14b01efed106177fac7b6fc2bde81cd87ae46f3e457680de70d8ad905`。外包、嵌套组件和独立组件已校验。两轮的 meow 和 bin/socket-request 字节相同。Rust 助手解压后 339000 字节，原 C 版 12096 字节，路径和 0755 权限保留。
- 52 项 supervisor 单测、2 项 socket-request 单测、49 项 Python 测试通过。另运行 `python tests/dns_recovery_check.py`，用 Tokio 模拟时钟检查快速响应、连接竞争、失败和截止时间。Android 系统 DNS、热点设置与锁继续通过原系统入口处理。
- NX769J 上用 `tests/android-supervisor-isolated.py` 运行 `--suite namespace --handoff-fixture`。验证默认与三档保活、等待退出码 0 定时、1 非法参数、2 网络事件、3 进程退出。两种切网入口均只关闭带目标标记的蜂窝 IPv4，保留 IPv6、Wi-Fi 和无标记连接。直连出口的 Shell 与 Netlink 身份一致，断网清空，单测拒绝双栈分离和多出口歧义。
- `--suite real-core` 调用控制脚本的 api、set_mode 和 prepare_keepalive，临时 meow 的规则配置恢复为保存的 Global（CRLF），切到规则再到直连，崩溃后直连恢复。拒绝过期会话。临时配置禁用 DNS，所有流量匹配 REJECT。
- `--suite integration` 12 个脚本全部通过，覆盖热点模拟、分流、进程退出、断连回退、启动等待与恢复。新增文本规则反例覆盖错误优先级、88100 与 8810 的区别。
- 用 Android NDK 链接器将 `tests/socket-request-bench.rs` 编译到 `build/socket-request-bench`（rustc --edition=2024 --target=aarch64-linux-android -O，Android API 28），在 real-core 后追加 `--compare-helper build/MinClash-Root-arm64-v1.3.10-rust-runtime-controller-test.zip`。固定旧助手摘要，验证二进制转发、提前响应、无请求半关闭、16 MiB 上限和超限拒绝。独立命令原样传递响应，常驻探测只回传状态。
- 三组对同一隔离 meow 请求 GET /version。预热后轮换顺序，6 轮每轮各 30 次，暂移测试目录的模式偏好以免附加 PATCH。每轮常驻组含一次启动和 begin，一轮内连续请求，无巡检睡眠。CPU 取驱动进程 getrusage(RUSAGE_CHILDREN) 用户态与内核态之和，排除驱动自身与 meow。进程数按测试驱动的成功启动次数统计。

| 方式 | 180 次启动进程数 | 平均耗时 ms | 平均助手 CPU ms |
| --- | ---: | ---: | ---: |
| C 独立 | 180 | 13.299 | 11.712 |
| Rust 独立 | 180 | 14.109 | 12.514 |
| Rust 常驻 | 6 | 1.116 | 0.710 |

常驻探测相对旧 C 平均耗时下降 91.6%，助手 CPU 时间下降 93.9%。独立转发本轮分别增加 6.1% 和 6.8%，轮间有波动。未测试真实蜂窝和 Wi-Fi 切换、外部 DNS、热点客户端、持续流量吞吐或整机功耗。未刷入模块。

以下原始值依次为轮次、入口、请求数、整轮耗时和助手 CPU 时间，时间单位为微秒。

```text
0 ./baseline 30 396838 351247
0 ./bin/socket-request 30 432824 385649
0 resident 30 40073 26794
1 ./bin/socket-request 30 391088 343298
1 resident 30 29260 18294
1 ./baseline 30 385574 332839
2 resident 30 31363 19458
2 ./baseline 30 457170 407795
2 ./bin/socket-request 30 399501 350779
3 ./baseline 30 413882 366793
3 ./bin/socket-request 30 431655 383874
3 resident 30 29900 18474
4 ./bin/socket-request 30 425187 377727
4 resident 30 40437 25908
4 ./baseline 30 359588 313539
5 resident 30 29800 18897
5 ./baseline 30 380765 335980
5 ./bin/socket-request 30 459427 411217
```

### r52 复核表第一批运行组件

2026-12-28，V3、V1、V2、V12 并入 Rust 1.3.10（62，r52），未打包、未安装。问题摘要见[问题库](../KNOWN_ISSUES.md#r52-复核表第一批运行组件)。

- macOS 主机：`rustc --edition 2024 --test module-src/supervisor.rs` 57/57 通过，含 `corrupt_or_stale_core_pid_is_treated_as_absent`、`clean_staged_pids_removes_only_numeric_core_pid_temps` 和 `single_template_counts_exact_duplicates_without_squaring`。`rustc --edition 2024 --test module-src/socket-request.rs` 3/3 通过，普通编译成功。`python3 -m unittest tests/test_build.py tests/test_split.py` 46 项通过，跳过 6 项。`sh -n tests/core-manager-check.sh tests/route-namespace-check.sh` 通过。
- 用 NDK clang 以 `--target=aarch64-linux-android28 -Wall -Wextra -Werror` 编译 `tests/dup-rule-fixture.c`，并以 `rustc --target=aarch64-linux-android` 交叉编译 socket-request（含 `--test`）和 supervisor `--test`，仅确认可链接，产物未保留。隔离运行前需将夹具输出到 `build/dup-rule-fixture`。
- 2026-12-29 NX769J（Android 16，KernelSU）补测见下节“r52 复核表 NX769J 隔离复核”。真机切网、停止与重启仍未运行。

### r52 复核表第二批内核补丁与第三批 App

2026-12-28，V5、V4、V10 并入 Rust 1.3.10（62，r52）；V6、V7、V8、V9、V14、V15、V16 只改 App，版本号未改。未打包 APK、未安装。问题摘要见[问题库](../KNOWN_ISSUES.md#r52-复核表第二批内核补丁)。

- 内核补丁：`python3 tests/dns_recovery_check.py` 默认与 `--features doh-h2` 两次运行通过。`python3 -m tests.direct_lab` 16/16 通过，新增用例记录 1+1、2+1、1+2、2+2 和 100 条无关通知后均 120 ms 补拨成功，单族无路由 0 ms 失败。用旧补丁复跑时，DoH 槽位用例与 2+1 用例失败。`python3 -m unittest tests/test_build.py tests/test_split.py tests/test_meow_patches.py` 50 项通过，跳过 6 项。
- ARM64 完整构建：`python3 build_rust_core.py --target aarch64-linux-android` 通过，补丁锚点全部命中。主机缺 cmake，本次用 `build/` 下临时虚拟环境的 cmake 4.5.2；构建前为锁定的 1.98.1 工具链补装 Android 目标。3 条编译警告均在未改动的代码。产物未打包、未安装。
- App：用 aapt2 生成的 R.java 与 SnakeYAML 2.5、org.json 20240303 在主机 JVM 编译全部 App 源码并运行 49 项检查（不含需设备的 Android* 和需分包夹具的 SplitPayloadCheck），全部通过。新增 SelectionRestoreJobCheck、RuntimeStatusCacheCheck，扩充 PersonalRulesCheck、SubscriptionRequestsCheck、AppRoutingCheck、LiveRoutingCheck。
- 未运行：真机蜂窝与 Wi-Fi 互切时直连 IPv4/IPv6、代理和 DNS 的首个成功时间；慢速订阅源单独更新期间磁贴与浮窗的响应；停止时改选择后经磁贴或开机启动的恢复；浮窗节点恢复失败的按钮与文案；跨进程状态缓存失效。

### r52 复核表 NX769J 隔离复核

2026-12-29，NX769J，Android 16（API 36），KernelSU，`adb shell` 为 root。使用本树 `e81642c` 构建的 Rust 单内核运行组件 `build/r52-review/runtime.zip`，SHA-256 `873e9b9a261d867915fc89bd737c5b47189ec421ac5facfad23a2f3ae21cd636`，随附 ARM64 meow `840275057509db001dbda97eed96fdfe25697d6c5cc5cc8e82f57590bcf88aed`。全部在 `/data/local/tmp` 临时目录和独立网络命名空间中运行，结束后已删除。手机原有安装（引导为 1.3.8 r50，运行组件已在线更新到 r52，另有一份 1.3.10 整包在管理器中暂存待重启）与 App 4.6.6 未替换，测试前后运行中的内核 PID 不变。

- 设备单测：`supervisor.rs --test` 57/57；`socket-request.rs --test` 9/9，含四个 UnixListener 用例和新增“读空后关闭”用例，`--test-threads=1` 连续 100 次全部通过。首轮“读 1 字节后关闭”用例断言 BrokenPipe 失败，实际为 ConnectionReset：对端带未读数据关闭时内核重置连接，读空后关闭才走 V2 的 EOF 分支。两者 CLI 都退出 1，产品行为符合 V2，测试改为接受两种错误。
- `android-supervisor-isolated.py --suite integration` 12 组通过，`core-manager-check` 覆盖坏 `core.pid` → retire gone → start 成功（V3）。
- `--suite namespace --handoff-fixture --dup-rule-fixture` 通过，真实内核上 0、1、2、8 条重复 `dns`/`forward` 规则和同优先级外部规则一次清理成功，9 条返回 busy（V1）。
- `--suite traffic`：H01 双向双栈 TCP/UDP 160/160 成功，恢复耗时中位 6.1 ms、最大 22.7 ms，无旧路径、超时或错误。`--suite exits`、`--suite real-core` 通过。
- 未运行：真机蜂窝与 Wi-Fi 互切时 DNS 首次成功时间（V5）与双栈补拨耗时（V4）；App 的 V6、V7、V8、V14 设备交互，需安装新 APK。

### r52 复核表 NX769J 真机 App 复核

2026-12-29，同一台 NX769J。并列安装本树构建的实验包 `io.minclash.lab`（4.6.6，105，调试签名，内置模块 SHA-256 `78b313721b07c314fbf88258b7785b1046edaabc53a867bfc4bd3822ada5da48`，运行组件 `873e9b…`），在 KernelSU 中单独授予 Root，复制正式版 App 的偏好与分流设置。正式版 App 未替换。改动前备份 `/data/adb/minclash` 与模块目录，留在手机上。

- 起始状态：引导 1.3.8 r50，运行组件 r52 `fad18e1b…`（已确认），上一槽 `9e65f356…`；管理器中暂存 1.3.10 整包，等待重启。订阅已过期，测试期间所有代理节点 TCP 可达但协议握手超时，当日中午起已有大量同类错误，与本轮操作无关。直连正常。
- 运行组件更新未完成：模块暂存期间 App 不提供“准备内置运行组件”，按 App 的上传与提交方式手动提交 `update` 任务，在 checking 步骤以 validation 失败，状态未变，上传残留已删除。原因见[问题库 M16](../KNOWN_ISSUES.md#root安装升级与进程生命周期)。新运行组件需重启手机让暂存整包生效后再在线更新。
- 发现 M16：停止 TUN 后 App 与 `control.sh start` 都无法再启动，`deploy.sh start` 自检时 `module.prop` 校验失败。KernelSU 暂存安装时把新包 `module.prop` 镜像到活动目录（14:17:43 改写），活动引导的 `files.sha256` 仍记录 1.3.8 原文件。把与清单一致的 1.3.8 原描述写回活动目录后立即恢复，之后多次停止、启动均成功。重启后管理器会以暂存整包替换该目录。
- V7 通过：先在 App 中把 HK 组选为 02（记忆写入），再用控制接口把内核当前选择改回 01 并重启，确认内核自身持久化为 01。随后以 root 停止 TUN、强制结束 App、写入待恢复标记，只点实验包的快捷设置磁贴启动。4 秒 TUN 就绪，7 秒内 HK 变为 02，待恢复标记清除，全程无 MainActivity。未能单独构造“磁贴内恢复失败、由 SelectionRestoreJob 30 秒内补做”的路径，该分支只有主机检查。
- V14 通过：App 前台时用磁贴停止，约 2.5 秒截图已显示“TUN 已停止”，与内核退出同步。用磁贴启动时 TUN 接口约 2.5 秒出现，模块状态从 starting 变为 running 的同一采样窗口内 App 显示“已连接”，未见缓存旧状态滞留。采样间隔约 2 秒，不能给出毫秒级时延。
- `tests/android-wifi-recovery.sh --wifi-cycle` 已改为接受任意 `wlan[0-9]*` 默认接口（本机 Wi-Fi 为 `wlan1`）。在旧运行组件 `fad18e1b…` 上的基线检查中直连探测 200，经代理的 Cloudflare 探测超时，脚本按前置条件退出，未关闭 Wi-Fi。V4、V5 的真机切网时间仍未测得。
- 未运行：V6 辅订阅单独更新期间磁贴与浮窗响应（订阅已过期，更新可能用服务商返回的过期配置替换现有配置）；V8 浮窗节点恢复失败的按钮与文案（需在真实配置上构造热重载后恢复失败）；新运行组件上的真机切网。
- M16 修复（同日）：引导 `deploy.sh` 放行与暂存目录一致的 `module.prop`，`control.sh` 状态输出 `staged_start=1`；App 在无该标记时提示停止后需重启。重新打包后运行组件仍为 `873e9b…`，完整包 `363e4d82a3acd43dba89865a01077efabec11bdcc33b01a1d08b1009901786d9`，实验 APK `510d28da33a696a171351ae47d22eb588d27689f31ad2b4316ba40e07f510ca6`。主机：`tests/split-install-check.py` 在 macOS 上借 `build/` 下的 GNU `stat -c` 转换脚本运行，新增镜像用例在旧包失败、新包通过；Python 单测 50 项通过、跳过 6 项；JVM 检查 49 项通过。NX769J（仍为 r50 旧引导、已暂存）：App 停止按钮与磁贴均弹出提示，取消后 TUN 保持运行；磁贴“仍要停止”1 秒停止，再点磁贴 2 秒启动、无提示，直连 200。r52 引导上的镜像启动需重启手机后验证。
- 重启后（同日）：暂存的 1.3.10 整包生效，引导为 1.3.10 r52（暂存时的构建，不含 M16 修复），运行组件 `fad18e1b…`。按 App 方式提交 `update` 任务 → prepared，再提交 `apply`：约 8 秒后进入 switching，TUN 中断约 4 秒，16 秒内 confirmed，选中与可用均为 `873e9b…`，上一槽 `fad18e1b…`。
- 切网（新运行组件）：节点仍不可用，经控制接口临时切到直连模式（保存的模式仍为规则），测完切回规则。`android-wifi-recovery.sh --wifi-cycle` 5 轮全部通过，退出 0。Wi-Fi 打开后 1.15–1.59 秒系统路由就绪，之后百度首个成功 0.16–0.25 秒、Cloudflare 0.75–0.92 秒（TLS 约 0.55 秒，与基线 0.53 秒相当），系统验证约 0.3 秒；离线期间两项探测均快速失败（rc=6）。Wi-Fi 当时为 `wlan0`，无全局 IPv6 与 IPv6 默认路由，配置为 fake-ip 加 DoH/DoT 上游。
- 结论边界：V4 的双栈补拨需要 Wi-Fi 有 IPv6，本次未覆盖。V5 针对旧 HTTP/2 连接仍存活但延迟高的情况（如蜂窝切 Wi-Fi），同一 Wi-Fi 关开会直接断开旧连接，本次只能说明恢复后无额外约 550 ms 的等待、无回归，不能证明修复生效。本机蜂窝仅 IMS，无法做蜂窝↔Wi-Fi 互切。
- M16 真机验证：用 ksud 刷入修复后的完整包 `363e4d82…`（两份描述相同，暂存本身不触发 M16）并重启，状态输出 `staged_start=1`，运行组件仍为 `873e9b…`。另建仅描述不同的测试包 `0e949a1f…` 用 ksud 暂存，KernelSU 把暂存描述复制到活动目录（两者 SHA-256 前缀均为 `7c3ec8b2`）并创建 `update` 标记，即 M16 条件。`deploy.sh start` 的跟踪中 `mirrored=1`。`control.sh stop` 后紧接 `start` 首次返回 1（见问题库 M17），直接 `deploy.sh start` 成功；之后停止紧接启动 4/4 成功。实验 App 停止不弹提示，显示“已暂存”，停止 1 秒、再启动 3 秒，直连 200。随后删除暂存目录与 `update` 标记，恢复原描述、`next-install`，删除测试包的 prepare 记录，自检通过。
- M17 排查（再次重启后）：开机约 34 秒、TUN 运行后第一次停止紧接启动成功（启动约 10 秒）；用 ksud 暂存测试包后立即停止、启动也成功（约 13 秒），两次启动前仅守护进程持 `daemon.lock`。用后台进程对 `runtime/update.lock` 持共享锁 5 秒，此时 `control.sh start` 0.36 秒返回 1、无输出、状态仍为 stopped，释放后重试成功。正式版 App 通知进程的 `notification-heartbeat` 间隔约 10.6 秒（30 秒内 4 次），以 root 直接调用 5 次耗时 450–580 ms，期间持共享锁。测试包暂存已撤销，描述与 `next-install` 已恢复，自检通过。
- M17 修复（主机）：通知标记命令不再持更新锁，`start`、`boot`、`watch` 对更新锁有界等待约 8 秒后输出 `MINCLASH_BUSY`。完整包 `3f995163a11337712898bba5f0239673c9e9e3aaf28a8a576cc414780d9534e0`，运行组件仍为 `873e9b…`，实验 APK `52cae22e40582819661052b7ffce828e0d536af5b55a8de52e00bd4b3de2fcd1`。`split-install-check.py` 4 组通过，新增用例在 `363e4d82…` 上失败；Python 单测 50 项通过、跳过 6 项；JVM 检查 49 项通过。未刷入设备。
- M17 真机验证：用 ksud 刷入完整包 `3f995163…`、安装实验 APK `52cae22e…` 并重启，活动引导含 `MINCLASH_BUSY` 与心跳豁免，运行组件 `873e9b…`、无暂存。持共享锁 5 秒：停止后 `control.sh start` 5.68 秒返回 0、无输出，TUN 启动。持独占锁 14 秒：`notification-heartbeat` 0.58 秒返回 0；`start` 11.8 秒后返回 1，输出“Update lock unavailable”原因与 `MINCLASH_BUSY`，状态保持 stopped，锁释放后重试成功。实验 App：持独占锁 30 秒时点“启动 TUN”，约 9 秒后显示“另一项模块操作仍在进行，TUN 暂未启动。请稍后重试。”，状态仍为已停止；锁释放后再点启动，TUN 已连接，直连 200。未测：开机 `boot` 与守护 `watch` 在真实持锁下的等待、Magisk／SKRoot。
- App 4.6.7 正式包（`python build.py --release`，未发布）：APK `eba101c13c5718c7…` 为 io.minclash.app、versionCode 106、versionName 4.6.7，仅 v3 签名，证书 SHA-256 与发布证书 `8c7b06c0…` 一致。内嵌模块与导出的完整包逐字节一致，即上文真机验证的 `3f995163…`，描述为 1.3.10、62、r52、split-v1、引导 API 1；内层运行包与导出的运行包一致，为 `873e9b9a…`。未在设备上安装。
- 测试结束时：TUN 运行，规则模式，HK 为 01，运行组件 `873e9b…`（上一槽 `fad18e1b…`），引导为含 M16 修复的 1.3.10 r52（完整包 `363e4d82…`），无暂存包。实验包、其 Root 授权、快捷设置磁贴和备份保留在手机上，待确认后清理。

### 1.3.10 r52 controller-test 控制接口、模式与状态

- 51 项 Rust 单测和 49 项 Python 测试通过。覆盖 HTTP 状态行和响应头校验、未知模式、拒绝切换后保留旧偏好、离线就绪与开机等待的区别。
- NX769J 独立网络命名空间内执行 `--suite real-core`。真实 meow 初始配置为规则模式，保存偏好为全局。检查 `/configs` 确认恢复全局后切换到规则、再到直连。强制结束独立测试内核，新 PID 就绪后再次检查为直连。测试禁止调用旧 Shell 探测和模式写入函数。
- 临时暂停测试内核，确认探测在两秒限时内结束，恢复后继续切换。旧就绪标记、错误开机标识、非法模式和未就绪状态均未授权模式写入。通过模拟出口状态检查 App 读取的运行中、启动中和离线就绪状态及热点字段。测试未安装模块，未改动主网络，未验证真实外网流量。
- 运行组件 SHA-256 `97cefeecbefdb5f203c822eb0eef38b1c2c5894882412ae43a4f4e7b3d490e7c`
- 完整包 SHA-256 `2647a4bf327c30fa080594298c3da6a001ac59fabc4a3eecc24435107fb4b736`

### 1.3.10 r52 lifecycle-test 内核启动、停止与崩溃恢复

- 沿用本轮待发布版本和功能修订。47 项 Rust 单测、49 项 Python 测试通过。完整包与独立运行组件通过清单校验，内嵌运行组件逐字节一致。meow 与本地 1.3.9 整包内的二进制相同。
- NX769J 系统 sh，使用 `tests/android-supervisor-isolated.py` 运行临时目录测试。未替换已安装的模块，未修改手机主网络。以运行组件 ZIP、下方 SHA-256 和 `--serial` 指定设备。
- `--suite real-core` 在独立网络命名空间运行打包的 meow、常驻 Rust 守护进程和正常的 TUN 路由管理。临时配置启用双栈 TUN，禁用 DNS，拒绝转发。第一次控制接口探测成功后，仅对已核对路径及 PID 的测试内核发送 SIGKILL。确认新 PID 的控制接口再次就绪，停止后确认专用路由表和规则可用，控制套接字、就绪标记与 PID 记录已清理。
- `--suite integration` 的 12 组测试全部通过。其中 `--suite lifecycle` 使用替身进程验证 PID 先于内核执行登记、启动阶段与就绪后异常退出、重复启动拒绝、常驻进程丢失、单次启动、旧开机标识和损坏记录、模块禁用及卸载标记。
- `--suite namespace` 通过。新出口唤醒退避中的重试，Rust 对忽略 TERM 的模拟内核限时升级至 KILL 并清理。撤销游戏 UID 后，当前会话沿用 8802 捕获规则直到重启。
- 真实外网直连、代理、DNS、热点和 Wi-Fi／蜂窝切换未在本轮测试。未验证缺少 pidfd 的旧系统。
- 运行组件 SHA-256 `91913d94a85ec006fdf3bc23b9219a1d49ebfe083fde8ffc8fa4f52f31f5c840`
- 完整包 SHA-256 `a844bce924bd39926d48e91ad626fafe900b831ad003739c95d5fa19425a7d1e`

### 1.3.10 r52 netlink-test 路由与策略规则

- Windows 通过 45 项 Rust 单测和 49 项 Python 测试。用 `split_package.verify_outer`、`verify_runtime` 核对 ARM64 文件、清单、版本和摘要，完整包内的运行组件与独立 ZIP 逐字节一致。
- NX769J 系统 sh 下运行 `tests/android-supervisor-isolated.py`。本轮 `integration` 通过 11 组临时目录测试，覆盖热点、游戏分流、切网、离线恢复与守护进程。随后收紧常驻快照对专用表的检查，保留旧 Go 对照包的就绪判断。
- 最终包通过 `namespace` 和 `runtime`，常驻进程第二次原生 TUN 确认返回 1。在独立网络命名空间直接断言 `routing free/sync/ready` 和旧会话清理结果。实测双栈默认路由、外部同优先级规则、IPv6 表冲突时保留 IPv4、128 个 UID 的选择性修复、部分写入失败和清理重试。热点防火墙实际走 IPv4 模式，双栈热点通过模拟回归。
- 未安装模块，未改动手机主网络或热点设置。实际切网耗时、外网 DNS、直连、代理和真实热点客户端流量仍需在线验证。
- 运行组件 SHA-256 `bfff4027bfc7a6d4c844d5cc9ce2bd94af20245df3c859a026c5b3befc051733`
- 完整包 SHA-256 `ecbacd7a437115e0666b391b6bdbfb08befd6bca91b11ec892a4a589509ab55b`

### 1.3.9 r51 recovery-test 分阶段验证

NX769J 的 ADB shell 为 UID 0。测试使用新建的临时目录，没有安装模块、修改手机主网络或写入系统热点设置。常驻测试只读当前路由，用测试进程和临时状态文件替代已安装的服务。

| 运行组件文件名后缀 | SHA-256 前 12 位 | 已验证 |
| --- | --- | --- |
| status-test | 826fe28b4254 | KernelSU BusyBox 1.36.1.1 下原有 7 组基线 |
| hotspot-a-test | 91e02dbcd7a5 | 系统 sh 和 BusyBox 各 2 组。通过控制脚本分派开关和状态请求，模拟权限、锁、系统设置、接口与防火墙 |
| routes-a-test | 2f8affb85670 | BusyBox 5 组隔离测试，另在独立网络命名空间执行内核策略规则安装与撤销 |
| maintenance-a-test | 7a60c0896a45 | BusyBox 4 组。含通知心跳、保留追加句柄的日志轮转、常驻断连与停止 |
| recovery-test | 53d89bf79faf | BusyBox 与系统 sh 各通过集成 11 组，含重复开启失败、记录丢失和清理重试。系统 sh 另通过独立网络命名空间测试。Windows 上 Rust 单测 20 项、项目测试 49 项通过 |

命令为 `python tests/android-supervisor-isolated.py <运行组件.zip> <完整SHA256> --serial <设备序列号> --suite integration`。附加 `--busybox build/downloads/ksu-arm64-busybox` 使用 BusyBox。旧 status 包用 `--suite baseline`。内核检查单独选择 `--suite namespace`，必须支持 unshare -n。脚本先确认网络命名空间与父进程、init 不同且路由表为空，再在虚拟接口上验证 IPv4 保留、IPv6 撤销与恢复、UID 规则、同优先级其他 lookup 保留和清理重试。仅策略规则记录撤销意图，设备路由随虚拟接口删除。部分失败通过模拟 ip 注入。

- 运行组件 SHA-256 `53d89bf79fafe0ca55ee39122b1c0b5080f92b1fc225e4db3970a6e490342326`
- 完整包 SHA-256 `e055dd0d896aa577a3dc52659a1858e59d7a662559303e41be8a734851f28ac1`

### 1.3.9 r51 events-test 常驻监听

以 recovery-test 为基底，仅替换 ARM64 的 `bin/live-profile`，重新生成内外层清单并校验。Windows 上 Rust 单测 22 项、项目测试 49 项通过。NX769J 系统 sh 和 KernelSU BusyBox 各通过 integration 11 组。

系统 sh 的 namespace 测试不推送 C 辅助程序。在独立网络命名空间内，分别于健康确认前添加策略规则、确认后删除规则、终止模拟内核，三次均在 1 秒读取期限内收到唤醒，早于健康巡检的 3 秒定时器。此测试不测量真实切网恢复时间。

- 运行组件 SHA-256 `5c5ef96ca62d0fd26ae61474b36b1200377608b949d03fd1e587e4854a97f547`
- 完整包 SHA-256 `f9d47eceac677d363aabf137ab54e22dd5142bdfc27cd4c81549c7fd23cf6fe7`

### 1.3.9 r51 native-test 内核进程与默认路由

以 recovery-test 为基底，更新 live-profile、control.sh 和内嵌解析辅助程序的 rust-trial.sh，重建并验证两层清单。Windows Rust 单测 24 项、项目测试 49 项通过。NX769J 系统 sh 与 KernelSU BusyBox 各通过 integration 11 组和带 TCP 测试进程的 namespace 测试。测试没有安装模块或改动系统主网络。

在已配置 NDK 的仓库根目录编译独立测试进程，按上面的隔离命令传入本版运行组件与校验值，选择 `--suite namespace --handoff-fixture`。测试进程仅供隔离验证，不装入模块。

```sh
python -c "import build; build.execute(build.ndk_clang(), '--target=aarch64-linux-android28', '-Wl,-z,max-page-size=16384', '-Wall', '-Wextra', '-Werror', 'tests/handoff-fixture.c', '-o', 'build/handoff-fixture')"
```

- 在独立命名空间使用虚拟 wlan0 与 rmnet0，只有 IPv4 具备 Wi-Fi 默认路由。四条本地 TCP 连接中仅带内核标记的蜂窝 IPv4 连接关闭。蜂窝 IPv6、Wi-Fi 和未标记连接仍能发送数据。
- 错误开机标识不能停止模拟内核。正常退出触发常驻唤醒。忽略 TERM 的模拟进程在原有 8 秒期限后被强制停止，PID 和就绪文件清理完成。
- 原生默认路由写入拒绝非专用表和重复添加，验证 IPv6 撤销与恢复时 IPv4 保留。策略规则及防火墙仍由 Shell 负责。
- 运行组件 SHA-256 `de855fe527b5f2b7f50b14281545e5f547286c3c1b0688333533bc42898bc97b`
- 完整包 SHA-256 `5fc03ebd9fc9cadd00069a35f851bb2c2bf173e81cdad8d98257240c0d85a951`

### 1.3.9 r51 policy-test 策略规则和守护进程

Windows Rust 单测 27 项、项目测试 49 项通过。NX769J 系统 sh 和 KernelSU BusyBox 各通过 integration 11 组及 `--suite namespace --handoff-fixture`。沿用上节的测试进程构建方式。完整包和运行组件清单已校验，完整包内嵌的运行组件与独立更新包一致。

- 独立网络命名空间验证双栈 TUN、游戏 UID、热点、转发与热点 DNS 规则。验证拒绝仅按优先级删除，保留额外 UID 选择器和其他目标表，清理冲突后可以重试。
- 守护进程测试使用临时目录、真实启动器和模拟内核，覆盖提前退出、PID 文件发布及已就绪状态、错误开机标识拒绝、断连回退、停止与锁释放。启动就绪指守护进程完成登记，代理通断另由健康检查确认。
- 旧版仅有归属标记的会话仍走兼容清理。真实 Root 管理器启动、受限 Netlink 环境与长时间运行仍待验证。
- 运行组件 SHA-256 `b4e60634f5039791391cb397b3760252d651798f7d6ce115fc2b107e020f97a1`
- 完整包 SHA-256 `10a8057e26b3f0a5461e2fbf919cf48ef4524705dd92eaa43db2857531138122`

### 1.3.9 r51 batch-test 守护调度与规则批处理

先用 driver-test 在 NX769J 上通过 BusyBox runtime 4 组，再接入规则批处理。最终 batch-test 在 Windows 上通过 Rust 单测 30 项及项目测试 49 项，NX769J 系统 sh 和 KernelSU BusyBox 各通过 integration 11 组和 `--suite namespace --handoff-fixture`。完整包和运行组件清单已校验，两份运行组件逐字节一致。

- 模拟控制器连续失败，确认旧内核退出后才创建第二个内核，守护进程 PID 不变，常驻 Rust 进程继续巡检。另测健康回执前后断连、停止、锁释放、启动失败回退和网络变化提前结束退避。
- 独立网络命名空间内禁用逐条写入回退，按降序绑定 128 个 UID，在 IPv4、IPv6 各确认 128 条规则。删除一个 IPv6 UID 后补齐并按记录撤销。撤销前每个涉及的地址族读取一次内核规则列表。
- 第二条 UID 预置相同规则触发冲突，第一条已生效，第三条和 IPv6 未写入。测试移除预置冲突后再清理，验证不存在的记录不会阻塞撤销。批量写入不是原子操作，仍按顺序逐条等待内核确认。完全相同的外部规则不能仅靠选择器区分归属。
- 运行组件 SHA-256 `6e335411b540be296743e94dd74bf4c66fe5c74ec36de4c98027ecdcce79f27c`
- 完整包 SHA-256 `5584810aabb3ec823d4200e10a3bcbc72c57e36222b91d10ab10fdbc8fef5fcb`

### 1.3.9 r51 hotspot-test 热点与防火墙

沿用构建 61、修订 51。Windows 上通过 38 项 Rust 单测、49 项项目测试。ARM64 运行组件已交叉编译，完整包和运行组件通过清单校验，内嵌与单独输出的运行组件逐字节一致。

- 将 `module-src/supervisor.rs` 用 `rustc --edition=2024` 编译为本机程序。分别用 Bash 运行 `tests/hotspot-actions-check.sh` 和 `tests/hotspot-sharing-check.sh`，依次传入 `module/control.sh` 和本机程序路径。模拟内核命令，覆盖双栈转发、DNS 冲突、接口变更、规则被抢占、NAT66 不可用、探测失败、安装中断、撤销重试及设置恢复。
- Rust 单测额外检查跨开机清理不会操作新内核，安装前未能检查的 IPv6 NAT 表在撤销时跳过。模拟命令无法验证设备的 Netlink 权限、iptables 输出格式或热点客户端流量。
- 早期 firewall-test 在 NX769J 的共享模拟与独立网络命名空间测试未通过。已调整 NAT66 模拟和虚拟接口环境。当前包待用系统 sh 和 KernelSU BusyBox 复测 `--suite integration` 与 `--suite namespace --handoff-fixture`，再核对真实共享、直连、代理、DNS 和切网恢复。
- 运行组件 SHA-256 `770319f51e1316bde40f9b46b8849ed48b1d7470a21747be9bf3f60845db88d3`
- 完整包 SHA-256 `4c4da98da7777b4e67ba30a17e573716903e0b0ac2d686c9e58430649b84f3d7`

### 1.3.9 r51 offload-test 加速设置与网络等待

Windows 上通过 41 项 Rust 单测、49 项项目测试，以及热点开关、双栈共享、开机出口选择和运行恢复脚本。ARM64 完整包和独立运行组件均通过清单校验，两者的运行组件逐字节一致。

- 用临时文件模拟 settings、device_config 和 dumpsys。检查写入前保存原值、二次开启失败、旧版单行备份、跨开机 BPF 缓存失效、用户改值后再次巡检以及部分恢复失败后的重试。缺少原生程序时保留应急恢复。
- App 查询合并进程身份、热点状态及流量计数，忽略已失去归属的活动状态。开机等待和故障重试先订阅再读取出口，比较时忽略 Shell 去掉的末尾换行。网络消失后即使原出口恢复也立即返回。
- 尚未在手机运行本包。独立网络命名空间新增默认路由唤醒、相同出口超时和禁用模块退出测试。需复测上阶段防火墙，另行核对设备上 Binder 读写、BPF 实际状态及真实热点客户端流量。
- 运行组件 SHA-256 `e810be7ce98e9a3ad98821ed6cc0d98e73c01efa3f353e07b17be14ec6b9a30c`
- 完整包 SHA-256 `a6deac45e81d0fb5e856dae38239560bd7529e57d4f266634b29640fe7df1485`

后续验证清单

- 在可更改网络的测试机上验证真实热点客户端、系统加速设置恢复、Wi-Fi 与蜂窝切换、直连、代理、DNS、健康长连接和 IPv6 外网连通性。
- 实测 Root 管理器完整启动、旧版组件回滚、系统通知显示及长时间待机功耗。独立 BusyBox 测试没有覆盖这些项目。
- 检查不同厂商的规则显示格式及受限网络。保持权限检查、实际路由写入与清理独立，遇到未知占用时不得追加重复 UID 规则。

| 场景 | 检查入口 | 方式 |
| --- | --- | --- |
| 已装模块能力、旧 DNS 迁移、预览及备份、绕过清理、互斥和协议提示脱敏 | RustCompatibilityCheck.java | JVM，参数为测试输出目录 |
| App 渲染的 DNS 上游、代理名解码、SNI、独立节点解析与双内核片段 | check_dns_upstream.py、dns_upstream_compat.rs | 传入上一步的 dns-cases.tsv 和已发布的 1.3.2 源码压缩包，离线编译原解析文件 |
| 原生热点 DNS、双栈规则、部分失败清理与冲突 | hotspot-forwarding-check.sh | 模拟内核命令 |
| 完整双栈、缺少 NAT66 的 IPv4 兼容模式、防绕行 | hotspot-sharing-check.sh | 状态化路由与防火墙模型 |
| 热点接口变化、规则丢失、无 IPv4 上游、能力缺失 | hotspot-sharing-check.sh | 状态化模型 |
| 系统修改加速设置、BPF 服务重启、设置服务失败 | hotspot-sharing-check.sh | 时钟与命令故障注入 |
| Wi-Fi／移动／双卡路由变化、离线恢复、新出口中断退避 | runtime-recovery-check.sh | 模拟时钟与路由变化 |
| 监听失败回退、无关事件、连续崩溃、稳定运行后恢复首次立即重试 | runtime-recovery-check.sh | 进程退出状态和模拟时钟 |
| 策略规则变更唤醒、进程退出、IPv6 接管撤销和恢复、直连与代理、DNS | android_module_trial.py、rust-root-tun-check.sh | ARM64 手机独立网络和挂载命名空间 |
| 纯 IPv4 Wi-Fi 缺少 IPv6 默认规则、蜂窝待机、同网卡 IPv6 恢复与双向切换 | boot-uplink-check.sh、minclash_uplink_linux_test.go、minclash_default_android_test.go | 模拟 Android 路由与策略规则 |
| Rust 双栈切换、IPv6 清理失败、IPv4 保持可用、TUN 接口失效 | rust-handoff-check.sh | 真实守护循环与模拟 ip 命令 |
| UDP 已排队同流及交错包合并、端点切换、双表冲突、查询失败、队列清空后重新归属 | udp_burst.rs、socket_table.rs | Rust 主机单元测试 |
| DIRECT UDP 单流自收、双流互投、端口重用、同内容重复包 | udp_ingress.rs | 主机真实 UDP 套接字，模拟回注和入接口，最多 64 次回写 |
| DIRECT UDP 收包队列清空、接口更新、已连接和未连接套接字 | `python -m tests.udp_lab` | Linux 使用真实回环接口，Windows 模拟入接口并运行生产轮询逻辑，`--android` 仅交叉编译 |
| 单流直连 UDP 有效吞吐、丢包、CPU 时间、单向延迟和可选的包序号检查 | udp_single_flow.c、android_module_trial.py --udp-bench | ARM64 手机隔离 TUN 与 veth 对端 |
| UDP 同 UID 重绑、原套接字出口稳定、不同 UID 交错放行与拒绝 | tun_probe.rs、rust-root-tun-check.sh | ARM64 手机独立网络和挂载命名空间 |
| 切换出口后复用原 UDP 套接字、双栈直连 UDP 明确无路由时快速返回错误 | tun_probe.rs、rust-root-tun-check.sh | ARM64 手机独立网络和挂载命名空间 |
| 概览摘要与旧接口结果一致、同包名跨用户隔离、共享 UID、计数缺失 | LatencyOverviewCheck.java、LiveConnectionsCheck.java、ModuleStatusCheck.java | JVM |
| 单次读取订阅目录、本地配置排序、旧配置兼容、私人节点状态 | ProfileIndexCheck.java | JVM 元数据快照 |
| fork 源码摘要不符、与模块共享的保护策略文件不同步 | ci_meow_source_check.py | 固定 fork 源码 |
| 通知开关、心跳超时、启动限流、强行停止、跨开机记录 | runtime-recovery-check.sh | 通知生命周期模型 |
| 旧模块协议、实际健康状态、共享原因与回包解析 | ModuleStatusCheck.java | JVM |
| 订阅、应用分流、连接归属、诊断隐私 | 其余 Java 检查 | JVM／专用 Android 检查 |
| 慢下载与控制队列隔离、界面观察者替换、结果与错误保留、通知刷新合并 | BackgroundWorkCheck.java | JVM、阻塞下载模型与可控回调队列 |
| 通知偏好跨进程读取、旧偏好兼容、失败写入与通知退出时限 | NotificationLifecycleCheck.java | JVM、独立写入进程与可控时钟 |
| 节点排序与筛选后的身份、订阅收藏隔离、并发上限、取消重测、网络切换与采样归属 | NodePickerCheck.java | JVM、受阻探测与可控执行器 |
| 按应用排除 TUN、真实 IP DNS、所有模式、保存／备份迁移、保护／共享 UID 冲突与 TUN 重建门控 | TunBypassCheck.java | JVM 与实际 Mihomo 配置校验 |
| 加密／明文备份往返、错误密码、篡改与截断、大小上限、格式／偏好／配置验证和恢复失败回滚 | BackupArchiveCheck.java | JVM、密码学接口与失败注入 |
| 域名／CIDR 验证、规则优先级、配置升级、个人规则保留、订阅出口冲突及旧新备份 | PersonalRulesCheck.java | JVM 与 Mihomo 配置校验 |
| 订阅字段缺失／异常／溢出、到期时间、最终响应头与重定向 | SubscriptionUsageCheck.java | JVM 与本地 HTTP 服务器 |
| 连接详情、未知来源、IPv6、字段筛选、累计流量与断开 ID 校验 | ConnectionSnapshotCheck.java | JVM |
| 刷新合并、读写操作交错与旧结果隔离、测速响应分类、旧 HTTP 状态行、响应长度和 UTF-8 字节计数 | ConnectionRefreshCheck.java | JVM、确定性状态序列 |
| Root TCP 保活启用、订阅重载、不启用时的上游行为、健康套接字和实际内核参数 | mihomo-patches/component/keepalive/*test.go | 主机 Go 测试及 Android ARM64 原生测试程序 |
| 默认关闭、三档参数、内核拒绝与部分设置失败、配置开销及零额外分配 | mihomo-patches/component/keepalive/*test.go | Android 原生测试、故障注入与微基准 |
| 保活开关持久化、延后应用、旧模块能力门控与不支持时退让 | tcp-keepalive-check.sh、TcpKeepAliveCheck.java | BusyBox 模型与 JVM 状态检查 |

模拟测试覆盖不同能力和失败情形，不代表对应 Android 版本或厂商已经通过真机验证。

## 节点质量采样阶段 A

- `ConnectionRefreshCheck` 覆盖正整数延迟、已确认的 503 和 504、未核实内核、鉴权失败、错误消息不符、截断及畸形响应。`ModuleStatusCheck` 验证同修订号下仍需 Rust 单内核标记和运行会话才能记录失败。
- `NodePickerCheck` 使用固定测试密钥验证订阅与本地配置隔离、规则更新、传输参数变化、重名、嵌套组和提供者。独立队列收到 500 个唯一节点的 500 条样本，未消费界面快照时只通知开始、进度、结束三次。另测取消重测、切网中断、网络往返、配置失效、内核会话变化与清除代次。
- JVM 用模拟网络事件和内存接收器验证，尚需真机覆盖 Android 默认网络回调、前后台恢复、VPN 及大订阅开销。本阶段没有历史数据库。

## Rust 模块 1.3.2 单流 UDP 上行优化（2026-12-16，本地测试）

### 丢包定位

在 1.3.1 的临时诊断内核中分别统计入口、会话发送队列溢出和直连临时写错误。一次完整上行测试（含预热）少收 31,048 包，其中 23,260 包明确由会话队列满导致，约占 75%。直连写错误计数为 0，两端 UDP 套接字收发缓冲区错误和 TUN 网卡丢包也为 0。MIPS 配置走 lwIP，实际入口是 `meow-lwip/rust/core.rs` 的 UDP 通道，另一个 system 栈入口的计数不适用于这次测试。其余 7,788 包没有逐包定位。

只扩大每条会话的队列到 256 包时，960 Mbps 负载下的丢包从 2.556% 降到 1.367%，已收到数据包的单向 P99 却从 1.44 ms 增至 3.29 ms。两项均为诊断单次观察。候选版改用以下有上限的方式。

- Android lwIP 的 UDP 入队容量从 64 调至 128，保留 32 包归属检查上限和原有的逐批重新核验。
- 只允许已完成拨号的原生直连 UDP 会话借用 64 个额外发送位置，单包最多 1500 字节，全进程最多 16 条会话同时借用。下次入队时若积压低于原上限，或流表项销毁时归还额度。未拨通和封装传输保留 64 包上限，不等待空位。
- 在原有发送任务中先尝试一次非阻塞写，遇到暂不可写时继续走可取消的异步写。成功时只统计一次上行字节。保留切网刷新、旧套接字替换、明确无路由反馈及原有的单包错误处理。

### 同机对照

同一台 2410DPN6CC，独立网络与挂载命名空间。A 为 1.3.1 发布包，B 为 1.3.2 本地包，包内只有 `bin/meow` 和 `module.prop` 有变化。按 A–B–B–A 重复两组。复用下节的编译及运行命令，编译时加 `-DUDP_UPLINK`。单流 IPv4 直连，每包 1200 字节，预热 1 秒，480 Mbps 测 3 秒，960 Mbps 测 12 秒。两端在同一设备上用单调时钟记录发送前和接收后的时间，单向延迟包含系统调度和探针开销，分桶精度 10 微秒，仅统计收到的数据包。各列取 4 次测量的中位数，CPU 为内核进程消耗的 CPU 时间除以发包时长，100% 对应一个逻辑核。

| 发包负载 | 模块 | 实收 Mbps | 丢包率 | CPU | 每个有效包 CPU 时间 | P50 / P95 / P99 单向延迟（微秒） |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 480 Mbps | 1.3.1 | 478.58 | 0.296% | 100.67% | 20.19 μs | 335 / 735 / 1365 |
| 480 Mbps | 1.3.2 | 479.79 | 0.043% | 99.00% | 19.82 μs | 330 / 700 / 1155 |
| 960 Mbps | 1.3.1 | 937.88 | 2.304% | 168.04% | 17.19 μs | 400 / 965 / 1350 |
| 960 Mbps | 1.3.2 | 957.85 | 0.225% | 161.79% | 16.21 μs | 345 / 955 / 1415 |

960 Mbps 下，4 轮丢包率范围从 2.219%～2.444% 降至 0.149%～0.406%。中位丢包率相对减少约 90%，P99 单向延迟增加 65 微秒。8 轮两端均未记录 UDP 套接字收发缓冲错误。结果限于这台手机的隔离链路，不能外推至公网、代理协议或长期热负载。

候选包另跑 `warm-no-go` 和 `protection-no-go`。同 UID 套接字重绑、不同 UID 隔离、健康会话端口稳定、IPv4/IPv6 切换后原套接字收发、代理与 DNS 恢复、受保护应用和严格 DNS 失败时阻断均通过。明确无路由时，IPv4 和 IPv6 分别在 915 和 868 微秒返回错误，均为本次单次观测。

### 1.3.2 剩余丢包复查

对上表的 1.3.2 初版（`rust-uplink`）临时增加丢包计数。在一次包含预热和两档上行的测试中，共发送 1,358,000 包，少收 7,012 包。lwIP 入口 `try_send` 失败 3,773 次（53.8%），会话入队失败 3,239 次（46.2%），合计与缺包数一致。直连临时写错误、两端 UDP 套接字缓冲错误和 TUN 网卡丢包均为零。计数定位到丢包环节，不能据此区分瞬时调度延迟和持续处理能力不足。

将归属核验的单批上限分别设为 32、48、64 包各试跑一次，960 Mbps 时丢包率为 0.577%、1.658%、1.110%，P99 为 1.78、2.98、2.34 ms。未观察到扩大批次的好处，保留原 32 包上限。诊断计数与批次开关均未带入常规测试包。

### 同版本交叉对照

A 为上一轮 `rust-uplink`，B 为本轮 `rust-tail`。两个包均为 1.3.2、构建 54、功能修订 44，解压后仅 `bin/meow` 有差异。B 在同一批已核验的包中跳过重复的任务完成轮询，每个包只查一次流表，仍逐包判断 UID、套接字替换和防泄漏规则。原生直连连续成功写入时最多连发 8 个已就绪的包，逐包检查切网刷新，有待收回包就回到事件循环。遇到不可写时只对当前包走原有异步写，不提前取走下一个包。队列容量、归属检查上限和超时设置保持不变。

沿用同机隔离环境和测量口径，按 A–B–B–A、B–A–A–B 各运行一组。每个版本各 4 轮，下表按列取中位数，丢包率用每轮原始收发计数计算。一轮在 ADB 复制文件时中断，未启动发包，原位重跑。8 轮均无 TUN 网卡丢包或套接字收发缓冲错误。

| 负载与时长 | 包 | 实收 Mbps | 丢包率 | 单向 P99 | 内核 CPU | 每个有效包 CPU 时间 |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 480 Mbps × 3 秒 | A | 479.74 | 0.055% | 1.290 ms | 100.00% | 20.01 μs |
| 480 Mbps × 3 秒 | B | 479.42 | 0.121% | 1.270 ms | 93.83% | 18.80 μs |
| 960 Mbps × 12 秒 | A | 957.64 | 0.246% | 1.395 ms | 161.13% | 16.15 μs |
| 960 Mbps × 12 秒 | B | 958.43 | 0.164% | 1.255 ms | 157.33% | 15.75 μs |

960 Mbps 的 4 对测试中，B 每对的丢包率、P99 和 CPU 均低于 A，丢包率中位数相对下降 33%。480 Mbps 的短测出现反向变化，A 各轮丢包数依次为 297、165、0、0，B 为 186、378、176、14。

### 等时长复测和包序检查

为复查 480 Mbps 的短测波动，编译探针时同时加 `-DUDP_UPLINK -DUDP_SUSTAINED -DUDP_CHECK_ORDER`。两档都发 12 秒，按 B–A–A–B、A–B–B–A 交错复测。允许接收序号有空缺，收到重复或倒退的序号则立即报错。两版各 4 轮均未检测到重复或乱序，UDP 套接字收发缓冲错误均为零。首对测试的 TUN 发送丢包累计为 A 77 包、B 456 包，计数覆盖预热及两档负载。其余 6 轮均为零。所有轮次都计入端到端结果。

| 负载与时长 | 包 | 实收 Mbps | 丢包率 | 单向 P99 | 内核 CPU | 每个有效包 CPU 时间 |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 480 Mbps × 12 秒 | A | 479.83 | 0.036% | 1.160 ms | 98.88% | 19.78 μs |
| 480 Mbps × 12 秒 | B | 479.88 | 0.025% | 1.025 ms | 93.33% | 18.67 μs |
| 960 Mbps × 12 秒 | A | 957.31 | 0.280% | 1.440 ms | 161.63% | 16.21 μs |
| 960 Mbps × 12 秒 | B | 958.15 | 0.190% | 1.210 ms | 157.71% | 15.80 μs |

两组 960 Mbps 都测了 12 秒，合并两组各 8 轮的中位数，A → B 实收 957.40 → 958.38 Mbps，丢包率 0.271% → 0.169%，P99 为 1.395 → 1.235 ms，CPU 为 161.38% → 157.67%。8 对中有 7 对丢包率下降，全部 8 对的 P99 和 CPU 均下降。按总收发计数，A 发送 9,600,000 包丢 26,802 包，B 发送 9,599,936 包丢 19,529 包，累计丢包率相对降低约 27%。480 Mbps 的短测和长测方向相反，两组合计各约 300 万包，A 丢 1,444 包，B 丢 1,592 包，不能认定该档丢包有改善。

B 另跑 `warm-no-go` 和 `protection-no-go`，通过同 UID 重绑、不同 UID 隔离、健康端口稳定、双栈切网后复用原套接字、代理和 DNS 恢复、受保护应用与严格 DNS 失败时阻断检查。明确无路由时，IPv4、IPv6 分别在 846、719 微秒返回错误，均为单次观测。性能对照只覆盖此设备隔离环境的 IPv4 直连单流。

### 480 Mbps 短测丢包复查（2026-12-17）

沿用 2410DPN6CC 上的隔离网络、同一份配置和 1,200 字节 IPv4 直连单流。使用 `-DUDP_SHORT_TRACE` 编译诊断探针可在预热后连续测三段 3 秒的 480 Mbps。每 16 包按单调时钟设定一次发送期限。接收端记录序号，结束后输出各缺口的起点、长度、发送时间跨度，以及缺口及前 256 包相对发送期限的最大滞后。正式性能对照只用 `-DUDP_UPLINK`，二进制与前一天的探针一致。

在上轮优化版 `rust-tail` 上加临时丢包计数器，按原速做两轮诊断。计数覆盖各轮预热与三段短测，预热没有缺包。

| 轮次 | 端到端少收 | lwIP 入口入队失败 | 会话入队失败 | 直连临时写错误 | TUN 网卡丢包 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1 | 4,585 | 4,426 | 159 | 0 | 0 |
| 2 | 2,187 | 2,134 | 53 | 0 | 0 |

合计 96.9% 的缺包发生在 lwIP 入口。按缺口起点统计，6,772 包中有 1,264 包的缺口起于各段前 250 ms，6,469 包所在的缺口或其前 256 包出现过超过 1 ms 的发送滞后。调度停顿后探针会按原计划补发，容易形成突发。该相关性不能区分发包线程和转发线程是否同时被延迟，也无法逐包追溯前一天的短测。另测限制补发后两版实际平均发包仅约 475.6 和 476.9 Mbps，未纳入原速对照。

#### 三版原速交叉对照

A 为 `rust-uplink`，B 为 `rust-tail`，C 在 B 上使用 `recv_many` 一次取出同一核验批次的其余就绪包，不等新包。按 ABC、CBA、BCA、ACB、CAB、BAC 测试，每轮 480 Mbps 发 3 秒，960 Mbps 发 12 秒。除最后一列累计丢包外，各列为每版 6 次的中位数，CPU 按单逻辑核 100% 计。

| 负载 | 包 | 实收 Mbps | 丢包率 | 单向 P99 | 内核 CPU | 累计丢包 |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 480 Mbps | A | 478.61 | 0.289% | 2.070 ms | 95.17% | 3,475 |
| 480 Mbps | B | 479.36 | 0.133% | 1.840 ms | 94.83% | 3,314 |
| 480 Mbps | C | 478.85 | 0.239% | 1.450 ms | 93.17% | 2,609 |
| 960 Mbps | A | 952.65 | 0.765% | 1.870 ms | 160.29% | 58,115 |
| 960 Mbps | B | 951.86 | 0.848% | 1.815 ms | 155.58% | 67,557 |
| 960 Mbps | C | 953.31 | 0.697% | 1.825 ms | 156.04% | 58,810 |

B 的 480 Mbps 缺包数依次为 0、0、1,077、1,838、40、359。相对 A，上轮短测的丢包增加未稳定复现。960 Mbps 的丢包优势本轮也未复现，CPU 优势仍在。A、B、C 覆盖两档的 TUN 网卡丢包总数分别为 4,166、4,145、3,675，均计入端到端结果。C 虽然累计丢包较少，480 Mbps 丢包率中位数仍高于 B，960 Mbps 的 P99 和 CPU 也没有降低，未保留该改动。不同测试批次的设备调度波动明显，只在同一批交叉测试内比较。

#### 单独验证入口容量

D 以 B 为基础，仅在 lwIP 入口为不超过 1,500 字节的包增加 32 个位置，未叠加 C 的改动。按 BDDB、DBBD、BDDB 对照，时长与统计口径同上。

| 负载 | 包 | 实收 Mbps | 丢包率 | 单向 P99 | 内核 CPU | 累计丢包 |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 480 Mbps | B | 479.44 | 0.117% | 1.320 ms | 96.33% | 2,262 |
| 480 Mbps | D | 479.97 | 0.005% | 1.325 ms | 96.67% | 2,930 |
| 960 Mbps | B | 943.95 | 1.672% | 2.630 ms | 154.83% | 123,941 |
| 960 Mbps | D | 948.35 | 1.214% | 2.580 ms | 155.25% | 129,728 |

D 的 480 Mbps 短测有 3 次零丢包，另有一次丢 2,695 包，累计丢包比 B 多 668 包。D 的第 3 轮记录到 1 次对端 UDP 接收缓冲错误，已计入结果，无法按负载拆分该计数。B、D 两档合计 TUN 网卡丢包分别为 9,808、5,941。D 的丢包率中位数下降，但两档累计缺包都增加，CPU 中位数也略高。480 Mbps 单向 P99 中位数相差 5 微秒，小于探针的 10 微秒分桶精度，不能据此判定延迟发生实质变化。未采用 D，保留 B 原有 128 包入口及重连修复。

最终核对 B 的内核文件与测试包一致。用新增的 `UDP_SHORT_TRACE` 在真机复测，三段缺包数为 75、48、672，按序号统计与收发差额相符，未见重复或乱序。`warm-no-go` 与 `protection-no-go` 通过同端口重绑、健康连接端口稳定、不同 UID 隔离、原 UDP 套接字跨双栈切换、代理与 DNS 恢复、应用保护与严格 DNS 失败阻断。明确无路由时单次 IPv4、IPv6 错误反馈耗时为 2,282、813 微秒。

## Rust 1.3.0 与 1.3.1 单流 UDP 真机对照（2026-12-16）

在同一台 2410DPN6CC 上交替启动 4.5.6、4.5.7 随附的 ARM64 发布包，校验发布清单和设备端 SHA-256。每次使用独立挂载及网络命名空间、独立配置和虚拟对端。流量通过 IPv4 TUN 直连，启用 `find-process-mode: always`，模拟有应用分流的情况。只测试单条已连接的 UDP 流，握手后复用同一套接字。上行从本机应用侧发往虚拟对端，下行反向发送。

每包 1200 字节有效载荷，每 16 包按单调时钟调度，每个方向预热 1 秒。短测每档 3 秒，按 A–B–B–A 重复两组，A 为 1.3.0，B 为 1.3.1。以下为各版本 4 次的中位数。吞吐按接收端收到的有效载荷和发包时长计算。CPU 取 `/proc/<meow pid>/stat` 的进程用户态和内核态时间增量除以发包时长，包含 20 毫秒准备和 150 毫秒收尾开销。100% 代表占满一个 CPU 核心，未计入发包与收包探针进程。手机使用正常动态调频。

| 方向与发包负载 | 1.3.0 实收 Mbps | 1.3.1 实收 Mbps | 1.3.0 CPU | 1.3.1 CPU |
| --- | ---: | ---: | ---: | ---: |
| 上行 96 Mbps | 96.0 | 96.0 | 56.2% | 59.3% |
| 上行 480 Mbps | 478.7 | 478.1 | 101.7% | 99.8% |
| 上行 960 Mbps | 901.8 | 904.1 | 170.5% | 169.8% |
| 下行 96 Mbps | 96.0 | 96.0 | 44.5% | 39.0% |
| 下行 480 Mbps | 479.9 | 480.0 | 81.2% | 81.2% |
| 下行 960 Mbps | 959.6 | 959.0 | 104.8% | 107.5% |

上行 960 Mbps 的短测丢包中位数分别为 6.06% 和 5.82%。1.3.0 实收范围 882.1～935.1 Mbps，1.3.1 为 856.0～946.8 Mbps。该档已经出现明显丢包，不能将实收值解释为无损容量。

长测固定每秒 10 万包，按 B–A–A–B 各测两次，每方向 12 秒。上行实际发包数最少为 1,199,984，目标为 1,200,000。下表为两次平均值。

| 方向 | 1.3.0 实收 Mbps | 1.3.1 实收 Mbps | 1.3.0 CPU | 1.3.1 CPU | 1.3.0 丢包 | 1.3.1 丢包 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 上行 | 925.27 | 920.97 | 169.25% | 170.75% | 3.62% | 4.06% |
| 下行 | 959.26 | 959.26 | 104.83% | 101.38% | 0.08% | 0.08% |

两次配对的上行差值为 +3.72 和 −12.32 Mbps。长测上行平均少 0.46%，CPU 多 1.50 个百分点，短测上行中位数方向相反。下行长测 CPU 变化也与短测相反。此次未发现可重复的版本回退，保留现有实现。样本来自一台手机的隔离网络，不能推断公网、代理协议、长时间热降频或其他机型的表现。

另用 1.3.1 运行完整 `warm-no-go`，确认同 UID 端口重绑、跨 UID 隔离、明确无路由反馈、原 IPv4/IPv6 UDP 套接字切网恢复、代理和 DNS 检查通过。

复现时在仓库根目录使用 Android NDK Clang 编译探针。长测额外加 `-DUDP_SUSTAINED`。驱动沿用现有的 `warm-no-go` 环境和参数，`--udp-bench` 会在隔离内核就绪后执行性能测试，跳过后续恢复检查。

```sh
clang --target=aarch64-linux-android28 -O2 -Wall -Wextra -Werror -Wl,-z,max-page-size=16384 tests/udp_single_flow.c -o build/udp_single_flow
python experiments/rust-core/android_module_trial.py --serial "$SERIAL" --module "$MODULE" --probe "$TUN_PROBE" --dns-probe "$DNS_PROBE" --profile "$SMOKE_YAML" --udp-bench build/udp_single_flow warm-no-go
```

## Rust 模块 1.3.1 本地 UDP 回归（2026-12-16）

同一台 ARM64 手机运行 `android_module_trial.py warm-no-go`，在独立网络和挂载命名空间创建两个双栈出口。以下为单次观测，不能换算成公网延迟或实际游戏表现。

- 明确拒绝 IPv6 目标路由时，早期测试包的已连接 UDP 套接字等到探针约 318 毫秒超时。合并包在 1.08 毫秒收到拒绝错误。另测 IPv4、IPv6 不可达，分别在 1.23、0.75 毫秒返回错误。测试要求收到明确拒绝，不以超时作为通过条件。
- 默认出口从 A 切换到 B 后，原有 IPv4、IPv6 UDP 套接字首次发送都收到 B 的回复。已有 TCP 连接在仍可用的 A 上保持收发。IPv6 暂时撤销时 IPv4 代理可用，恢复后双栈直连、SOCKS5 及 DNS 均通过。
- 同一 UID 保持套接字时出口端口稳定，关闭并重绑后建立新会话。两个 UID 交错各发 16 个数据包，放行端有序收到全部回包，拒绝端没有回包。

## Rust 模块 1.2.9 网络恢复对照（2026-12-13）

同一台 ARM64 手机（Android 内核 6.6.77），用 `experiments/rust-core/android_module_trial.py` 的 `warm-no-go` 模式在独立网络和挂载命名空间测试。两个版本各运行三轮，使用相同的 meow 二进制、探针与虚拟双栈出口。表中为中位耗时，单位毫秒。

| 测量项 | 1.2.8 | 1.2.9 |
| --- | ---: | ---: |
| 结束测试内核至新控制器就绪 | 5460 | 700 |
| 删除最后一条 IPv6 默认路由至撤销 TUN IPv6 接管 | 300 | 100 |
| 恢复 IPv6 默认路由至恢复 TUN IPv6 接管 | 3110 | 220 |
| 恢复 IPv6 默认路由至 SOCKS5 HTTP 校验完成 | 3150 | 270 |
| 恢复 IPv6 默认路由至双栈 TCP、UDP Fake-IP DNS 校验全部完成 | 3400 | 550 |

代理和 DNS 校验在观察到 IPv6 接管恢复后并发启动，两个数值都包含接管等待和探针执行时间。IPv6 撤销期间 IPv4 代理仍可用。两版在双栈出口 A 切至 B 后，IPv4、IPv6 的 TCP 和 UDP 新流均首次尝试收到 B 回包，已有 TCP 流仍能通过 A 收发。此处未切换手机的实际 Wi-Fi 或蜂窝网络。

1.2.9 另通过 `early-no-go` 和 `protection-no-go`。验证了先启动后联网、热点共享、受保护应用代理失效时阻断、严格 DNS 和开机恢复。定时兜底、连续短时崩溃和故障恢复由守护脚本回归补充覆盖。

## 0.2.4：后台连接恢复指南

- App 完整编译与既有发布证书校验通过。APK 内嵌模块与原有 0.0.9 压缩包 SHA-256 一致，仍为构建 18、修订 8；模块源码、内核补丁与 Manifest 权限未变。
- Android API 36、x86_64 独立模拟器确认设置入口、指南内容滚动、未找到 Telegram 时的手动选择提示、系统应用列表、MinClash 应用信息，以及返回后的指南滚动位置。指南末尾可生成既有诊断报告；缺少 Root 时明确报告状态不可读，仍显示 HTTPS 检测结果。
- 指南与后台连接保活页面可相互进入；Android 返回键回到设置目录。横屏后仍保留指南页面，1.3 倍字号下标题、段落与导航可换行／滚动阅读。
- 指南和系统设置入口不新增 Root 操作、不自动修改后台权限。现有状态刷新照常工作，诊断入口沿用既有报告流程；只有用户进入保活设置并自行操作时，才沿用已有保存与重连流程。
- 本轮不覆盖其他厂商的系统菜单、多个真实 Telegram 客户端、小米自启动入口在不同系统上的可用性，以及长时间锁屏的实际消息送达。系统入口异常均提供手动路径；文案不承诺即时消息或固定恢复时间。

## 真机验证步骤

当前可用设备：2410DPN6CC，Android API 36，KernelSU。验证保留现有订阅、代理选择与通知偏好。

1. 读取模块版本、TUN 健康状态与共享状态；确认本机 HTTPS、热点 DNS 和双向转发计数。
2. 前台启动／停止 TUN，检查概览、通知和磁贴采用相同状态。
3. 共享开关反复开启／关闭，检查自有规则完整安装与清理、原生热点真实 DNS 和共享恢复。
4. 将 App 置于后台、锁屏，检查模块持续运行；中断通知服务后观察心跳超时恢复。
5. 在可用网络条件下切换 Wi-Fi／流量；没有第二网络或第二 SIM 时记录未实测，依赖自动化故障模型覆盖逻辑。
6. 重启未解锁时验证模块独立工作；通知在 Android 允许启动并可读取用户偏好后恢复。此步骤需要用户允许重启与配合解锁。

Android 9–15、Magisk、其他 ROM 及 IPv6-only／NAT64 网络仍需要额外设备验证。测试不得以全局清空防火墙、清除用户应用数据或关闭系统权限限制代替兼容处理。

## 2026-11-11 本次结果

- 全部 4 项 Shell 回归及 5 项 JVM 回归通过，发布签名与模块内嵌校验通过。
- 当前手机已运行 App 0.1.3（构建 26）和模块 0.0.8（修订 7），运行脚本的 SHA-256 与源码及 APK 内置模块一致。
- 真机报告内核、IPv4/IPv6 TUN 路由、控制接口均就绪；使用无 NAT66 的 IPv4 共享兼容模式，记录到热点双向流量。用户确认百度和 Google 均可访问。
- App 在后台时，中断通知服务并重新登记恢复后，模块记录恢复尝试并独立拉起前台通知服务，通知心跳恢复；用户原有通知偏好与权限保留。
- 本次未再重启或切换实际 SIM／物理上游。未解锁启动、其他网络与机型的实际覆盖仍按上表补测，持续恢复逻辑已通过模拟测试。

## 0.1.4 App 优化验证（2026-11-11）

- 发布构建通过，APK 为 0.1.4（构建 27），签名指纹与已发布版本一致。内置模块仍为 0.0.8（构建 17、修订 7），内嵌 SHA-256 与模块源码逐文件比对通过。
- `BackgroundWorkCheck` 及原有 5 项 JVM 回归通过。新增检查使用阻塞下载验证控制队列可继续执行；通过可控回调队列验证旧界面解绑、新界面接收结果、已显示结果与错误保留、重复任务拒绝，以及 1000 次刷新请求合并为一次后续查询。
- 构建前注入有效的旧 class 与旧资源源码，重新执行发布构建后，确认文件已清理且没有进入 DEX 打包输入。
- 此轮未安装到真机。系统实际旋转屏幕、后台进程终止、安装确认与通知服务生命周期仍需 Android 真机验证；JVM 检查不代替这些验证。跨配置变化保留任务，不承诺跨 App 进程终止恢复下载或预览。

## 0.1.5 通知修复验证（2026-11-12）

- 发布构建通过，APK 为 0.1.5（构建 28），签名指纹与已发布版本一致。内置模块仍为 0.0.8（构建 17、修订 7）；内嵌摘要、模块源码比对通过，完整内嵌模块 ZIP 与 0.1.4 逐字节一致。
- `NotificationLifecycleCheck` 通过：旧通知偏好回退、重建后保留开关、未发布写入和保存失败保留原值、独立 JVM 进程连续切换开关且读取者无缓存、损坏数据不恢复旧开关；短暂重连不退出、持续停止自动退出、恢复等待有上限。
- 原有 6 项 JVM 检查通过：后台任务、模块兼容、订阅预览、连接归属、诊断隐私、应用分流。
- 当前 ADB 未检测到设备，未安装或执行真机最近任务移除、进程终止、锁屏、通知点击与浮窗交互。独立进程和移除任务的实际行为，尤其厂商后台清理策略，仍需在手机上验证；上述 JVM 检查只覆盖共享偏好与退出策略，不代替 Android 生命周期验证。

## 0.1.5 小米真机补测（2026-11-12）

- 在 2410DPN6CC、API 36 上复现：未允许 MinClash 自启动时，移除最近任务触发 `SwipeUpClean: force-stop`，主进程与通知进程同时退出，包状态变为 `stopped=true`。独立进程不能解决系统对整个应用的强行停止。
- 仅允许 MinClash 的自启动后重复移除任务，系统改为普通进程清理，包保持 `stopped=false`，通知服务独立重建；移除后的最近任务列表没有 MinClash，后台前台服务和通知恢复，通知心跳继续更新。系统清理期间仍可能短暂没有通知，不承诺全程无间断。
- 修复构建 29 保持 0.1.5，新增「后台运行设置」和小米自启动管理／应用信息入口，发布签名构建及覆盖安装、打开成功。模块版本与内容保持不变。此构建仅补充设置入口，通知服务与上述划掉测试的构建 28 相同。
- 本机覆盖安装后自启动操作被系统重置，已重新允许并核对；没有改动其他应用权限，没有清除数据或重新安装模块。

## 0.1.6 节点列表验证（2026-11-13）

- 发布签名构建通过，APK 为 0.1.6（构建 30），签名指纹与已发布版本一致。内置模块仍为 0.0.8（构建 17、修订 7），完整内嵌模块 ZIP 与此前 0.1.5 逐字节一致。
- `NodePickerCheck` 验证收藏置顶、延迟排序、隐藏失败与未测速出口保留、原节点选择索引、订阅和本地收藏键隔离；受阻探测验证最多 3 个并发、不阻塞控制队列、重复启动拒绝、失败不终止整组、停止后重测与迟到结果隔离，以及关闭后释放线程。原有单独 DIRECT 测速保持可用。
- 原有 7 项 JVM 回归检查通过：后台任务、通知生命周期、订阅预览、连接归属、诊断隐私、模块兼容与应用分流。
- 本次未安装到手机，节点列表的实际布局、点击、收藏落盘与重开恢复，以及旋转屏幕后的取消仍需真机交互验证；JVM 检查不代替 Android 界面与 Root 测速实测。

## 0.1.7 备份与恢复验证（2026-11-13）

- App 发布签名构建通过，为 0.1.7（构建 31）。内置模块保持 0.0.8（构建 17、修订 7），内嵌完整 ZIP 与 0.1.6 逐字节一致。
- `BackupArchiveCheck` 覆盖 Unicode 配置、全部订阅及当前源、未安装应用的分流、分类、收藏和偏好的明文／加密往返；验证随机盐与 nonce、错误密码、密文与文件头篡改、明文损坏、截断、未知版本、16 MiB 限制、禁止迁移设备权限及状态、错误字段类型、非法分类和不存在的分流出口。
- 通过设置写入与配置写入阶段的失败注入，验证回滚执行和完整／不完整回滚的不同提示；原有 8 项 JVM 检查通过。
- 本次未安装到手机。系统文件选择器、密码框和旋转屏幕的实际交互、Android 偏好落盘、Root 导入与设备写入故障后的恢复仍需真机验证；JVM 失败注入不代替这些实际环境验证。

### 0.1.7 安装补验

- 已在 NX769J 上保留数据覆盖安装，确认版本为 0.1.7（构建 31），启动返回 `Status: ok`。未执行实际备份恢复或改动当前配置，文件选择器、恢复及写入故障场景仍按上述边界补测。

## 0.1.8 分流、用量和连接管理验证（2026-11-13）

- 发布签名构建通过，App 为 0.1.8（构建 32）。内置模块仍为 0.0.8（构建 17、修订 7），内嵌完整 ZIP 与 0.1.7 逐字节一致。
- 新增 3 项 JVM 检查通过：域名／CIDR 规范化与非法输入拒绝、规则顺序和优先级、旧配置读取和新配置往返、订阅更新与应用编辑保留个人规则、缺失出口预览冲突、0.1.7 与新备份兼容；订阅字段缺失、重复、异常、加法溢出、日期界限和本地 HTTP 重定向；连接解析、未知来源、IPv6、按字段筛选及精确 UUID 校验。
- 原有 9 项 JVM 检查通过，总计 12 项。生成的有／无应用分流两份个人规则配置通过 Windows Mihomo v1.19.33 的 `-t` 检查，不修改宿主网络。
- 本次未安装到手机。Android 界面交互与旋转屏幕、Root 控制套接字的实际断开、服务商实际用量响应，以及手机 TUN 中个人规则的最终命中仍需真机验证。JVM 和桌面配置校验不代替 Android 路由、归属识别及连接控制实测。

## 0.1.9 界面和兼容性优化（2026-11-13）

- 发布签名构建通过，App 为 0.1.9（构建 33）；内置模块仍为 0.0.8（构建 17、修订 7），完整内嵌 ZIP 与 0.1.8 逐字节一致。
- 总计 13 项 JVM 检查通过。新增刷新状态序列验证 1000 次请求合并、旧读取分别早于／晚于操作完成时均不会覆盖新状态；验证旧 HTTP 状态行、UTF-8 响应长度、截断和错误响应不泄露服务端原文。
- 订阅本地 HTTP 检查增加 gzip、仅头部用量读取、非 YAML 正文用量、循环与缺失地址重定向、解压超限和 UTF-8 BOM。模拟用量存储失败验证辅助缓存不会阻止配置操作；连接解析增加数字字符串、旧 processPath、超大／小数 UID 与计数，以及带括号 IPv6。
- 已在 NX769J 保留数据覆盖安装并打开，TUN 保持运行。真机查看连接页的实际 Root 读取与新布局，不断开现有连接、不应用测试分流；真实断开动作、其他 ROM 和 Android 9–15 的运行兼容仍需额外验证。
- 真机交互补验：连接筛选文字、暂停／恢复刷新、无匹配提示、清空搜索及键盘显示；自定义规则列表、表单及非法域名拒绝（草稿取消，不落盘）；订阅列表和用量详情卡片。验证后恢复自动刷新，未断开现有连接，TUN 仍运行。未实测横屏和其他字号，自动收起统计区的适配仍需更多屏幕验证。


## 0.1.10 TCP 保活优化验证（2026-11-14）

- App 为 0.1.10（构建 34），内置模块为 0.0.9（构建 18、修订 8），Mihomo 为 `v1.19.33-minclash.1`。源码和官方 vendor 包使用固定 SHA-256，提供完整对应源码、依赖和构建说明。
- 功能默认关闭。保守 180／30 秒、均衡 120／20 秒、激进 60／15 秒，均为 3 次重试。保存不更改当前会话的套接字，设置页区分已保存和已应用，用户可选择重连。
- Android API 36、KernelSU 手机上，在独立临时目录运行原生 Go 测试：三档配置重载、关闭与非法值、健康套接字、内核能力不足、部分参数失败，以及实际 `getsockopt` 参数检查均通过。关闭时真实套接字 `SO_KEEPALIVE=0`，开启时各档 idle／interval 与三次重试参数相符。四项能力检查分别故障注入，均正确停止启用。
- 真机微基准：两轮中策略关闭时约 2.8–5.6 ns／次，开启各档约 0.21–0.63 微秒／次，均为 0 B／次、0 次分配。仅测配置代码，不包含网络传输、无线电功耗、吞吐或延迟；不能据此推算电量百分比。
- 新内核版本查询、直连 smoke 配置检查及原生 helper 能力检查通过。Android ARM64、Android API 28 编译目标、with_gvisor 和 16 KiB ELF LOAD 对齐保持有效。现有 5 项 Shell 回归及新增保活 Shell 检查在 KernelSU BusyBox 下通过；路由和防火墙检查使用模拟命令。
- 5 项相关 JVM 回归通过，包括旧模块能力门控、默认关闭、待应用与不支持状态、修订 7 → 8 的更新判断、诊断隐私、后台任务和连接刷新。
- 尚未覆盖其他设备、Android 9–15、Magisk、16 KiB 实际设备，以及长时间锁屏后的 Telegram 恢复率和待机耗电。此轮没有替换手机现有 App、模块、订阅或路由，UI 尚需安装后验证。测试不保证即时后台推送，也不覆盖 UDP／QUIC 恢复。


## 0.1.11 保活界面更新验证（2026-11-14）

- App 发布签名构建通过，版本为 0.1.11（构建 35），签名指纹与已有安装一致。内置模块完整 ZIP 与 0.1.10 逐字节一致，仍为 0.0.9（构建 18、修订 8），SHA-256 为 `ee2ba5d1df450264170aaae646d7b19fae00b1f049bb7c2e94791c65529bd7f8`。
- ModuleStatusCheck 与 TcpKeepAliveCheck 通过，复核旧模块能力门控、默认关闭、待生效及不支持状态。此次仅调整 App 选择界面与使用说明，参数及模块行为保持原样。
- 档位采用整卡选择、标题／用途／参数分层、均衡推荐标识及选中边框；内容放入 ScrollView，取消不触发保存。自定义卡片向无障碍服务提供单选及选中状态，装饰性单选图标不单独获得焦点。
- 用户选择暂不连接手机，因此本轮没有安装或执行真机视觉检查。横屏、大字号、TalkBack 和实际选择／保存／取消交互仍需真机验证。


## 0.2.0 发布验证（2026-11-14）

- 版本统一为 0.2.0（构建 36），CHANGELOG 将 0.1.10 与 0.1.11 的开发更新合并为一个发布条目，README 同步更新。
- 完整发布签名构建及内核 Go 检查通过，签名与已发布 APK 一致。内置模块仍为 0.0.9（构建 18、修订 8），完整 ZIP 与 0.1.11 逐字节一致；修改后的内核完整源码与所有覆盖文件一致，并随 Release 提供。
- 14 项 JVM 回归通过，覆盖订阅、分流、备份、通知、连接管理、后台任务及保活兼容。通知跨进程偏好测试首次遇到 Windows 文件替换访问冲突，独立复测通过，未为此修改 Android 生产逻辑。
- 在 NX769J 上保留数据覆盖安装并启动，系统确认 versionName=0.2.0、versionCode=36，启动返回 Status: ok。此次未替换手机模块或要求重启；跨机型、长期锁屏恢复和耗电验证仍遵循前述限制。

## 0.2.1 订阅显示与提醒开发验证（2026-11-14）

- App 构建为 0.2.1（构建 37），签名与已发布 APK 一致。沿用现有 0.0.9 模块 ZIP，不修改模块脚本、内核、构建版本或修订号；没有发布 Release 或安装到手机。
- SubscriptionReminderCheck 覆盖自定义天数、7／3／1 天及到期边界、错过多个阶段、续费新周期、读取持久化回执后的重复抑制、无效回执、未知到期时间、定时检查间隔、失败读取节流、时钟回退、剩余比例与小时倒计时。
- SubscriptionUsageCheck、BackupArchiveCheck、NotificationLifecycleCheck、ModuleStatusCheck 通过。布局和百分比偏好可随备份往返，通知偏好与回执不迁移；旧备份与旧模块兼容策略保留。
- 以上为编译与 JVM 验证。两种布局的横屏／大字号／TalkBack、通知授权／拒绝／点击、重启恢复、锁屏及厂商后台限制仍需 Android 真机验证。提醒使用系统安排的后台任务，不承诺精确分钟送达；强行停止后的恢复需要用户重新打开 App。

## 0.2.2 紧凑额度入口验证（2026-11-14）

- App 0.2.2（构建 38）签名构建通过；SubscriptionReminderCheck、BackupArchiveCheck、ModuleStatusCheck 通过。内嵌模块 ZIP 与 0.2.1 逐字节一致，模块版本和功能修订号保持原值。
- 在 NX769J 上保留数据覆盖安装并启动，Download 留存带版本号的 APK，手机与本地 SHA-256 一致。真机截图确认首页移除大额度卡片，右上角圆环显示剩余 98% 与 30 天，连接状态、延迟和代理控制可完整显示；UI 层次确认圆环是可点击的按钮，并能展开流量与有效期详情。
- 操作提示增加 5 秒自动清理、新提示重置计时、点按关闭、离开 App 清理及无障碍超时适配。未完成提示定时消失的真机自动化验证；不为该 UI 修复新增镜像实现的单元测试。
- 本轮未注入临期／低余量真实订阅，也未更改 TUN 状态、模块或手机权限。横屏、大字号、TalkBack 和后台通知送达的长期验证仍需补测。

## 0.2.2 通知与设置优化验证（2026-11-14）

- App 为 0.2.2（构建 40），发布签名构建及签名指纹校验通过。内嵌模块 ZIP 与 0.2.1 逐字节一致，仍为 0.0.9（构建 18、修订 8），SHA-256 为 `ee2ba5d1df450264170aaae646d7b19fae00b1f049bb7c2e94791c65529bd7f8`，模块与内核源码均未改动。
- NotificationChannelCheck 覆盖新装、未改动的低优先级渠道迁移、用户关闭／降级／调高／手动确认重要程度／更改声音或其他设置后的保留、Android 9 无法可靠识别手动选择时保留旧渠道，以及迁移后稳定使用同一渠道。NotificationLifecycleCheck、ModuleStatusCheck、TcpKeepAliveCheck、SubscriptionReminderCheck、BackgroundWorkCheck 通过。
- Android 16 的干净隔离模拟器安装中，AndroidNotificationChannelsCheck 通过：Android 持久化后的旧默认渠道能够迁移；新渠道 importance=DEFAULT、sound=null、振动和指示灯关闭、不绕过勿扰、不显示桌面角标；重复初始化不会继续创建渠道，旧渠道保持原值。该 instrumentation 检查只适用于干净的临时模拟器安装，不应用于用户现有 App 数据。
- 实际 App 模拟器界面检查通过：设置目录七项入口、订阅和图标直接打开、通知独立详情、系统返回、保活详情横屏后恢复、1.5 倍字号及底部导航文字完整显示；设置页不再显示诊断工具，「关于」中可找到环境检测、内核日志、诊断报告与 DNS 修复。截图位于本地 `build/ui-review-022-settings/`。
- 未在真实手机安装本次 APK 或修改模块。真机离屏渲染被系统终止；完整通知诊断读取和 Root 渲染重试被自动审批拒绝，改用隔离模拟器完成上述验证。不同厂商、多通知混排时的实际排序、长期通知恢复及 TalkBack 仍需真机补测；排序最终由 Android 与厂商系统决定。

### 0.2.2 关于与配置页面整理（版本保持不变）

- 保持 versionName=0.2.2、versionCode=40，发布签名构建通过；内嵌模块与 0.2.1 逐字节一致，没有更新模块或发布 Release。
- 关于页应用信息改为紧凑横排，频道独立强调卡片位于首屏，保留原 Telegram 链接；诊断工具位于开源项目和软件信息之后。
- 配置页优先显示当前配置及分流规则，自动更新、本地导入独立展示，已有有效配置时隐藏首次使用指引；原有订阅预览、更新、导入和分流处理沿用原入口。
- 隔离 Android 16 模拟器确认频道首屏入口、诊断下移、配置分区、管理订阅入口及 1.5 倍字号布局；已人工检查关于与配置截图。一次 UI 层次读取临时失败，重试通过。未将本轮界面修订安装到手机。

### 0.2.2 发布前核对

- 发布 APK 与已推送手机的最终 APK 一致，SHA-256 为 `8d03b0e81c542c9d31c728a59c485d337e2f17c20b293b54215f32f264e662d0`。版本仍为 0.2.2（构建 40），内置模块保持 0.0.9（构建 18、修订 8）。
- 发布前重跑 NotificationChannelCheck、NotificationLifecycleCheck、ModuleStatusCheck、TcpKeepAliveCheck、SubscriptionReminderCheck、BackgroundWorkCheck 均通过。通知跨进程测试首次在 Windows 遇到原子替换文件占用，独立复跑通过；未因此修改 Android 生产逻辑。
- Release 说明按要求省略关于页的界面调整。附件包括两种 APK 文件名、对应内核完整源码及 SHA256SUMS.txt。

## 0.2.3 分流快速应用验证（2026-11-15）

- App 为 0.2.3（构建 41），发布签名构建与签名指纹核对通过。内嵌模块 ZIP 与 0.2.2 逐字节一致，仍为 0.0.9（构建 18、修订 8），SHA-256 为 `ee2ba5d1df450264170aaae646d7b19fae00b1f049bb7c2e94791c65529bd7f8`；没有改动模块、原生辅助程序或内核。
- LiveRoutingCheck 覆盖同源应用／个人规则修改、订阅与源变化、旧模块、未就绪状态、外部配置修改的门控；验证模式与临时进程识别保留、运行副本不修改源设置、不能用运行覆盖掩盖非法持久字段、UTF-8 分帧及大小限制。注入重载、就绪检查、连接重建、持久保存、节点恢复与回滚失败，检查恢复顺序与错误提示，配置冲突不会覆盖外部改动。
- AppRoutingCheck、PersonalRulesCheck、SubscriptionPreviewCheck、BackupArchiveCheck、TcpKeepAliveCheck、ModuleStatusCheck、ConnectionRefreshCheck、BackgroundWorkCheck 共 8 项既有 JVM 回归通过；与新增检查合计 9 项。首次调用 AppRoutingCheck 遗漏输出目录参数，补齐参数后通过，未修改测试或生产逻辑规避失败。
- `tests/live-profile-check.py` 使用缓存的官方 v1.19.33 Windows 内核、临时合成配置及 127.0.0.1 控制接口，执行 App 实际生成的 Root shell。Windows 测试仅将 Android Unix socket 检查与传输替换成本机夹具，并模拟 BusyBox 分派与操作锁；没有读取手机或用户配置。
- 集成测试确认新规则实际生效、热加载前后 PID 不变、会话模式保留、持久配置原子替换及 DELETE /connections 可用；覆盖旧校验值、锁拒绝、截断／多余字节、无效 YAML、错误 HTTP 状态、响应丢失、持久替换失败、大体积中文数据分帧与临时文件清理。对不明确结果验证从未替换的原文件完整停止并重新启动可恢复原状态。
- 上述隔离内核测试关闭 TUN，不代表 Android 路由、真实 BusyBox／socket-request、热点共享及厂商进程管理的真机验证，也不提供真机加速比例或固定延迟承诺。仍需真机确认 TUN 接口复用、热点与 IPv6、实际订阅提供者初始化、后台通知，以及保存期间的连接恢复。此次未安装到手机或发布 Release。

### 0.2.3 发布前核对

- 已在 NX769J 保留数据覆盖安装并启动，手机 Download 副本和已安装 APK 的 SHA-256 均为 `f6b12e4cf8e617385a108d9d9b84fa9bc60528eeb6451f71e65a02260040299e`，与本次发布附件一致。此次只确认安装、启动及文件完整性，尚未进行真机分流保存耗时测试。
- 发布附件包含带版本号 APK、MinClash.apk、未改动的内核完整源码及 SHA256SUMS.txt；内嵌模块 ZIP 与 0.2.2 逐字节一致。


## 0.2.5：应用防泄漏保护

- App 完整编译与原发布证书签名校验；模块更新为 0.0.10、构建 19、修订 9，内核 v1.19.33-minclash.2。功能默认关闭，未使用时不要求 IPv4／IPv6 防火墙能力，不改原分流策略。
- 本地 Go 回归覆盖策略格式与共享 UID、过期策略冲突、部分 IPv6 安装失败保留 HOLD、损坏策略的明确关闭恢复；防火墙命令由有状态模拟执行器验证，不等同于 Android 内核验收。
- 真实回环 SOCKS 服务已验证受保护数据能经过代理；嵌套代理组选择别名直连时 TCP／UDP 被拒绝，IPv4／可用 IPv6 的目标监听器未收到直连连接。测试还覆盖普通模式优先级、未知来源拒绝、严格 DNS 缺少出口拒绝与订阅 DNS 覆盖。
- JVM 回归覆盖保护策略、能力门控、旧模块功能修订、原应用分流、自定义规则、热加载回滚、诊断脱敏与保活；脚本验证新保护启停顺序、失败时不启动、明确关闭、热点冲突，以及既有运行恢复／启动等待／保活逻辑。
- 尚未在 Root 真机验证 iptables／ip6tables 安装、TCP／UDP 实际出口、切网、杀内核、停止 TUN、冷启动早期窗口、应用卸载重装和厂商差异。PID 脚本需要 Android /proc 与 /data/local/tmp，本机未执行该设备检查。未据本地模拟测试宣称零泄漏。

### 2026-11-16 Root 真机补验

- 设备为 NX769J、Android 16、KernelSU Root；已安装 App 0.2.5（构建 44）及模块 0.0.10（构建 19、修订 9），原有一项应用保护，严格 DNS 与热点共享关闭。运行中的 `control.sh` SHA-256 与当前源码一致。以下结果补充前述尚未实测的相应项目，不扩大到未覆盖场景。
- 使用独立的临时 App `io.minclash.selfcheck`，在 Android instrumentation 中以真实应用 UID 发起请求。TLS 验证证书与主机名，不读取其他应用数据。普通规则下 IPv4 HTTPS 返回 HTTP 200、出口位置为香港；将该测试 App 临时加入原保护策略并指定 US 后，规则模式与直连模式均返回 HTTP 200、出口位置为美国，出口指纹一致。重新启动 TUN 后冷启动测试仍走美国；还原原策略后回到原香港出口指纹。
- IPv4／IPv6 本机 TCP／UDP 旁路测试中，普通 UID 均成功到达独立测试服务；受保护 UID 的四种连接均失败，服务端收到的测试数据为 0。实际 Android 测试 App 在停止 TUN 后无法完成 IPv4 HTTPS 或 UDP DNS 请求，原有防火墙及 UID 绑定仍就绪；普通 UID 此时仍能联网。停止后的 IPv6 外网测试返回无路由，不能据此单独证明物理 IPv6 上游的阻断；双栈本机旁路已分别验证。
- 对已核对可执行文件路径的 Mihomo 进程发送 SIGKILL 后，双栈本机 TCP／UDP 阻断继续有效；守护进程约 7.9 秒恢复新内核 PID、双栈 TUN 与控制接口。该时间为本次单次样本，不是恢复时限承诺。
- 真机 BusyBox PID 检查六项通过：有效 PID、PID 重用、旧开机标识、非法记录、失效 PID、缺失记录。当前源码重新编译成 DEX 后，`AndroidRoutingCheck` 和 `AndroidInventoryCheck` 通过；应用清单样本为 418 个，首次读取 485 ms、缓存读取 17 ms，并验证持久化、规则优先级、缓存失效、异步图标与失败重试。该单次耗时不代表其他设备性能。
- 普通 Activity 探针曾被 ROM 冻结，实测其 cgroup 为 `frozen 1`，连探针超时线程也暂停。此前 Activity／降权原生探针的超时或失败不作为防泄漏功能故障的结论；最终出口结论以冷启动 instrumentation 的实际成功请求及前后对照为准。
- IPv6 字面量 HTTPS 目标 `2606:4700:4700::1111` 的 TLS 握手在普通规则与保护模式下均失败；IPv6 外网 HTTPS 可用性仍待定位，不能宣称已通过。双栈 UDP DNS 测试可收到有效响应，但 53 端口经过 TUN DNS 劫持，不能替代任意 UDP 流量的远端代理出口验收。
- 未执行手机重启、实际 Wi-Fi／移动数据切换、严格 DNS 开关切换、应用卸载重装导致 UID 改变或其他 ROM 验证。未改动系统网络权限或厂商后台设置，未据本次测试宣称零泄漏。
- 测试结束后已恢复原配置及原保护策略文件的 SHA-256、原模式、全部可恢复的手动代理组选择，确认 TUN 双栈、防火墙、UID 绑定及内核策略均就绪。临时 App 已卸载，专用临时目录与诊断链已清理；已校验的探针 APK 留在手机 Download。未更新 App／模块版本、安装模块或发布产物。

## 0.2.6 App 边界与诊断优化验证（2026-11-16）

- App 为 0.2.6（构建 45），原发布证书签名校验通过。最终 APK SHA-256 为 `7157d93f0c38e55f061b4a7ff6bca4e09336784e1673e5533847d45416883294`。内置模块 ZIP 与 0.2.5 逐字节相同，SHA-256 为 `833ab07312ffd7d0923f21c0d821a4149db19bae956e8350f0dfb20211338391`；模块仍为 0.0.10（构建 19、修订 9），未改动模块脚本、原生辅助程序或内核。
- 21 项 JVM 检查通过。新增及扩展检查覆盖保护应用上限、共享 UID 冲突、失效出口、UTF-8 长度、失败与部分保存后的草稿协调；已取消排队任务不执行、迟到结果不覆盖新任务、写入阶段不承诺取消；用量写入顺序、并发写入和磁盘失败；IPv4／IPv6 故障阶段、已知厂商 App 拒绝规则与导出脱敏。
- `DownloadRequestCheck` 用本机 HTTP 夹具验证慢速响应头、持续滴流正文、重定向共用总时限、阻塞读取取消，以及取消后共享下载线程能立即处理下一请求。首次收紧阻塞读取检查后发现平台 disconnect 仍可能等待读锁，修正为有上限的独立网络执行器和可立即结束的协调结果，再复跑下载、任务生命周期及既有订阅压缩／重定向检查通过。没有通过延长测试等待来规避该问题。
- NX769J、Android 16、KernelSU 上运行同证书 `AndroidOptimizationCheck` instrumentation，五项场景通过：批量应用／UID 清单缓存与失效、独立 SharedPreferences 的新旧用量落盘、真实 Android HTTP 超时与取消／后续请求、真实保护页保存失败及 Activity 重建后的草稿保留、实际诊断报告生成。失败保存使用不存在的包触发模块在安装阻断前拒绝，确认原保护策略 digest 不变；没有对用户保护策略做成功写入。
- 真机诊断显示 TUN 双栈、控制接口和主代理探测正常，Google／百度／Cloudflare HTTPS 均可达；固定 IPv4 目标可达，固定 IPv6 目标为 `TLS_FAILED`，同时单独显示 IPv6 上游默认路由存在。该结果仍不能证明 IPv6 外网已修复；本次仅增加诊断区分，没有调整 TUN、路由或 DNS。
- 测试准备时观察到 ZTE 私有链存在对 MinClash 自身 UID 的 REJECT 规则，App 内本机 HTTP 夹具也被阻断；后续覆盖安装复查时系统已自行撤下该 UID 规则。用户允许临时放行后，本轮实际删除规则数为 0，没有添加规则来制造测试条件；结束时 IPv4／IPv6 相关系统链与测试前逐行一致。此状态会变化，已知规则检测只表示读取时的快照，不是全部厂商联网策略的认证。
- 电脑使用的 ADB 33 在大 APK 压缩／流式传输中发生过停滞，改用 `push -Z` 和 `install --no-streaming -r` 后成功。手机 Download 副本与已安装 APK 的 SHA-256 均与最终构建一致，保留数据覆盖安装并启动成功，没有清除应用数据或更改系统权限。
- 最终核对原配置及保护策略文件哈希、模式、全部手动代理组选择、已安装模块文件均保持一致；TUN 双栈、保护防火墙、UID 绑定、内核策略就绪。测试 APK 已卸载，专用临时脚本与目录已清理，0.2.6 已重新启动。跨升级准备区间曾观察到内核 PID 变化，且 instrumentation 设置包含强行停止 App，不将该区间作为不断线或 PID 不变的证明。
- 未发布 Release、重装模块或重启手机。未补做冷启动早期保护、真实切网、其他 ROM 和任意 UDP 远端出口的全面验收；这些边界继续沿用上节说明。

### 0.2.6 默认代理 IPv6 恢复（2026-11-16）

- 对手机当前订阅的 63 个 Trojan TCP 节点，用独立于运行中 Mihomo 的临时客户端逐个探测固定 IPv4／IPv6 地址。IPv4 对照 63 个成功，本轮 IPv6 HTTPS 与 HTTP 同时成功的只有 1 个节点。此结果是当时的探测快照，不代表永久能力或其他订阅。
- 可用节点在订阅中名为 `Brazil | 01`。独立客户端重复三轮的 IPv4／IPv6 HTTPS 均返回 200，响应中的出口地址族分别为 4／6，Cloudflare 的位置字段均为 US；节点名称与该服务的位置判断不一致，不能据此承诺其他平台的地区识别。
- 手机前台、TUN 双栈开启时，以 MinClash UID 10528 的降权原生探针复现原默认线路 IPv4 HTTPS 200、IPv6 TLS EOF。将 `Proxies` 和 `GLOBAL` 两个手动选择切换到上述节点后，连续三轮固定 IPv4／IPv6 HTTPS 均返回 200，且响应出口地址族匹配；IPv6 HTTP 对照均返回正常的 301。shell UID 2000 的同组对照也通过。该验证覆盖实际 UID 路由及 TUN，不等同于重新执行 Android Java instrumentation。
- 保留验证通过的两个默认选点；其他手动选择、规则模式、运行配置、原配置与保护策略文件哈希均不变。App 仍为 0.2.6（构建 45），模块仍为 0.0.10（构建 19、修订 9），本轮未修改生产源码、APK 或模块，已安装 APK 哈希与上节一致。无需重装模块或重启。
- 此恢复范围为默认代理。固定地区组继续使用原节点，其 IPv6 能力未恢复；本地 Wi-Fi 直连公网 IPv6 的既有故障也未修复。国内直连规则下的 AliDNS IPv6 HTTP 曾失败，不能把默认代理测试通过扩大为所有分流均可用。
- 熄屏 Doze 期间系统会动态加入厂商 UID 拒绝规则，导致原生探针也被拦截；最终验收唤醒手机并将 MinClash 保持前台，未修改后台权限或省电设置。最终测试实际临时删除的规则数为 0，相关系统链前后相同。原受保护应用 UID 10526 仍有厂商 IPv4／IPv6 REJECT，探针被拒绝；未放行该 UID，也未改变其 US 保护目标、防火墙、绑定或内核策略。
- 所有临时手机探针及恢复脚本目录已删除，TUN 双栈及原保护状态仍就绪。完整节点矩阵、独立客户端结果、TUN 前后对照和最终哈希核对位于本机构建目录 `build/ipv6-repair-0.2.6/`；私有节点索引未纳入版本控制。

### 0.2.6 发布前核对（2026-11-17）

- 新增无订阅且无本地配置时的概览引导，点击直接进入添加订阅表单；配置页空订阅入口同样直接添加，已有本地配置时隐藏概览新手引导。本次新增界面尚未完成真机交互验证，不将此前的设备验证扩大到该入口。
- 完整 App 编译及原发布证书校验通过，发布 APK 为 0.2.6（构建 45），SHA-256 为 `9c24d6f9b399aedc660fb92e8b163d84b4314841d475857ff91b54f96669d622`；此 APK 在此前 11 月 16 日设备验证版基础上增加订阅引导。
- 重新编译并运行全部 21 项 JVM 回归，全部通过，覆盖订阅超时与取消、用量写入顺序、保护草稿与校验、诊断脱敏、备份、分流、节点及通知逻辑。结果保存在本地 `build/release-0.2.6-checks/`。
- APK 内嵌及独立分发的模块 ZIP 与 0.2.5 逐字节相同，仍为 0.0.10（构建 19、功能修订 9），SHA-256 为 `833ab07312ffd7d0923f21c0d821a4149db19bae956e8350f0dfb20211338391`；对应内核源码包也与 0.2.5 一致。已有该模块无需重装或重启。

## 0.2.7：游戏绕过 TUN（2026-11-17）

- App 0.2.7（构建 46）完整编译及原发布证书校验通过，APK SHA-256 为 `617832ae31e8d97233a918550bf4b3eca0e6c6dcafba1598e791e3ea41807225`。复用既有 Mihomo 的 `tun.exclude-package` 能力，没有修改模块脚本、内核或原生辅助程序；内嵌模块与 0.2.6 逐字节一致，仍为 0.0.10（构建 19、修订 9）。
- 22 项 JVM 回归全部通过。新增检查覆盖绕过列表为实际 YAML 序列、与普通分流分别保存、所有运行模式保留排除设置、返回真实 IP 和删除绕过后的订阅 DNS 恢复；应用／备份数据版本 3 往返及版本 1／2 兼容；保护应用、跨资料相同 app ID、共享 UID、系统 UID、严格 DNS、重叠策略和非法输入；绕过列表变化拒绝热加载，普通分流变化保留热加载路径。
- 使用缓存的 Mihomo v1.19.33 Windows 内核，对 App 实际生成的绕过与恢复配置执行 `-t` 校验，均通过。纯配置校验不启动 TUN；本机 JVM 和配置检查不代替 Android 内核的 UID 路由验证。
- 此次未在用户手机安装、切换真实游戏路由或测量延迟，也未发布 0.2.7 Release。仍需真机确认 IPv4／IPv6 的实际绕过与恢复、UDP／TCP、系统 DNS、后台保护及其他 Android 资料的行为；不宣称零额外延迟。

### 0.2.7 同版本优化（2026-11-17）

- 按用户要求保持 App 0.2.7、构建 46，重新完成编译和原发布证书校验。优化版 APK SHA-256 为 `807d36c6303c6298572191632b513010bc9b55126b5f8299754716edd37df88c`；内嵌模块 ZIP 保持不变，无需重装模块或重启手机。
- 「绕过 TUN」移至直连之后、订阅代理组之前。选择项用独立的出口与绕过字段表示，回归覆盖插入绕过选项后的代理组身份、重复项及代理组名称与绕过文案相似时的区分。
- 校验使用 Root 辅助程序的新 `uids` 模式，仅返回包名与 UID，不查询应用标签或启动器；保护冲突通过集合核对，仍在保存前读取最新安装信息及保护策略，没有引入 UID 缓存。
- 为已绕过的应用增加「重新应用绕过」，强制绕过配置内容相同及热加载的复用路径，供游戏重装后重建路由；沿用原完整应用、节点恢复与失败回滚。未运行 TUN 时保存配置，不自动启动。
- 重新编译并运行 22 项 JVM 回归，全部通过；本轮生成的绕过／恢复 YAML 与上轮通过 Mihomo 校验的文件逐字节一致。记录位于本地 `build/checks-0.2.7-optimized/`。尚未进行真机实际路由、UID 查询耗时或游戏延迟测试。

### 0.2.7 发布前核对（2026-11-17）

- 保持 App 0.2.7（构建 46），发布候选与上述同版本优化 APK 完全相同，SHA-256 为 `807d36c6303c6298572191632b513010bc9b55126b5f8299754716edd37df88c`。22 项 JVM 回归和签名校验结果适用于此 APK，没有在验证后修改生产源码。
- 已在唯一在线的 2410DPN6CC 手机上，从 0.2.4（构建 43）保留数据覆盖安装本 APK，手机 `/sdcard/Download/MinClash-0.2.7.apk` 的大小与 SHA-256 均核对一致，安装返回 Success，启动返回 Status: ok，恢复到 MinClash 前台。未安装 Root 模块、重启手机、修改游戏绕过选择或验证实际游戏路由。
- Release 更新说明合并 0.2.6～0.2.7 内容。附件准备包含两个同内容 APK、原样模块 0.0.10、对应内核完整源码及 SHA256SUMS.txt，不替换已发布的 0.2.6 附件。

## 配置恢复与 Root 状态检查

- JVM 回归验证 Root 已提交而 App 尚未保存、两边均已提交、热更新结果不明确、外部文件已变化和日志截断。单独 JVM 进程被终止后，另一个进程可获取原有写入锁，且同线程可重入。
- Windows 隔离 Mihomo 集成检查验证热更新保留内核 PID 和既有 TCP 连接，响应丢失后可撤销旧写入令牌，并识别磁盘仍为旧配置、运行时结果不明确的情形。夹具使用回环控制接口和模拟锁。
- Shell 模拟验证配置在停止 TUN 前校验一次，校验期间发生停止或保护策略变化时拒绝提交。路由保持就绪、控制接口持续失败时，守护进程会重建会话。原有切网、热点、保护和保活检查通过。
- 分别用原样模块 0.1.8 和本地候选模块 0.1.10（功能修订 19）构建调试 APK，通过签名和内嵌 ZIP、SHA-256、版本元数据核对。模块的新功能来自脚本，Mihomo 与原生 helper 字节与 0.1.8 一致。
- 按公开版本序列生成 App 0.3.3（构建 69）和模块 0.1.9（构建 29、功能修订 19）。APK 使用与公开版相同的发布证书，内嵌模块与独立 ZIP 逐字节一致。Mihomo、原生 helper 及对应内核源码包与公开 0.3.2 附件一致。
- ADB 未检测到设备。Android 上的进程中断、厂商后台限制、真实热点与切网并发、UDP 应用归属耗时和失败率仍需真机验证。

## 0.3.6 联网回归（2026-11-23）

- 核心 Go 回归、7 项 JVM 检查、3 项 Shell 生命周期和切网检查、4 项打包检查通过。验证覆盖套接字归属补证、同 UDP 本地端口跨 UID 冲突的拒绝、切网解析连接重置及出站选择。
- 在一台原本能够正常联网的 Android 16／KernelSU 手机上使用同签名测试 APK 和 Root 模块 0.2.2（修订 23）。重启后确认新版模块生效，在同一蜂窝网络用微信「搜一搜」分别在 TUN 规则、直连模式加载到公开搜索结果，两轮使用不同查询，直连前重新启动微信。
- 测试后恢复原网络和代理模式。保护页显示「保护已就绪」，严格 DNS 在该设备上未启用。此次确认了现有防火墙及保护状态，没有故意让代理失效；未连上可用 Wi-Fi，Wi-Fi 与蜂窝之间的实际切换仍待验证。最初反馈断网的设备未参与测试。
