# 车机原厂桌面适配通道（`targets/`）

本项目通过 `targets/<target>.env` 将**车机平台差异**与**核心增强引擎**解耦，维护目标机型的：
- 原厂桌面底座 APK（`OEM_APK_DEFAULT`）与包名（`OEM_PACKAGE`）
- Smali 注入策略（`OEM_HOOK_PROFILE`）
- 底部常驻空调 Dock 高度与座舱深空融合覆盖层标识（`OEM_DOCK_HEIGHT_DP` / `OEM_DOCK_RRO_*`）
- 单通道正式版 HTTPS OTA 更新路径（`OEM_UPDATE_HOST` / `OEM_UPDATE_PREFIX`）

## 当前目标

| Target ID | 车型 / 系统 | 正式版单通道 OTA 清单 | 状态 |
|---|---|---|---|
| `e03` | 领克 03 · E03（`512` · Android 10 / API 29） | `https://ota.jdoer.com/oem-enhancer/e03/latest.json` | ✅ 主力维护（**`v2.2.1 / 4448`** · 纯夜固定双屏架构） |

> 注：已彻底移除 820A 分支、`preview` 预览版通道及云端应用清单，统一收敛为 E03 单通道正式版 OTA。

## 构建与单通道 OTA 发布

1. **确认原厂桌面底座就位**：`oem-apks/e03/base.apk`（从 E03 实车提取的原厂 `ecarx.launcher3`）。
2. **递增 `version.properties`**：更新 `versionName` 并单调递增 `versionCode`（避免 CDN `immutable` 缓存命中旧包）。
3. **单测、编译打包并发布至正式版 OTA**：
   ```bash
   source ../env.sh

   # 1. 运行 JVM 单元测试
   "$CARDESK_GRADLE" :app:testSystemUnitTest

   # 2. 构建 E03 平台签名正式版 APK
   bash tools/build-oem-enhanced-launcher.sh --target e03

   # 3. 上传 APK、发布 latest.json 并自动校验 HTTPS HTTP/2 200
   bash tools/publish_self_hosted.sh \
     --apk dist/LynkScape-OEM-E03-512-<versionCode>.apk \
     --notes "更新说明..."
   ```
