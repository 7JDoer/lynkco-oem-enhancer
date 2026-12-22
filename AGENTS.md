# `lynkco-oem-enhancer` 项目开发与运维约定（纯 E03 分支）

本项目当前为 **领克 E03（`e03_high_arm64`，Android 10 / API 29，固件 `20.01.01.233740.240512 / 691`）专属分支**，基于 [Bigcaibird/lynkco-oem-enhancer](https://github.com/Bigcaibird/lynkco-oem-enhancer) 二次开发，已移除 820A 平台支持，对外名称为 **Neon**，包名保持 `ecarx.launcher3`（AOSP `platform` 证书签名覆盖原厂桌面）。

---

## 1. 本地编译与发版环境

- **独立工具链**：`../toolchain/`（Temurin JDK 17、Gradle 8.7、Android SDK API 29、`build-tools 34.0.0`、`apktool 3.0.3`），通过 `source ../env.sh` 激活，不污染系统全局 JDK。
- **原厂桌面底座**：`oem-apks/e03/base.apk`（从实车提取的 E03 691 原厂 `ecarx.launcher3`，已加入 `.gitignore`）。
- **自建 OTA 源**（默认域配置于 `targets/e03.env` 的 `OEM_UPDATE_HOST`）：
  - 正式版：`https://<OEM_UPDATE_HOST>/oem-enhancer/e03/latest.json`
  - 预览版：`https://<OEM_UPDATE_HOST>/oem-enhancer/e03/preview/latest.json`
  - 云端壁纸：`https://<OEM_UPDATE_HOST>/cardesk/wallpapers.json`
  - 自建云应用：`https://<OEM_UPDATE_HOST>/apks/apks.json`

## 2. 常用命令

```bash
source ../env.sh

# 构建正式版 & 复打包预览版
bash tools/build-oem-enhanced-launcher.sh --target e03 --stable
bash tools/build-oem-enhanced-launcher.sh --target e03 --preview --skip-build

# 发布到自建 OTA（若切换 WiFi 后 SSH 复用卡住，先清理 ~/.ssh/cm-* 复用套接字）
bash tools/publish_self_hosted.sh --target e03 --channel stable --apk dist/LynkScape-OEM-E03-521-<code>-stable.apk --notes "..."
bash tools/publish_self_hosted.sh --target e03 --channel preview --apk dist/LynkScape-OEM-E03-521-<code>-preview.apk --notes "..."

# ADB 覆盖安装（务必在驻车 P 档执行）
adb install -r -d -g dist/LynkScape-OEM-E03-521-<code>-stable.apk

# 拉取车机上报的诊断日志
bash tools/pull_diag_logs.sh
```

## 3. 硬性开发约束

1. **行车安全第一**：严禁在用户行驶中执行 `adb install`、`kill`、`input` 等变更车机状态的命令；行驶中仅允许只读采集。
2. **严禁修改 `CellLayout` 子 View 的 String `tag`**：原厂 `Workspace.mapOverItems()` 会强转子 View 的 `tag` 为 `ItemInfo`，自定义宿主严禁设置 String tag。
3. **E03 信号口径约束**：
   - 车身六门/盖走 `car_signal` 通道 `DoorSts2` 枚举（`0=Ukwn, 1=Opend, 2=Clsd`），不要用死值 VHAL 覆盖；
   - 标准 VHAL `0x11400400 (GEAR_SELECTION)` 在 E03 上常年为 `status=2 (UNAVAILABLE)` 死值，挡位必须走 `EcarxSignals` + `CarSignalMath.resolveE03Gear`（`GearIndcn + DrvrDesDir + EpbLampReq + VehSpdLgtSafe/VehMtnStSafe`）；
   - 平均油耗优先读 DIM 仪表盘 `FuCnsAvg (0x7356)`，其次 `PA_TS_TripAverageConsumption`（`PAFloatType`, `area=0x20000000`）。
4. **敏感凭据不入库**：`../diag-upload.secret`、`oem-apks/`、`dist/` 严禁提交或打印到日志。
5. **分支管理与许可**：`upstream-main` 跟踪上游原仓库，本地 E03 定制开发在 `main` 分支进行；须完整保留根目录 [LICENSE](LICENSE) 与原作者署名声明。
