# GIF 转换器技术设计文档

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
data class FFmpegConfig(
    val fps: Int = 15,                    // 帧率
    val resolution: Int = 480,            // 分辨率
    val threads: Int = 4,                 // 线程数
    val scaleAlgorithm: ScaleAlgorithm,   // 缩放算法
    val lanczosTaps: Int = 3,             // Lanczos参数
    val compressionLevel: Int = 3,        // PNG压缩级别
    val filters: Filters                  // 滤镜配置
)

// Gifski配置
data class GifskiConfig(
    val quality: Int = 90,                // 质量
    val motionQuality: Int = 100,         // 运动质量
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

```
buildGifFilterGraph()
     │
     ├─> fps=15:round=near                    # 帧率控制
     │
     ├─> mpdecimate=hi=1280:lo=512:frac=0.15 # 重复帧去除（可选）
     │
     ├─> zscale=w=480:h=-2:filter=lanczos     # 缩放
     │
     ├─> setsar=1:1                           # 像素宽高比
     │
     ├─> eq=brightness=...                    # 色彩调整（可选）
     │
     ├─> hqdn3d=...                           # 降噪（可选）
     │
     ├─> unsharp=...                          # 锐化（可选）
     │
     └─> split[s0][s1];[s0]palettegen[...];[s1][p]paletteuse[...]
                                               # 调色板生成与应用
```

### 6.2 完整命令示例

```bash
ffmpeg -y -ss 0 -t 5 -i "input.mp4" -an -vf "fps=15:round=near,zscale=w=480:h=-2:filter=lanczos:param_a=3:rangein=tv:range=full:dither=error_diffusion,setsar=1:1,split[s0][s1];[s0]palettegen=max_colors=256[p];[s1][p]paletteuse=dither=bayer:bayer_scale=3" -threads 4 -loop 0 "output.gif"
```

## 7. 错误处理机制

### 7.1 异常分类

| 异常类型 | 触发场景 | 处理方式 |
|----------|----------|----------|
| `ConversionException` | 转换各阶段失败 | 携带 ConversionStage，精确定位失败环节 |
| `NetworkException` | 网络请求失败 | 提示用户检查网络 |
| `InvalidInputException` | 输入参数无效 | 提示用户修正参数 |

### 7.2 全局异常处理

```kotlin
fun handleException(context: Context, exception: AppException) {
    when (exception) {
        is NetworkException -> showToast(context, "网络连接失败")
        is InvalidInputException -> showToast(context, "输入参数无效")
        is ConversionException -> showToast(context, "转换失败: ${exception.message}")
    }
}
```

**位置**: `app/src/main/java/com/example/gifconverter/exception/AppException.kt`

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