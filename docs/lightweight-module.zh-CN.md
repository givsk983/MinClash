# MinClash 轻量模块与免重启更新实施方案

**4.6.0 本地构建已接入正式分层模块 1.3.3（55，修订 45）。** 使用方式见[用户指南](guide.zh-CN.md)。下文保留实验记录和当时的限制。第 17、18 节的 NX769J 结果仅适用于隔离包。正式运行组件新增多订阅动态节点隔离，仍待单独真机验收。

## 1. 用户体验和交付边界

**设计目标是让兼容的老用户等下一次正常开机完成迁移。此后可在 App 内更新代理内核、运行脚本和辅助程序。** 正常更新最多重连一次 TUN。如果新版启动失败，优先恢复上一个可用版本，此时可能再次重连。不要承诺已有 TCP、UDP 会话无损。

| 用户操作 | 预期结果 |
| --- | --- |
| 只升级 APK | 原有模块、服务和设置照常工作。不开启迁移，不中断代理 |
| 在设置中选择「升级为轻量模块」 | 说明需要一次重启，可稍后进行。使用原 ID 升级，保留旧服务，确认暂存成功后只显示一次明确状态 |
| 等待重启期间使用 App | 仍由当前旧模块处理配置、分流、启停和保护。可以继续改设置，不重复安装 |
| 下次正常开机 | 无需打开 App 即可恢复早期保护。按当时有效的自启开关、配置和网络状态决定是否启动 TUN |
| 轻量架构下选择「更新运行组件」 | 正在运行则预检后短暂重连，原本停止则保持停止。可选「下次启动时应用」 |
| 只升级界面、订阅或应用分流 | 不触发任何模块或运行组件更新 |
| 确实缺少必要的开机能力 | 单独解释需要更新轻量模块的原因，沿用管理器安装和重启流程 |

第一版保留 Magisk、KernelSU、APatch 的现有安装入口和导出 ZIP。沿用 SKRoot 独立安装及其能力限制。暂不做管理器专属热安装、后台静默换核、联网下载可执行文件或无 Root 模式。迁移不捆绑代理内核行为变更，先用同一份已验证的 Rust 内核证明新架构可用。

## 2. 先固定兼容边界

基线来自 [项目约定](../AGENTS.md)、[更新记录](../CHANGELOG.md)、[模块元数据](../module/module.prop) 和实际安装包。工作区基线为 App 4.5.9（98），Rust 单内核模块 1.3.2（54，功能修订 44）。实施前重新核对当前分支、待发布改动与已发布版本。

本地 `dist/release-4.5.8/` 和 `dist/release-4.5.9/` 中的 `MinClash-Root-arm64-v1.3.2-rust.zip` 内容摘要相同，可用作迁移夹具。SHA-256 为 `9ebe6e188d81cc77d26321fc07482bf987e01788f67569f88e8e6e62da9b74e9`。构建机可能没有这些本地文件。测试用脱敏夹具，发布构建从核对过的发布包生成清单，禁止把个人配置或二进制测试包提交到仓库。

| 检测结果 | 迁移决策 |
| --- | --- |
| 受支持的 Rust 1.x 单内核 | 优先覆盖 1.3.2。能验证旧运行文件、生成可恢复副本并通过预检后，提供同 ID 迁移。按同一流程补齐旧版夹具 |
| Go 0.x、双内核、使用绕过 TUN 或非默认协议栈 | 轻量模块只支持 Rust 单内核，不提供 Go、双内核、绕过 TUN 或旧协议栈切换。旧模块不自动迁移，不删除用户保存的规则。 |
| 0.0.1、0.0.2 | 仍按修订 1 处理，二者之间没有升级提示 |
| 已暂存同一目标 | 显示「等待重启」，重复点击不再写入。只把管理器实际暂存的包当作待生效模块 |
| 已暂存旧更新 | 能确认归属、兼容性且目标更新时，经用户选择走原有「更新待生效模块」合并为一次重启。未知、更高版本或状态冲突时保留现场 |
| 禁用、待删除、检测不完整或不认识的修改版 | 尊重管理器状态，禁止自动启用、降级或切换至独立安装。显示恢复方法 |
| SKRoot 独立安装 | 原目录、标识、解锁后自启和更新方式不变，不安装管理器模块，不宣称支持开机早期保护、应用防泄漏或严格 DNS |
| 全新安装 | 同一个完整安装包完成首次部署。没有旧版可回退时，配置失败保持停止并提供修复入口 |

### 三项版本各自负责什么

- App 继续使用 Android 的版本名和构建号。按 [AGENTS.md](../AGENTS.md) 沿用同一轮未发布编号，不覆盖已有 Release。
- 轻量模块保留 `id=minclash` 和现有 1.x 递增规则。引导脚本、开机防护或管理器能力实际变化时才更新对应的 `version/versionCode/revision`。新增明确的架构标记和引导协议号，例如 `layout=split-v1`、`bootstrapApi=1`。
- 运行组件有独立的版本、构建号、功能修订、所需引导协议、能力列表和内容摘要。功能修订沿用现有功能历史，旧版 44 的能力判断继续有效。首次拆分按实际改动编号，后续仅换运行组件时保持轻量模块元数据不动。
- 新 App 分开记录管理器当前及待生效模块、内置目标、当前选用组件、实际进程和最近验证通过的组件。旧架构沿用原来的 `functionalRevision()`，新架构的代理能力取自实际运行组件。单凭版本字符串、APK 更新或包摘要变化不得弹升级提示。摘要用于完整性、身份和修复判断。

## 3. 安装包和落盘布局

**保留一个可离线安装和导出的完整 ZIP。** APK 继续内置 `minclash-module.zip`。外层包含引导文件、安装脚本、清单和一份 `payload/runtime.zip`。首次安装或迁移由安装脚本部署内层包，部署成功后从本次安装的暂存目录移除内层压缩包，保留引导所需清单。日常更新由 App 只提取内层包交给 Root 更新程序。这样手动导出的 ZIP 也能独立完成安装，APK 无需重复携带同一份内核。

```text
/data/adb/modules/minclash/                  管理器负责
  module.prop  skip_mount  control.sh        身份、协议、统一命令入口
  post-fs-data.sh  service.sh  uninstall.sh  开机、防护巡检、卸载
  bootstrap/                                 版本解析、恢复、最小早期保护能力

/data/adb/minclash/                          原数据根目录
  config.yaml  protection.json  mode         继续使用原文件
  boot-off  hotspot-on  webrtc-apps  ...     保留实际开关和策略
  runtime/
    state                                    原子提交的一份版本记录
    versions/<内容摘要>/                      每版独立，发布后只读使用
      runtime.prop  control.sh  root-env.sh  ...
      bin/meow  bin/libc++_shared.so  bin/protection
      bin/socket-request  bin/live-profile
    staging/                                 同一文件系统中的临时目录
  standalone/                                仅原 SKRoot 独立模式使用
```

这里的 `runtime/state` 和现有记录 TUN 状态的 `/data/adb/minclash/state` 是两个文件。构建号或修订相同的测试包用完整摘要区分。不要直接覆盖正在运行的目录。

1. **管理器目录**负责 `disable`、`remove`、开机入口和生命周期。引导脚本每次调用解析一个确定的版本，已启动的守护进程、子进程、辅助程序和动态库始终来自同一版本。不要在循环中追随一个会改变的链接。
2. **数据目录**保留配置、订阅相关数据、策略、模式、节点选择缓存及统计来源。App 私有数据原地保留。进程号、套接字、路由所有权、心跳和临时锁按当前系统启动标识重建或核验，不复制为迁移数据。核实实际选点持久化来源，不能只靠文件仍在就宣称选点恢复。
3. **恢复能力**独立于候选版本。引导层保留能读取原保护策略并执行早期阻断的最小实现，优先复用现有 `bin/protection` 的 `hold` 能力。避免在开机早期等待 App、网络、全包解压或完整内核校验。单独验收其依赖库和策略格式。候选损坏仍能执行阻断并尝试上一版。
4. **包校验**从已签名 APK 的受信清单取得预期摘要，延续构建期、App 端和 Root 收包后校验。手动安装沿用用户选择的管理器包信任边界。校验版本、ABI、大小上限、空间、文件白名单、逐文件摘要、权限和可执行性。拒绝路径越界、链接、重复条目和未识别的安装标记。只在 Root 私有目录内操作，状态文件作为数据解析，不作为 shell 执行。日志不写订阅、密钥、原始 YAML 或保护应用清单。
5. **打包兼容**内层保留 SKRoot 所需的 `module.prop`、Rust 标志和完整运行文件。新 App 识别外层格式后把内层及对应摘要传给独立安装器。旧版完整 ZIP 仍走原路径。`rust-standalone` 表示 Rust 单内核，`.app-managed` 表示 SKRoot 安装，两者不能混用。

## 4. 从旧模块迁移

以已在运行的 1.3.2 用户为例。A 代表可恢复的旧运行组件，B 代表本次候选。管理器可能在重启时替换整个模块目录，**必须在提交安装前准备好独立于旧目录的 A**。

1. **只读预检。** 获取管理器当前和待生效状态、架构、运行会话、配置与策略摘要、存储空间、开机开关及保护/共享状态。检查目标所需命令、TUN、ABI、动态库和 Root 目录执行权限。调用已有 Rust 兼容性检查及候选校验器，在隔离目录验证当前配置。无配置允许安装。未完成的分流恢复先走原恢复流程。网络下载失败与配置拒绝分开显示。
2. **准备 A。** 从已核对的历史发行包生成运行文件白名单和逐项摘要。安装时只复制匹配的旧内核、库、助手及配套脚本，排除开机、安装、卸载脚本和动态状态。为旧版提供随新安装包交付的、按版本验证的适配入口，处理真实模块目录的启停标记和工具路径。按最终布局验证动态库、助手协议、保护策略读取和配置测试。任一项失败就保持原样。不能把随手复制的旧目录或与 B 相同的包声称为已验证回退版。
3. **准备 B。** App 与导出 ZIP 共用同一套校验和部署逻辑。App 发起时先准备组件，`customize.sh` 复核并复用。手动安装时由脚本完成同等预检和准备，不假设 App 曾运行。只写版本目录和独立的安装准备记录，记录绑定本次安装标识、外层协议和 B 的摘要。若已有可用的轻量架构，绝不能改动其当前指针。
4. **提交同 ID 更新。** App 经原来的管理器命令安装。安装脚本把与准备记录匹配的标识写入本次待生效模块。手动升级时若既无法读取当前模块，又没有已验证的恢复副本，在覆盖前中止并提示从 App 发起。禁止先卸载、直接改写活动模块或手工清空 `modules_update`。原 [uninstall.sh](../module/uninstall.sh) 会停止 TUN、关闭共享及保护，迁移期间不得调用。
5. **核实暂存结果。** 重新读取当前和待生效目录中的实际标识。命令返回成功但标识不匹配时显示「尚未确认安装状态」，保留 A、B 和原服务。只有安装标识匹配的新引导入口可以接管这份准备记录。失败、取消或被其他更新取代的记录不会自行生效。用户此时仍可修改配置和自启偏好。
6. **首次开机。** 先用独立早期入口恢复阻断，再核对已生效的模块、组件及准备记录。重新读取最新配置和策略，若与预检时不同则重新校验，不回写旧快照。自启开启且有配置时启动 B，按第 5 节确认。自启关闭或无配置时保留 A 和待试用的 B，显示「迁移已完成，首次启动时验证」，不偷偷拉起代理。
7. **失败处理。** B 明确不可用时将控制入口切回 A，按最新意图恢复。回退的是运行文件，轻量模块仍然保留。A 也不可用时维持可建立的保护，停止重复启动，显示具体故障与「修复运行组件」。如果开机脚本本身未执行，App 诊断要能区分引导故障，提供重新安装同 ID 模块的入口，说明可能需要重启。不能承诺从未执行的入口自动自救。

迁移对话框建议写「升级后，日常内核更新无需重启手机。现有配置会保留，当前代理继续运行，下次重启后启用轻量模块。」按钮为「稍后」和「准备升级」。暂存后写「已准备好，等下次重启即可」。禁用、无配置等状态按实际情况调整文案。

## 5. 日常更新、回退和中断恢复

### 5.1 一份持久状态，一次只试一个版本

使用一份小型、带格式版本的 `runtime/state` 同时记录阶段、事务 ID、选用版本、最近验证通过版、上一可用版、候选摘要、上次结果。切换期间另存当前系统启动标识、原会话、目标启停意图和配置/策略代次。写同目录临时文件，持久化后原子替换并同步父目录。不能分别覆盖两个独立指针。状态值必须严格解析，版本路径只能由校验过的摘要构造。

| 阶段 | 当前行为 | 中断后的判定 |
| --- | --- | --- |
| 稳定 | A 已确认可用 | 保持 A。首次新装可没有 A |
| 已准备 | B 已校验，A 不变 | 可在下次启动试用 B，也可取消。停止的用户仍保持停止 |
| 切换中 | 已保存恢复信息，准备停 A、启动 B | 核对实际进程和会话。A 仍健康则沿用 A。未确认 B 且无可接管的健康会话时恢复 A |
| 验证中 | B 已启动，保留 A | 同次开机可接管并核实 B。跨开机若上次试用异常中断，优先恢复 A，禁止反复试错开机 |
| 已确认 | 一次写入 B 为当前及最近可用版，A 为上一版 | 遗留临时文件不影响结果。旧版仍可手动回退 |
| 已回退或需修复 | 记录原因及失败包摘要 | 同一失败包不自动重试。手动重试、修复或换新包前保留诊断 |

更新由独立 Root 任务负责。App 传输、校验和提交后按事务 ID 查询进度，重新打开能看到最终结果。App 退出或 `su` 连接超时不能触发第二次切换。失去任务进程时，常驻服务和下次开机通过同一恢复入口幂等收尾。恢复以当前用户意图为准，明确停止、禁用或删除的优先级高于旧事务的「原来运行中」。同一次开机按用户最后的启停操作恢复，跨开机按自启开关恢复。

建议沿用现有逐行 `key=value` 状态协议，增加 `layout`、`bootstrap_api`、`runtime_revision`、`running_revision`、`previous_revision`、`candidate_revision`、`update_phase`、`transaction_id` 和 `last_error`。现有 `state` 继续表示 TUN 状态。未启动时不报实际进程版本。只有确认没有分层标志的旧版才使用旧解析逻辑。已声明分层却读不到运行组件时显示「需要修复」，不能误报未安装或要求再次刷模块。

### 5.2 只在必要的阶段中断代理

1. **准备阶段不动 A。** 固定候选摘要，核对必要能力、可回退的数据格式和配置，离线可用的部分先完成。候选校验器不得改线上配置、激活路由或绑定线上控制套接字。热点开启时保留共享开关，确认可恢复后再切换。首次版本无法保证某个组合安全切换时，明确提示改为下次停用后更新。
2. **提交前重新比较。** 串行化更新，重读会话、模块标记、配置、保护策略、分流事务、开关和能力。快照过期就重新评估，不能拿旧快照覆盖最新设置。用户选择「下次启动时应用」或原本停止时，停在已准备阶段。手动回退也必须校验当前配置与保护兼容性。
3. **切换。** 有保护时先确认双栈阻断已经建立，失败则不得继续停旧服务。停止 A 的守护进程和内核，核实旧 PID、TUN 及本次拥有的路由已清理，再以 B 的固定路径启动。禁止新旧两个守护进程抢占 `minclash0`。保留防泄漏、严格 DNS、模式、WebRTC、保活和热点偏好。不能通过 `protection-off` 换取启动成功。
4. **确认。** 不能只看命令退出码或守护进程 PID。核实新会话和可执行文件来源、控制接口实际响应、TUN、当前需要的 IPv4/IPv6 路由、DNS 配置、已启用的保护和共享状态。核实模式与仍然有效的手选节点。沿用 [Controller.restoreSelections](../app/src/io/minclash/app/Controller.java) 的同组有效成员语义，自动选择保持自动。无 App 时也要验证选点是否持久化。
5. **判断失败。** 缺文件、执行失败、配置拒绝、可复现的本地控制或路由故障、启动反复崩溃触发有界回退。网络离线、外站超时、单个代理不可达或上游尚未提供 IPv6 不得单独触发回退。离线时允许「等待系统网络」，释放操作锁，收到有效出口事件立即重评。优先恢复可用地址族，不增加固定冷却或重复成功次数要求。外网探测用于诊断和验收，不能拖延已可用的连接。
6. **回退和清理。** B 失败先保持保护并清理 B，再用同一套检查恢复 A。两版都失败就停止循环，报告保护与网络的真实状态，提供修复。仅回收确认不被当前、上一版、暂存更新、未完成事务或活进程引用的自有目录。磁盘不足在切换前报错，不删除唯一可用版腾空间。

### 5.3 并发和保护

- 先画出现有锁顺序。更新任务用独立的更新锁串行，按已有顺序协调 `routing-apply.lock → profile-validation.lock → action.lock`，需要时在动作内部短持 `hotspot.lock`。以实际调用链和并发测试为准。长时间验包、外网请求及等待启动不得占用动作锁。用事务阶段阻止冲突写入，状态、必要的紧急停止和保护恢复保持可用。
- [control.sh](../module/control.sh) 的 `start`、`stop` 入口会自行获取动作锁，[rust_refresh_profile](../experiments/rust-core/module-trial.sh) 也会申请。持锁父进程不能再次调用需要同一把锁的子命令并等待结果。守护进程和后台子进程不得继承更新锁。沿用 `daemon.lock`、启动标识和进程启动时间校验，避免 PID 复用。
- 让保护巡检知道「正在切换」和「正常运行」的区别。切换中继续维持阻断，不能由巡检提前恢复放行。核对 UID、保护策略摘要、防火墙、严格 DNS 和内核策略后再恢复正常保护。策略格式变更须保证早期入口和回退版均能读取，否则按引导能力升级处理。早期防护失败要显式报告，不能把停止 TUN 当成已成功阻断。

## 6. 代码落点

| 范围 | 现有入口 | 具体改动 |
| --- | --- | --- |
| 构建与导出 | [build.py](../build.py)、[BundledModule.java](../app/src/io/minclash/app/BundledModule.java)、[test_build.py](../tests/test_build.py) | 增加分层包的显式构建路径、内外清单和摘要。保留旧 `--module-zip`、Rust 单内核、双内核及隔离测试路径。保留许可证，拒绝测试包混入发布包。日常更新不得调用管理器安装命令 |
| 引导入口 | [customize.sh](../module/customize.sh)、[post-fs-data.sh](../module/post-fs-data.sh)、[service.sh](../module/service.sh)、[uninstall.sh](../module/uninstall.sh) | 将引导文件与运行文件分别列清单，避免原构建按目录全量打包时混入。引导负责早期保护、开机、巡检、版本选择和异常恢复。真正卸载才清理模块负责的规则和程序，保留用户配置，不删整个数据目录 |
| 运行与保护 | [control.sh](../module/control.sh)、[root-env.sh](../module/root-env.sh)、[runtime.sh](../module/runtime.sh)、[protection.sh](../module/protection.sh)、[保护助手](../module-src/protection/src/main.rs) | 区分引导目录、固定运行目录、持久数据目录。保留现有状态与命令兼容性。分开处理管理器禁用和运行程序缺失。保留已有锁、进程身份、路由所有权和保护机制 |
| App 状态与调用 | [Module.java](../app/src/io/minclash/app/Module.java)、[Controller.java](../app/src/io/minclash/app/Controller.java)、[LiveProfile.java](../app/src/io/minclash/app/LiveProfile.java)、[live-profile.rs](../module-src/live-profile.rs) | 统一定位入口。检查所有 `MODULE_DIR`、`$MODDIR/bin`、`root-env.sh`、`/proc/.../exe` 和 Rust 标记读取。助手从固定运行目录取，原生热重载的禁用检查仍指向真实管理器目录。切换期间拒绝迟到的旧会话写入 |
| 独立模式 | [skroot_install.sh](../app/res/raw/skroot_install.sh)、[NotificationRestoreReceiver.java](../app/src/io/minclash/app/NotificationRestoreReceiver.java) | 保留两种安装互斥、`.boot-on` 和自启限制。管理器模块损坏、禁用或待删除时不得退到独立模式启动另一份 |
| 界面与说明 | [MainActivity.java](../app/src/io/minclash/app/MainActivity.java)、[ModuleReleaseNotes.java](../app/src/io/minclash/app/ModuleReleaseNotes.java)、[更新说明数据](../app/res/raw/module_release_notes.json) | 设置入口改为「内核与模块」。分行展示当前运行组件、轻量模块和待生效状态。更新说明按目标类型和修订选择。检查首页、诊断、搜索、通知及所有「重启手机」提示，保留确实需要重启的热点等提示 |

## 7. 按阶段实施

每一阶段先读当前差异，保留已有开发中的节点质量、分流及网络改动。每阶段结束记录修改范围、验证命令、通过项、尚未验证项和下一步。尚未接通完整恢复路径前，新架构只供显式测试，不能作为默认发布入口。

### 第 1 阶段　先验证更新判断，保持现有行为

- [x] 新增不依赖 Android 的 Java 数据模型和纯判断函数，建议放在 `app/src/io/minclash/app/ModuleUpdatePlan.java`。输入为安装类型、启用/待删除状态、已安装及待生效标识、引导协议、当前与候选功能修订、能力、兼容性和事务阶段。输出唯一主操作、原因、是否要求管理器、是否需要重启或重连，不在判断函数里调用 Root。
- [x] 优先处理未知、禁用、待删除、事务未决和待生效模块，再处理新装、独立模式、可迁移旧版、引导能力不足、运行组件更新、修复或已是最新。保留旧版修订映射。正常更新禁止降级，显式回退单独建模。
- [x] 新增 `tests/ModuleUpdatePlanCheck.java`，逐行覆盖第 2 节、同修订不同版本、App 单独升级、版本相同但关键能力缺失、引导够用仅运行组件落后、组件已准备未运行和回退后不循环提示。新模型先用夹具验证，不替换生产分支。
- [x] 用 JDK 17 或以上独立编译运行新检查，同时按现有环境回归 `ModuleStatusCheck` 和 `ModuleReleaseNotesCheck`。第一阶段不改版本、安装脚本、发布包或手机状态。

新增独立检查后的最小验证命令，均在仓库根目录执行。

```powershell
javac -encoding UTF-8 -d build/checks-lightweight app/src/io/minclash/app/ModuleUpdatePlan.java tests/ModuleUpdatePlanCheck.java
java -cp build/checks-lightweight io.minclash.app.ModuleUpdatePlanCheck
```

### 第 2 阶段　分层构建与只读解析

- [x] 生成完整 ZIP、内层包、历史恢复清单、兼容标志和摘要。新包仅通过显式测试参数生成。确认导出包与内置包一致，更新组件无需重新编译旧引导文件。
- [x] 先在临时目录实现版本解析、包校验、状态原子提交、异常恢复和清理。模拟错包、路径越界、缺文件、权限失败、空间不足、断电和同修订测试包。运行 `python -m unittest discover -s tests -p test_build.py`。

### 第 3 阶段　打通一次同 ID 迁移

- [x] 在 Android 临时目录用测试包自带的部署脚本验证 1.3.2 文件准备、身份绑定、接管、新装和助手。仅覆盖文件操作。
- [x] 1.2.9 专用测试机实测管理器暂存、旧会话保持、开机接管和引导修复。隔离环境覆盖 SKRoot 内层包、文件级新装、禁用、取消与卸载保留配置。
- [x] 1.3.2 隔离迁移验证保护和自启偏好变化、候选损坏、早期阻断与首次回退。
- [ ] 实际系统开机时的早期阻断与首次故障回退，以及管理器原生取消与卸载。
- [x] 隔离验证三种迁移状态下的客户端控制路径，包括原生助手和旧版脚本回退，详见第 18 节。
- [ ] 从新版 App 界面完整复核未迁移、待重启、已迁移三种设备的状态、导入/校验、热重载、测速、模式、内存、系统通知和启停。

### 第 4 阶段　免重启更新和恢复

- [x] Android 临时目录内的独立 Root 文件任务。验证发起 su 退出、回执丢失、跨连接查询、重复提交、并发互斥、提交前后中断和显式恢复，详见第 12 节。
- [x] 在 Android 临时目录验证停止状态的内层收包、取消、重放、手动回退准备和状态替换前后退出。用注入的状态覆盖切换中、验证中恢复，不涉及真实会话。
- [x] 主机验证事务取消、并发、跨进程锁释放和回退决定持久化。Android 临时目录验证准备锁冲突及 PID 识别。
- [x] 隔离环境实测两次即时更新、停止时准备、下次启动、手动回退、失败恢复、配置互斥和工作进程中断。切换中恢复上一版，验证中接管健康候选，重复恢复无重复启动。
- [x] 回退中再次中断测试进程，查询中断回执并执行两次恢复，确认旧版流量可用。
- [x] 隔离模拟跨重启恢复和两版损坏后的显式修复，详见第 18 节。
- [ ] 真实断电与重启中断仍待验证。
- [x] 回归 `tests/` 下的 `pid-check.sh`、`profile-replacement-check.sh`、`runtime-recovery-check.sh`、`boot-uplink-check.sh`、`rust-handoff-check.sh`、`protection-lifecycle-check.sh`、`hotspot-sharing-check.sh`、`skroot-standalone.sh` 以及 LiveProfile 系列检查。使用各脚本要求的模拟或隔离环境，不能将单机模拟结果记成真实开机结果。

### 第 5 阶段　接入设置和发布验收

- [x] 分别读取内置引导和运行组件修订，核验实际 APK 的组件摘要与更新说明，区分同修订测试包。
- [x] 只读设置区分首次验证、验证中、等待网络、正在恢复、已回退及修复状态，保留隔离包安装限制。
- [x] 测试版接入状态、确认、进度、修复、回退和更新说明。实机准备回退、关闭 Lab、重开查询和取消后，运行内核会话未变。
- [x] JVM 验证修复操作的可用条件和待重启限制。
- [ ] 发布前复核旧版原位升级、修复页面及不同管理器提示，不因 APK 更新自动发起安装。
- [ ] 按第 8 节验证后再切换默认构建。同步 [README](../README.md)、[使用指南](guide.zh-CN.md)、[测试矩阵](../tests/COMPATIBILITY.md) 和更新记录。发布、上传和设备实操按当时授权范围执行。

## 8. 发布前必须能回答的问题

| 验收场景 | 通过依据 |
| --- | --- |
| 旧用户是否真的只需一次正常重启 | 在支持的管理器上分别记录当前/待生效身份、系统启动标识、旧进程会话、重启前后配置与策略摘要。升级准备期间旧服务未被重启，开机后无需打开 App 即可恢复 |
| 后续是否完全避开刷模块 | 连续更新两次运行组件，轻量模块元数据、管理器待更新目录和系统启动标识均不变。运行时只发生预期的 TUN 切换，停止时不新建 TUN |
| 等待重启期间用户改变主意怎么办 | 更换配置、切换自启、改变保护策略、禁用模块、取消暂存，分别验证最新选择生效。无重复守护进程、无过期设置回写 |
| 中断或坏包能否恢复 | 在写入、停止 A、启动 B、验证、提交和回退途中分别模拟失败。杀 App、杀更新进程、重启、破坏候选文件、控制器不响应、两版失败均有可解释结果 |
| 网络是否可用 | 分别记录更新前后的直连、代理、DNS、IPv4/IPv6、Wi-Fi 与移动网络切换、离线后恢复所需时间。比较可用上游出现到首个成功请求的时间。不得强制等待整机重连 |
| 启用保护的应用是否泄漏 | 双栈持续发起受保护请求，覆盖早期启动、更新、候选崩溃、回退和停止 TUN。检查实际出口、严格 DNS 和防火墙，不得出现经禁止路径成功的请求。单独验证热点共享和冲突拦截 |
| 日常设置是否保留 | 对照配置、订阅、规则、收藏、选点、模式、统计、自启、通知、保活、WebRTC、热点和保护。验证手动停机与开机自启相互独立 |

先做主机夹具，再用 [Android 隔离测试工具](../experiments/rust-core/android_module_trial.py) 验证真实 TUN、路由和防护。管理器暂存与系统开机时序必须单列真机结果。没有对应设备就标「未验证」，不要扩大兼容承诺。

实施中若验证推翻设计假设，更新本文并写明原因。不要覆盖无关工作区改动。

## 9. 本地实施记录

### 阶段 1 · 已通过主机检查

基线为 main 本地标签 v4.5.9（98），模块 1.3.2（54，修订 44）。未联网核对远端。保留节点质量、分流与网络差异。新增 ModuleUpdatePlan 与 ModuleUpdatePlanCheck，未接入生产。JDK 18.0.2.1 执行第 7 节命令通过。另用下列命令回归，两项通过。未改设备、版本或安装流程。下一步为显式分层测试构建。

```powershell
$cp='build/checks-lightweight;build/downloads/json-20240303.jar;build/downloads/snakeyaml-2.5.jar;build/release-sdk/platforms/android-36/android.jar'
$sources=(Get-ChildItem app/src,build/generated -Recurse -Filter *.java).FullName
javac --release 17 -encoding UTF-8 -cp $cp -d build/checks-lightweight $sources tests/ModuleStatusCheck.java tests/ModuleReleaseNotesCheck.java
if ($LASTEXITCODE -eq 0) {java -cp $cp io.minclash.app.ModuleStatusCheck; java -cp $cp io.minclash.app.ModuleReleaseNotesCheck}
```

### 阶段 2 · 主机范围通过

新增 split_package.py、build.py --split-test、experiments/lightweight/store.py 和 tests/test_split.py。测试引导使用 1.3.3-test（55、45）作为夹具，运行组件沿用 1.3.2（54、44），不修改正式元数据。构建只接受第 2 节已核对的源包。运行组件可单独打包，测试 ZIP 拒绝正常刷入和默认 APK 打包。调试 APK 签名及内置外层 ZIP 与导出文件一致性检查通过。

```powershell
$env:ANDROID_HOME=(Resolve-Path build/release-sdk).Path; python build.py --split-test dist/release-4.5.9/MinClash-Root-arm64-v1.3.2-rust.zip
python -m unittest discover -s tests -p test_build.py
python -m unittest discover -s tests -p test_split.py
```

构建 8 项、分层 4 项通过，含错包、缺件、路径、链接、权限和空间失败、同修订并存、原子替换中断及回收。Windows 仅验证文件同步和替换，父目录 fsync 为 POSIX 路径，未验证实际掉电。ADB 无连接设备。下一步验证 1.3.2 的迁移夹具。

### 阶段 3 · 已通过部分主机检查，设备验收待做

重读差异后新增 migration.py 和 1.3.2 适配入口。第 2 阶段分层命令现为 9 项通过，含本机真实历史 ZIP 的文件级复制、脱敏新装、拒绝修改版和禁用状态、取消/替换暂存、早期保护回调失败、跨启动标识回退。准备和接管由 Python 临时目录模型驱动。旧 control.sh 的 enabled 原本查自身目录，适配后指向管理器。App 分开解析运行组件和引导，Controller、LiveProfile 解析固定运行目录，原生助手仅用传入的模块目录判断 disable/remove，仍传真实管理器目录。SKRoot 识别内层摘要，待生效目录阻止独立模式接管。

阶段 1 编译命令追加 tests/LiveRoutingCheck.java，执行 ModuleStatusCheck、ModuleReleaseNotesCheck、LiveRoutingCheck 通过。未验证实际 Root 安装、ARM64 执行、旧服务会话、保护、开机、卸载和 SKRoot。测试包禁止刷入，尚不能据此迁移。下一步在主机演练切换、回退和并发，设备验收仍是独立门槛。

### 阶段 4 · 主机演练通过，Root 任务待接入

新增 experiments/lightweight/update.py，主机后续改为独立更新文件锁，在两个更新对象间串行处理，模拟服务提供会话、保护、健康与网络结果。test_split.py 17 项通过，含两份同修订不同摘要包、停止与延迟应用、并发请求、配置代次改变、手动回退、失败包抑制、两版失败、离线重评、切换与验证中断。不是 Android 跨进程锁或真实健康探测。实际锁顺序需区分路径，LiveProfile 的冷操作先取 routing-apply.lock 再进 control.sh，SKRoot 安装则先取 action.lock 再非阻塞尝试 profile-validation.lock。更新器不能持锁调用会再次加锁的命令。

在 Git Bash 执行下列命令，6 个脚本通过。Windows 另执行 python tests/live-profile-check.py 通过（本机 Mihomo，回环网络、模拟 Android 传输）。pid-check.sh 依赖 Android 启动 ID 和管理器 BusyBox，skroot-standalone.sh 依赖网络命名空间，android-*live* 依赖设备，均未执行。独立 Root 任务、断电与跨进程抢占、选点和实际双栈防护未验收。下一步为只读设置和测试门禁。

```bash
set -e; for test in profile-replacement runtime-recovery boot-uplink rust-handoff protection-lifecycle hotspot-sharing; do echo "$test"; bash "tests/$test-check.sh" module/control.sh; done
```

### 阶段 5 · 只读状态接入，未切换默认构建

设置页和搜索改为「内核与模块」。复用第 1 阶段的旧修订映射与事务判断，展示已选、运行、待生效和修复状态。分层测试包单列更新说明，禁用安装按钮。README、使用指南、兼容性矩阵和未发布记录已同步。未更改 App 或正式模块编号，未发布。

最终复跑第 2 阶段命令，8 项构建、20 项分层检查通过。增加了独立更新对象并发、切换前损坏、等待开机期间关闭自启和首次启动恢复旧版。Git Bash 执行 `bash tests/split-dispatch-check.sh` 通过（替换 Android 路径并使用模拟助手）。以下 9 个 JVM 检查均通过，最后一个依赖第 2 阶段的构建产物。git diff --check 通过。

```powershell
$cp='build/checks-lightweight;build/downloads/json-20240303.jar;build/downloads/snakeyaml-2.5.jar;build/release-sdk/platforms/android-36/android.jar'
$sources=(Get-ChildItem app/src,build/generated -Recurse -Filter *.java).FullName
$checks="ModuleUpdatePlanCheck","ModuleStatusCheck","ModuleReleaseNotesCheck","LiveRoutingCheck","LiveConnectionsCheck","SettingsSearchCheck","ConnectionRefreshCheck","NodePickerCheck","SplitPayloadCheck"
$checksources=$checks | ForEach-Object { "tests/$_.java" }
javac --release 17 -encoding UTF-8 -cp $cp -d build/checks-lightweight $sources $checksources
if ($LASTEXITCODE -ne 0) {exit 1}
foreach ($check in $checks) {java -cp $cp io.minclash.app.$check; if ($LASTEXITCODE -ne 0) {exit 1}}
```

**本轮之后的进展见第 10 节。** 现有测试 customize.sh 会主动中止刷入。第 8 节各项仍未完成真机验收，不能据主机模拟宣称已支持免重启更新。

## 10. 本轮续做记录

### 阶段 1 复核

main 的本地标签仍为 v4.5.9，保留原未发布差异。JDK 18.0.2.1 重跑第 7 节独立命令及第 9 节阶段 1 命令，判断、旧版状态、更新说明均通过。未改正式版本，未核对远端。下一步复跑显式测试构建。

### 阶段 2 复核

第 9 节阶段 2 三条命令通过，APK v3 签名与内置 ZIP 一致性通过，构建 8 项、分层 20 项通过。运行包摘要为 01496d594adc4c08a865cca2dd0c9bfc24faa6ce006d91aa001c85e29272f983。未验证真实掉电。下一步仅在临时目录验证文件部署与助手。

### 阶段 3 增量验证，仍未完成迁移验收

新增 tests/android-split-files.py 和同名 Shell 夹具。NX769J 上执行下列命令通过。只在新建临时目录解包已核对的 1.3.2，复核外层、旧运行文件、适配副本和候选摘要，验证两版 live-profile 协议 1、socket-request 参数拒绝、保护助手与引导助手读取相同脱敏策略、模拟暂存与禁用。设备上 hash 是 Shell 内建命令，改用 file_digest 并核对长度。ADB 标准输入传输摘要不一致，改用 push 后在私有目录重新核对。引导入口按固定字段与指针关系校验状态，新装未验证时仅报告候选。Git Bash 运行 bash tests/split-dispatch-check.sh 通过，修改后复测手机通过。

```powershell
# $serial 为获准进行临时目录测试的设备序列号
python tests/android-split-files.py $serial dist/release-4.5.9/MinClash-Root-arm64-v1.3.2-rust.zip
```

早期探测中 -t 拒绝不含 TUN 的配置，带 TUN 的验证被自动审批拦截。最终夹具不执行内核。未改网络、管理器或现有模块。正式安装、真实开机、有效配置、TUN、保护阻断、旧服务、卸载及 SKRoot 仍待验收。下一步在主机补事务中断和用户意图检查。

### 阶段 4 增量验证，主机事务与设备 PID

重跑第 9 节阶段 2 的 test_split.py，27 项通过。新增取消已准备更新、预检中替换会话、健康检查中停止或文件损坏、启动后中断、保护失败后继续回退、独立 Python 进程异常退出释放文件锁。回退决定先落盘，避免恢复时误确认失败版。第 9 节阶段 4 的 6 个 Git Bash 脚本及 python tests/live-profile-check.py 均通过。上节设备命令加入 pid-check.sh，管理器 BusyBox 读取临时 PID 文件的 6 个用例均通过。

尚未接入常驻 Root 更新任务。真实路由、选点、双栈保护、Android LiveProfile、需网络命名空间的 skroot-standalone.sh 均未验证。下一步改进只读设置显示，保留测试门禁。

### 阶段 5 增量验证，只读界面

新增首次安装等待验证、正在恢复、回退原因提示。缺件不再推断支持绕过或建议重启解决热点问题，切换期间限制配置应用和新启动，保留活动服务的停止入口。第 9 节阶段 5 的 9 个 JVM 检查通过，阶段 2 构建、8 项构建检查和 27 项分层检查通过。未安装 App 或验证实机 UI。继续禁止测试包安装，暂不切换默认构建。下一步将临时目录的接管校验放入测试引导，去掉夹具直接提交状态的假设。

### 补验阶段 3 的包内入口与阶段 4 的锁

测试外层包新增 bootstrap/deploy.sh 和两份最终布局清单。重新执行本节 Android 命令，NX769J 通过准备、接管、新装、错误标识、缺失候选文件、禁用、待删除、重复接管、锁竞争和 6 项 PID 检查。Android mksh 下直接执行 flock -n 8 返回 Bad file descriptor，改为由父进程持有描述符 8，复制到子进程标准输入后加锁，另一进程尝试准备时被拒绝。临时目录完成后清理。该入口依赖主机预先验证的夹具，尚未接入管理器安装、开机脚本或 App。

最终重跑第 9 节阶段 2 和阶段 5 命令，APK 签名、内置包一致性、8 项构建、27 项分层、9 个 JVM 检查及 git diff --check 通过。外层测试 ZIP 摘要 ca915bc7f057811c67a59c329718ad9b9004601e497d597a17856333c658c241，内层不变。未修改正式版本或上传。

下一步仍从阶段 3 的有效配置和隔离 TUN 验证继续。需要另行授权允许网络命名空间测试的设备。管理器安装和重启验收另列。阶段 4 的独立 Root 任务、阶段 5 的迁移和修复操作仍待接通。在恢复路径通过前保留显式测试构建和刷入限制。

## 11. 离线部署与恢复续做

### 阶段 3 · 临时目录接管前复核通过

包内 deploy.sh 和主机 migration.py 复核已部署副本与安装记录，拒绝指向未知恢复包的记录。额外文件、执行权限异常、内容缺失均进入失败处理。候选损坏且旧副本完整则写入回退状态，恢复副本不可信时记录修复状态。临时策略输出和准备目录随命令清理。

重跑第 9 节的 test_split.py，30 项通过。第 10 节设备命令在 NX769J 通过，含缺件、额外安装标记、旧内核文件权限异常、暂存清理、重复接管和 PID 文件。仅改变临时副本，无内核或联网操作。仍需验证真实开机和运行健康。下一步为停止状态下的独立组件准备、取消与中断恢复。

### 阶段 4 · 停止状态下的文件事务通过

新增测试包 bootstrap/offline.sh，复用部署锁和最终目录检查。引导和文件任务共用 state.sh 解析有序状态字段。第 10 节设备命令在 NX769J 通过，构造一个已确认状态及同修订、不同摘要的内层包，核验错误摘要、存在 PID 文件时拒绝操作、请求重放、过期事务、切换和验证中断、失败包抑制、主动重试、取消及手动回退准备。按主机 State.encode() 比对结果，管理器夹具元数据与脱敏策略不变。Git Bash 执行 bash tests/split-dispatch-check.sh 通过，主机 test_split.py 32 项通过，含首次开机前保护准备记录及跳过含未知文件的目录。

文件任务只在临时目录内运行。可信输入来自主机核验过的夹具。已确认状态和中断是注入的测试数据。没有启动代理、验证活会话或将文件校验当作运行确认。常驻任务、实际断电持久性和真实网络仍待验证。下一步在 App 识别同修订组件的不同身份。

### 阶段 5 · 组件身份和更新说明通过主机回归

引导状态增加已选、候选、上一版和失败包的完整摘要。App 校验格式，详情只显示前 12 位，摘要不触发升级。构建把内层版本和修订单独写入 APK，更新说明分别展示引导与运行组件，运行组件按自身修订选择更新记录。实际生成的 APK 通过 SplitPayloadCheck 的元数据、内包摘要与文案断言。

重跑第 9 节阶段 2、5 命令和 Git Bash 的 split-dispatch-check.sh，APK v3 签名与内置 ZIP 一致性、8 项构建、32 项分层、9 个 JVM 检查、引导分发及 git diff --check 均通过。未安装到手机，未验收真实界面。下一步补测临时目录更新任务的中断与恢复边界。

### 阶段 4 补验 · 状态替换中断

更新入口分别接收测试夹具提供的可信包摘要和清单摘要，复核私有副本后才解包。版本清单随组件保存在临时数据目录，移走收包目录后仍能验证上一版。第 10 节命令在 NX769J 通过，含篡改清单、替换前后让临时子进程以 77 退出、重放原事务、移走收包目录后准备回退。替换前保留旧记录，替换后完整保留新记录。测试未改手机网络、现有模块或 App，临时目录已清理。

最后复跑第 9 节阶段 2 和阶段 5 命令，8 项构建、32 项分层、9 项 JVM 检查通过。测试外层 ZIP SHA-256 为 5e19dc584f1923e8823ee7be79c11377f250def9f17060f0089f9f8c16d1bf50，内层仍为 01496d594adc4c08a865cca2dd0c9bfc24faa6ce006d91aa001c85e29272f983。未更改默认构建或正式版本，未发布。

接下来可在主机继续验证独立任务和 App 断开再查询的交互。手机端仍只允许临时文件和助手测试。实际开机、运行中切换、双栈保护、SKRoot 与管理器安装、真实掉电均未验收。阶段 3 至 5 保持部分完成。

### 阶段 4 补验 · 主机独立进程查询

给主机 Update 增加按事务 ID 读取已提交快照的 query，不争用更新锁。独立 Python 进程以模拟服务进入验证阶段后，另一客户端可立即查询，错误事务被拒绝。关闭原请求流后任务完成，重建客户端可读最终结果，同一事务再次提交不重复启停。重跑 python -m unittest discover -s tests -p test_split.py，33 项通过。此项覆盖主机进程与文件协议，Android 的 su 会话断开与进程存活仍需独立验收。

## 12. Android 独立文件更新任务

### 阶段 4 · 跨 su 会话存活与查询

测试包新增 bootstrap/task.sh。通过 nohup、setsid 启动独立 Root Shell，标准输入输出和错误均脱离原连接。工作进程自行持有事务锁，再进入原有更新锁。按事务 ID 查询独立进度记录，不获取更新锁。请求绑定安装标识、操作、前序事务及输入摘要。同一请求重放只查询，冲突请求拒绝。

在已获授权的 NX769J 上执行下列命令。发起的 adb shell 和 su 退出后，另一个 su 查询到同一任务处于提交前，旧状态未变。重复提交没有启动第二个工作进程，未知事务和同 ID 冲突操作被拒。放行后再次连接读到 done 和 prepared，状态与主机夹具逐字节一致。done 表示文件任务已结束，prepared 表示仍待运行验证。没有运行内核或操作现有模块。下一步验证中断后接管与清理。

```powershell
python tests/android-split-files.py $serial dist/release-4.5.9/MinClash-Root-arm64-v1.3.2-rust.zip --tasks
```

### 阶段 4 · 任务中断与恢复

加入独立尝试 ID、仅显式 resume 可恢复的中断记录及事务私有工作目录。第 12 节命令在 NX769J 通过。临时工作 Shell 在状态替换前和替换后分别跳过退出清理、以 77 退出，下一次查询通过锁已释放和未完成的进度记录判定 interrupted。重新 submit 不重启任务，resume 更换尝试 ID 并清理临时数据。替换后移走收包目录仍可收尾，状态文件 inode 不变。切换中和验证中两种注入状态均由独立 recover 任务回退，禁用标记使更新失败且旧状态不变。

此处验证的是进程退出与文件事务，未模拟设备断电或真实内核崩溃。下一步补充提交回执丢失、查询协议及回归。

### 阶段 4 · 回执丢失、恢复接管与最终回归

第 12 节设备命令再次通过。关闭提交回执读取端后，只凭事务 ID 从新连接查询到 unpacking。并发任务报告 busy，原任务保持同一尝试 ID 并完成。同一事务进入切换后，旧的准备完成记录不会再挡住 recover。工作进程在锁内复核事务和状态，恢复后返回 rollback 和 interrupted。禁用夹具返回 disabled，保留原状态。

| 临时测试包命令 | 含义 |
| --- | --- |
| `task.sh submit TX update PREVIOUS ZIP_SHA MANIFEST_SHA` | 按已核验的两个摘要准备组件，PREVIOUS 是前序事务 ID，无前序时用 `-` |
| `task.sh query TX` | 只读查询。task_status 为 running、interrupted、done 或 failed。task_step 和 task_error 说明进度与失败原因。若当前状态仍属于该事务，同时返回 update_phase 和 last_error |
| `task.sh resume TX update PREVIOUS ZIP_SHA MANIFEST_SHA` | 原参数显式恢复，仍存活或已完成的任务只返回原回执 |
| `task.sh submit TX recover` | 对注入的未确认试用记录执行停止状态下的文件恢复。没有真实会话健康检查 |

这些命令只在测试工具创建的私有临时目录内调用。普通提交不自动重试。进度查询使用工作锁和原子替换的回执，PID 仅用于诊断。事务 ID 标识一项操作，尝试 ID 区分中断前后两次执行。退出故障点只在临时夹具创建对应标记时生效。

RuntimeTaskStatus 在 Java 端核对事务、尝试 ID、状态与失败码。传输层明确报告回执丢失时只查询。手机回执保存在忽略的 build/split-test/task-replies.txt，数量随轮询变化。本轮 68 条全部解析通过。以下命令在第 12 节设备命令后执行。

```powershell
javac --release 17 -encoding UTF-8 -d build/checks-lightweight app/src/io/minclash/app/RuntimeTaskStatus.java tests/RuntimeTaskCheck.java
java -cp build/checks-lightweight io.minclash.app.RuntimeTaskCheck build/split-test/task-replies.txt
```

复跑第 9 节阶段 2 与阶段 5 命令，追加 RuntimeTaskCheck，8 项构建、33 项分层、10 个 JVM 检查、APK 签名和内置包一致性均通过。第 10 节原手机文件测试与 6 项 PID 检查通过。临时目录已清理。外层测试包 SHA-256 为 4d8073ebbb41e9ea3691903611f4689fd675f343b1358da63145ce43f1b3a296，运行包摘要不变。

本轮未安装 APK、启动内核、更换真实模块或修改网络。Java 传输接口未接正式安装入口。当前只验证了 NX769J 上发起 su 正常退出和回执通道关闭，不代表所有 Root 管理器强制终止进程组后仍能运行。下一步需接入常驻服务和开机恢复、验证真实网络会话及保护、验证 App 重开后的任务查询。继续保留隔离构建限制。

## 13. 隔离系统的迁移、会话切换与设置入口

本轮推进第 3 至 5 阶段的基础实现。第 7 节的综合验收仍保留未勾选。默认构建、正式版本号和管理器安装流程不变。测试包的 customize.sh 仍拒绝刷入。

### 第 3 阶段

split_package.py 将 paths.sh、session.sh 和独立 service.sh 放入测试包。原临时目录只允许文件任务。新增环境面向一次性隔离 Android 系统，使用管理器的 active 和 pending 路径，需要 Root 私有的 .split-lab 标识。标识只用于显式启用，环境隔离由外部测试工具提供。不得在日用手机上创建标识。

隔离夹具负责提供已认证的待生效包和模拟管理器切换。deploy.sh prepare 从旧模块核对并准备 A/B，新装允许无 A。service.sh 在开机执行早期保护、takeover、boot，并巡检未确认的切换。首次使用允许导入配置、校验和启动。App 助手使用共享更新锁，原生热重载继续按管理器目录识别禁用和删除。

### 第 4 阶段

准备任务可在隔离系统内保留当前连接。独立任务支持 apply、cancel 和 restore。session.sh 在更新锁内核对运行文件、配置、保护策略、开机标识和旧会话。先建立保护，再切换。启动子进程关闭任务锁和更新锁。确认条件包括实际可执行路径、控制器 HTTP 响应、TUN 路由和保护状态。等待网络期间释放更新锁。常驻巡检可重新确认候选，跨开机中断按自启意图尝试恢复。热点开启时保留候选并沿用原版。

### 第 5 阶段

仅分层测试 APK 且设备报告隔离标识时显示「管理运行组件」。SplitActions 复用 ModuleUpdatePlan，按状态提供准备、重试、取消、立即应用、准备回退和修复。提交前复查状态，保存任务编号，回执丢失后只查询。重开设置可手动查询上次任务。文件任务完成后仍需查看实际运行状态。修复要求存在可校验的恢复副本，不覆盖损坏或未知的安装。

### 本轮检查和剩余工作

- 主机执行第 2 阶段的 --split-test 构建、test_split.py，以及 ModuleUpdatePlanCheck、ModuleStatusCheck、RuntimeTaskCheck 和 SplitPayloadCheck。隔离 APK 构建及 v3 调试签名通过，33 项 Python 检查和 4 个 JVM 入口通过。
- Git Bash 执行 bash tests/split-dispatch-check.sh 和 bash tests/split-session-check.sh。后者使用真实状态脚本和模拟服务，覆盖运行中切换、候选启动失败后的回退、等待网络后重新确认。未使用真实 TUN。
- 仍需接入真实管理器暂存与取消、旧版和 SKRoot 全路径、卸载清理，完善模式与选点恢复、严格 DNS 和双栈出口验证、热点切换、配置并发及进程中断覆盖。未验证实际设备的开机、保护、App 重开查询和管理器兼容性。按第 8 节逐项验收后才能考虑默认构建。

## 14. 管理器迁移、会话恢复和任务进度

本节更新第 13 节。普通系统仍拒绝刷入测试包，默认构建没有切换。使用单独的隔离系统，Root 标识本身不提供隔离。

### 第 3 阶段

- App 的 BundledModule 和管理器的 customize.sh 都检查隔离环境。仅允许同 ID 的 modules_update 暂存。检查架构、TUN、工具、旧文件、配置、保护助手和候选组件。App 提交后核对安装标识、最新准备记录与目标摘要。
- 从本地 release-4.5.6、4.5.7、4.5.9 的 Rust 单内核包逐文件比对。1.3.0、1.3.1 和 1.3.2 只有 module.prop 与 bin/meow 不同。split_package.py 为修订 42、43、44 分别生成原包与适配后的恢复清单。混装、Go、双内核与未知旧版不自动迁移。
- 取消暂存由原 Root 管理器执行。App 重新读取待生效目录，不直接删除该目录。新一次准备替换 latest-install，旧准备记录不能再接管。uninstall.sh 要求真正的删除标记、无待生效目录及匹配的安装身份，停止服务并处理保护后才清理自有版本，保留用户配置。
- SKRoot 使用已核验的内层组件、独立目录和原有自启入口，拒绝管理器目录及悬空链接冲突。独立模式不提供早期保护。

### 第 4 阶段

- build.py 为隔离安装包单独编译 SessionCheck.java 和 ControlResponse.java。文件测试夹具没有可运行的辅助 DEX，不能走管理器安装。即时切换前保存可见手选组，确认前按同组有效成员恢复，并复查模式和内核会话。自动组和隐藏组不改动。停止后再启动沿用内核自身的选点持久化。
- 有策略时通过原生助手核对防火墙、应用绑定、内核策略摘要和私人 DNS 冲突。巡检不在切换期间重复设置 HOLD。热点开启时禁用即时切换，允许在下次启动时应用并检查共享状态。实际流量与防泄漏仍须真机验证。

### 第 5 阶段

- 设置页轮询未完成任务，区分切换、验证、恢复及终态。提交前保存任务编号，未确认时仅允许查询。连续三次查询失败后保留手动入口。手动核对尚无首条回执的任务时，先拿任务锁再封存编号，禁止迟到的工作进程启动。首次安装失败且没有已确认版本时，允许显式重试相同的内置组件。

### 主机记录与下一步

- 第 2 阶段 --split-test 构建、APK v3 调试签名、内置包一致性通过。外层 ZIP SHA-256 为 3aed8bee60d4d19f81a37d28b12ffff1b96d98e9e868444b2b90f61b81db93f6。三份历史 ZIP 均与原始清单、适配后清单逐文件匹配。
- python -m unittest discover -s tests -p test_build.py 通过 8 项，test_split.py 通过 34 项。按第 9 节 JVM 命令补入 experiments/lightweight/SessionCheck.java，运行 ModuleUpdatePlanCheck、ModuleStatusCheck、RuntimeTaskCheck、SplitPayloadCheck、SessionCheckTest、ModuleReleaseNotesCheck、LiveRoutingCheck、LiveConnectionsCheck，8 个入口通过。
- Git Bash 运行 tests/split-session-check.sh 和 tests/split-dispatch-check.sh 通过。bash -n 检查分层脚本、android-split-files.sh 和 skroot_install.sh 通过。git diff --check 通过。
- 未操作设备。新增取消后旧目录重新出现的 Android 夹具尚未运行。下一轮先验证隔离环境的实际管理器路径、安装权限与取消、SKRoot、开机接管及卸载，再验证辅助 DEX、双栈和严格 DNS 流量、热点、配置并发、故障中断、App 重开与两次连续更新。第 7 节综合验收未勾选。

## 15. NX769J 隔离验收（2026-12-18）

- tests/android-split-files.py 和 --tasks 使用 1.3.2 发行包通过。含取消后旧目录拒绝接管、新装、文件事务、6 项 PID、并发与中断。RuntimeTaskCheck 解析 68 条回执通过。
- 临时 unshare -m -n 隔离 /data/adb，使用 build/split-test 实际外层包模拟管理器暂存与接管，session.dex 加载、无回执核对、取消候选回到 stable 通过。未实际刷入、重启或安装 APK。
- android_module_trial.py 使用 1.3.2 基线，SKRoot no-go、no-go、protection-no-go 通过。early-no-go 至 SOCKS5 切网通过，旧探针缺 udp6-unavailable。用仓库 tun_probe.rs 无优化交叉编译替换后，重跑 early-no-go warm-no-go 在 adb push 120 秒超时。见 build/split-test/net.log 和 switch.log。下次从这两项继续，随后验收真实分层切换、管理器、开机和 App。基线不能替代分层验收。

## 16. NX769J 切网基线复验（2026-12-20）

**1.3.2 单内核包的两项切网测试通过。分层运行组件的实机切换仍待验证。** 第 15 节的 `adb push` 超时本次未复现，未修改传输超时或测试断言。两项串行执行，进程退出码为 0，结束时设备保护策略文件摘要检查通过。未刷入模块、安装 APK 或重启设备。

### 复跑条件和命令

在 MinClash 根目录使用 PowerShell。先核对设备，只在获准运行 Root 隔离测试的设备上执行。需要支持 `unshare -m -n` 的系统、原始发行包、测试配置及两个 Android CLI 探针。以下为本次本地路径，`build/` 下的文件需另行准备。

```powershell
adb devices -l
$serial = '<设备序列号>'
python experiments/rust-core/android_module_trial.py `
    --serial $serial `
    --module dist/release-4.5.9/MinClash-Root-arm64-v1.3.2-rust.zip `
    --probe build/split-test/tun_probe `
    --dns-probe build/recovery40/rust_root_tun_dns `
    --profile build/split-test/trial.yaml early-no-go warm-no-go
if ($LASTEXITCODE -ne 0) { throw '切网基线未通过，请核对最后一条 PASS 和退出原因' }
```

| 输入 | 本次 SHA-256 |
| --- | --- |
| 1.3.2 发行 ZIP | `9ebe6e188d81cc77d26321fc07482bf987e01788f67569f88e8e6e62da9b74e9` |
| [tun_probe](../experiments/rust-core/examples/tun_probe.rs) 编译产物 | `3fb7ba27a1c7bcdc2d0c5a8daf49614ea4c8f9a519481942868b6f4a6b7167e9` |
| [DNS 探针](../tests/rust_root_tun_dns.rs) 编译产物 | `076fad0c3a8212551732de80009cf014948c72e1d162c539002123adb850b503` |
| trial.yaml | `7c9730254a0e80b7cf3b20ef41cdd7aced3839f7754b0d427adcf63afd416817` |

### 第 4 阶段验证记录

- [x] 两种模式均通过 [TUN 检查](../tests/rust-root-tun-check.sh) 的最终拆除断言。切换出口前后均有 HTTP 载荷经 SOCKS5 到达。双栈无路由时直连 UDP 明确报错，路由恢复后双栈流量、代理和 DNS 恢复。单独丢失 IPv6 时 IPv4 代理和原 TUN 会话保留。
- [x] `early-no-go` 的模拟热点进入 `active_ipv4`。IPv4 UDP/TCP DNS 成功，IPv6 DNS 探针失败且防火墙拒绝计数增加，符合无 NAT66 时的预期。未覆盖双栈热点 DNS。
- [x] `warm-no-go` 验证 Rust 自动恢复后沿用已保存的 UID 规则并恢复 SOCKS5 流量。保存 TCP keepalive 和 WebRTC 规则时会话保持。此模式在拆除后退出，未覆盖下次启动后的规则生效。

### 下一项验收：分层运行组件切换

[基线工具](../experiments/rust-core/android_module_trial.py) 按旧包文件清单验包，直接调用旧版 control.sh。分层验证需要另建隔离夹具，使用实际引导、session.dex 和两个身份可区分的运行组件。保留旧包校验及隔离门禁。先确认挂载和网络命名空间均与宿主隔离，整个 /data/adb 映射至测试目录，再在隔离副本内启用测试入口。无法确认隔离时停止。

按 [会话脚本](../experiments/lightweight/session.sh) 核对下表。每次保留事务编号、组件身份、启动标识、前后 core_session、进程可执行文件路径和流量探测结果。任务回执 done 仅表明任务结束。

| 待测情形 | 通过条件 |
| --- | --- |
| A 运行时立即应用 B | 准备期间 A 会话不变。切换后 confirmed、good=B、previous=A，进程来自 B，手选组、模式、双栈、代理和 DNS 均复核通过 |
| 停止时准备 B | prepared 期间不创建 TUN，手动启动后才验证 B。取消后仍可启动 A |
| B 等待网络 | 保持 verifying 和 offline，good 仍为 A。恢复出口后由 watch 核验同一候选，再确认 B |
| B 启动失败或验证中断 | 恢复后检查 rollback、good=A、failed=B 和用户最新启停意图。两版均不可用时进入 repair。重复恢复不产生第二个守护进程 |
| 连续两次更新 | 每次都核对引导摘要、管理器待更新目录和系统启动标识未变，并分别记录 TUN 重连次数 |

## 17. NX769J 分层迁移与更新（2026-12-20）

### 实际 KernelSU 迁移

- 在专用 NX769J（Android API 36）上保留原应用，另装调试签名的 MinClash Lab（`io.minclash.lab`）。两个应用有独立的偏好和权限，共用同一套 Root 服务。首次运行需要单独授予 Lab Root。没有导入原应用的订阅或私有数据。
- 原模块为 1.2.9（修订 40）。以 release-4.5.5 发行包为基准，逐项验证 17 个运行文件。相对 1.3.2 除内核和模块描述外还要单独核验 hotspot.sh。修订 41 仍未列入白名单。
- 使用真实 `ksud module install` 暂存同 ID 包，复查发现 KernelSU 在重启前会更新活动目录的 module.prop，且安装完成后删除 customize.sh。App 在旧脚本仍在运行时读已核验恢复副本的版本。替换暂存时复核恢复副本及全部活动文件。安装阶段仍校验 customize.sh，接管时仅允许缺少已消费的安装脚本和载荷。
- 覆盖暂存后原服务 PID 与会话未变化。一次重启后，未手动打开 App，观察到 prepared → confirmed，运行修订 44，上一版 40。内核来自已选版本目录，双栈 TUN 和控制器就绪，待更新目录消失。配置、模式和保护策略摘要与重启前一致。实际设备未开启严格 DNS。
- 引导脚本的锁修复另走了一次管理器维护流程。同协议且原始载荷匹配时，校验已安装身份、准备记录、当前及上一版，复用原安装标识，不改运行事务。此流程不用于日常运行组件更新。

### 隔离网络中的真实 TUN

在项目根目录准备第 16 节的探针、配置和发行包，另需 `dist/release-4.5.5/MinClash-Root-arm64-v1.2.9-rust.zip`。复跑第 9 节的分层构建后，按需选择下列测试。测试要求 Root ADB 与独立挂载和网络命名空间。不要与刷入、重启或修改宿主配置同时进行。

```powershell
python -B tests/android-split-live.py --serial $serial
python -B tests/android-split-live.py --serial $serial --protection
python -B tests/android-split-live.py --serial $serial --skroot
python -B tests/android-split-live.py --serial $serial --interrupt
python -B tests/android-split-live.py --serial $serial --migration
```

| 入口 | 实测结果 |
| --- | --- |
| 默认 | 1.2.9 在线准备、重复暂存、首次接管、引导修复、连续两次即时更新、手选组与模式、停止时准备与取消、下次启动回退、离线恢复、启动失败回退、配置互斥和卸载保留配置通过。核对进程实际路径、双栈 TCP/UDP、DNS 和 SOCKS5 载荷。两次更新使用不同脚本摘要和相同内核版本 |
| `--protection` | 保护策略触发重启后能继续收包。切换和故障回退期间循环探测真实 UID，两个地址族的禁止直连计数均未增加。另测停止 TUN、恢复保护、原生热重载、严格 DNS 代理、直连拒绝、代理离线及系统解析阻断。严格 DNS 未与每个切换故障点组合 |
| `--migration` | 从 1.3.2 开始，暂存后启用 UID 保护并关闭自启。损坏隔离候选执行权限，验证早期阻断、接管回退、自启关闭时不启动，重新启用后受保护请求通过 SOCKS5，双栈直连及 DNS 恢复 |
| `--interrupt` | 分别在 switching、restoring、verifying 终止已核对网络及挂载命名空间、事务编号的临时工作进程。中断回执可查询。前两者恢复上一版，验证中的健康候选被接管。两次执行 watch 后流量正常 |
| `--skroot` | 使用实际内层 ZIP 和 Android 系统命令，覆盖冲突、校验、更新、自启、保护限制、切网、热重载与移除保留配置。未在真实 SKRoot 管理器上测试 |

已修复三个实测问题。停止检查改查当前网络命名空间，避免误读宿主 sysfs。SessionCheck 不再向 LocalSocket 写空 GET 请求体。策略变更及原生热重载由父进程持有共享锁，子进程关闭锁描述符，防止新守护进程长期占锁。

### App 与设备最终状态

- 引导维护单独重启一次。两次真实开机后恢复了相同的运行组件和原配置。引导为 1.3.3-test（修订 45），运行 1.3.2（修订 44），可回退至修订 40。修订 45 为测试编号，没有发布。
- 实机在 KernelSU 单独授权 Lab 后，从设置 → 内核与模块 → 管理运行组件准备回退。强制停止 Lab，冷启动后查询上次任务，正确显示运行 44、候选 40。取消后回到 stable，无候选，无管理器待更新，核心会话与原 PID 不变。用户手动选择的规则模式保持不变。原应用保留，实测检查时处于停止状态。
- 调试 APK 位于 `build/split-test/MinClash.apk`，SHA-256 为 `ca50805e884d6b309df281cb6ff3534dfd467dd76d22467c529e191d8dbd7893`。同目录外层 ZIP 为 `9acf2d09c11d1cf8b74251b262555e399979d883c9119eeb17447ae79affbe5c`。内层运行包为 `01496d594adc4c08a865cca2dd0c9bfc24faa6ce006d91aa001c85e29272f983`。

### 实际 Wi-Fi 连通性

按用户要求不切蜂窝网络，不改变规则模式。以下请求绑定 wlan0，只测实际 Wi-Fi 出口。加密 DNS 的 A 与 AAAA 查询均返回 Status 0。百度 IPv4 HTTPS HEAD 返回 200，首次响应约 412 ms。两个公共 DNS 地址和一个网站的 IPv6 HTTPS 请求均在约 4 秒超时。接口有两个就绪的全局地址和默认路由，两个 IPv6 回显请求发出后未收到响应，接口的无路由和丢弃计数未增加。尚不能定位根因。真实 Wi-Fi IPv6 保留为未通过，不以隔离双栈测试代替。

### 回归与发布边界

- 第 9 节构建及内置包一致性、APK v3 验签通过。test_build.py 8 项、test_split.py 35 项通过，含 1.2.9、1.3.0、1.3.1、1.3.2 四份发行 ZIP 的原始及适配清单逐文件比对。第 9 节的 9 个 JVM 入口加 RuntimeTaskCheck、SessionCheckTest 共 11 个入口通过。第 10、12 节的文件及独立任务检查通过，包括 6 项 PID 和 69 条回执解析。
- Git Bash 执行 split-session、split-dispatch、profile-replacement、runtime-recovery、boot-uplink、rust-handoff、protection-lifecycle、hotspot-sharing 对应的 `tests/*-check.sh` 通过。保护与独立模式的隔离验收在增加同协议引导维护路径前完成，最终维护包另跑默认、进程中断与真实接管。
- 未做真实断电、真实 Wi-Fi 与蜂窝切换、真实热点客户端、不同管理器原生取消与卸载、发行签名原位升级和不同机型的完整回归。保留 `--split-test` 和专用系统标记，不切换默认构建，不提交、上传或发布。

第 7 节未完成项保留未勾选。真实管理器迁移与隔离故障测试分别记录。

## 18. Wi-Fi IPv6 对照与最终测试包复验（2026-12-20）

### IPv6 在服务停止时仍超时

NX769J 保持同一 Wi-Fi 和规则模式。固定目标 IP 并保留 HTTPS 主机名，绕过域名解析。停止后确认状态为 stopped、minclash0 消失、策略路由不再查表 20882。测试结束后恢复服务。

| 绑定 wlan0 的请求 | 运行中 | 停止后 | 恢复后 |
| --- | --- | --- | --- |
| dns.alidns.com（223.5.5.5） | HTTP 404 | HTTP 404 | HTTP 404 |
| dns.alidns.com（2400:3200::1） | TCP 超时 | TCP 超时 | TCP 超时 |
| www.baidu.com（2409:8c20:6:1794:0:ff:b080:87f0） | TCP 超时 | TCP 超时 | TCP 超时 |

IPv4 的 HEAD 请求收到 404，说明 TCP 和 TLS 已成功。IPv6 的 curl 返回 28，连接未建立。路由器邻居可达，两个全局源地址分别绑定测试都超时。对 2400:3200::1 的抓包在运行和停止两轮各看到 wlan0 发出 2 个 SYN，均未看到 SYN-ACK。只记录计数。经 minclash0 复测也出现相同的双栈差异。

当前证据指向手机 Wi-Fi 出口或上游路径，无法区分手机网络栈、接入点及运营商。保留 IPv6 和现有保护策略。下一步可用另一台设备在同一 Wi-Fi 复测，或让本机接入已知 IPv6 正常的 Wi-Fi。未使用蜂窝流量。恢复后配置、模式与保护文件摘要一致，运行修订 44、stable、控制器就绪，双栈 TUN 均已启动。

[只读探测脚本](../tests/wifi-ipv6-check.sh) 复测上表的阿里 DNS 两行。以下 PowerShell 命令适用于已有 Root shell 的测试机。脚本不切换网络或服务，退出码 0 表示两个请求均成功，1 表示探测失败，2 表示缺少前置条件。

```powershell
adb -s $serial shell -T ((Get-Content -Raw -Encoding UTF8 tests/wifi-ipv6-check.sh) -replace '\r','')
```

### 隔离验收

使用第 17 节的最终测试包，按前文准备好测试依赖后分别执行下列命令。四项通过。

```powershell
python -B tests/android-split-live.py --serial $serial --client
python -B tests/android-split-live.py --serial $serial --recovery
python -B tests/android-split-live.py --serial $serial --protection
python -B tests/android-split-live.py --serial $serial --skroot
```

- `--client` 从编译后的 Java 类导出客户端脚本，在未迁移 1.2.9、已暂存但旧代码仍运行、引导 45 配运行 44 三种环境测试。状态、导入与校验、测速、模式、进程身份和内存、通知心跳与状态、启停均通过。原生及回退热重载保留 PID。模式切换只发生在隔离环境。
- `--recovery` 覆盖模块禁用、离线验证时模拟启动标识变化、自启关闭时保持停止、开启时回退。两版均无法执行时进入修复状态，拒绝启动和无效恢复。修复可用版本的文件权限后，显式恢复并启动，双栈流量通过。
- `--protection` 复验切换、回退、阻断、策略恢复及严格 DNS，代理失败时无明文或系统解析回退。`--skroot` 复验独立安装、更新、双栈通信、热重载及移除后保留配置。
- 主机复验 test_build.py 8 项、test_split.py 35 项、JVM 11 个入口通过。ModuleStatusCheck 新增首次失败重试、恢复可用版本、待重启限制和摘要不匹配判断。真实断电、系统通知显示和损坏状态下的界面操作仍需单独验收。


## 2026-12-20 · NX769J 隔离引导维护与守护恢复

- 轻量入口拒绝旧内核选择和直接 run，分层状态固定使用 Rust DNS 后端。原版独立安装路径保留。运行包 SHA-256 仍为 01496d594adc4c08a865cca2dd0c9bfc24faa6ce006d91aa001c85e29272f983。引导包为 1a20c110cc75bc29b0e16c493ab38b4f4ecbbf9d4bde9ff51ce4a16ea1453575。
- service.sh 复用原有 3 秒循环，用本次开机标识、PID 和启动时间检查守护进程。session.sh 在更新锁内确认状态，清理残留后启动已选运行包，失败退避。手动停止优先，本次开机不再恢复，下一次重启按自启开关执行。恢复可能中断已有连接。
- python -B build.py --split-test dist/release-4.5.9/MinClash-Root-arm64-v1.3.2-rust.zip 构建通过。Git Bash 执行 tests/split-session-check.sh 和 tests/split-dispatch-check.sh 通过。python -B -m unittest discover -s tests -p test_split.py 通过 35 项。
- KernelSU 原位维护后真实重启，无手动打开 App。守护、内核、Lab 进程启动时间依次为 1496、1713、2150 个时钟节拍。强停 io.minclash.lab，守护 8727 和内核 10122 保持。对 8727 发送 SIGKILL，7 秒后检查守护 20457、内核 20587、双栈 TUN、控制器均就绪。
- 手动 stop 16 秒后仍为 stopped，两个 PID 文件均不存在。手动 start 后双栈恢复，重开 Lab 后 PID 23859 和 23946 保持，/version 返回 HTTP 200。配置摘要未变。没有测量长期电耗、深度休眠或引导 service.sh 自身被杀。仅限隔离测试，未发布。
