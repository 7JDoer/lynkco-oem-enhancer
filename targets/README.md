# 多车机原厂桌面适配通道（`targets/`）

本项目通过 `targets/<target>.env` 将**车机平台差异**与**核心增强引擎**解耦，每个车机型号拥有独立的：
- 原厂桌面底座 APK（`OEM_APK_DEFAULT`）与包名（`OEM_PACKAGE`）
- Smali 注入策略（`OEM_HOOK_PROFILE`）
- 底部 Dock 高度与 RRO 覆盖包配置（`OEM_DOCK_HEIGHT_DP` / `OEM_DOCK_RRO_*`）
- 独立 Cloudflare R2 在线更新路径（`OEM_UPDATE_PREFIX`，避免跨车型误更新）

## 已有目标

| Target ID | 车型 / 系统 | 正式版清单 | 开发版清单 | 状态 |
|---|---|---|---|---|
| `e03` | 领克 E03（512/691） | `oem-enhancer/e03/latest.json` | `oem-enhancer/e03/preview/latest.json` | ✅ 主力适配 |

## 快速接入新车型（以 E03 为例）

1. **放入原厂桌面 APK**：将提取的 E03 原厂桌面放到 `oem-apks/e03/base.apk`（或构建时传 `--oem-apk <路径>`）。
2. **核对 `targets/e03.env`**：确认 `OEM_PACKAGE`（如 `ecarx.launcher3` 或其他包名）、`OEM_DOCK_HEIGHT_DP` 以及是否需要 E03 专属 RRO。
3. **补全运行时与 Smali 钩子**：
   - 运行时槽位映射：在 [OemTargetProfile.kt](../app/src/main/java/com/cardesk/launcher/oem/OemTargetProfile.kt) 中按 `targetId == "e03"` 配置 Widget 包名与 `Workspace` 类名；
   - Smali 钩子：在 [build-oem-enhanced-launcher.sh](../tools/build-oem-enhanced-launcher.sh) 的 `hook_profile == "e03_launcher"` 分支接入 E03 桌面生命周期与卡片绑定点。
4. **一键构建与发布到独立 R2 通道**：
   ```bash
   # 构建 preview 包
   bash tools/build-oem-enhanced-launcher.sh --target e03 --channel preview \
     --out dist/LynkScape-OEM-e03-4391-preview.apk

   # 生成清单（自动写入 oem-enhancer/e03/preview/）
   python3 tools/make_manifest.py --target e03 --channel preview \
     --apk dist/LynkScape-OEM-e03-4391-preview.apk \
     --version 2.0.5-preview --code 4391 \
     --out dist/oem-enhancer-e03-latest-preview.json

   # 上传 R2（自动推到 oem-enhancer/e03/preview/latest.json）
   R2_AK="..." R2_SK="..." python3 tools/publish_r2.py --target e03 --channel preview \
     --apk dist/LynkScape-OEM-e03-4391-preview.apk \
     --manifest dist/oem-enhancer-e03-latest-preview.json
   ```
