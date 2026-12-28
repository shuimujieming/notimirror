# NotiMirror（安卓平板 / 小米澎湃OS 优化中文版）

让安卓平板 / 手机通过低功耗蓝牙（**Apple ANCS 协议**）实时接收 iPhone 的全部通知——**iPhone 端无需安装任何 App，无需越狱，不经过第三方消息服务器**。

> 本仓库 Fork 自 [nikhilpatil12/notimirror](https://github.com/nikhilpatil12/notimirror)（GPL-3.0 开源协议），针对 **小米平板（HyperOS）与中文日常使用场景** 做了深度稳定性修复与体验增强。

---

## 核心特性

### 1. 稳定省电的 BLE ANCS 同步
* **单实例 GATT 防泄漏 + 串行订阅**：修复并发多开连接导致报文错位超时的问题；严格按苹果规范先订阅 `Data Source` 再订阅 `Notification Source`，支持失败自愈、大 MTU（517 字节）与中文分包边界完整解析。
* **极低功耗硬件被动重连**：短断连快速重连，长时间离开蓝牙范围自动切入 BLE 硬件白名单被动待机（`autoConnect = true`），几乎零耗电且回到范围秒连。

### 2. 原版 iOS 图标 + 灵动顶部悬浮横幅
* **原版高清 iOS 图标缓存**：自动通过苹果官方 iTunes Lookup 接口拉取并持久化缓存原版圆角 iOS App 图标，支持微信、QQ、抖音、B站、京东、小红书等完整中文应用名。
* **自定义顶部悬浮横幅**：左侧直接显示原版 iOS 图标与正文（不显示 NotiMirror 图标），支持同联系人连发消息合并（最多 3 行）、不同联系人排队顺次弹出、停留时长（3s/5s/8s）与静音开关、完美遵守系统勿扰模式与息屏状态。
* **智能「视频 / 游戏」迷你单行胶囊**：检测到小米游戏加速或横屏前台视频应用时自动切换为极窄单行胶囊不挡画面，同时彻底排除横屏听背景音乐误触发。

### 3. 跨设备高效联动
* **双向同步清除**：手动划掉悬浮横幅、划掉平板下拉通知栏或点击「清 iPhone」，都会同步清除 iPhone 锁屏上的对应通知（超时自动收起不会误清）。
* **验证码自动识别与复制**：自动识别中英文 4～8 位验证码，支持自动写入平板剪贴板，并在横幅、通知栏与卡片上提供一键「复制验证码」按钮。
* **点击通知直跳本地应用 & 一键开链接**：点击微信/QQ/B站/抖音/京东等通知可直接拉起平板已安装的同名应用；消息内含网址时提供「打开链接」快捷按钮。
* **大屏双栏布局 + 历史持久化 + 关键词/应用屏蔽**：横屏大屏自动启用左侧筛选栏 + 右侧消息流双栏布局；最近 100 条通知自动本地持久化，支持搜索、按 App 筛选及按关键词/应用屏蔽。

---

## 快速上手（以小米平板 HyperOS + iPhone 为例）

1. 前往本仓库 [Releases](https://github.com/shuimujieming/notimirror/releases) 下载最新的 `NotiMirror-v1.x.x-release.apk`（仅约 2.8 MB）并安装到平板。
2. **配对蓝牙**：在小米平板 `设置 → 蓝牙` 主动搜索并配对你的 iPhone。
   * **重要防蹭流量提示**：配对后在小米平板点开 iPhone 右侧详情，**关闭「互联网访问」**（避免平板拉起 iPhone 蓝牙个人热点导致 iPhone 断开 Wi-Fi 走蜂窝流量）。
3. **开启共享系统通知**：打开 iPhone `设置 → 蓝牙` → 点开小米平板右侧 `ⓘ` → 打开 **「共享系统通知」**。
4. **打开 NotiMirror 连接**：授予蓝牙、定位、通知权限，在配对页点击你的 iPhone 即可秒连。
5. **推荐在设置里开启**：
   * **原版图标悬浮横幅**（授予「显示在其他应用上层」权限）
   * **使用情况访问权限**（用于精准识别视频/游戏，排除背景音乐）
6. **小米平板防杀后台三件套**：
   * `设置 → 应用管理 → NotiMirror`：开启 **自启动**，省电策略选 **无限制**，多任务后台界面 **长按加锁**。

---

## 本地编译说明

本项目使用 Gradle + Kotlin + Jetpack Compose（JDK 17 / Android SDK 34）：

```bash
./gradlew testDebugUnitTest assembleDebug
```

如需构建 R8 瘦身正式版，在项目根目录创建 `keystore.properties`（已被 `.gitignore` 忽略）：

```properties
storeFile=your-release.jks
storePassword=***
keyAlias=***
keyPassword=***
```

然后执行 `./gradlew assembleRelease`。

## 开源协议

本项目遵循 [GNU General Public License v3.0 (GPL-3.0)](LICENSE)。
