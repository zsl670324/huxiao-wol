# 一键唤醒 WolApp v1.8

远程唤醒 PC 的安卓 App。v1.3 移除所有内置默认设备信息并改为正式签名发布；界面沿用 v1.2 的用户 UI 套件 v3（Compose + backdrop 液态玻璃、虎头盾牌图标、设置页），唤醒逻辑与 v1.1 一致。

## 功能
- 主页：链路状态（手机→Tailscale→OpenWrt→PC）、一键唤醒、隧道唤醒、局域网直发、探测在线、日志
- 设置页（配置管理）：OpenWrt 地址/账号/密码、PC 名称/MAC/IP、唤醒方式（隧道优先/隧道/局域网）
- 局域网直发 WOL 魔术包（UDP 广播，端口 9/7）
- 经 OpenWrt 远程唤醒：Tailscale 访问 LuCI，ubus etherwake 优先，LuCI WOL 表单回退
- 密码 Android Keystore AES-GCM 加密存本地，不上传、不写日志

## 隐私说明
- 安装包内不含任何预设 MAC、路由器地址、账号或 PC IP；所有配置需首次打开后在「配置管理」中自行填写
- 签名密钥与密码保存在本地 `keystore/`，已加入 `.gitignore`，不会随源码上传

## 配置
在 App「配置管理」填写：OpenWrt 地址（如 `192.168.1.1`）、账号、密码，PC 的 MAC 地址（如 `AA:BB:CC:DD:EE:FF`）与可选 IP。

## 使用
手机开 Tailscale（子网路由覆盖 OpenWrt 所在网段）或连家里 Wi-Fi。配置管理填 OpenWrt 密码→保存→一键唤醒。
PC 需 BIOS/网卡开启 Wake on LAN。

## 构建
Compose + Material3 + `io.github.kyant0:backdrop:2.0.0`，Gradle 8.14.3 / AGP 8.13.2 / Kotlin 2.2.21，compileSdk 36 / targetSdk 36。

- 本地或 CI：`bash build.sh`（自动还原图标、装 SDK 36、下载 Gradle），产物 `app-release.apk`
- Windows 本机：`gradle assembleRelease --no-daemon`，输出 `app/build/outputs/apk/release/app-release.apk`
- 若本机 `keystore/huxiao-wol-release.jks` 与 `keystore/keystore.properties` 存在则使用正式签名，否则回退 debug 签名以便仓库直接构建
- GitHub Actions push main 自动云构建，artifact `huxiao-wol-apk`

## 下载
正式版 APK 请在本仓库 [Releases](https://github.com/zsl670324/huxiao-wol/releases) 下载。
