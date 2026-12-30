# Security Policy / 安全政策

## Supported versions / 支持版本

仅最新发布版本（v3.0.0）获得安全修复。

## Reporting a vulnerability / 漏洞反馈

请通过 GitHub 仓库的 **Security → Report a vulnerability** 私密渠道提交，不要在公开 Issue 中披露利用细节。

## Privacy statement / 隐私说明

- Android 客户端基于系统 WebView 浏览 GitHub，网页缓存、Cookie 与登录数据只保存在系统应用沙箱内。
- 内置加速器基于 `VpnService` 只接管 DNS（虚拟地址 `10.111.0.2/32`），不代理其它流量、不安装证书；下载保存在应用专属目录。
- 无统计、无埋点、无第三方 SDK、无账号体系；不申请存储写入权限。
- 抽屉面板底部提供「完全卸载」：停止 VPN、清除 WebView 缓存 / Cookie / 登录数据 / 下载记录 / 偏好设置，再打开系统卸载确认；系统卸载会移除应用及其数据。

## Audit notes / 审计说明

- `10.111.0.2/32` 是 Android `VpnService` 的虚拟 DNS 地址（本地虚拟网卡），不是真实内网主机。
- 清单中的域名与候选 IP 来自 GitHub / 学术站点公开 DNS 结果，属于公开服务地址。
- 仓库内不存在真实个人邮箱、访问令牌、私钥或密码。