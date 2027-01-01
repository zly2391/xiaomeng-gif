# 小萌GIF (Xiaomeng GIF)

一个基于 FFmpeg + Gifski 的 Android 视频转 GIF 工具，支持视频剪辑、实时预览、高质量 GIF 导出。

[![Platform](https://img.shields.io/badge/Platform-Android-green.svg)](https://developer.android.com/)
[![Min SDK](https://img.shields.io/badge/minSdk-23-blue.svg)](https://developer.android.com/about/dashboards)
[![License](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/zly2391/xiaomeng-gif)](https://github.com/zly2391/xiaomeng-gif/releases/latest)

## 下载

最新正式版：[v1.1.0](https://github.com/zly2391/xiaomeng-gif/releases/tag/v1.1.0)
（正式签名 APK，Android 6.0 及以上，仅 arm64-v8a 设备）。
历史版本见 [Releases](https://github.com/zly2391/xiaomeng-gif/releases)。

## 功能特性

- **视频选择**：支持相册选择和文件浏览器选择两种方式
- **视频剪辑**：时间线分割、片段删除、撤销/重做；拖动 scrubbing 预览（Media3），高清缩略图胶片条
- **可视化裁剪**：支持 1:1、4:3、16:9、9:16、3:4 等多种比例
- **剪辑文字**：剪辑时添加多行文字，颜色可调（色板/HSV/十六进制），单指拖动位置、双指捏合缩放字号，导出烧进 GIF
- **体积预估**：选片后粗估 + 抽样实测预估预计文件大小
- **实时预览**：基于 ExoPlayer (Media3) 帧级同步预览
- **高质量导出**：FFmpeg（zscale/libzimg）缩放 + Gifski 编码，质量可调
- **参数自定义**：
  - 帧率 (5-30 fps)：自动帧率开关开启时按源帧率整除选取且上限 24（帧率滑杆禁用，手动调帧率退出自动）
  - 最大输出宽度 (240-1080 px，步长 40)：实际输出不超过裁剪后源视频宽度，小源不放大；开启原视频分辨率时按裁剪后源宽输出（可超过 1080，内部上限 4096），宽度设置不生效
  - 缩放算法 15 档：zscale（libzimg）7 档（spline36/spline64/lanczos/spline16/bicubic/bilinear/point，默认 spline36）+ swscale 回退 8 档（lanczos/spline/bicubic/gauss/sinc/bilinear/area/neighbor）
  - zscale 抖动 4 档（none/ordered/random/error_diffusion）
  - 参数预设：小体积 / 标准 / 高画质 / 极致画质（极致画质为 zscale spline36 + error_diffusion 抖动、640 宽、帧率按源帧率整除选取且上限 24、Gifski quality/motion-quality/lossy-quality 全 100）
  - GIF 质量 (30-100，步长 5) / 运动质量 (50-100，步长 5) / 有损质量 (0-100，步长 5)
  - 降噪（hqdn3d，空间强度 0-10 / 时域强度 0-15，在调色前、缩放后执行）、锐化、去色带、色彩调整等滤镜
- **现代化界面**：Material3 设计

## 技术栈

| 类别 | 技术 |
|------|------|
| 语言 | Kotlin |
| 最低版本 | minSdk 23 (Android 6.0) |
| 目标版本 | targetSdk 35 |
| 播放器 | AndroidX Media3 1.11.2 (ExoPlayer，时间线拖动 scrubbing mode) |
| 视频处理 | FFmpeg 9.1 精简版 + libzimg 3.0.6 (arm64-v8a) |
| GIF 编码 | Gifski 1.34.0 (arm64-v8a) |
| 架构 | 模块化 (Activity / 自定义 View / 工具类分离) |
| CI / 测试 | GitHub Actions（assembleDebug + assembleRelease 验证 + 350 个 JVM 单元测试；lint error 拦截 CI，当前 0 error） |

## 项目结构

```
app/src/main/java/com/example/gifconverter/  # 源码包名（内部），应用包名 applicationId 为 com.zly2391.xiaomenggif
├── MainActivity.kt          # 主界面（选择视频、转换入口）
├── MainDialogs.kt / MainSelectionState.kt  # 选片对话框与选片快照
├── SettingsActivity.kt      # 参数设置界面
├── BinaryManager.kt         # 二进制文件管理（FFmpeg/Gifski 提取）
├── Logger.kt / CrashHandler.kt / MyApplication.kt
├── config/
│   └── AppConfig.kt         # 统一配置管理
├── settings/
│   ├── ParamBinding.kt       # 参数表定义与滑杆绑定器
│   └── SettingsParams.kt     # 29 参数表与预设
├── converter/
│   ├── VideoConverter.kt    # 转换流程编排
│   ├── ConversionHolder.kt  # application 作用域转换持有者
│   └── SettingsManager.kt   # 设置持久化
├── export/
│   └── GifExporter.kt       # 导出落盘（相册/自定义目录/应用目录）
├── estimator/
│   ├── SampleEstimator.kt / RoughEstimator.kt  # 抽样规划与粗估公式
│   └── SampleEstimateController.kt             # 预估编排
├── editor/
│   ├── VideoEditorActivity.kt   # 视频剪辑界面
│   ├── TimelineView.kt          # 时间线自定义 View
│   ├── VideoClipManager.kt       # 片段管理逻辑
│   ├── CropActivity.kt / CropView.kt  # 裁剪功能
│   └── Clip.kt / VideoSegment.kt
└── processor/
    ├── MediaProcessor.kt    # 转换编排（校验→探测→命令→管道→落盘）
    ├── FfmpegCommandBuilder.kt / ProcessRunner.kt
    ├── GifOutputCommitter.kt / SourceProbe.kt / ConversionBudget.kt
```

## 构建说明

### 前提条件

- Android Studio ( Hedgehog 或更新版本 )
- JDK 17
- Android SDK 36（Media3 1.11.x 要求 compileSdk 36；targetSdk 仍为 35）
- NDK 27 (仅需构建时符号剥离，本项目无 native 源码)

### 构建步骤

```bash
# Debug 构建
./gradlew.bat assembleDebug

# Release 构建（有 keystore.properties 时用正式签名，否则回退 debug 签名）
./gradlew.bat assembleRelease

# 单元测试（350 个 JVM 单元测试）
./gradlew.bat testDebugUnitTest

# 代码规范检查（lint error 拦截 CI，当前 0 error）
./gradlew.bat lintDebug
```

Linux/macOS 下把 `./gradlew.bat` 换成 `./gradlew`。

### 正式签名

应用包名（applicationId）：`com.zly2391.xiaomenggif`。

正式发布包使用自建 keystore 签名，配置方式：

1. 在本地生成 keystore 并妥善备份（丢失将无法为已发布应用提供升级）。
2. 复制 `keystore.properties.example` 为仓库根目录下的 `keystore.properties`，填入 keystore 路径与密码。
   该文件已加入 `.gitignore`，切勿提交到仓库。
3. 执行 `./gradlew assembleRelease`，构建脚本会自动使用正式签名；
   没有 `keystore.properties` 时回退 debug 签名，仅供本地验证，不要用于发布。

正式发布包由 GitHub Actions 手动触发 `Android CI` 的 signed 模式构建
（Actions → Android CI → Run workflow → release_mode 选 signed）：
keystore 的 GPG AES-256 加密副本存于
[third_party/signing](third_party/signing/README.md)，解密口令与
store/key 口令相互独立，经仓库 Secrets 注入
（`KEYSTORE_DECRYPT_PASSWORD` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` /
`KEY_PASSWORD`），缺任一 secret 时构建直接失败，不回退 debug 签名；
日常 push/PR 只跑无密钥的 verify 模式验证 release 变体。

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
| FFmpeg | 9.1 | GPL-2.0-or-later | 以独立可执行文件形式随应用分发（`libffmpeg.so`），含 GPL 滤镜 eq/hqdn3d 与 libzimg（zscale），未启用 nonfree 组件；构建脚本、完整 configure 参数与源码获取方式见 [third_party/ffmpeg](third_party/ffmpeg/README.md) |
| zimg | 3.0.6 | WTFPL | 静态链入 FFmpeg、提供 zscale 滤镜；许可文本见 [third_party/ffmpeg/COPYING.zimg](third_party/ffmpeg/COPYING.zimg) |
| Gifski | 1.34.0 | AGPL-3.0-or-later | 含 libimagequant（随 Gifski 以 AGPL-3.0-or-later 分发）；以独立可执行文件形式随应用分发（`libgifski.so`）；许可与对应源码获取方式见 [third_party/gifski](third_party/gifski/README.md) |
| AndroidX / Jetpack | — | Apache License 2.0 | |
| Media3 (ExoPlayer) | 1.11.2 | Apache License 2.0 | 源码：https://github.com/androidx/media |
| Material Components | 1.14.0 | Apache License 2.0 | 依赖声明见 app/build.gradle |
| Kotlin 标准库与协程 | — | Apache License 2.0 | 源码：https://github.com/JetBrains/kotlin |

This software uses code of [FFmpeg](https://ffmpeg.org) licensed under the
[GPLv2](third_party/ffmpeg/COPYING.GPLv2) and its source can be
downloaded from the corresponding GitHub Release (see
[third_party/ffmpeg](third_party/ffmpeg/README.md)).
FFmpeg is a trademark of Fabrice Bellard.

## 贡献

欢迎提交 Issue 和 Pull Request！

## 发版检查清单

每次发版前逐项确认（CI signed 模式会校验同名 tag 不存在，忘记 bump 会直接失败）：

1. `app/build.gradle` 的 `versionCode` +1、`versionName` 改为新版本（与 tag `v<versionName>` 一致）。
2. 更新本文件更新日志「未发布」小节移入新版本条目。
3. 手动触发 Android CI signed 模式，下载正式包核 SHA-256 与证书指纹，真机测核心流程。
4. 打 tag 并创建 Release，附正式 APK 与 FFmpeg 源码 tarball；Gifski/zimg 对应源码链接见 `third_party/` 声明。
5. targetSdk 升级（现 35，compileSdk 36）须单独真机回归 Android 16 行为变化后再做，不与功能版混发。

## 更新日志

### v1.1.0 (2027-01-01)
- 分阶段重构阶段1（测试安全网）：FFmpeg/Gifski 命令构造提为纯函数并加逐字快照单测，AppConfig 持久化往返与抽样预估边界补测，单测 147→204；用户可见行为不变
- 分阶段重构阶段2（转换管线）：MediaProcessor 拆为命令构造/进程运行/落盘/探测/预算五层；多片段改多输入截取（删掉的空隙不再解码，片段过多自动回退旧通路）；转换预算拦截过大量并提示降档、超时按预算推导+停滞检测；zscale 失败自动回退 swscale 重试；手动帧率封顶源帧率、线程总预算；进度与帧数口径统一、成品帧数回填实际值；单测 204→220
- 分阶段重构阶段3（编辑器）：VideoEditorActivity 拆出播放器控制/帧表/缩略图加载三层；播放器出错页内自动重建恢复（保留位置、限次防死循环，裁剪页同修）；缩略图首轮按恢复位置优先、缓存淘汰后远区自动补解；撤销栈/片段数上限与撤销身份校验；时间显示小时口径统一、刻度标签不再被裁；文字对话框旋转重开保留取消语义、文本长度输入即钳制；裁剪只认编辑页确认值（文字预览与导出同口径）；单测 220→246
- 分阶段重构阶段4（设置页）：29 个参数改表驱动绑定（范围/步长/格式化/校验单源，SettingsActivity 2053→935 行），滑杆非触摸调整即时进配置，速度/渐变修复补数字输入；持久化模型统一待保存（导出目录点保存才落盘、选择器取消回滚、套预设不打回导出开关、保存 commit 查结果、保存前真校验导出目录）；重置加确认且只清参数不清导出目录授权；prefs 异类型值安全读取不再崩溃；预设高亮+未覆盖项说明、未保存离开确认；设置页无障碍（labelFor/contentDescription、触摸目标 48dp）与浅色对比度达 AA（品牌红/青文字与按钮加深近似色、hint/Spinner 语义色）；单测 246→269
- 分阶段重构阶段5（触摸状态机）：TimelineView/CropView 触摸抽为纯状态机（TimelineTouchStateMachine/CropTouchStateMachine，View 只做事件翻译与绘制）；修触摸三串扰（第二指仅拖动中结束拖动、CANCEL 不再轻点定位、长按后可转拖动）与裁剪多指跳变（pointerId 跟踪、剩余手指重锚接续）；onDraw 分配清理（参考缩略图缓存、aspect-fill/合成定位 holder 复用）；时间线/裁剪裸像素改 dp/sp（刻度字号 12sp、轨道与描边按 dp）；自定义 View 无障碍（可聚焦、状态描述、performClick）与进度/预估 liveRegion 播报；单测 269→314
- 分阶段重构阶段6上半（收尾清扫第一批）：死代码清理（Clip 只留 trimRange、VideoSegment.isSelected、splitVideo/cropToSelectedSegment/clearHistory 及连带 Crop 撤销动作、Logger 未用方法、AppException.NetworkException、VideoConverter 死临时目录，另 grep 全仓零引用方法一并删）；pendingCrop 旁路整套删除（裁剪只认编辑页确认回传，旧 prefs 残留键启动清理）；空/非法片段在命令构造层明确抛 IllegalArgumentException；Logger 旧 .bak 按日期清理、轮转查返回值失败停轮转、写队列有界丢弃计数；CrashHandler 防重入/init 幂等、崩溃日志改落内部存储、日志统一走 Logger（裁剪页/缩略图不再直用 Log）；MyApplication 独立文件；许可页 Material 版本修正 1.14.0 且 URL 可点；单测 314→316
- 分阶段重构阶段6下半（收尾清扫第二批，小问题销账清零或书面接受）：MainActivity 拆分（ConversionHolder 迁 converter/、导出迁 export/GifExporter、粗估与抽样编排迁 estimator/、选片快照与对话框独立文件，主文件 1829→约 940 行）；导出残件清理与字节校验（MediaStore pending/SAF 文档/目录暂存 rename，失败不留半截）、成功弹窗显示保存位置；Uri 授权只保留当前选片/目录（GET_CONTENT 不再强取持久化授权）；抽样缓存键加源文件大小+mtime 指纹；错误模型收敛为单一 AppException 层级+ConversionResult，release 失败日志带脱敏 stderr 尾部；裁剪 x/y 钳制、捕获帧率慢动作误判、恢复片段上限、文字块高上限自动缩字号且字号严格按比例；起止/时长全程毫秒（不再整秒截断）、编辑器回传参数入口清洗、选片校验 MIME/可读/时长；API≤28 存储权限等结果再转换、被拒明示回退应用目录；抽样中禁进设置且完成重算键防过期、取消中断阻塞复制并清半截、设置防连点 singleTop、转换/抽样中返回确认、主线程清理移 IO；重复探测合并为一次 SourceProbe；管道去逐块 flush；BinaryManager ELF machine 预检；粗估明确标注未计滤镜/文字影响；主界面显示已选视频时长/分辨率/片段数、删无实现拖放文案、常亮仅转换/抽样/播放期间；单测 316→328。接受不修（书面）：API 23–26 缩略图全分辨率解码（平台无缩放帧 API，OOM 跳帧不崩）、SAR 变形像素（需真机样本）、硬编码中文不入 strings（中文单语应用）、内部包名不改、lint warning 不设 baseline（error 拦截保持）
- 修复文字对话框色板选中白色时白填充+白描边在白底上整圈看不见：未选中统一中性灰描边，选中加粗描边按色块明度取黑/白，浅色与深色底都可见
- 修复时间线 dp 化观感回归：阶段5 把旧裸像素值直接当 dp 致刻度标签重叠、播放头圆点过大、轨道边距内缩；刻度字号 12→10sp、标签间隔改按实测文字宽自适应跳档（永不重叠）、播放头圆点 20→12dp、轨道边距收回，缩略图条恢复高度占比；单测 328→329
- UI 美化（LakeUI 湖界质感+shadcn 结构，只借鉴设计原生等效实现）：暗黑深蓝/纯白浅蓝双主题（跟随系统/浅色/深色，设置页可切换记住）、窗口级背景光晕、毛玻璃卡片与顶底栏、胶囊按钮与渐变主按钮、线性图标全套去彩色（删除红色线性）、剪辑/裁剪保持深色沉浸毛玻璃工具栏、对话框跟随主题圆角卡片、文字对话框胶囊按钮与品牌色滑杆；只动视觉，功能/设置兼容不变
- 设置生效审计必修批：帧率×播放速度按封顶/整除后的生效帧率校验（源 15fps 设 30fps×2x 不再误拒、真超限仍报错）；降噪四参量程对齐 hqdn3d 实际（空间 0-10/时域 0-15、默认温和有效值、后两参改名时域强度，旧 0-1 设置自动等比迁移）；去色带阈值范围改 0-0.5 消灭半条死滑杆（旧超限值自动钳回）；自动帧率新增独立开关（开时帧率滑杆禁用、点数值看自动态说明不误退）；原分辨率开启时宽度数字输入一并禁用；swscale 档时抖动下拉禁用并注脚、宽高比注脚说明手动裁剪时以裁剪框为准；关滤镜保存时子参数一并落盘、重进再开恢复原参数；主题读取异类型不再崩溃；删持久化裁剪坐标等死代码；单测 329→337
- 设置生效审计值得做批：数字输入对话框显示范围/步长、越界与步长对齐明确提示已调整（不再静默钳）；联动注脚补齐（实际帧率不超过源帧率、处理线程不超过核数-1 且标签改「处理线程数」、预设说明含抖动/运动/有损/快速/自动帧率、调色默认非中性与渐变修复默认开标注）；预设高亮纳入原分辨率（开启时熄灭，套预设自动关原分辨率）；标准预设缩放升 spline36 与默认对齐（新装/重置即高亮标准）；粗估补快速/抖动/锐化/去色带颗粒温和粗系数（未真机校准，标注粗估）；预估缓存键只含影响体积字段（改线程/速度/循环不重跑抽样）；预算 WARN 档转换前提示可能较慢（不阻断）、超预算建议补关原分辨率/降质量、源尺寸未知按竖屏保守估高；导出关开保留待保存选择、授权失败给明确出路、保存失败说明参数未存；脏状态指示（标题/保存按钮加星变色）；设置分组重排（Gifski 质量三项前置、导出移 Gifski 后）+滤镜标签带组名；Gifski 质量下限放开到 30（低档崩坏注脚，小体积预设保持 70）、有损步长细化到 5；滤镜顺序降噪移到调色前（缩放后跑保性能）、去色带与渐变修复双开互斥提示；zscale 回退 swscale 时进度与结果提示抖动不生效；单测补锐化 X/Y 互异、去色带正常区间、预设 applyTo 绑定快照、封顶/原分辨率命令层、缓存键隔离与 UI 纯函数，单测 337→350

### v1.0.1 (2026-12-31)
- CI/供应链/声明加固（补查报告重要 7 + 一般 10 全修）：Actions 钉 commit SHA + 最小权限、FFmpeg 构建与回提交拆 job、加密 keystore 解密口令与签名口令分离（GPG 带完整性校验）、依赖校验元数据 + wrapper 校验和 + 移出阿里云镜像、APK 保留依赖 LICENSE/NOTICE/services、Gifski 补 AGPL 全文与二进制哈希/依赖许可清单、lint error 拦截 CI、Dependabot 每周更新提醒
- 全代码检查新增重要八条：主页/设置页状态保存（旋转、切后台不丢选片/片段/文字与未保存设置，转换进度可接回）；转换失败/取消保留选片与编辑结果可直接重试（仅成功后清空）；重新选片后在编辑器取消完整回滚到旧视频旧片段；数字输入对话框不再崩溃、输入值自动对齐合法档位；旧版本遗留的超范围设置自动钳制，设置页不再打不开；导出保存移后台线程不卡界面，成品「查看/分享」改走 FileProvider 授权；仓库 LICENSE 第三方许可声明改准补全；滤镜开关关闭再打开恢复原参数，滑杆显示与实际保存一致
- 全代码检查先修五条：时间线双指捏合松开一指后缩略图换档与剩余手指拖动修复、指距为 0 不再使缩放失效；文字 Bitmap 加像素预算（极端大字长文降采样渲染、导出等比放大，不再 OOM），预览捏合改缩放旧图+停顿重渲染；极致画质帧率×播放速度按生效帧率校验，超 GIF 上限明确报错不再静默钳速；长视频帧表稀疏采样覆盖全长、表外吸附/步进按平均帧时长外推，不再跳回截断点；删除/撤销/重做后播放头按源画面重映射，暂停删前段不再跳帧

### v1.0.0 (2026-12-29) 首个正式版
- 内置 FFmpeg 换为 9.1 精简重编版（GPL-2.0-or-later，含 libzimg 3.0.6/zscale），替代旧 nonfree 全功能版
- 新增「极致画质」预设；缩放算法扩至 15 档（zscale 7 档 + swscale 回退 8 档，默认 zscale spline36），新增 zscale 抖动 4 档，四个预设全改 zscale
- 正式包名（applicationId）定为 `com.zly2391.xiaomenggif`，release 签名改读本地 `keystore.properties`
- 输出宽度改为上限语义：设置值是最大输出宽度，实际输出不超过裁剪后源视频宽度，小源不再被放大
- 新增转换前体积预估：选片后即时粗估（已校准），点「抽样预估」真转约 2 秒样本推算预计大小（极短片整片样本基本确切），结果带来源标注
- Media3 升级 1.4.1 → 1.11.2，时间线拖动接入 ExoPlayer scrubbing mode（拖动中频繁 seek 由播放器合并、松手帧对齐精确 seek），最低版本抬至 minSdk 23（Android 6.0+，Media3 1.9+ 要求），compileSdk 升至 36（targetSdk 不变）
- 时间线全优化：缩略图分档缓存+可见区优先+增量发布（API 27+ 直接解小图）、片段分割/删除/撤销改 Media3 增量更新播放列表（不重新 prepare）、播放刷新节流、渲染缓存与前缀和、默认缩放缩略图可见、旋转恢复时间线缩放；缩略图改胶片条式槽宽+aspect-fill 中心裁剪，竖屏/横屏均不变形；缩略图解码尺寸按轨道高取档（约 320px 与槽位 1:1 显示，不再放大发糊），缓存改 32MB 字节预算有界
- 剪辑页新增文字功能：剪辑时输入文字（多行），16 色色板 + HSV/十六进制自定义颜色，字号（占画面宽百分比）/描边开关与描边色/粗体/不透明度可调，九宫格定位 + 预览上单指拖动位置、双指捏合缩放字号（带选中框与字号提示），实时预览叠加（按裁剪后可见画面映射）；导出时 Canvas 渲染透明 PNG 经 FFmpeg overlay 烧进 GIF 全程，抽样预估同样计入文字；文字为单次剪辑内容，不进设置持久化
- 系统要求：Android 6.0（API 23）及以上，仅 arm64-v8a 设备；成品保存在 `Pictures/小萌GIF/`
- 设置页新增「开源许可」入口，列明 FFmpeg / zimg / Gifski / AndroidX 等组件的版本、许可与源码获取方式
- GitHub Actions CI 跑通（assembleDebug + assembleRelease 验证 + 125 个单元测试）

