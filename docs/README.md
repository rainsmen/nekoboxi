# ThBox 项目技术与评估文档

本目录收录 ThBox for Android 项目的核心技术评估、升级路线、架构拓扑与关键问题排查文档。

## 目录索引

当前分支基线 **`1.7.1-beta.4`**（sing-box `1.14.12`，Go `1.26.x`）；最近正式版本为 **`1.7.0`**（sing-box `1.14.4`）。历史升级见升级清单；1.7.0 修复与验收范围见 2026-11 改进记录，发布概览见 [1.7.0 发布说明](releases/1.7.0.md)。

### 当前文档

| 文档 | 类型 | 说明 |
|---|---|---|
| [1.14.12 实施与断点恢复](implementation-1.14.12.md) | 交接 | 提交、验证、Preview 及待办 |
| [**升级与优化改进清单**](./upgrade-and-improvement-checklist.md) | 路线图 | 历史记录：1.6.0 已完成的升级、签名、安全与工程化改进，以及“后续计划” |
| [**2026-11 可靠性与界面改进**](./reliability-improvement-2026-11.md) | 当前工作与验收 | 修复范围、支持矩阵、测试证据与设备验证边界 |
| [**发布签名与密钥轮换**](./release-signing.md) | 构建与签名 | 包名与覆盖安装原理、v3 密钥轮换、所需 Secrets、发布流程与常见错误 |
| [**常见问题与排查指南 (FAQ)**](./troubleshooting-faq.md) | 用户支持 | 覆盖安装、NekoBox 共存、DNS / FakeDNS、Hysteria2 超时、后台保活、规则文件导入 |
| [**Material 3 适配与 UI 美化评估**](./material-3-ui-adaptation-evaluation.md) | 实施与验收说明 | Material 3、动态取色、边到边及尚需设备验证的范围 |
| [**Shadowrocket 高级规则集可行性分析**](./shadowrocket-advanced-rules-feasibility.md) | 专题方案（未实施） | Shadowrocket 规则在 sing-box / ThBox 中的映射、边界与落地路线 |

### 已归档

内容已实施或已并入升级清单，保留原文供查阅，不再更新。

| 文档 | 说明 |
|---|---|
| [项目问题评估](./archive/project-issues-assessment.md) | 1.5.7 时期的代码、构建与安全问题评估 |
| [代码架构与构建优化评估](./archive/code-architecture-and-build-optimization-assessment.md) | JVM 目标、CI/CD 与依赖治理评估（2026-09） |
| [sing-box 1.14.0 升级评估](./archive/singbox-latest-upgrade-and-optimization-assessment-2026-09.md) | 1.14.0 新特性与破坏性变更评估（2026-09） |
| [安装包签名与证书冲突说明](./archive/android-package-signature-install-conflict.md) | 包名共存与固定 keystore 方案（已被密钥轮换取代） |
| `docs/improvement-assessment-2026-12-13.md`（本地评估记录） | 历史基线：`1.7.0`（`sing-box 1.14.4` / Go `1.25.14`），保留为历史记录；其中 `1.7.1` 核心升级与 Naive 原生出站等项已实施 |

---

## 核心架构与数据流拓扑

```mermaid
graph TD
    UI["Android UI / Preferences (Activity / Fragment)"]
    DB[("Room 数据库 / DataStore")]
    VpnSvc["VpnService (:bg 独立进程)"]
    TunDev["Android TUN 虚拟网卡 (VPN Interface)"]
    LibCore["LibCore 原生引擎 (Go Mobile JNI 桥接)"]
    SingBoxRouter["sing-box 核心路由器 (DNS / Rule Router)"]
    OutDirect["Direct (直连)"]
    OutProxy["Core Outbounds / Endpoints (Hysteria2 / Snell / Shadowsocks / VMess / VLESS / TUIC / NaiveProxy / WireGuard 等)"]
    OutPlugin["External Native Plugin (libnaive.so 回退 / Trojan-Go / Mieru / Hysteria 等)"]

    UI <-->|"IPC / Coroutines"| VpnSvc
    UI <-->|"CRUD"| DB
    VpnSvc -->|"Config JSON"| LibCore
    VpnSvc <-->|"FD 读写"| TunDev
    TunDev <-->|"Tun Inbound"| LibCore
    LibCore --> SingBoxRouter
    SingBoxRouter --> OutDirect
    SingBoxRouter --> OutProxy
    SingBoxRouter --> OutPlugin
```
