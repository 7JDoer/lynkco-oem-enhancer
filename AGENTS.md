# `lynkco-oem-enhancer` 项目开发与运维约定（纯 E03 分支 · `v2.3.0`）

本项目为 **领克 03 · E03（`e03_high_arm64`，Android 10 / API 29，固件 `512` · `20.01.01.233740.240512`，`1920×1080 @ 240dpi`）专属分支**，基于 [Bigcaibird/lynkco-oem-enhancer](https://github.com/Bigcaibird/lynkco-oem-enhancer) 二次开发，对外应用名称为 **Neon**，包名保持 `ecarx.launcher3`（AOSP `platform` 证书签名覆盖原厂桌面）。

当前架构基线：**`v2.3.0`（`versionCode = 4449`）纯夜固定双屏座舱与 4GB 系统减负提速架构**（已移除 820A 分支、日间模式、旧四屏与旧桌面 AppWidget 卡片、动态视频壁纸、后台 FFT 频谱、云端应用/插件中心、小咔 AI 联动及 `preview` 预览版通道；完整音源方案见 [docs/audio-source-scheme.md](docs/audio-source-scheme.md)）。

---

## 1. 本地编译与单通道 OTA 环境

- **独立工具链**：`../toolchain/`（Temurin JDK 17、Gradle 8.7、Android SDK API 29、`build-tools 34.0.0`、`apktool 3.0.3`），通过 `source ../env.sh` 激活，不污染系统全局 JDK。
- **原厂桌面底座**：`oem-apks/e03/base.apk`（从实车提取的 E03 512 原厂 `ecarx.launcher3`，已加入 `.gitignore`）。
- **内置底栏覆盖层资产**：`app/src/main/assets/oem-dock-cockpit-overlay.apk`（`com.cardesk.dockcockpit.rro`，由 `tools/build-dock-cockpit-overlay.sh` 构建的 `8 KB` 纯夜座舱深空融合底栏 RRO，支持在设置页一键切换与无损卸载还原原厂默认底栏）。
- **单通道正式版 HTTPS OTA 源**（配置于 `targets/e03.env` 的 `OEM_UPDATE_HOST`，已舍弃 `preview` 预览版通道并关闭第三方外部源，所有下载强制校验 `https://` 与 64 位 `SHA-256`）：
  - 桌面正式版唯一清单：`https://<OEM_UPDATE_HOST>/oem-enhancer/e03/latest.json`
  - 底栏开机秒出加速资源清单：`https://<OEM_UPDATE_HOST>/oem-enhancer/e03/systemui-plugin/latest.json`
  - 云端静态壁纸库：`https://<OEM_UPDATE_HOST>/cardesk/wallpapers.json`
- **注意 CDN 不可变缓存**：`ota.jdoer.com` 对 APK 响应携带 `cache-control: public, max-age=31536000, immutable`，每次构建发布必须单调递增 `version.properties` 中的 `versionCode` 以生成唯一文件名 `LynkScape-OEM-E03-512-<versionCode>.apk`。

## 2. 常用命令

```bash
source ../env.sh

# 运行全量 JVM 单元测试
"$CARDESK_GRADLE" :app:testSystemUnitTest

# 构建 E03 正式版 APK
bash tools/build-oem-enhanced-launcher.sh --target e03

# 发布至单通道正式版 HTTPS OTA（自动清理旧 preview 目录并校验 HTTP/2 200）
bash tools/publish_self_hosted.sh \
  --apk dist/LynkScape-OEM-E03-512-<versionCode>.apk \
  --notes "更新说明..."

# ADB 覆盖安装（务必在驻车 P 挡执行）
adb install -r -d -g dist/LynkScape-OEM-E03-512-<versionCode>.apk

# 拉取车机一键上报的诊断日志包
bash tools/pull_diag_logs.sh
```

## 3. 硬性开发约束

1. **行车安全与无线 ADB 极速采集铁律**：
   - 常规 `adb install`、卸载、重启等变更车机状态的操作应在驻车（P 挡）执行，行车途中严禁拉起干扰驾驶的全屏界面；
   - **无线 ADB `logcat` 必须带 `-b main -t <行数> -s <Tag:*>` 限流**（如 `adb shell "logcat -b main -d -t 400 -s CarDesk/Media:*"`），严禁跑无限制的全量 `logcat -d`（实车行驶态每秒 1,000+ 行总线日志会阻塞回传 15~38 秒）；
   - **大文件与系统 `apk / odex / vdex` 严禁在车机 CPU 上跑整包 `oatdump` 反编译**，必须优先复用本地备份或先 `adb pull` 拉回 Mac 本地后用本机 `dexdump` / `strings` 秒级解析。
2. **零 `!!` 与全链路异常隔离**：`app/src/main/java` 全仓严格保持 **`0` 处 `!!` 非空断言**；所有跨进程 Binder、反射（AdaptAPI / CarService / BluetoothHeadsetClient / Harman / MediaCenter）与 UI 回调均须使用 `runCatching` 安全包裹。
3. **固定双屏与零写库保护**：
   - `OemCardEnhancer.filterBindScreenIds` 仅对桌面主 Workspace（`container == -100`）返回固定双屏 `[9001L, 9002L]`，完整放行 `:appsvr` 应用抽屉（`container == -102`）；
   - `LauncherModel.o00000O` 钩子过滤虚拟屏 ID，严禁向磁盘原厂 `launcher.db` 写入虚拟屏或自定义卡片记录；严禁修改 `CellLayout` 子 View 的 String `tag`。
4. **E03 信号与硬件边界约束**：
   - 严禁读取会导致 E03 VHAL `SIGSEGV` 的 AOSP `DOOR_POS (0x16400B00)` / `WINDOW_POS (0x13400BC0)`；
   - 全车四门与前机盖走 `car_signal` + `PA_McuLog_Panic (0x21708302)` 事件流，后备箱走 `car_signal`，四窗与天窗走 `AdaptapiBody` / `OemWindowController`；
   - 室外温度优先采用联网实时气温与天气，地库无网时回落 `CarSignalManager.getAmbTIndcd() (0x7351..0x7353)` / `VHAL 0x21407351`（屏蔽恒返 `25.0°C` 的模拟 `0x11600703`）。
5. **蓝牙路由与媒体联动**：
   - 「蓝牙语音输入走手机」（`BluetoothVoiceRouteController`）仅控制 `HeadsetClient (profile=16)` 的自动重连优先级并在 `STATE_CONNECTED` 时断开，严禁触碰 `A2dpSink (11)` 与 `AvrcpController`，关闭开关时必须完整恢复 `PRIORITY_AUTO_CONNECT (1000)` 并主动重连车载 HFP；
   - 原车 `com.tencent.wecarflow` 在三方播放器抢占 MediaCenter 焦点后会清空 `CUR_FOCUS_MEDIA_COMP_NAME` 并在后台以 3ms 延迟反向掐断蓝牙播放，须通过 `StockBluetoothGuard` 在非前台/非活跃播放收音机或爱趣听时静默清理并配合 `prepare()` 恢复 `A2dpSinkStreamHandler` 音频焦点，切回蓝牙严禁拉起全屏原车多媒体界面；
   - 多行 LRC 命中时采用 `LyricTimeline.alignLiveIndex` 归一化对齐 + 单调前进锁，严禁用蓝牙单句篡改完整 LRC 行文本。
6. **纯净删除与原厂 100% 还原铁律**：执行「恢复原厂桌面」时必须完整解冻恢复全部 10 项原厂后台候选包、还原底栏 RRO 与 `com.ecarx.systemui.plugin` 开机加速更新、恢复蓝牙 HFP 优先级与自动日夜策略、复原方控/系统栏与 `launcher.db.oem.bak`（若历史存在），卸载后车机与原厂状态 100% 一致。
7. **敏感信息与开源合规**：`../diag-upload.secret`、`oem-apks/`、`dist/`、个人常去地址/电话及服务器公网 IP/私钥严禁入库；完整保留根目录 [LICENSE](LICENSE) 与 `Bigcaibird` 上游来源声明。
