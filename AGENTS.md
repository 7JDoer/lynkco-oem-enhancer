# `lynkco-oem-enhancer` 项目开发与运维约定（纯 E03 分支）

本项目当前为 **领克 E03（`e03_high_arm64`，Android 10 / API 29，固件 `512` · `20.01.01.233740.240512`）专属分支**，基于 [Bigcaibird/lynkco-oem-enhancer](https://github.com/Bigcaibird/lynkco-oem-enhancer) 二次开发，已移除 820A 平台支持与旧独立桌面死代码，采用单一 **Neon** 视觉设计体系，对外名称为 **Neon**，包名保持 `ecarx.launcher3`（AOSP `platform` 证书签名覆盖原厂桌面）。

---

## 1. 本地编译与发版环境

- **独立工具链**：`../toolchain/`（Temurin JDK 17、Gradle 8.7、Android SDK API 29、`build-tools 34.0.0`、`apktool 3.0.3`），通过 `source ../env.sh` 激活，不污染系统全局 JDK。
- **原厂桌面底座**：`oem-apks/e03/base.apk`（从实车提取的 E03 512 原厂 `ecarx.launcher3`，已加入 `.gitignore`）。
- **内置底栏覆盖层资产**：`app/src/main/assets/oem-dock-cockpit-overlay.apk`（`com.cardesk.dockcockpit.rro`，由 `tools/build-dock-cockpit-overlay.sh` 构建的 `8 KB` 纯实心座舱融合底栏 RRO，支持在设置页一键切换与无损卸载还原原厂底栏）。
- **HTTPS 云端源**（默认域配置于 `targets/e03.env` 的 `OEM_UPDATE_HOST`，已关闭第三方外部应用源，所有 APK 下载强制校验 `https://` 与 64 位 `SHA-256`）：
  - 正式版：`https://<OEM_UPDATE_HOST>/oem-enhancer/e03/latest.json`
  - 预览版：`https://<OEM_UPDATE_HOST>/oem-enhancer/e03/preview/latest.json`
  - 云端壁纸：`https://<OEM_UPDATE_HOST>/cardesk/wallpapers.json`
  - 云端应用（含纯 E03 小咔 AI 语音增强 `GKAIServiceUI_e03_ai_v2.1.3.apk`）：`https://<OEM_UPDATE_HOST>/apks/apks.json`

## 2. 常用命令

```bash
source ../env.sh

# 构建正式版 & 复打包预览版
bash tools/build-oem-enhanced-launcher.sh --target e03 --stable
bash tools/build-oem-enhanced-launcher.sh --target e03 --preview --skip-build

# 发布桌面 OTA（若切换 WiFi 后 SSH 复用卡住，先清理 ~/.ssh/cm-* 复用套接字）
bash tools/publish_self_hosted.sh --target e03 --channel stable --apk dist/LynkScape-OEM-E03-512-<code>-stable.apk --notes "..."
bash tools/publish_self_hosted.sh --target e03 --channel preview --apk dist/LynkScape-OEM-E03-512-<code>-preview.apk --notes "..."

# 发布/更新云端应用清单（自动按 packageName 去重并清理旧包）
bash tools/publish_self_apks.sh --apk ../lynkco-xiaoka-ai/dist/GKAIServiceUI_e03_ai_v2.1.3.apk --name "小咔 AI 语音增强（E03 Neon 专属版 v2.1.3）"

# ADB 覆盖安装（务必在驻车 P 档执行）
adb install -r -d -g dist/LynkScape-OEM-E03-512-<code>-stable.apk

# 拉取车机上报的诊断日志
bash tools/pull_diag_logs.sh
```

## 3. 硬性开发约束

1. **行车安全第一**：严禁在用户行驶中执行 `adb install`、`kill`、`input` 等变更车机状态的命令；行驶中仅允许只读采集。
2. **严禁修改 `CellLayout` 子 View 的 String `tag`**：原厂 `Workspace.mapOverItems()` 会强转子 View 的 `tag` 为 `ItemInfo`，自定义宿主严禁设置 String tag。
3. **E03 信号口径约束**：
   - 车身六门/盖走 `car_signal` 通道 `DoorSts2` 枚举（`0=Ukwn, 1=Opend, 2=Clsd`）+ `PA_McuLog_Panic (0x21708302)`，严禁读取会导致 VHAL `SIGSEGV` 的 AOSP `DOOR_POS` / `WINDOW_POS`；
   - 标准 VHAL `0x11400400 (GEAR_SELECTION)` 在 E03 上常年为 `status=2 (UNAVAILABLE)` 死值，车况屏已精简去掉 `N` 挡，仅保留 `P / R / D` 三挡显示（走 `EcarxSignals` + `CarSignalMath.resolveE03Gear` 读取 `GearIndcn + DrvrDesDir`）；
   - 车外环境温度走 `CarSignalManager.getAmbTIndcd() (0x7351..0x7353)` / `VHAL 0x21407351`（屏蔽恒返 `25.0°C` 的模拟 `ENV_OUTSIDE_TEMPERATURE`）；
   - 平均油耗优先读有效 DIM `FuCnsAvg (0x7356)`，并融合 `PA_TS_fuelStats100 + PA_TS_fuelStats10` 分段桶与驻车怠速燃油还原仪表盘 `行程2` 同口径全程油耗。
4. **纯净删除与原厂 100% 还原铁律**：
   - 桌面、底栏 RRO（`com.cardesk.dockcockpit.rro`）与配套云应用（`lynkco-xiaoka-ai` / `com.ecarx.xiaokagui`）的一切持久化修改必须支持零残留回退；
   - 执行「一键卸载并恢复原厂桌面」时，必须联动触发小咔 AI 自毁私有加密数据与 Keystore 密钥并卸载小咔 AI 与底栏 RRO 覆盖包，同时还原原厂自动日夜策略、方控/系统栏与 `launcher.db.oem.bak` 备份，保证卸载后与安装前系统一模一样。
5. **跨组件控音与 IPC 安全边界**：
   - 方控桥接遵循四级音源路由（真实混音器出声态优先并同步记忆当前音源 → CarPlay `isRelayOnly` 按键中继 → 最近暂停会话 → 无音源仅播放键冷拉起 QQ 音乐）；
   - 小咔 AI 语音控音唯一走 `com.cardesk.media.VOICE_CMD` 定向广播，双端控制广播（`VOICE_CMD` / `AI_CMD`）均须挂载 `android.permission.WRITE_SECURE_SETTINGS` 权限保护。
6. **敏感凭据不入库**：`../diag-upload.secret`、`oem-apks/`、`dist/` 及任何服务器公网 IP / 私钥严禁提交或打印到日志。
7. **分支管理与许可**：`upstream-main` 跟踪上游原仓库，本地 E03 定制开发在 `main` 分支进行；须完整保留根目录 [LICENSE](LICENSE) 与原作者署名声明。
