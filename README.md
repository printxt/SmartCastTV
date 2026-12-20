# 智屏投射 TV (SmartCast TV)

面向 **Android TV** 的中文/双语投屏接收端应用（支持 **DLNA / UPnP DMR**、**Miracast / Wi-Fi Display Sink 框架**，以及 **自动检测并裁剪黑边全屏播放**）。

---

## 核心功能 | Features

1. **DLNA / UPnP MediaRenderer (DMR)**（可直接运行）
   - `SsdpService`：监听 `239.255.255.250:1900` 组播，自动获取 `WifiManager.MulticastLock`，响应 `M-SEARCH` 并定时广播 `ssdp:alive` / `ssdp:byebye`。
   - `DlnaHttpServer`：零第三方依赖的嵌入式 HTTP/1.1 + SOAP + GENA 服务器（默认端口 `49152`，占用时自动递增回退）。
   - 完整实现 `AVTransport:1`（`SetAVTransportURI`、`Play`、`Pause`、`Stop`、`Seek`、`GetTransportInfo`、`GetPositionInfo`、`GetMediaInfo`）、`RenderingControl:1`（音量/静音）、`ConnectionManager:1`（常见视频/音频/图片 MIME）。
   - 支持爱奇艺、腾讯视频、B 站、VLC、BubbleUPnP 等局域网推送播放。

2. **Miracast / Wi-Fi Display Sink 框架**（含真实 OS 限制说明）
   - `MiracastSinkManager`：使用公开 `WifiP2pManager` API 管理 Wi-Fi Direct 群组创建（`createGroup`）、设备发现（`discoverPeers`）与连接监听，并在运行时检测系统级权限 `android.permission.CONFIGURE_WIFI_DISPLAY`。
   - `MiracastRtspSinkServer`：实现 RTSP M1–M9 协商服务端骨架（默认端口 `7236`：`OPTIONS`、`GET_PARAMETER`、`SET_PARAMETER`、`SETUP`、`PLAY`、`PAUSE`、`TEARDOWN`）。
   - **重要平台限制说明**：在未经系统签名（platform key）或未安装为 `/system/priv-app` 的普通 Android TV 应用中，Android 系统**禁止**第三方 App 调用隐藏 API（如 `WifiP2pWfdInfo`、`RemoteDisplay`、`CONFIGURE_WIFI_DISPLAY`）向系统声明自己为原生 Miracast Sink IE，因此手机端系统“无线投屏”列表通常无法直接发现未签名的普通 App。若需完整硬件级 Miracast 接收（含 HDCP2.x / MPEG-TS 解复用），需结合**厂商 SDK（Amlogic/Rockchip/MediaTek）**或**系统级签名 ROM**。

3. **自动去黑边全屏播放**
   - `BlackBarDetector`：对 `TextureView` 下采样帧（160×90）做上下/左右边界扫描，同时校验**平均亮度、标准差、亮点像素占比**（防止暗场夜景或底部字幕被误裁）。
   - 内置**最小有效画面保护（≥45%）**、**EMA 时域平滑**、**连续 3 帧稳定防抖**与**滞后阈值**，避免缩放画面抖动闪烁。
   - `FrameCropController`：支持一键切换三种模式：
     - `自动去黑边（全屏）` (`AUTO`)
     - `强制铺满裁剪` (`FILL_CROP`)
     - `原始比例` (`ORIGINAL`)
   - 首页提供两个**内置演示按钮**（`2.39:1 上下黑边`、`4:3 左右黑边`），无需外部投屏源即可直接验证黑边检测与自动裁剪效果。

---

## 如何编译 APK | Build Instructions

### 方式 1：Android Studio（推荐）
1. 解压本项目并用 **Android Studio Hedgehog / Iguana / Jellyfish+** 打开根目录。
2. 等待 Gradle Sync 自动下载依赖（需联网；JDK 17、Android SDK Platform 34）。
3. 菜单选择 **Build → Build Bundle(s) / APK(s) → Build APK(s)**。
4. 生成的 APK 位于：`app/build/outputs/apk/debug/app-debug.apk`。

### 方式 2：命令行
```bash
# 需安装 JDK 17、Android SDK 34、Gradle 8.7
gradle assembleDebug
```

### 方式 3：GitHub Actions 自动云端编译
项目已附带 `.github/workflows/build-apk.yml`。推送到 GitHub 仓库后，在 **Actions** 标签页运行 **Build Android TV Debug APK**，即可直接下载 `SmartCastTV-debug-apk` 产物。

---

## 安装与测试 | Testing

```bash
adb connect <电视IP>:5555
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

- **测试自动去黑边**：打开 App → 用遥控器点击 `演示：电影黑边自动裁剪` 或 `演示：4:3 左右黑边裁剪`，等待约 1 秒（3 帧稳定采样）即可看到画面自动放大裁剪至全屏，按遥控器 `OK` 可查看实时检测到的四边黑边百分比。
- **测试 DLNA 投屏**：确保手机与电视在同一 Wi-Fi / 局域网，打开支持 DLNA 的视频 App 或 BubbleUPnP，选择设备 **智屏投射-客厅TV** 推送视频即可。
