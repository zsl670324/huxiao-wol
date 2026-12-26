# 虎啸唤醒 WolApp v1.1

远程唤醒 PC 的安卓 App（Gemini 协助方案 + 手工实现）。

## 功能
- 局域网直发 WOL 魔术包（UDP 广播 255.255.255.255 / 子网广播，端口 9/7）
- 经 OpenWrt 远程唤醒：Tailscale/局域网访问 LuCI 登录后触发 WOL（ubus etherwake 优先，LuCI WOL 表单回退）
- 一键唤醒：先局域网直发，再经 OpenWrt
- 配置保存：地址/账号/MAC/PC IP 明文存本地，密码用 Android Keystore AES-GCM 加密存本地，不上传
- 状态日志 + PC 在线探测（可选填 PC IP）

## 默认值
- OpenWrt: ，账号 root
- PC MAC: 

## 使用
手机需开 Tailscale（子网路由 10.0.0.0/24）或连家里 Wi-Fi。填 OpenWrt 密码→保存→一键唤醒。
PC 需 BIOS/网卡开启 Wake on LAN。

## 构建
纯 Java 单 Activity + Prismal 液态玻璃（libs/ 内置 aar），手工 aapt2+javac+d8 签名（debug 签名）。
本地：bash build.sh；GitHub Actions：push main 自动云构建，artifact huxiao-wol-apk。
v1.1：Gemini 协助全新 UI（液态玻璃、虎啸橙主按钮、2x2 网格、终端日志、深浅色、全面屏、虎头电源图标），唤醒逻辑不变。
