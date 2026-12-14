# `lynkco-oem-enhancer` 项目操作约定

本项目是领克原厂桌面（`ecarx.launcher3`）增强项目，同时支持 **820A** 和 **E03** 两套车机目标。

## 1. 双车机验证环境（硬性要求）

**任何修改都必须在对应车型的车机复原 AVD 上实测验证**，只编译通过或只在单机型跑过都不算完成：

| 目标 (`--target`) | 验证 AVD | 端口 | 系统 / 分辨率 | 一键启动命令 | 截图命令 |
|---|---|---|---|---|---|
| **`820a`**（领克 820A / 753） | `Lynkco_820A_car15_arm64` | **5572**（`emulator-5572`） | Android 9 (API 28) ARM64，1920×1080 @160dpi | `cd /Users/roy/Documents/desktopapp/Lynkco-AAOS28-820A-share-202611161049 && bash tools/car-avd-up.sh --mock-vehicle` | `adb -s emulator-5572 emu screenrecord screenshot <路径>` |
| **`e03`**（领克 E03 / 521） | `E03_high_arm64` | **5574**（`emulator-5574`） | Android 10 (API 29) ARM64，1920×1080 @240dpi | `cd /Users/roy/Documents/desktopapp/E03-Dolphin-AAOS29-share-20261212 && bash tools/e03-up.sh` | `adb -s emulator-5574 emu screenrecord screenshot <路径>` |

### 验证规范
- **820A 目标**在 `Lynkco_820A_car15_arm64`（`emulator-5572`）上验证；
- **E03 目标**在 `E03_high_arm64`（`emulator-5574`）上验证；
- 改动涉及公共逻辑（如首页分栏、高德画中画、卡片增强、冷启动初始化、主题/壁纸等）时，**两台 AVD 都必须构建并实测**；
- 判定标准：**真实截图 + logcat（无 FATAL/崩溃/关键报错）+ `dumpsys`/运行状态**，两套 AVD 均固定使用 `emu screenrecord screenshot` 截图（`screencap` 不可用）。

## 2. 构建与安装命令

```bash
# 构建 820A 并安装到 emulator-5572
bash tools/build-oem-enhanced-launcher.sh --target 820a --channel preview --out dist/test-820a.apk
adb -s emulator-5572 install -r -d -g dist/test-820a.apk

# 构建 E03 并安装到 emulator-5574
bash tools/build-oem-enhanced-launcher.sh --target e03 --channel preview --out dist/test-e03.apk
adb -s emulator-5574 install -r -d -g dist/test-e03.apk
```
