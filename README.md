# 小萌GIF (Xiaomeng GIF)

一个基于 FFmpeg + Gifski 的 Android 视频转 GIF 工具，支持视频剪辑、实时预览、高质量 GIF 导出。

[![Platform](https://img.shields.io/badge/Platform-Android-green.svg)](https://developer.android.com/)
[![Min SDK](https://img.shields.io/badge/minSdk-21-blue.svg)](https://developer.android.com/about/dashboards)
[![License](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

## 功能特性

- **视频选择**：支持相册选择和文件浏览器选择两种方式
- **视频剪辑**：时间线分割、片段删除、撤销/重做
- **可视化裁剪**：支持 1:1、4:3、16:9、9:16、3:4 等多种比例
- **实时预览**：基于 ExoPlayer (Media3) 帧级同步预览
- **高质量导出**：FFmpeg 缩放 + Gifski 编码，质量可调
- **参数自定义**：
  - 帧率 (1-60 fps)
  - 分辨率 (100-4096 px)
  - 缩放算法 (Lanczos/Spline/Bicubic 等 8 种)
  - GIF 质量 / 运动质量 (1-100)
  - 降噪、锐化、去色带、色彩调整等滤镜
- **现代化界面**：Material3 设计

## 技术栈

| 类别 | 技术 |
|------|------|
| 语言 | Kotlin |
| 最低版本 | minSdk 21 (Android 5.0) |
| 目标版本 | targetSdk 35 |
| 播放器 | AndroidX Media3 (ExoPlayer) |
| 视频处理 | FFmpeg (arm64-v8a) |
| GIF 编码 | Gifski (arm64-v8a) |
| 架构 | 模块化 (Activity / 自定义 View / 工具类分离) |

## 项目结构

```
app/src/main/java/com/example/gifconverter/  # 源码包名（内部），应用包名 applicationId 为 com.zly2391.xiaomenggif
├── MainActivity.kt          # 主界面（选择视频、转换入口）
├── SettingsActivity.kt      # 参数设置界面
├── BinaryManager.kt         # 二进制文件管理（FFmpeg/Gifski 提取）
├── Logger.kt / CrashHandler.kt
├── config/
│   └── AppConfig.kt         # 统一配置管理
├── converter/
│   ├── VideoConverter.kt    # 转换流程编排
│   └── SettingsManager.kt   # 设置持久化
├── editor/
│   ├── VideoEditorActivity.kt   # 视频剪辑界面
│   ├── TimelineView.kt          # 时间线自定义 View
│   ├── VideoClipManager.kt       # 片段管理逻辑
│   ├── CropActivity.kt / CropView.kt  # 裁剪功能
│   └── Clip.kt / VideoSegment.kt
└── processor/
    └── MediaProcessor.kt    # FFmpeg/Gifski 命令构建与执行
```

## 构建说明

### 前提条件

- Android Studio ( Hedgehog 或更新版本 )
- JDK 17
- Android SDK 35
- NDK 27 (仅需构建时符号剥离，本项目无 native 源码)

### 构建步骤

```bash
# Debug 构建
./gradlew.bat assembleDebug

# Release 构建（有 keystore.properties 时用正式签名，否则回退 debug 签名）
./gradlew.bat assembleRelease

# 代码规范检查
./gradlew.bat lintDebug
```

### 正式签名

应用包名（applicationId）：`com.zly2391.xiaomenggif`。

正式发布包使用自建 keystore 签名，配置方式：

1. 在本地生成 keystore 并妥善备份（丢失将无法为已发布应用提供升级）。
2. 复制 `keystore.properties.example` 为仓库根目录下的 `keystore.properties`，填入 keystore 路径与密码。
   该文件已加入 `.gitignore`，切勿提交到仓库。
3. 执行 `./gradlew assembleRelease`，构建脚本会自动使用正式签名；
   没有 `keystore.properties` 时回退 debug 签名，仅供本地验证，不要用于发布。

### 预编译二进制说明

项目已内置 `arm64-v8a` 架构的预编译二进制：
- `app/src/main/jniLibs/arm64-v8a/libffmpeg.so`
- `app/src/main/jniLibs/arm64-v8a/libgifski.so`

如需支持其他架构（armeabi-v7a / x86_64），请自行编译对应版本并放入 `jniLibs` 目录，然后修改 [app/build.gradle](app/build.gradle) 中的 `splits.abi` 配置。

## 使用方法

1. 打开应用 → 点击「选择视频」
2. 选择视频后自动进入剪辑界面
3. 在剪辑界面进行分割、删除、裁剪等操作
4. 点击保存返回主界面
5. 点击「生成GIF」开始转换
6. 转换完成后，GIF 保存在 `Pictures/小萌GIF/` 目录

## 开源许可

本项目采用 **MIT License**，详见 [LICENSE](LICENSE)。

### 第三方依赖声明

| 组件 | 版本 | 许可证 | 说明 |
|------|------|--------|------|
| FFmpeg | 9.1 | GPL-2.0-or-later | 以独立可执行文件形式随应用分发（`libffmpeg.so`），含 GPL 滤镜 eq/hqdn3d，未启用 nonfree 组件；构建脚本、完整 configure 参数与源码获取方式见 [third_party/ffmpeg](third_party/ffmpeg/README.md) |
| Gifski | （待核实） | AGPL-3.0-or-later | 以独立可执行文件形式随应用分发（`libgifski.so`）；许可合规补齐专项进行中，未完成前不宣称已合规 |
| AndroidX / Jetpack | — | Apache License 2.0 | |
| Media3 (ExoPlayer) | — | Apache License 2.0 | |

This software uses code of [FFmpeg](https://ffmpeg.org) licensed under the
[GPLv2](third_party/ffmpeg/COPYING.GPLv2) and its source can be
downloaded from the corresponding GitHub Release (see
[third_party/ffmpeg](third_party/ffmpeg/README.md)).
FFmpeg is a trademark of Fabrice Bellard.

## 贡献

欢迎提交 Issue 和 Pull Request！

## 更新日志

### v1.0.0 (2026-12-24)
- 首个开源版本发布
- 支持视频剪辑、裁剪、GIF 导出
