# ThBox 项目复核与 sing-box 1.14.12 升级评估

2026-12-29 · Android 分支 `beta/1.7.1` · `fcc6a7a` · `1.7.1-beta.3`（53）

**建议先发 Preview，验证后再进入正式版。** 从当前核心升级有明确的 Android WireGuard、长时间运行、网络切换和分流正确性收益。最需要在发布前确认的是自定义规则能否加载、真实 VPN 切网能否恢复，以及定制核心的统计和控制功能。没有依据承诺所有协议提速或功耗下降。

这份评估以当前分支为准。正式版 1.7.0 使用更早的核心，不能用本次差异代替从正式版升级的全部变更。12 月 25 日报告针对 beta.2，后续提交已处理测速收尾、IPv6 地址族排序、STUN 成功位、外置 Naive 导出和离线 gomobile 初始化等问题。以下仅列本次仍有依据的发现。路径简写 `S` 表示 `app/src/main/java/io/nekohasekai/sagernet`。

## 一、客户端问题与改进顺序

以下为源码路径判断。P1 表示建议优先解决的连接或状态正确性问题，P2 表示限定条件下的可靠性问题，P3 表示体验或维护问题。未把可能的后果当作已发生的设备故障。

### P1 · 订阅强制解析可能使 TUIC 节点失去原域名

`S/group/RawUpdater.kt:107` 在订阅开启强制解析时改写地址。`S/group/GroupUpdater.kt:52–65,86–113` 对部分 TLS 类型保留原域名，缺少独立继承 AbstractBean 的 TuicBean。TUIC 分享链接允许省略 SNI，`S/fmt/tuic/TuicFmt.kt:35–37,75–86` 仅在其非空时写出 `tls.server_name`。核心 `protocol/tuic/outbound.go:50–53` 和 `common/tls/std_client.go:118–126` 此时使用服务器地址。

当原地址是域名、未显式填 SNI，且证书只覆盖域名时，解析后客户端会使用 IP 作为校验名称，可能无法连接。Clash 入口显式带 `ip` 时已有单独的保留分支（`RawUpdater.kt:676–681`），不能据此认为其他入口也已处理。

- 在地址写回前为 TUIC 保存原域名，保留显式 SNI 和 `disable_sni` 语义。优先共用同一个地址改写函数。
- 给 `GroupUpdaterAddressSelectionTest` 增加 TUIC 分享链接和 Clash 无 `ip` 两个入口，断言改写后的 server 为 IP、校验名称仍为原域名、显式名称不被覆盖。分别覆盖 A、AAAA 和仅 IPv6 无匹配结果。

### P1 · 连接中停止可能短暂重报已连接

`S/bg/BaseService.kt:315–328,490–509` 先发布 Stopping 再取消并等待启动任务。IO 线程执行的 `S/bg/proto/ProxyInstance.kt:32–38` 和 `BoxInstance.kt:215` 包含同步 `box.start()`。若停止发生在同步调用期间，返回后仍可发布 Connected 并进入 lateInit。状态通过 `BaseService.kt:94–99` 通知界面，重复停止保护也依赖该值。最终清理仍可能正常完成。

- 把状态转换串行化，在同一临界区校验当前启动代次、任务状态及 Connecting 状态，再提交 Connected。仅在转换成功后进入 lateInit。单独加一次取消检查仍有检查与写入间的竞态。
- 用可阻塞的启动替身固定时序，发出停止或重启，再释放启动。断言 Stopping 后没有旧任务的 Connected、只清理一次、后续重启可用。

### P2 · 跨进程回调表可能持续保留旧代理

`S/ui/MainActivity.kt:487,492` 每次前后台切换通过 `S/bg/SagerConnection.kt:98–102` 重新注册。生成的 AIDL 代码 `ISagerNetService.java:122,132` 对每次注册与注销调用 asInterface，远程分支 `ISagerNetServiceCallback.java:44–53` 重新包装同一个 Binder。`S/bg/BaseService.kt:104–123,144–147,267` 以包装对象为键，因此同一远端可能多次新增键，注销也可能无法移除旧键。服务销毁才整表清空。这里能推断的是旧条目滞留，未确认重复广播。

- 统一用 `cb.asBinder()` 标识注册、更新、死亡、注销和 `S/bg/proto/TrafficLooper.kt:141` 的查询，或使用 RemoteCallbackList 的 cookie 管理可更新的身份。注册失败应回滚。
- 测试同一个远端 Binder 的多个代理实例，切换前后台 100 次仍只有一个有效身份，解绑或进程死亡后归零。仅用本地 Stub 无法覆盖。

### P2 · 服务绑定立即失败仍需等 20 秒

`S/bg/SagerConnection.kt:145–155` 在 bindService 返回 false 时调用默认空实现 onServiceDisconnected。`S/bg/ServiceStopper.kt:21–29,63–68` 的两处等待只处理连接成功和 Binder 死亡，无法在此路径完成。备份、恢复和清空流量会等到超时或外部取消（`S/ui/BackupFragment.kt:102,279`、`S/ui/ConfigurationFragment.kt:460`）。

将两段等待提取为一个辅助函数，在绑定返回失败或连接建立前断开时立即以明确异常结束，保留真正无响应时的超时。模拟 bindService 返回 false，断言不进入维护块、不修改数据且无需推进 20 秒的测试时钟。

### P3 · 强制解析进度分母不准确

`S/group/GroupUpdater.kt:42–72` 以全部节点计算最大值，却跳过 Naive 和已有 IP 的节点。`S/ui/GroupFragment.kt:485–493` 直接展示该分母。另一个问题是并发的 progress++ 由委托拆成 get 和 set（`S/ktx/Utils.kt:350–351`），可能丢失增量。过滤出实际待查列表后再计数，使用 incrementAndGet，零任务直接完成。混合 8 个 IP 和 2 个域名时应显示 2/2。此问题影响进度显示，不能据此判断订阅数据丢失。

## 二、相对 1.14.9 的核心收益

依据 SagerNet/sing-box 官方 Git 标签及提交源码。下列日期是标签指向的提交日期。以 `git log v1.14.9..v1.14.12` 可复核 91 个提交。实际可用范围由 `libcore/box_include.go` 的注册表和 `libcore/build.sh` 的编译标签决定。

| 版本与提交 | 对当前客户端的意义 | 适用边界与验收 |
|---|---|---|
| 1.14.10 · 12 月 18 日 · `b66874723` | 系统栈 TCP NAT 会话释放、TUN TCP 清理及 NAT 端口耗尽恢复，修复关闭连接计时器和停止实例被保留的问题（`f7e825881`、`9ab15aa20`、`fedf2db21`、`c549feb93`、`402569b6f`） | 分开测系统栈与 gVisor。重复连接、启停、空闲后比较内存和文件描述符，观察能否建立新连接 |
| 1.14.10 | WireGuard 绑定失败后恢复、切网重试，Tailscale 入站 UDP 清理和发送队列满时的停机处理（`4a332308a`、`bd40865db`、`dcd228151`、`e57ec9b9f`） | 测 Wi-Fi 与蜂窝切换、离线恢复、传输中停止。身份目录初始化不能证明真实组网可用 |
| 1.14.11 · 12 月 23 日 · `dd41fd809` | **Android WireGuard 重点修复**。非系统模式延至 post-start 建立绑定，避免数据流回 TUN（`eed15eaa5`）。WS 未显式指定 Host 时回退到 TLS server name（`9ec0aff35`） | WireGuard 重点测纯 IP peer，另测域名 peer。WS 覆盖 IP 服务器 + SNI、显式 Host 和无 TLS，已有显式 Host 优先 |
| 1.14.11 | FakeIP 对 HTTPS/SVCB 返回成功空答，调整 HTTPS 地址提示和反向映射，改进 EDNS0 keepalive 缓存及复用 DNS 连接空闲处理（`98d6c0053`、`5a7162f03`、`d649db13f`、`e996c9b79`） | `S/fmt/ConfigBuilderDns.kt:182–196` 已将默认 FakeIP 限于 A/AAAA。保留此策略，更新旧注释。自定义 DNS 规则更容易触及变化，复测 CDN 分流 |
| 1.14.12 · 12 月 28 日 · `68c269c0f` | 修复 QUIC BBR 吞吐异常（`297a9d4ef`），改善 QUIC 客户端识别（`dd2b8450e`） | 重点测实际使用 BBR 的 Hysteria2 和 TUIC。TUIC 默认 cubic（`TuicBean.java:46` 附近），Hysteria2 也可能走 Brutal。固定设备、服务器、网络及拥塞算法后比较吞吐中位数与重连耗时 |
| 1.14.12 | 统一去除匹配域名末尾的点，修正纯 IP 规则集按源 IP 匹配时的 DNS 启动校验、URLTest 组跳过间隔、无主机名 DERP 空查询（`41d2ee50e`、`ea5f66a19`、`f7f915d51`、`0c61bcfc0`） | 测带尾点域名、依赖尾点的自定义正则及源 IP 规则。URLTest 是核心自动选择组，和应用手动批量测速分开验收 |
| 1.14.12 | Clash API WebSocket 来源校验更新（`94bd31257`） | 实测内置 Yacd 的流量图和连接列表，并回归用户配置的面板地址。检查实际允许的来源 |

上游 Windows TUN、桌面客户端、Naive **入站**和 Tailscale SSH 的改动不计入本应用的常规收益。ThBox 注册 Naive 出站，另有独立外置插件，编译标签含 `ts_omit_ssh`。上游移除 CCM/OCM 服务，当前 `libcore/box_include.go:129–133` 的服务注册表原本为空。

## 三、升级时具体改什么

1. **保留 fork。** 当前 gitlink 为 `54401faedd1ea1bb8316ae75a9105cc785a68f56`，相对 `v1.14.9`（`45705f2fd`）多 6 个提交，净变更 11 个文件。以官方 `v1.14.12`（`68c269c0f816ab3740a29f8531ba544e56694506`）建立 fork 候选分支，例如 `1.14.12-neko`，移植并复核净差异。保留 boxapi 和 RoutedFlow 统计、nekoutils 与本地规则集回调、RegisterPlatformInterface、DoNotSelectInterface、selector 与 VLESS mux 定制。`experimental/libbox/pidfd_android.go` 在目标上游已存在，检查保留即可。不要重复添加，也不要直接将父仓库指向官方裸标签。
2. **固定真实构建来源。** 确保 fork 提交可由 CI 拉取后，更新父仓库 `sing-box` gitlink 和 `.gitmodules:4` 分支提示，同时改 `buildScript/lib/core/version.txt` 为 `1.14.12`。`buildScript/lib/core/get_source.sh:12–29` 按 gitlink 检出，`libcore/build.sh:26–31` 从文本文件注入版本。只改文本会让界面及 User-Agent 显示错误版本。现有 Preview/Release 缓存键包含 gitlink，无须手工改缓存键。
3. **同步 Go 依赖。** 保留 `libcore/go.mod` 里的本地 replace，在已移植的源码旁运行 `go mod tidy`，提交 `go.mod` 与 `go.sum`。本次实算直接变化包括 sing → `7151e5119da6`、sing-tun → `09853d2cb194`、tailscale → `4fb5ace8dccd`，同时更新 sing-quic → `bde8d2c8158b`、wireguard-go → `e688beddfd07` 等传递依赖。QUIC 修复落在 sing-quic，直接依赖 quic-go 仍为 `v0.61.0-sing-box-mod.16`。
4. **工具链独立决策。** 模块最低版本仍为 Go 1.26.0。上游工作流调整到 1.26.12（`dd137b2c1`），可单独评估将 `.github/workflows/preview.yml:38,70` 和 `release.yml:79,111` 的 1.26.5 同步到该补丁版。固定的 `libcore/gomobile/go.mod` 依赖 `gotypesalias=0`，本次保留 1.26.x。无需为这个补丁升级直接改 Android minSdk、Room 数据库或新增协议设置。
5. **验证最终 JSON。** 1.14.10 的 `0504d723e` 使 `option/rule_action.go:212,251,277` 的路由与 DNS 的 `route-options` 及 `reject` 动作拒绝未知字段。覆盖完整自定义配置、全局与单节点 JSON 合并（`S/fmt/ConfigBuilder.kt:677–680`），特别注意测速模式会跳过全局配置。用与 `libcore/box.go:121` 相同的解析器校验最终结果，向用户返回规则位置与字段名，保留原配置供编辑，避免静默删字段。把正反例加入 `libcore/config_check_test.go` 和 Kotlin 配置夹具。
6. **重新构建并检查版本。** 执行项目的 `./run lib core` 和 Preview 流程，用新 AAR 重新编译应用，核对关于页的核心版本、标签及端点统计，更新 README、docs 索引和发布记录。建议 CI 在构建前对比 fork 所基于的上游标签与 version.txt，防止两处漂移。

## 四、复核记录与发布条件

### 当前分支

- JDK 17 执行 `./gradlew --offline app:testOssDebugUnitTest app:lintOssRelease` 成功。55 份测试报告共 258 项，0 失败、0 错误、0 跳过。该轮使用工作区现有 AAR。
- 离线 Lint 为 0 错误、82 个警告。45 个 ObsoleteSdkInt 可按最低 API 29 清理。优先处理 `S/widget/StatsBar.kt:81,84` 在 onLayout 中反复创建的 Rect 和 RectF，以及 `moe/matsuri/nb4a/utils/KotlinUtil.kt:53–55` 的数字格式化区域设置。离线结果不能反映全部在线依赖更新提示。
- 建议为使用中的核心维护小型兼容性样例，按实际编译标签测试。以匹配结果、启动结果和退出后的状态作为断言，避免只比较 JSON 文本。

### 临时升级验证

在隔离目录获取官方标签，将 `git diff --binary v1.14.9 54401faed` 生成的净补丁用 `git apply --check` 和 `git apply` 应用于 1.14.12，无文本冲突。保留原项目的 libneko 和 gomobile 版本，复制 libcore 后运行 `go mod tidy`，go.mod 增 14 行、删 21 行，go.sum 增 28 行、删 48 行。使用本机 Go 1.26.11，与 CI 固定的 1.26.5 有差异。

| 验证项 | 当前 1.14.9 定制版 | 1.14.12 加同一组定制 |
|---|---|---|
| 按项目标签执行 Go 测试，含 `-race -count=1` | 通过 | 通过 |
| 本次 Kotlin 生成的 11 份启动配置及 7 份 Tailscale 配置 | 通过 | 通过 |
| 精确规则 `example.com` 匹配 `EXAMPLE.com.` | 未命中 | 命中 |
| 将 HTTPS（65）及 SVCB（64）直接交给 FakeIP | 两者均报错 | 两者均返回 NOERROR，答案数为 0 |
| 合法 `reject` 动作含 `no_drop: true` | 通过 | 通过 |
| 在上述动作或含 `udp_connect: true` 的 `route-options` 中加 `typo_field: true` | 两者均通过 | 两者均报未知字段 |

后三类行为通过临时 Go 测试直接调用核心匹配、FakeIP Exchange 和 option.Rule 解析路径对比。可复测的旧配置示例为 `{"domain":"example.com","action":"reject","no_drop":true,"typo_field":true}`。纠正或移除误写的字段后再校验。这里只测试了路由规则的反例，DNS 的严格校验结论来自源码。

候选版用固定的 gomobile 源码重新生成绑定，运行 `libcore/build.sh` 构建 Android API 29 arm64 AAR 成功。生成的 libcore Java 源文件与工作区现有生成物一致，`buildScript/verify/native_bridge.py` 对候选 AAR 的 Java 声明和 arm64 JNI Wi-Fi 异常处理检查通过。未改动项目内的 AAR、子模块指针、版本和业务代码，未推送分支或发布安装包。

### 发布前验收及回滚

- 在固定 CI 环境构建新的 Preview APK，跑新 AAR 对应的 Android 单测、签包前校验和 APK 内规则库加载测试。本次未打新 APK，未提供 THBOX_APK，该专项测试未运行。
- 配置夹具使用回环接口，11 份做启动、模拟断网恢复和关闭。7 份 Tailscale 中 6 份仅构造、1 份做无认证本地启动。真机至少覆盖 Android 10 和一台较新 Android，验证 pidfd、VPN 接管、WireGuard 切网、Tailscale 登录与退出节点、链式代理及 selector 流量归属、Naive 原生与外置回退、Yacd 实时图表。未测实际吞吐、耗电和长期内存。
- 将核心升级和客户端修复分别提交。若 Preview 出现启动失败、流量回环、统计错位或反复重连，先停止推广，整体回退 gitlink、分支提示、version.txt 和 Go 依赖文件至本次基线，重建并复测。保留原配置和备份，避免回退时丢失自定义规则。
