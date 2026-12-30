# GitHub 客户端 · Android 版（v3.0.0）

一个自带 DNS 加速的 GitHub 独立客户端：浏览 GitHub、网页中文化、下载管理、中英文界面，内置仅接管 DNS 的轻量加速器（系统 VPN 只路由虚拟 DNS 地址 `10.111.0.2/32`，不代理其他流量）。

> 分仓发布：本仓库只含 Android 客户端；Windows 桌面客户端见 [Aiphile/github-client](https://github.com/Aiphile/github-client)，通用 Harness MCP 插件见 [Aiphile/github-client-plugin](https://github.com/Aiphile/github-client-plugin)。

- 包名：`com.aiphile.ghclient`　版本：3.0.0（versionCode 300）
- 系统要求：Android 8.0（API 26）及以上；targetSdk 34
- 发行 APK：Release 附件 `GitHub-Client-v3.0.0-android.apk`（约 663 KB）
- 技术栈：Kotlin + Android 系统控件（`android.app.Activity` + 代码构建界面，无 AndroidX/Compose 等第三方依赖）

## 功能

| 模块 | 说明 |
|---|---|
| GitHub 浏览 | 内置 WebView，仅允许 GitHub 系域名（github.com / githubusercontent.com / githubassets.com / github.io / github.dev）在客户端内打开；其他链接交给系统浏览器。支持地址栏输入、后退、前进、刷新、回首页与顶部进度条。 |
| 网页中文化 | 页面加载完成后注入 `assets/translator.js`（与 Windows 版同源，约 360 条 GitHub 界面词条）；单页应用跳转后自动补注入；面板里可单独开关，关闭时恢复英文原文。 |
| 中文 / English | 工具栏「中/EN」与抽屉面板分段按钮均可切换界面语言；切到中文默认开启网页中文化，切到 English 默认关闭。 |
| 下载管理 | 自研断点续传下载引擎（`DownloadStore.kt`）：`HttpURLConnection` + `Range: bytes=done-`，服务器支持 206 时断点续传，否则从头下载。支持暂停、继续、取消、重试、打开、移除、清除已完成；文件保存在应用专属外部目录 `Android/data/com.aiphile.ghclient/files/Download/`，通过只读 `DownloadFileProvider` 交给系统打开。 |
| 内置加速器 | `GhVpnService` 前台服务（`specialUse` 类型 + 常驻通知，可显示实时 DNS 查询统计与开关）。点开应用约 0.5 秒后自动开启（可在面板关闭「打开时自动开启加速」）；首次开启会弹出 Android 系统 VPN 授权确认。面板提供连通检测、**还原网络**（停止 VPN）、再次开启、DNS 接管 / 处理查询 / 优选命中 / 加速时长统计。 |
| 偏好设置 | `SharedPreferences`（文件名 `ghclient`）持久化 `lang` / `translate` / `autoStart` / `lastUrl` / `consentAsked`；再次打开回到上次的地址。 |
| 完全卸载 | 抽屉面板底部红色「完全卸载」按钮：确认后停止内置加速（断开 VPN）、清除 WebView 缓存 / Cookie / 登录数据 / 下载记录与偏好设置，再打开系统卸载确认；确认后系统彻底移除应用及其数据。也可在系统「设置 → 应用 → GitHub 客户端 → 卸载」直接卸载。 |
| 其他 | 清除 WebView 缓存；面板显示版本号与说明。 |

## 权限说明

- `INTERNET`：访问网络。
- `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE`、`POST_NOTIFICATIONS`：加速时显示常驻通知，Android 13+ 首次会请求通知权限。
- 绑定 `VpnService` 由系统 VPN 授权流程授予（首次开启弹出确认框）。
- `DownloadFileProvider`（`${applicationId}.files`）为只读、不可导出，仅用于把下载完的文件交给系统查看器。
- 不申请存储写入权限、不申请安装应用权限、不收集或上传任何数据。

## 完全卸载

1. 打开客户端抽屉面板 → 最底部红色「完全卸载」。
2. 确认后会先停止内置加速（断开 VPN）、取消下载任务、清除 WebView 缓存 / Cookie / 登录数据、历史与表单、偏好设置，并删除应用缓存与专属外部文件。
3. 随后自动打开 Android 系统卸载确认；确认卸载后，应用本身、`SharedPreferences` 与 `Android/data/com.aiphile.ghclient/` 目录都会被系统彻底移除。
4. 如果系统没有弹出卸载确认（部分定制 ROM 限制），可到「设置 → 应用 → GitHub 客户端 → 卸载」手动完成；Android 同样会自动清除应用数据。

本应用不安装证书、不改系统级 VPN 配置；卸载后不会遗留 VPN 或代理设置。

## 构建

仓库不包含约 2 GB 的本机构建工具链 `toolchain/`；请自备 **JDK 17 + Android SDK 34（build-tools 34.0.0）**，使用 Gradle 8.7 wrapper 或 Android Studio 打开本目录：

```bat
:: 已安装 JDK 17 且设置好 ANDROID_HOME 时（首次会下载 Gradle 8.7）
gradlew.bat assembleRelease
gradlew.bat testReleaseUnitTest
```

产物：`app\build\outputs\apk\release\app-release.apk`。也可在 Android Studio 中直接同步并构建。

> 发布版当前使用 Android 自动生成的 debug keystore 签名，方便直接侧载安装；如需上架商店请替换为正式签名。

## 自动化测试与已知限制

- `app/src/test/java/com/aiphile/ghclient/PacketTest.kt`：DNS 报文解析 / 构造等纯 JVM 逻辑单元测试（7 项，全部通过）。
- 本机没有连接 Android 真机，也没有安装模拟器系统镜像，**界面、WebView、VPN 与下载流程尚未做真机运行验证**；已通过的是编译打包、`aapt2 dump badging` 清单校验与单元测试。首次装到手机上如遇问题请抓 `adb logcat -s GhVpnService:*` 或反馈界面截图。

## 与 Windows 客户端的关系

- 共用同一套 `translator.js` 词条与加速器优选算法思路（`Config.kt` / `Resolver.kt` 与桌面版 `src/core/config.js`、`resolver.js` 同源）。
- Windows 版是独立 Electron 桌面客户端，见 [Aiphile/github-client](https://github.com/Aiphile/github-client)；两者数据互不相通。