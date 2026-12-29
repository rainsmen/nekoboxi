# ThBox for Android

[![API](https://img.shields.io/badge/API-29%2B-brightgreen.svg?style=flat)](https://android-arsenal.com/api?level=29)
[![Releases](https://img.shields.io/github/v/release/rainsmen/nekoboxi)](https://github.com/rainsmen/nekoboxi/releases)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-orange.svg)](https://www.gnu.org/licenses/gpl-3.0)

ThBox is a NekoBox for Android fork based on sing-box. This repository tracks the current Android app and cloud build setup used by this fork.

ThBox 是基于 NekoBox for Android 和 sing-box 的自用维护分支。当前仓库以本 fork 的 Android 客户端、libcore 构建和云端编译流程为准。

最近正式版本：**1.7.0**（[更新日志](CHANGELOG.md)、[1.7.0 发布说明](docs/releases/1.7.0.md)）；当前分支（`beta/1.7.1`）基线为 **`1.7.1-beta.4`**（`versionCode 54`，见 [nb4a.properties](nb4a.properties)）。

## 下载 / Downloads

[GitHub Releases](https://github.com/rainsmen/nekoboxi/releases)

[GitHub Actions Preview Builds](https://github.com/rainsmen/nekoboxi/actions/workflows/preview.yml)

本仓库不发布 Google Play 版本。请以 `rainsmen/nekoboxi` 的 Releases 或 Actions 构建产物为准，不要把上游 `MatsuriDayo/NekoBoxForAndroid` 的发布信息当成本 fork 的发布信息。

This fork does not publish a Google Play build. Use artifacts from this repository only.

当前 APK 最低要求 **Android 10 / API 29**，发布与预览包均为 **arm64-v8a**。
本分支 Preview 显示为 `ThBox Preview`，包名 `io.github.rainsmen.thbox.preview`，可与正式版共存；节点和设置分别保存，可通过应用内备份迁移。旧的同包名 Preview 不适用这一说明。云端 Preview 使用专用 `PREVIEW_*` 证书；旧签名 Preview 的备份与迁移步骤见签名指南。

## 当前分支差异 / Fork Notes

- 应用显示名称为 `ThBox`，Android `applicationId` 为 `io.github.rainsmen.thbox`，可与原版 NekoBox/NB4A 共存；Gradle 项目名仍为 `NB4A`。
- Android 原生核心基于 sing-box v1.14.12，使用 `rainsmen/singbox` 的 `1.14.12-neko` 分支，以 git submodule 固定到具体提交，`buildScript/lib/core/get_source.sh` 检出并校验该提交。
- Tailscale 已作为 sing-box endpoint 启用，编入 11 个官方 `ts_omit_*` 裁剪标签，并保留 Android pidfd workaround（`experimental/libbox/pidfd_android.go`），避免部分 Android 10 设备因 `pidfd_open` 被 seccomp 杀进程后反复连接/断开。
- `libcore/go.mod` 要求 Go `1.26.0`，云端 libcore 构建与测试使用 Go `1.26.12` 和固定子模块 `libcore/gomobile`（注意：当前固定的 `libcore/gomobile` 依赖 `godebug gotypesalias=0`，需使用 Go `1.26.x`，暂不兼容 Go `1.27+`）；Preview/Release workflow 的 cache key 覆盖 workflow、`buildScript` 与 `libcore` 状态，相关脚本变更会触发重新构建 `libcore.aar`。
- NaiveProxy 原生出站已通过 `with_naive_outbound`（`cronet-go`）编入 `libcore`；云端 APK 同时通过 `download_naive.sh` 下载并打包 `arm64-v8a` 的外部 `libnaive.so`（与 `splits.abi` 一致，可用 `NAIVE_ABIS` 覆盖）。应用支持在「原生优先」与「外部插件优先」之间切换，并在其中一方不可用时自动回退。
- 发布签名密钥不在仓库中，由 GitHub Secrets 提供，并通过 APK v3 密钥轮换从旧证书过渡到新证书，已安装且使用已知正式证书的版本可覆盖升级；早期随机签名版本需备份迁移。详见 [docs/release-signing.md](docs/release-signing.md)。

## 支持的代理协议 / Supported Proxy Protocols

内置 sing-box 能力：

- SOCKS (4/4a/5)
- HTTP(S)
- Shadowsocks
- VMess
- Trojan
- VLESS
- AnyTLS
- ShadowTLS
- TUIC
- Hysteria 1/2
- SSH
- Snell v4 / v6
- NaiveProxy（内置 `with_naive_outbound`，并保留外部 `libnaive.so` 回退）
- WireGuard endpoint
- Tailscale endpoint
- sing-box custom config / outbound

外部插件路径包括 NaiveProxy 外部插件回退（云端打包 arm64 `libnaive.so`）、Trojan-Go、Mieru 和部分 Hysteria 兼容路径。插件能力取决于已打包或已安装的插件包，和本仓库内置 libcore 能力不是同一件事。

Built-in sing-box support includes SOCKS, HTTP(S), Shadowsocks, VMess, Trojan, VLESS, AnyTLS, ShadowTLS, TUIC, Hysteria 1/2, SSH, Snell v4/v6, NaiveProxy (`with_naive_outbound`), WireGuard endpoint, Tailscale endpoint, and custom sing-box configs/outbounds. External plugins cover NaiveProxy fallback (`libnaive.so`), Trojan-Go, Mieru, and legacy Hysteria paths.

## 支持的订阅格式 / Supported Subscription Format

- 常见分享链接和订阅格式，例如 Shadowsocks、ClashMeta、v2rayN 等
- sing-box outbound / custom config

订阅导入解析出站节点及独立 WireGuard/Tailscale endpoint，并保留可展开的线性 detour 依赖；内嵌依赖是独立副本，可在节点设置中编辑。分流规则等完整客户端配置不会作为订阅规则集导入。Clash/Mihomo 的线性 `dialer-proxy` 也保留为内嵌依赖；Hysteria2 支持 `realm-opts` 及其启用状态。策略组、缺失或循环依赖无法拆分时会明确提示使用完整自定义配置。显式引用外部 DNS 服务器的 `domain_resolver` 不能随单节点导入，请使用完整自定义配置保留 DNS 策略。

Subscriptions import outbound nodes and standalone WireGuard/Tailscale endpoints, including linear detour dependencies. Routing rules and DNS policies are not imported; explicit external DNS dependencies require a complete custom configuration.

## 云端编译 / GitHub Actions Build

- Preview: `.github/workflows/preview.yml`
- Release: `.github/workflows/release.yml`
- Native core build: `./run lib core`
- Android package build: `app:assemblePreviewRelease` or `app:assembleOssRelease`

The libcore job uploads `app/libs/libcore.aar`, and the APK job downloads that artifact before Gradle packaging. Preview builds also run on every push to `feat/**` branches. The Tailscale pidfd workaround (`experimental/libbox/pidfd_android.go`) is committed in the `1.14.12-neko` sing-box branch. Release APKs are re-signed with key rotation by `buildScript/sign/rotate_sign.sh`; see [docs/release-signing.md](docs/release-signing.md) for the required secrets.

### 本地构建与验证 / Local Build & Verification

本地构建需要 **JDK 17**、**Android SDK 35**、**NDK `28.2.13676358`** 和 **Go `1.26.x`**（CI 使用 **`1.26.12`**）。原生脚本从 `GOPATH/bin` 调用由本地固定子模块构建的 `gomobile-matsuri` / `gobind-matsuri`：

```bash
git submodule update --init --checkout sing-box libneko libcore/gomobile
./run lib core
./run init action gradle
bash download_naive.sh
./gradlew app:testOssDebugUnitTest app:lintOssRelease app:assemblePreviewRelease
```

Go 单元测试与 Kotlin 生成配置夹具的集成验证（与 CI 使用一致的编译标签）：

```bash
cd libcore
go test -race -ldflags=-checklinkname=0 -tags with_conntrack,with_gvisor,with_quic,with_wireguard,with_utls,with_clash_api,with_tailscale,with_naive_outbound,with_purego,ts_omit_logtail,ts_omit_ssh,ts_omit_drive,ts_omit_taildrop,ts_omit_webclient,ts_omit_doctor,ts_omit_capture,ts_omit_kube,ts_omit_aws,ts_omit_synology,ts_omit_bird ./...
THBOX_CONFIG_FIXTURES="$PWD/../app/build/generated/config-fixtures/testOssDebugUnitTest" go test -race -count=1 -ldflags=-checklinkname=0 -tags with_conntrack,with_gvisor,with_quic,with_wireguard,with_utls,with_clash_api,with_tailscale,with_naive_outbound,with_purego,ts_omit_logtail,ts_omit_ssh,ts_omit_drive,ts_omit_taildrop,ts_omit_webclient,ts_omit_doctor,ts_omit_capture,ts_omit_kube,ts_omit_aws,ts_omit_synology,ts_omit_bird -run TestKotlinGeneratedConfigurationStarts .
```

F-Droid 的 `app:assembleArm64FdroidRelease` / `app:assembleFdroidRelease` 生成未签名 arm64 APK，供分发方独立签名；与其他 release 变体分开调用，不需要提供本项目私钥。其他 ABI 任务明确报错。

下载步骤支持 `THBOX_DOWNLOAD_CACHE=/绝对路径/缓存目录`，缓存的规则数据库和 Naive 插件 APK 每次打包前仍校验固定哈希。设置 `THBOX_OFFLINE=1` 时不下载缺失输入（`libcore/init.sh` 直接使用本地固定 `libcore/gomobile` 子模块，不发起 `@latest` 联网安装）；还需预先准备固定子模块、Go 模块缓存、SDK/NDK 和 Gradle 依赖，并对 Gradle 使用 `--offline`。F-Droid 变体当前仍打包锁定的外部 Naive 二进制，“未签名”不等同于所有组件都由本仓库源码重建。具体输入文件名和范围见 [构建与签名指南](docs/release-signing.md#离线输入与-f-droid-范围)。

工具链和规则资产版本固定在构建脚本及 `buildScript/lib/assets.lock`。自动测试、核心启动和设备验证的覆盖范围见 [本轮改进记录](docs/reliability-improvement-2026-11.md)。

## 上游与 Credits

This fork is based on [MatsuriDayo/NekoBoxForAndroid](https://github.com/MatsuriDayo/NekoBoxForAndroid). General usage documentation from upstream may still be useful, but repository links, releases, build behavior, and supported built-in features should follow this README.

Core:

- [SagerNet/sing-box](https://github.com/SagerNet/sing-box)
- [rainsmen/singbox](https://github.com/rainsmen/singbox)

Android GUI:

- [MatsuriDayo/NekoBoxForAndroid](https://github.com/MatsuriDayo/NekoBoxForAndroid)
- [shadowsocks/shadowsocks-android](https://github.com/shadowsocks/shadowsocks-android)
- [SagerNet/SagerNet](https://github.com/SagerNet/SagerNet)

Web Dashboard:

- [Yacd-meta](https://github.com/MetaCubeX/Yacd-meta)
