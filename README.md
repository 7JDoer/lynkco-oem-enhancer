# <img src="docs/screenshots/neon-icon.png" width="34" align="absmiddle" alt="Neon Icon" /> Neon · 领克 E03 原厂桌面增强版 (`lynkco-oem-enhancer`)

> **来源声明 / Origin Notice**
> 本项目基于 **lynkco-oem-enhancer**（<https://github.com/Bigcaibird/lynkco-oem-enhancer>）二次开发。
>
> `Required Notice: lynkco-oem-enhancer — https://github.com/Bigcaibird/lynkco-oem-enhancer`
>
> Based on lynkco-oem-enhancer (<https://github.com/Bigcaibird/lynkco-oem-enhancer>).

面向 **领克 03 · E03（`e03_high_arm64`，Android 10 / API 29，固件 `512` · `20.01.01.233740.240512`，`1920×1080 @ 240dpi`）** 的原厂桌面 `ecarx.launcher3` 深度定制与定点增强工程，与配套语音工程 **[lynkco-xiaoka-ai](https://github.com/7JDoer/lynkco-xiaoka-ai)（小咔 AI 语音增强版）** 深度协同。

当前版本：**`v2.1.5`（`versionCode = 4433`）** · HTTPS OTA：`https://ota.jdoer.com`

---

## E03 实车界面预览（`v2.1.5` 夜间 / 日间双模式）

> 以下全部截图均为 **领克 03 · E03（`512` 固件，`1920×1080 @ 240dpi`）** 实车直出（当前演示主题色：**极夜萤绿** + **座舱融合实心底栏**）。

### 1. `-2` 车况主屏 &「监测与快捷」精简双栏弹窗

| 夜间模式（曜石深灰实心底栏） | 日间模式（柔雾灰白实心底栏） |
| :---: | :---: |
| ![车况主屏 · 夜间](docs/screenshots/01-vehicle-night.jpg) | ![车况主屏 · 日间](docs/screenshots/01-vehicle-day.jpg) |
| ![监测与快捷弹窗 · 夜间](docs/screenshots/02-monitor-night.jpg) | ![监测与快捷弹窗 · 日间](docs/screenshots/02-monitor-day.jpg) |

### 2. `-1` 沉浸歌词与 `1 : 2 : 1` 三态音源场景屏 & 第 `0` 屏高德实时画中画

| 夜间模式 | 日间模式 |
| :---: | :---: |
| ![-1 场景屏 · 夜间](docs/screenshots/03-lyric-scene-night.jpg) | ![-1 场景屏 · 日间](docs/screenshots/03-lyric-scene-day.jpg) |
| ![第 0 屏高德画中画 · 夜间](docs/screenshots/04-home-pip-night.jpg) | ![第 0 屏高德画中画 · 日间](docs/screenshots/04-home-pip-day.jpg) |

### 3. 第 `+1` 屏增强时钟天气日出日落卡 & 原厂应用抽屉（方案 6「暗夜内刃」图标）

| 夜间模式 | 日间模式 |
| :---: | :---: |
| ![时钟天气增强卡 · 夜间](docs/screenshots/05-weather-cards-night.jpg) | ![时钟天气增强卡 · 日间](docs/screenshots/05-weather-cards-day.jpg) |
| ![原厂应用抽屉 · 夜间](docs/screenshots/06-app-drawer-night.jpg) | ![原厂应用抽屉 · 日间](docs/screenshots/06-app-drawer-day.jpg) |

### 4. 统一 Neon 设置中心、双态音源记忆、云端应用库与小咔 AI 配置面板

| 夜间模式 | 日间模式 / 弹窗详情 |
| :---: | :---: |
| ![外观与日夜 · 夜间](docs/screenshots/07-settings-appearance-night.jpg) | ![外观与日夜 · 日间](docs/screenshots/07-settings-appearance-day.jpg) |
| ![云端应用库 · 夜间](docs/screenshots/08b-settings-cloud-night.jpg) | ![云端应用库 · 日间](docs/screenshots/08b-settings-cloud-day.jpg) |
| ![音乐与小咔 · 双态音源记忆](docs/screenshots/08-settings-media-night.jpg) | ![居中无跳动在线更新弹窗](docs/screenshots/08c-update-dialog-night.jpg) |
| ![小咔 AI 车机配置面板 · 夜间](docs/screenshots/09-xiaoka-panel-night.jpg) | ![小咔 AI 车机配置面板 · 日间](docs/screenshots/09-xiaoka-panel-day.jpg) |

---

## 开机静默极速进桌面优化（Cold-Start & Silent Boot Architecture）

针对车机冷启动点火时 T-Box 拨号、高德导航初始化与系统服务高并发争抢 CPU / Binder 的痛点，Neon 对进入桌面的全链路进行了**「零打扰、零跳屏、零首帧阻塞」**专项重构（E03 实车诊断快照实测首帧绘制 **`draw:bg = 0 ms`、`draw:scene = 3 ms`**）：

1. **四段式分层异步冷启动管线（Zero-Blocking Staged Pipeline）**
   - **`Phase 0`（`0 ms` 首帧合成前）**：`onLauncherResume` 仅执行内存级主题配置读取、挂载不透明 `OemWallpaperHost`（实测 `draw:bg = 0 ms`），并以 `0 ms Handler.post`（取代旧版 `150 ms` 延迟补挂）在首帧落定前一次性完成 `-1` 场景屏挂载与默认屏定位（实测 `draw:scene = 3 ms`），**彻底消除开机进桌面闪屏与跳回第 `0` 屏现象**；
   - **`Phase 1a`（`+350 ms`）**：异步初始化 `ECARX AdaptAPI / VHAL` 车控网关与后台独立信号采样线程，UI 线程仅按需消费内存就绪快照，严禁主线程同步轮询 Binder；
   - **`Phase 1b`（`+750 ms` 独立后台线程）**：在 `cardesk-oem-keys-init` 后台线程挂载 `MusicController` 媒体会话追踪与 `OemKeyRegistry` 方控按键通道；
   - **`Phase 2`（`+2500 ms ~ +4500 ms` `THREAD_PRIORITY_BACKGROUND` 低优后台线程）**：待桌面交互完全稳定后，再依次静默执行保活服务、日出日落全局日夜校对、`+4500 ms` 座舱实心底栏 RRO 状态核对（已生效态**零 overlay 切换、零重绘闪烁**）、`+5500 ms` 海拔 GPS 监听、`+6000 ms` 向小咔 AI 静默同步当前主题/城市天气快照以及遗留缓存清理。
2. **开机 100% 静默零打扰 & 消除双层整屏过度绘制**
   - **彻底移除开机自动联网检查更新与弹窗**：避免冷启动期网络争抢与行车起步弹窗干扰，在线更新仅在「设置 → 更新与应用」按需触发；
   - **单次系统栏 IPC 复位**：进程生命周期内缓存 `statusBarResetDone` 状态，避免每次回桌面重复反射调用 `StatusBarManager.disable(0)`；
   - **剥离原厂冗余窗口底图**：在 `onResume + 450 ms` 自动清除原厂 `BaseFragmentActivity.updateBgAsync()` 异步铺设的 `1920×1080` 底层背景图，消除整屏双层 Overdraw。
3. **代码与常驻运行时深度瘦身**
   - 累计裁除约 **3.7 万行**旧独立桌面死代码、820A 分支、视频壁纸解码器、后台 `Visualizer` 音频 FFT 频谱采集、氛围灯、启停控制、局域网传输与无用手机融合卡片，大幅降低 DEX 类加载与常驻内存占用。

---

## 核心特性

### 1. 保留原厂稳定底座 + 单一 Neon 座舱设计语言
- **100% 保留原厂领克桌面骨架**：保留原厂底部空调 Dock 键位、`:appsvr` 应用抽屉、高德画中画主屏及全部系统广播。
- **单一 Neon 设计体系 × 5 套四字主题色**：统一收敛为单一高辨识度 **Neon** 座舱风格（防眩哑光矿石实底、顶部 `1px` 微高光收边、同心圆角层级、矢量居中指示箭头、等宽 `tnum` 动态读数与弹性触感反馈），搭配 **「暗夜内刃」应用图标** 与 **5 套主题配色（石墨钴蓝 / 玄碳炽橙 / 黑曜暖炭 / 缪斯霜紫 / 极夜萤绿）**，原子持久化且跨进程同步至小咔 AI 车机配置面板与手机扫码页。
- **底栏 (Dock) 座舱融合与一键无损还原**：内置 `8 KB` 纯实心座舱融合底栏覆盖层（`com.cardesk.dockcockpit.rro`，夜间曜石深灰 / 日间柔雾灰白 + 壁纸底边 `1px` 收边线 + 卡片/翻页圆点黄金对齐），支持在「设置 → 外观与日夜 → 底栏样式」一键无损切回原厂默认底栏。
- **离线天文日出/日落自动日夜**：内置 NOAA 离线天文日出/日落算法（[SolarTimes.kt](app/src/main/java/com/cardesk/launcher/core/SolarTimes.kt)），离线地库亦可精准联动全车日夜主题。

### 2. `-2` 车况主屏与 E03 真车仪表级信号对齐
- **高对比 03 纯深灰俯视数字孪生**（内置 `assets/car3d/lynk03_clean_darkgray.png`），支持四门 + 前机盖 + 后备箱全车六门/盖事件驱动毫秒级刷新（全关状态静默留白，移除冗余车模切换开关与读不到的空 VIN 占位项）。
- **E03 极简 `P / R / D` 三挡显示**：顺应 E03 网关硬件边界，车况屏直接移除 `N` 挡展示，仅保留 `P / R / D` 三挡（基于 `GearIndcn (0x743B)` + `DrvrDesDir (0x73FD)` 硬件直出，零启发式误判）。
- **仪表盘 `行程2` 同口径全程油耗 & 实测车外环温**：
  - 接入 `CarSignalManager.getAmbTIndcd() (0x7351..0x7353)` 及 `VHAL 0x21407351` 车外实测环境温度（同时向小咔 AI 同步实时天气与环温快照）；
  - 重构全行程油耗融合算法（`PA_TS_fuelStats100` + `PA_TS_fuelStats10` 分段桶余数 + 城市驻车怠速燃油补偿 + `FuCnsAvg` 优先通道），与仪表盘 `行程2` 平均油耗读数精准对齐。
- **「监测与快捷」精简双栏弹窗**：传感器实时监测 + 经实车核验的 5 项快捷入口（空调、车辆设置、蓝牙设置、我的汽车、信号自检）。

### 3. `-1` 歌词与场景屏（`1 : 2 : 1` 黄金三卡）& 智能音源协同
- **左卡（导航）**：高德实时 TBT 引导 / 巡航道路名 / 待机快捷「回家 / 去公司」。
- **中卡（宽幅媒体控制 + 三态音源切换与双态持久化记忆）**：
  - **激活音源与车机默认播放器彻底解耦**：支持 `[ 车机 ] [ 蓝牙 ] | [ CarPlay ]` 快速切源，「当前激活音源（车机 / 蓝牙）」与「车机默认播放器（QQ 音乐）」独立持久化记忆，冷启动/重启桌面绝不将蓝牙记忆覆盖回 QQ 音乐；切源自带 8 秒尾音竞态锁与 15 秒慢网旧播放器延迟抢焦点压制（彻底拦截 4G 慢网下 QQ 音乐电台延迟起播反抢蓝牙焦点）；
  - **E03 蓝牙 A2DP 硬件 Offload 适配 & 长标题/播客防误杀**：针对 E03 蓝牙协议栈固定上报 `position=0` 的硬件 Offload 特性豁免伪停滞判定（播客全程保持真实播放态与持久媒体卡片记忆）；跨音源切歌不继承旧标题，播客期数、结构化标题及 `≥20 分钟` 长音频跳过在线歌词反查，绝不误判为滚动歌词；
  - **无蓝牙会话三级自动唤起 & 隔夜蓝牙静默预激活**：点击蓝牙或无会话按播放键/方控播放键/语音播放时，若当前记忆音源为蓝牙则自动走蓝牙唤醒链路（不再误拉起 QQ 音乐）；熄火前为蓝牙音源时，下次点火及手机蓝牙重连后后台静默下发 `BluetoothMediaBrowserService.onPrepare()` 预激活 A2DP Sink 焦点（100% 静音不自启，手机点播客即刻出声，免进原车「多媒体」）；
  - **CarPlay 防误触保护**：独立分隔线 + 宽间距物理隔离，首次点击进入 3 秒「再点确认」武装态，杜绝行车误触切走画面。
- **右卡（快捷应用）**：默认高德地图 / QQ 音乐 / EasyPlay / 蓝牙设置，支持长按自定义。
- **四级方控智能音源调度与小咔 AI V3 单通道精准控音**：
  - **四级方控路由**：① 混音器真实出声音源优先 → ② CarPlay 按键中继防抢焦点 → ③ 全暂停恢复最近存活会话 → ④ 无任何存活会话时**仅按「播放/暂停键」**按当前记忆音源唤醒蓝牙音乐或冷启动 QQ 音乐；
  - **小咔 AI 单通道联动**：通过受 `WRITE_SECURE_SETTINGS` 权限保护的 `com.cardesk.media.VOICE_CMD` 定向广播统一承接小咔 AI 语音控音（播放/暂停/切歌/重播/快进快退 N 秒/单曲·随机·列表循环/收藏/推荐音乐/搜歌点播），彻底杜绝唤醒爱趣听或双倍切歌。

### 4. 设置体系（7 大分组）、单一可信源与 100% 纯净无痕还原
- 精简重组为 **外观与日夜 / 壁纸与歌词 / 方向盘与按键 / 媒体源（安装小咔 AI 后扩展为「音乐与小咔」） / 更新与应用 / 维护与重启 / 高级与关于** 共 7 页。
- **单一 HTTPS 云端源 & 强完整性校验**：「更新与应用」统一收口 `在线更新` 与 `云端应用` 双 Tab（移除全部冗余「自建」文案，彻底关闭第三方外部源），统一托管于 `https://ota.jdoer.com`，所有下载强制要求 `https://` 与非空 64 位十六进制 `SHA-256` 校验；下载进度采用等宽 `tnum` 无跳动排版，系统增强补丁（如小咔 AI）安装后自动热重载生效。
- **100% 纯净删除与原厂无痕还原**：
  - 首次向原厂 `launcher.db` 注入 `-2` 车辆页前自动生成 `launcher.db.oem.bak` 纯净快照；
  - 执行「一键卸载并恢复原厂桌面」时，自动先行通知小咔 AI 销毁私有加密配置、Android Keystore 密钥与缓存并同步卸载小咔 AI 与底栏 RRO 覆盖包，同时还原原厂自动日夜策略、方控按键、系统栏与 `launcher.db.oem.bak`，确保卸载后车机系统与安装前 100% 一致。
- **三通道诊断日志一键上报 & ADB 管理**：应用环形日志（封顶 4MB / 8 份）+ 系统 `logcat` 快照 + 独立 `logcat-xiaoka.txt` 语音专项通道一键加密上报（配合 `tools/pull_diag_logs.sh` 拉回排查）；支持一键开启有线/无线 ADB 与直达开发者选项。

---

## 本地构建与 OTA 发版

```bash
# 1. 激活独立工具链环境（JDK 17 / Gradle 8.7 / Android SDK API 29 / Apktool 3.0.3）
source ../env.sh

# 2. 构建 E03 正式版与预览版 APK（AOSP platform 证书签名，需先放好 oem-apks/e03/base.apk）
bash tools/build-oem-enhanced-launcher.sh --target e03 --stable
bash tools/build-oem-enhanced-launcher.sh --target e03 --preview --skip-build

# 3. 发布至 HTTPS OTA 源（默认通过 APP_UPDATER_SSH / OEM_UPDATE_HOST 配置）
bash tools/publish_self_hosted.sh --target e03 --channel stable \
  --apk dist/LynkScape-OEM-E03-512-<versionCode>-stable.apk --notes "更新说明"
bash tools/publish_self_hosted.sh --target e03 --channel preview \
  --apk dist/LynkScape-OEM-E03-512-<versionCode>-preview.apk --notes "更新说明"

# 4. 发布/更新配套云端应用（如小咔 AI 语音增强版）
bash tools/publish_self_apks.sh \
  --apk ../lynkco-xiaoka-ai/dist/GKAIServiceUI_e03_ai_v2.1.4.apk \
  --name "小咔 AI 语音增强（E03 Neon 专属版 v2.1.4）"

# 5. 拉取车机上报的诊断日志包
bash tools/pull_diag_logs.sh
```

---

## 开源许可与致谢（License & Attribution）

本项目遵循原作者的开源许可协议：**PolyForm Noncommercial License 1.0.0** 并附带**附加署名要求（Attribution Requirement）**，完整许可条款见根目录 [LICENSE](LICENSE) 文件。

- **原作者与上游仓库**：`roy.wang`（GitHub: [@Bigcaibird](https://github.com/Bigcaibird)）
  - 上游仓库：[Bigcaibird/lynkco-oem-enhancer](https://github.com/Bigcaibird/lynkco-oem-enhancer)
- **使用范围**：非商业用途免费（个人学习、研究、改装自己的车机、非商业开源项目等）；任何商业用途须先获得原作者书面授权。
- **再分发要求**：以任何形式分发本项目或其修改版时，须保留 [LICENSE](LICENSE) 全文、原始版权声明及 `Required Notice: lynkco-oem-enhancer — https://github.com/Bigcaibird/lynkco-oem-enhancer`。
