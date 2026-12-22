# Neon · 领克 E03 原厂桌面增强版 (`lynkco-oem-enhancer`)

> **来源声明 / Origin Notice**
> 本项目基于 **lynkco-oem-enhancer**（<https://github.com/Bigcaibird/lynkco-oem-enhancer>）二次开发。
>
> `Required Notice: lynkco-oem-enhancer — https://github.com/Bigcaibird/lynkco-oem-enhancer`
>
> Based on lynkco-oem-enhancer (<https://github.com/Bigcaibird/lynkco-oem-enhancer>).

面向领克 03 / E03（Android 10 / API 29，实车固件 `20.01.01.233740.240512 / 691`）的原厂桌面 `ecarx.launcher3` 深度定制与定点增强工程。

当前正式版本：**`v2.1.0`（`versionCode = 4427`）** · 自建 HTTPS OTA：`https://ota.jdoer.com`

---

## 核心特性

### 1. 保留原厂稳定底座 + 精简重构交互
- **100% 保留原厂领克桌面骨架**：原厂实心底栏 Dock（不启用透明毛玻璃 RRO）、`:appsvr` 应用抽屉、高德画中画主屏及全部系统广播。
- **双设计风格 × 5 套主题色一键切换**：支持「灵境（Muse）」与「极简（Minimal）」两套设计体系，以及 5 套主题配色（含极夜萤绿等），设置项原子持久化，重启/重进不回退。
- **日落日出自动日夜模式**：内置经纬度天文算法（[SolarTimes.kt](app/src/main/java/com/cardesk/launcher/core/SolarTimes.kt)），默认按日落/日出同步全车及高德日夜状态。
- **无毛玻璃、文字优先**：移除冗余图标与视觉噪点；裁掉氛围灯、局域网传输、启停控制、自动任务、驾驶模式自动切换、视频壁纸与后台音频 FFT 频谱采集，释放 CPU/内存。

### 2. `-2` 车况主屏与 E03 真车信号适配
- **高对比 03 纯深灰俯视车模**（内置 `assets/car3d/lynk03_clean_darkgray.png`），支持四门 + 前机盖 + 后备箱全车六门/盖事件驱动毫秒级刷新（全关状态保持干净留白）。
- **E03 挡位融合判定**：因 E03 网关未透传变速箱 P 挡锁止信号，在 `GearIndcn (0x743B)` + `DrvrDesDir (0x73FD)` 基础上融合电子手刹灯 `EpbLampReq (0x7432)` 与车速/溜车状态（`VehSpdLgtSafe` / `VehMtnStSafe`），自动区分 P/N/D/R，并订阅 EPB 实时回调无节流推送。
- **仪表盘同口径平均油耗**：优先读取 DIM 仪表盘广播 `CarSignalManager.getFuCnsAvg (0x7356)`，次选 `PA_TS_TripAverageConsumption`（支持 `PAFloatType` 与 `areaId = 0x20000000`），避免被单程分段桶拉偏。
- **「监测与快捷」精简弹窗 + 车机快捷入口**：空调（`HvacControlService` 官方通道）、车辆设置（`CLEAR_TASK` 清理蓝牙残留态）、蓝牙设置、我的汽车、**信号自检**（含挡位与油耗原始寄存器实时核验及一键刷新）。

### 3. `-1` 歌词与场景屏（`1 : 2 : 1` 黄金三卡）
- **左卡（导航）**：高德实时 TBT 引导 / 巡航道路名 / 待机快捷「回家 / 去公司」。
- **中卡（宽幅媒体控制 + 三态音源切换）**：
  - 支持 `[ QQ音乐 / 酷狗… ] [ 蓝牙 ] | [ CarPlay ]` 快速切源（长按车机源切换默认播放器，切车机待机不抢播）；
  - **蓝牙长标题/播客防误杀**：跨音源切歌不继承旧标题，播客期数、冒号结构标题与 ≥10 分钟长音频不再被误判为滚动歌词；
  - **无蓝牙会话自动唤起**：点击蓝牙且当前无蓝牙会话时，通过 Android 10 AVRCP `BluetoothMediaBrowserService` → E03 `IMediaCenterInternalApiSvc(SOURCE_TYPE_BT=2)` → 原车多媒体宿主三级兜底自动唤起；
  - **CarPlay 防误触保护**：独立分隔线 + 宽间距隔离，首次点击进入 3 秒「再点确认」武装态，彻底杜绝行车误触跳转全屏。
- **右卡（快捷应用）**：默认高德地图 / QQ音乐 / EasyPlay / 蓝牙设置，支持长按自定义。

### 4. 设置体系（7 大分组）与运维能力
- 精简重组为 **外观与日夜 / 壁纸与歌词 / 方向盘与按键 / 媒体源 / 更新与插件 / 维护与重启 / 高级与关于**。
- **双源云端应用 & 壁纸**：自建源（可通过 `OEM_UPDATE_HOST` 配置）优先，上游源过滤掉 820A 应用；支持单项插件/云应用安全卸载。
- **双层诊断日志一键上报**：应用日志（封顶 4MB / 8 份）+ 系统双层 `logcat` 快照一键上传至自建服务器（Token 通过本地 `../diag-upload.secret` 或 `OEM_DIAG_UPLOAD_TOKEN` 环境变量注入，绝不入库），配合 `tools/pull_diag_logs.sh` 拉回本地排查。
- **ADB 管理**：支持一键开启有线/无线 ADB 与直达开发者调试页。

---

## 本地构建与自建 OTA 发版

```bash
# 1. 激活独立工具链环境（JDK 17 / Gradle 8.7 / Android SDK API 29 / Apktool 3.0.3）
source ../env.sh

# 2. 构建 E03 正式版与预览版 APK（AOSP platform 证书签名，需先放好 oem-apks/e03/base.apk）
bash tools/build-oem-enhanced-launcher.sh --target e03 --stable
bash tools/build-oem-enhanced-launcher.sh --target e03 --preview --skip-build

# 3. 发布至自建 HTTPS OTA 源（默认通过 APP_UPDATER_SSH / OEM_UPDATE_HOST 配置）
bash tools/publish_self_hosted.sh --target e03 --channel stable \
  --apk dist/LynkScape-OEM-E03-521-<versionCode>-stable.apk --notes "更新说明"
bash tools/publish_self_hosted.sh --target e03 --channel preview \
  --apk dist/LynkScape-OEM-E03-521-<versionCode>-preview.apk --notes "更新说明"

# 4. 拉取车机上报的诊断日志包
bash tools/pull_diag_logs.sh
```

---

## 开源许可与致谢（License & Attribution）

本项目遵循原作者的开源许可协议：**PolyForm Noncommercial License 1.0.0** 并附带**附加署名要求（Attribution Requirement）**，完整许可条款见根目录 [LICENSE](LICENSE) 文件。

- **原作者与上游仓库**：`roy.wang`（GitHub: [@Bigcaibird](https://github.com/Bigcaibird)）
  - 上游仓库：[Bigcaibird/lynkco-oem-enhancer](https://github.com/Bigcaibird/lynkco-oem-enhancer)
- **使用范围**：非商业用途免费（个人学习、研究、改装自己的车机、非商业开源项目等）；任何商业用途须先获得原作者书面授权。
- **再分发要求**：以任何形式分发本项目或其修改版时，须保留 [LICENSE](LICENSE) 全文、原始版权声明及 `Required Notice: lynkco-oem-enhancer — https://github.com/Bigcaibird/lynkco-oem-enhancer`。
