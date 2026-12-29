# ThBox 1.14.12 实施与断点恢复

2026-12-29，父仓库 beta/1.7.1 从 fcc6a7a 开始，核心从 54401faed (1.14.9-neko) 开始。原有未跟踪文件保留。详见[评估](project-review-singbox-1.14.12-2026-12-29.md)。

恢复时先读取本文件末尾和 git status -sb、git log -6 --oneline、git -C sing-box status -sb，确认两库状态。每一步独立提交，未验证项以末尾结果为准。日志和临时工具在 .gradle/upgrade11412/。不要覆盖本地旧资料。

1. 本地完成：从官方 68c269c0f 移植定制，更新锁定版本、依赖、构建检查。
2. 本地完成：TUIC 域名和启停竞态，补回归。
3. 本地完成：Binder 回调、绑定失败、解析进度。
4. 本地完成：自定义规则兼容测试、构建验证、Preview。
5. 待办：真机及长期性能验收后才发布正式版。未获得结果前不得假定通过。

回退时按相反顺序 revert 对应提交，更新子模块到父仓库记录版本，重建 AAR 和 APK，保留备份。

## 1 · 核心落地

本地 sing-box 分支 1.14.12-neko 提交 97686b87e，父提交 68c269c0f。保留 11 文件定制和上游 pidfd。Go 1.26.12 已安装，tidy 与先前试验一致。父仓库锁定 gitlink、.gitmodules、version.txt、upstream.lock，CI 缓存命中时也核验。Preview 元数据更新到 beta.4 / 54，未发正式版。构建日志 native.log、race.log。adb 暂无设备。下一步按第 2 节修复。

## 2 · P1 修复

第 1 步父提交 a76319e。TUIC 强制解析仅在 SNI 为空时保留原域名，覆盖分享链接、Clash、显式名称、禁用 SNI 与地址族过滤。BaseService 将停止与启动完成串行放在主线程，使用 Job 身份和活动状态隔离过期启动，停止后清理 VPN 引用。新增 StartupRaceTest 阻塞启动、重复停止、重启和旧任务回调测试。待验证，下一步处理回调和进度。

## 3 · 回调、绑定与进度

第 2 步提交 c06ed8e。删除回调代理映射，使用 RemoteCallbackList 的 Binder 身份和 cookie 筛选前台，注册失败上报。ServiceStopper 两入口共用 awaitService，绑定失败立即终止。解析进度仅统计待查节点，原子递增。新增 100 次代理更新、失败绑定、混合地址和并发计数回归。待统一测试，下一步兼容夹具和打包。

## 4 · 配置和构建验证开始

第 3 步提交 76385f6。p1.log 首次编译期间源码变动，测试引用更新后的接口而主代码尚未重编。统一重跑。新增 global/node/full 三份最终 JSON 负例，验证原始字段保留并由真实启动解析器返回规则位置；Go 正反例覆盖 DNS 与路由。StatsBar 复用布局对象，流量展示显式使用本地区域。下一步核对 targeted.log、native.log、race.log 和 APK。
定向编译还发现 StopRecoveryUiTest 依赖旧回调表，已改为按维护连接 ID 检查广播接收者。

4a · b74303d 已提交兼容测试。新版 arm64 AAR、JNI、10 项校验测试和 252 对主题配色通过。首次运行 32 项定向测试有 3 项失败，停止测试需要等主队列完成调度，恢复测试遇到 JVM 初始化 Android 原生库。统一测试替身并使用有界等待，再跑全量验证。
4b · ee5c1f2 后，恢复 UI 两项已通过。264 项中仅新增启停测试触发 Robolectric 的 Room 远程服务空组件名，按其他单进程用例隔离跨进程失效通知。Go 规则及 global/node/full 诊断通过。
4c · 5f307cc 全量 Android 测试 264/264，Lint 0 错误 77 警告。首次本地打包输出仍为 beta.3/265，版本检查拦截，未发布。Helpers.kt 中顶层 Properties 跨 Gradle 构建缓存，改为每次配置读入、及时关闭输入流，重新构建并核验 beta.4/270。

4d · 7984d1f 通过本地全量验证。Go 1.26.12 + JDK 17 + NDK 28.2.13676358。./run lib core 和 native_bridge.py 成功。./gradlew --offline --max-workers=2 app:testOssDebugUnitTest app:lintOssRelease app:assemblePreviewRelease 通过，264/264，Lint 0 错误 77 警告。用本机调试证书指纹核验 APK，带 THBOX_APK 和 THBOX_CONFIG_FIXTURES 按 README 标签执行 go test -race -count=1 全量回归。11 份启动配置、7 份 Tailscale 和 3 份严格解析反例、APK 规则库通过。本地调试签名仅用于本地验证。云端使用专属签名。

## 5 · Preview 与设备交接

先推 rainsmen/singbox 的 1.14.12-neko，再推 rainsmen/nekoboxi 的 beta/1.7.1，手动触发 preview.yml。中断后先用 gh run list -R rainsmen/nekoboxi -w preview.yml -b beta/1.7.1 -L 3 确认当前提交是否已有构建，避免重复触发。禁止把本地调试签名 APK 当作云端 Preview 发布。

当前 adb devices 无设备。待 Android 10 和较新 Android 分别验证连接中停止/重启、TUIC 证书、WireGuard 纯 IP 和域名切网、Tailscale 真登录、Yacd、Naive 回退、分流和统计；长时间运行对比内存、文件描述符、耗电和同节点 QUIC BBR 吞吐。记录设备与结果后再决定正式版，不自动触发 release.yml。

云端 Preview 构建 [52428858665](https://github.com/rainsmen/nekoboxi/actions/runs/52428858665) 已启动，提交 bce7ef5，核心远端确认 97686b87e。恢复可用 gh run view 52428858665 -R rainsmen/nekoboxi。
5a · 52428858665 核心成功，APK 下载 GeoSite 20261212083538 返回 404。官方 release API 确认旧标签失效，改锁 20261228022534 及官方 SHA-256，空缓存下载校验通过，GeoIP 不变。重新推送并触发 Preview。
5b · 新构建 https://github.com/rainsmen/nekoboxi/actions/runs/52429869257 对应 1f97451。

## 最终检查点

云端 [Preview #52429869257](https://github.com/rainsmen/nekoboxi/actions/runs/52429869257) 成功。已下载 APKs 并独立核对仓库指定的 Preview 证书、包名、版本、ABI、快捷方式及规则库。签名包位于 app/build/verified-preview/52429869257/，可用 gh run download 52429869257 -R rainsmen/nekoboxi -n APKs 在空目录恢复。APK SHA-256 为 85faf94bec58b41f3e77dc71cc7e364a36c61b9ead3a1169d466981cf964d81f。更新 GeoSite 后本地 264 项 Android 测试、Lint、APK 加载及 Go 竞态回归也再次通过。运行代码和锁文件对应 1f97451，其后只补日志。

下一步仅剩设备与长期性能验收，按第 5 节执行。未发布正式版本。当前 Lint 仍有 77 条本地离线警告。工作区原先的未跟踪资料未提交。
## Android 12 真机验证
M2006J10C，arm64。初始独立包 beta.3 (265)、Preview 1.6.0 (245)，无活动 VPN。仅操作 Preview，先检查签名。
Preview 同签名 adb install -r 覆盖成功，未卸载或清数据，beta.3 独立包不变。
beta.4 270 冷启动 541 ms，已有配置列表可见。启动后观察 VpnService isForeground=true，后台 PSS 40304→78710 KiB；随后无线 ADB 掉线，不能据此前台状态判定隧道可用。
重连后观察到 tun0 UP，原 Naïve 节点两次应用内测试显示网络不可用，断开后 tun0 消失。切换 VLESS 后无线调试再次断开，未确认恢复原节点。用户反馈当时 IPv6 获取异常；恢复调试后先确认 WLAN IPv6、复测并恢复原选择。

### 2026-12-29 · WLAN IPv6 恢复后复测

Android 12，云端签名 Preview beta.4，核心 1.14.12。WLAN 有全局 IPv6 地址及经 wlan0 的路由，公网 IPv6 ping 2/2。应用内 HTTP 握手按测试顺序为原 Naïve 226 ms、VLESS 62 ms、另外两个 Naïve 165 ms 和 337 ms、切回原 Naïve 228 ms。共 4 节点 5/5 成功，原失败未复现。未抓包确认每条连接实际地址族，不能单凭此结果锁定上次失败根因。首次连接时无线 ADB 短暂掉线，同端口重连成功；后台进程未更换。结束核对已恢复原节点，VPN 关闭。未修改节点内容或卸载应用。

后续仍需另测 Android 10、实际 TUIC 强制解析、WireGuard 切网、Tailscale、Naïve 两种实现回退、Yacd 和长期性能。以上是短时连接测试，不代表全部设备验收通过。

## Beta Release

用户授权发布 1.7.1-beta.4 预发布版。已比对 beta.3 和 1.7.0 的 build-evidence，包名、正式证书及历史链一致，版本码 265/250 → 270。使用 release.yml 的签名和发布前验证，保留稳定版标记。
Release 构建 52437232248，提交 78e2b7166aad2885c446af25f4b016fcf698993c。
首次 APK 构建遇 Maven Central HTTP 429，重跑失败任务，保留签名检查。
已发布并下载复验，包名、版本码、v3 签名及轮换链一致，SHA-256 6eb07bb6b2c452b7d4ca9f47017215aa1f60fc89d08b5f708412372785b67579 与构建证据相符。未对用户手机执行覆盖安装。
