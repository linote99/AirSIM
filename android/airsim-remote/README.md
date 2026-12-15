# AirSIM Android 远程客户端

`android/airsim-remote` 是一个独立的 Android APK：它模仿 iPhone 端的角色，**不承载 SIM、不使用本机 Telecom，也不读取本机短信**，而是通过 VoWLAN 或自建／Cloudflare Relay 控制另一台已配对的 Android AirSIM 主机，完成拨号、来电接听／拒接／挂断、DTMF、双向音频和短信收发。

输出文件固定为：

```text
android/airsim-remote/build/android/AirSIM.apk
```

这是未发布的试验性客户端，使用 Debug 证书，不能视为正式 Release。

当前版本 **v0.1.24**（versionCode 25），界面为 MIUI 深色风格（「AirSIM通话」），除 Android 主机外也可配对 MU300 通话网关（mu300-sipgw）作为主机使用。

## 与主机端的关系

```text
同一局域网：
AirSIM Android 远程客户端（本 APK）
        │ 一次性 X25519/AES-GCM 配对
        │ HMAC-SHA256 签名控制
        │ PCM16LE 8 kHz 双向音频
        ▼
Android AirSIM Standalone 主机（运营商 SIM）

公网／不同网络：
AirSIM Android 远程客户端
        │ HTTPS 事件／命令
        │ WSS PCM 与通话动作
        ▼
自建／Cloudflare Relay（复用主机已有云端身份）
        ▼
Android AirSIM Standalone 主机
        ├─ Android Telecom
        ├─ 系统短信
        └─ Shizuku 通话 PCM 桥
```

主机端仍需使用 `android-standalone`，并完成默认电话角色、短信权限和 Shizuku PCM 桥配置。远程客户端保存主机地址、控制／PCM 端口、配对密钥，以及主机在加密配对响应中共享的 Relay 地址和设备身份。

配对注册带有 `airsim_remote_client` 标记：主机只新增这份 VoWLAN 凭据，不会用本地模式改写已有的 iPhone／Relay 注册。主机如果已经配置自建 Relay 或 Cloudflare Relay，会在加密配对响应中共享同一个 `relay_url`／`device_id`／`device_secret`；客户端不需要单独注册设备，也不会替换 iPhone 的 APNs token。

Relay 端需要新版 Worker：`POST /v1/client/events` 为 Android 客户端提供事件队列，主机来电／短信／通话状态在发送 iPhone APNs 的同时写入该队列。Cloudflare Worker 和 `self-hosted` 入口共用这套代码。

## 已实现

- 同一 Wi‑Fi 下的 `_airsim-pair._tcp.` DNS-SD 发现；
- 手动 IPv4／Tailscale 地址＋配对端口；
- 六位码加密配对，验证主机回传的控制／PCM 端口签名；
- 已配对主机的健康检查、设备名称／型号和在线状态；
- 最近通话、拨号、来电通知、接听、拒接、挂断和 DTMF；
- 8 kHz 单声道 PCM16 双向通话音频（麦克风由独立前台服务承载，锁屏后继续）；
- 短信列表、会话、发送和未读提醒；
- 前台轮询服务：应用退到后台后继续接收来电和短信；
- **连接模式**：自动（局域网优先，失败回退 Relay）、仅局域网、仅 Relay；
- **自建 Relay**：复用主机已配置的 `https://` Relay 身份，轮询事件队列、发送命令、通话动作和 WSS PCM；
- Android 14 前台服务类型、通知权限、全屏来电特殊访问检查和 `Notification.CallStyle`；
- **MIUI 深色风格界面**：通话／联系人／短信／设备／设置五页签，通话记录全部／未接筛选；
- **多设备配对**：可保存多台已配对设备（安卓主机或 MU300 网关），拨号和短信使用当前选中设备，设备页可切换；
- **设备名编辑**：设备卡片点铅笔图标原地编辑备注名（留空恢复设备上报名），列表、顶栏和通话页同步显示，重启不丢；
- **本机号码显示**：通话页连接卡片和设备卡片显示当前设备的本机号码（来自主机 health 上报），读不到时显示「未识别号码」；
- **联系人**：本机联系人导入、与网关同步联系人合并、按来源标记；
- **双 SIM 选择**：主机为双卡时拨号和新短信可选择 SIM（单卡时自动隐藏）；
- 设备电量、VoWLAN 在线状态与缓存的在线状态显示。

## 构建

需要 JDK 17、Android SDK Platform 35、Build Tools 35：

```sh
./android/airsim-remote/test.sh
# 或只构建
./android/airsim-remote/build.sh
```

`test.sh` 会先运行配对加密、HMAC、真实本地 TCP 配对／健康检查／拨号回执／短信协议的 JVM 集成测试，再构建 APK 并核对包名、`minSdk 29`、`targetSdk 35`、前台服务类型和权限。

Debug APK 可直接安装：

```sh
adb install -r android/airsim-remote/build/android/AirSIM.apk
```

正式签名构建：

```sh
AIRSIM_ANDROID_BUILD_VARIANT=release \
AIRSIM_ANDROID_KEYSTORE=/absolute/path/to/airsim-remote-release.jks \
AIRSIM_ANDROID_KEY_ALIAS=airsim \
AIRSIM_ANDROID_KEYSTORE_PASSWORD='从 Secret Store 注入' \
AIRSIM_ANDROID_KEY_PASSWORD='从 Secret Store 注入' \
./android/airsim-remote/build.sh
```

输出 `AirSIM-release.apk`。不要把 keystore 或密码写入仓库。

## 首次使用

1. 在主机 Android 上打开 AirSIM Standalone，确认默认电话角色、短信权限和 Shizuku PCM 桥就绪。
2. 在主机首页打开「配对 iPhone」，记下六位码、局域网地址和配对端口（默认端口可能由系统随机分配）。
3. 在远程客户端打开「设备 → 配对新安卓主机」：
   - 同一 Wi‑Fi：等待自动发现并选择设备；
   - 其他网络：填写地址、配对端口和六位码。
4. 授予远程客户端麦克风、通知权限；Android 14 建议再打开「设置 → 全屏来电」特殊访问。
5. 配对成功后，在「通话」页输入号码拨号，或在主机收到来电时从通知／来电页处理。

## 安全边界

- 配对密钥仅保存在客户端私有 `SharedPreferences`；不写入日志、通知或 UI。
- 控制请求使用时间戳、随机 nonce 和 HMAC-SHA256；时间偏移来自配对响应中的主机时钟。
- PCM 只在内存和局域网 TCP／Relay WSS 中传输，不落盘；日志不记录 PCM、号码、短信正文或密钥。
- 局域网控制使用已配对的私有 VoWLAN，因此 Manifest 开启 cleartext；Relay 必须是 HTTPS，客户端会校验服务器证书和主机名。
- Relay 模式复用主机云端 `device_id`／`device_secret`，凭据在加密配对通道中传递并保存在客户端私有存储。它等价于受信任的已配对客户端，不等同于独立的多租户身份；泄露该客户端会暴露主机的云端命令权限。
- 紧急呼叫始终由主机系统电话处理；本客户端不能替代紧急通信。

## 限制

- **Relay 依赖主机云端注册**：主机必须先完成自建／Cloudflare Relay 和 iPhone／云端注册；主机只有 local-only 配对时，客户端只能使用局域网。Relay 地址必须是可信 HTTPS，不支持关闭证书校验。
- **Relay 事件队列需要新版 Worker**：当前源码新增 `/v1/client/events` 和 `call-event` 队列；旧 Worker 不识别该接口，客户端会显示 Relay 连接失败。Cloudflare 和 `self-hosted` 需部署同一版源码。
- **轮询而非 APNs**：Android 客户端没有 APNs；即使使用 Relay，来电和短信仍依赖前台服务轮询事件队列。OEM 强停、系统省电限制或网络切换可能延迟或中断；没有 FCM 时不能承诺与 iOS 相同的后台唤醒。
- **加密短信**：Relay 的端到端加密短信只有 iPhone 持有解密密钥；Android 远程客户端目前不接收这类短信，普通明文短信正常。
- **非默认电话角色**：客户端不是系统拨号器；Android 14 的全屏来电权限需要用户手动授予，未授予时只显示可操作横幅。
- **主机需要较新的配对分支**：`airsim_remote_client` 注册标记随本客户端引入。旧 Standalone 主机不认识该标记，会把本次配对当作 local-only 注册，可能覆盖主机原有的云端／iPhone 注册；请先更新主机 APK。新主机只新增 VoWLAN 凭据，不覆盖已有注册。
- **短信队列是单读者语义**：客户端同步后会向主机确认短信；如果同一主机同时配对 iPhone 和本客户端，先确认的一端可能先消费队列。多客户端短信同步尚未设计。
- **未实现云端媒体、早期媒体、通话录音、多 SIM 选择界面**；当前使用主机默认通话／短信卡。
- 未在真实双机、运营商通话、锁屏、OEM 音频路径、Tailscale 或长期后台运行上验收。自动化测试通过不等于真机通话可用。

## 测试

```sh
./android/airsim-remote/test.sh
(cd push-relay-worker && npm test)
./git diff --check
```

本轮已在 Android 14（API 34）模拟器上安装并启动 Debug APK，使用本机最小 AirSIM
主机完成：手动地址配对、设备在线状态、前台服务启动、拨号、来电页、接听、PCM
`AIRSIMREADY` 握手与静音帧双向传输、短信列表和发送、挂断。模拟器只证明协议、界面和
Android 14 运行时路径，不证明真实运营商通话、锁屏全屏、真实语音质量或 OEM 音频。

JVM 集成测试会在本机启动一个最小 AirSIM 主机，覆盖：

- X25519／HKDF／AES-GCM 配对向量；
- 六位码 claim、端口签名验证；
- HMAC 健康检查、状态、长轮询路径签名；
- 拨号回执签名、短信读取和发送确认。

Worker 测试额外覆盖 `/v1/client/events` 队列鉴权、游标、重复事件抑制、来电和短信事件入队。自动化和本地集成测试不能代替真实自建 Relay、运营商通话和 WSS 音频验收。

PCM 握手和真实音频路由只能在 Android 真机验证。

## 相关文档

- [Android 14 支持与验收边界](../../docs/android-14-support.md)
- [Android Standalone 主机](../../android-standalone/README.md)
- [VoWLAN 设计](../../docs/2026-09-11-vowlan-design.md)
- [配对协议](../../docs/samsung-hotspot-pairing-protocol.md)
