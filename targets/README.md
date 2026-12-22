# 车机原厂桌面适配通道（`targets/`）

本项目通过 `targets/<target>.env` 将**车机平台差异**与**核心增强引擎**解耦，每个目标独立维护：
- 原厂桌面底座 APK（`OEM_APK_DEFAULT`）与包名（`OEM_PACKAGE`）
- Smali 注入策略（`OEM_HOOK_PROFILE`）
- 底部 Dock 高度与座舱融合覆盖层标识（`OEM_DOCK_HEIGHT_DP` / `OEM_DOCK_RRO_*`）
- HTTPS OTA 更新路径（`OEM_UPDATE_HOST` / `OEM_UPDATE_PREFIX`）

## 当前目标

| Target ID | 车型 / 系统 | 正式版清单 | 预览版清单 | 云端应用清单 | 状态 |
|---|---|---|---|---|---|
| `e03` | 领克 E03（512 · Android 10） | `https://ota.jdoer.com/oem-enhancer/e03/latest.json` | `https://ota.jdoer.com/oem-enhancer/e03/preview/latest.json` | `https://ota.jdoer.com/apks/apks.json` | ✅ 主力维护（`v2.1.3 / 4431`） |

## 构建与 OTA 发布

1. **确认原厂桌面底座就位**：`oem-apks/e03/base.apk`（从实车提取的原厂 `ecarx.launcher3`）。
2. **核对 `targets/e03.env` 与 `version.properties`**：确认 `versionCode` / `versionName` 与目标配置（如需更换更新域，可修改 `OEM_UPDATE_HOST`）。
3. **编译打包并发布至 OTA 源**：
   ```bash
   source ../env.sh

   # 构建正式版 & 复打包预览版
   bash tools/build-oem-enhanced-launcher.sh --target e03 --stable
   bash tools/build-oem-enhanced-launcher.sh --target e03 --preview --skip-build

   # 上传 APK、生成 latest.json 并自动执行 HTTPS 200 校验
   bash tools/publish_self_hosted.sh --target e03 --channel stable \
     --apk dist/LynkScape-OEM-E03-512-<versionCode>-stable.apk --notes "更新说明"
   bash tools/publish_self_hosted.sh --target e03 --channel preview \
     --apk dist/LynkScape-OEM-E03-512-<versionCode>-preview.apk --notes "更新说明"
   ```
