# GIF 转换器技术设计文档

> **注意：本文为早期设计稿**，部分类名、流程与参数示例与当前实现有出入，
> 仅作历史参考；当前功能与实现以 [README.md](README.md) 与源码为准。

## 1. 项目概述

本项目是一个基于 Android 平台的视频转 GIF 工具，核心功能是利用 FFmpeg 和 Gifski 实现高质量的视频转 GIF 转换。

## 2. 架构设计

### 2.1 整体架构

```
┌─────────────────────────────────────────────────────────────────────┐
│                         App 架构层                                   │
├─────────────────────────────────────────────────────────────────────┤
│  Presentation Layer (UI)                                            │
│    ├── MainActivity.kt         # 主界面入口                          │
│    ├── SettingsActivity.kt     # 设置界面                            │
│    ├── VideoPreviewActivity.kt # 视频预览界面                        │
│    └── CustomSeekBar.kt        # 自定义时间轴组件                     │
├─────────────────────────────────────────────────────────────────────┤
│  Domain Layer (业务逻辑)                                             │
│    ├── VideoConverter.kt       # 视频转换核心控制器                   │
│    ├── MediaProcessor.kt       # 媒体处理引擎（FFmpeg/Gifski调用）   │
│    └── BinaryManager.kt        # 二进制文件管理                       │
├─────────────────────────────────────────────────────────────────────┤
│  Data Layer (数据层)                                                 │
│    ├── AppConfig.kt            # 配置管理（SharedPreferences持久化） │
│    ├── Logger.kt               # 日志管理                           │
│    └── ConversionResult.kt     # 转换结果模型                       │
├─────────────────────────────────────────────────────────────────────┤
│  Native Layer (原生层)                                               │
│    └── jniLibs/arm64-v8a/      # FFmpeg/Gifski 动态库               │
└─────────────────────────────────────────────────────────────────────┘
```

### 2.2 核心组件职责

| 组件 | 职责 | 关键特性 |
|------|------|----------|
| **VideoConverter** | 转换流程编排 | 协程异步、状态流转、错误处理 |
| **MediaProcessor** | FFmpeg/Gifski 命令构建与执行 | 命令构建、进程管理、输出解析 |
| **BinaryManager** | 二进制文件路径管理 | 优先级策略（自定义→jniLibs→assets） |
| **AppConfig** | 配置管理 | 默认值、SharedPreferences 持久化 |
| **Logger** | 日志记录 | 文件持久化、异常追踪 |

### 2.3 模块依赖关系

```
MainActivity
    │
    ├── VideoPreviewActivity (预览视频)
    │
    ├── SettingsActivity (配置参数)
    │       │
    │       └── AppConfig (读取/保存配置)
    │
    └── VideoConverter (执行转换)
            │
            ├── BinaryManager (获取FFmpeg路径)
            ├── MediaProcessor (执行命令)
            │       │
            │       └── FFmpeg/Gifski (原生库)
            │
            └── Logger (记录日志)
```

## 3. 核心流程分析

### 3.1 视频转 GIF 流程

```
用户选择视频 → VideoConverter.convert() → Flow<ConversionResult>
     │
     ├─> VALIDATION        验证输入文件、时间参数
     │
     ├─> PREPARATION       确保输出目录存在
     │
     ├─> FRAME_EXTRACTION  (可选) FFmpeg提取帧到临时目录
     │
     ├─> GIF_GENERATION    FFmpeg直接生成或Gifski生成
     │
     ├─> CLEANUP           清理临时文件
     │
     └─> SUCCESS/ERROR     返回结果
```

### 3.2 FFmpeg 路径查找策略

```
getFfmpegExecutablePath()
     │
     ├─ 1. 检查自定义路径 (SharedPreferences)
     │       └─ 存在且可执行 → 返回
     │
     ├─ 2. 检查缓存路径
     │       └─ 存在 → 返回
     │
     ├─ 3. 检查 jniLibs 目录
     │       └─ libffmpeg.so 存在 → 设置执行权限 → 返回
     │
     └─ 4. 从 assets 复制到 files/bin
             └─ 设置执行权限 → 返回
```

## 4. 关键类设计

### 4.1 VideoConverter - 转换控制器

**职责**: 编排视频转换的完整流程，管理状态流转

**核心方法**:

| 方法 | 功能 | 参数 | 返回值 |
|------|------|------|--------|
| `convert()` | 执行视频转GIF转换 | inputPath, outputPath, startTime, duration, ffmpegConfig, gifskiConfig | `Flow<ConversionResult>` |
| `clearFfmpegCache()` | 清除FFmpeg路径缓存 | 无 | `Unit` |

**位置**: `app/src/main/java/com/example/gifconverter/converter/VideoConverter.kt`

### 4.2 MediaProcessor - 媒体处理引擎

**职责**: FFmpeg和Gifski命令的构建与执行

**核心方法**:

| 方法 | 功能 | 参数 |
|------|------|------|
| `generateGif(inputPath, outputPath, ...)` | FFmpeg直接生成GIF | 输入输出路径、时间参数、配置 |
| `extractFrames(inputPath, outputDir, ...)` | 提取帧到临时目录 | 输入路径、输出目录、时间参数 |
| `buildGifCommand(...)` | 构建FFmpeg命令 | 配置参数 |
| `executeFfmpegCommand(command)` | 执行命令并返回退出码 | 命令字符串 |

**位置**: `app/src/main/java/com/example/gifconverter/processor/MediaProcessor.kt`

### 4.3 AppConfig - 配置模型

**数据结构**:

```kotlin
data class AppConfig(
    val ffmpeg: FFmpegConfig = FFmpegConfig(),
    val gifski: GifskiConfig = GifskiConfig()
)

// FFmpeg配置
// 示意（字段以源码 AppConfig.kt 为准）
data class FFmpegConfig(
    val fps: Int = 15,                    // 帧率（手动 5-30）
    val resolution: Int = 480,            // 最大输出宽度（240-1080，步长 40；原视频分辨率开启时按裁剪后源宽、可超过 1080，内部上限 4096）
    val threads: Int = 4,                 // 线程数
    val scaleAlgorithm: ScaleAlgorithm = ScaleAlgorithm.ZSCALE_SPLINE36, // 缩放算法（15 档：zscale 7 + swscale 回退 8）
    val zscaleDither: ZscaleDither = ZscaleDither.NONE, // zscale 抖动（4 档）
    val autoFpsFromSource: Boolean = false, // 自动帧率独立开关（极致画质预设默认开）：按源整除选取（上限 24），开启时帧率滑杆禁用，手动调帧率退出自动
    val filters: FilterConfig             // 滤镜配置
)

// Gifski配置
data class GifskiConfig(
    val quality: Int = 90,                // 质量（30-100，步长 5）
    val motionQuality: Int = 100,         // 运动质量（50-100，步长 5）
    val repeat: Int = 0,                  // 循环次数（0=无限）
    val fastMode: Boolean = false         // 快速模式
)
```

**位置**: `app/src/main/java/com/example/gifconverter/config/AppConfig.kt`

### 4.4 ConversionResult - 转换结果模型

**状态定义**:

```kotlin
sealed class ConversionResult {
    data class Progress(
        val stage: ConversionStage, 
        val progress: Float, 
        val message: String
    )
    data class Success(
        val outputPath: String, 
        val fileSize: Long, 
        val frameCount: Int, 
        val duration: Int
    )
    data class Error(
        val message: String, 
        val stage: ConversionStage, 
        val exception: Throwable?
    )
}

enum class ConversionStage {
    VALIDATION, PREPARATION, FRAME_EXTRACTION, GIF_GENERATION, CLEANUP, COMPLETED
}
```

**位置**: `app/src/main/java/com/example/gifconverter/converter/ConversionResult.kt`

## 5. 数据流设计

### 5.1 配置数据流

```
用户修改设置 → SettingsActivity → SharedPreferences
                                        │
                                        ↓
                            AppConfig.fromPrefs()
                                        │
                                        ↓
                            VideoConverter.convert(config)
                                        │
                                        ↓
                            MediaProcessor.buildCommand(config)
```

### 5.2 转换状态流

```kotlin
// 使用方式
viewModelScope.launch {
    videoConverter.convert(...).collect { result ->
        when (result) {
            is Progress -> updateProgressBar(result.progress, result.message)
            is Success -> showSuccessDialog(result.outputPath)
            is Error -> showErrorDialog(result.message)
        }
    }
}
```

## 6. FFmpeg 命令构建逻辑

### 6.1 滤镜图构建流程

实际链路（`processor/FfmpegCommandBuilder.kt` 的 `buildBaseFilters`，示意）：

```
[crop] → fps=<帧率>:round=near
       → zscale=w=<宽>:h=-2:filter=spline36:dither=error_diffusion:rangein=input:range=input
         （或回退 scale=w=<宽>:h=-2:flags=<算法>，二选一）
       → setsar=1:1
       → [hqdn3d] → [eq/hue/colorchannelmixer] → [unsharp] → [deband] → [gradfun]
       → yuv4mpegpipe 管道 → Gifski 编码 GIF
```

方括号为按设置可选的滤镜；多片段时先用 `trim/setpts/fps/concat` 拼接再走同一链路。降噪（hqdn3d，空间强度 0-10 / 时域强度 0-15，滑杆 0 映射 0.01 避开 hqdn3d 把 0 当默认推导）在调色前执行，避免调色放大噪声后再降；仍在缩放后以输出尺寸运行，保性能。

### 6.2 完整命令示例

```bash
# 示意：FFmpeg 输出 yuv4mpegpipe 到 stdout 管道，由 Gifski 编码为 GIF（非 FFmpeg 直出 GIF）
ffmpeg -nostdin -y -ss 0 -t 5 -i "input.mp4" -an -vf "fps=15:round=near,zscale=w=640:h=-2:filter=spline36:dither=error_diffusion:rangein=input:range=input,setsar=1:1" -threads 4 -f yuv4mpegpipe - | gifski --quality 100 --motion-quality 100 --fps 15 --width 640 --output "output.gif" -
```

## 7. 错误处理机制

### 7.1 异常分类

| 异常类型 | 触发场景 | 处理方式 |
|----------|----------|----------|
| `ConversionException` | 转换各阶段失败 | 携带 ConversionStage，精确定位失败环节 |
| `InvalidInputException` | 输入参数无效 | 提示用户修正参数 |

### 7.2 全局异常处理

```kotlin
fun handleException(context: Context, exception: AppException) {
    when (exception) {
        is InvalidInputException -> showToast(context, "输入参数无效")
        is ConversionException -> showToast(context, "转换失败: ${exception.message}")
    }
}
```

**位置**: `app/src/main/java/com/example/gifconverter/exception/AppException.kt`（阶段6 已删零构造点的 `NetworkException`；阶段6下半错误模型收敛为单一 AppException 层级，VideoConverter.ConversionException 继承之并携带阶段，对外结果统一 ConversionResult）

## 8. 性能优化

### 8.1 异步处理

- 使用 Kotlin Coroutines + `Dispatchers.IO` 在后台线程执行转换
- 使用 `Flow` 实现流式状态监听，支持取消和重试

### 8.2 缓存策略

- FFmpeg 路径缓存，避免重复查找
- 临时目录按时间清理（超过24小时自动删除）

### 8.3 资源管理

- 使用 try-with-resources 自动关闭 IO 流
- 命令执行后及时清理进程资源

## 9. 安全性考虑

### 9.1 文件路径安全

- 对输入路径进行严格验证
- 避免路径遍历攻击

### 9.2 执行权限

- 动态库使用前检查执行权限
- 使用 `chmod 755` 设置正确权限

### 9.3 Android 14+ 兼容性

- 使用 `sh -p` 以特权模式运行二进制文件
- 绕过 SELinux 限制

## 10. 扩展能力

### 10.1 支持的扩展点

| 扩展点 | 说明 |
|--------|------|
| 自定义 FFmpeg 路径 | 支持使用外部提供的 FFmpeg 版本 |
| 滤镜配置 | 可扩展更多滤镜选项 |
| 输出格式 | 可扩展支持 WebP 等其他格式 |

### 10.2 未来规划

- 添加批量转换功能
- 支持更多视频格式
- 添加视频编辑功能（裁剪、旋转等）

---

**文档版本**: v1.0  
**生成日期**: 2026-06-03  
**项目路径**: `f:\gif`