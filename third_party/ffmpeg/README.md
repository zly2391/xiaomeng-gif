# FFmpeg（精简重编）

小萌GIF 内置的 `libffmpeg.so` 不是共享库，而是 FFmpeg 命令行可执行文件改名而来：
App 把它放在 `jniLibs/arm64-v8a/`，经 `ProcessBuilder` 从 `nativeLibraryDir` 直接执行
（见 `BinaryManager.kt` / `MediaProcessor.kt`），解码本地视频、套滤镜后以
`yuv4mpegpipe` 管道输出给 gifski。本目录是它的可复现构建配方，替代此前来源不明的
全功能预编译版（FFmpeg 8.1.1，26,365,552 B，含 `--enable-libzimg --enable-openssl
--enable-version3 --enable-gpl --enable-nonfree`，二进制自报
`license: nonfree and unredistributable`，既臃肿又不可合法再分发；且其目标 API 34
与 App minSdk 不符，API<28 设备大概率加载失败）。

> 状态：路线 B 已拍板并在 CI 构建验证通过（见下「许可」）；2026-12-25 起
> 另编入 libzimg 3.0.6/zscale，App 已调用（默认 spline36，7 档滤镜 +
> 4 档抖动可选，swscale `scale` 8 档作回退保留）；2026-12-29 补编
> overlay+image2+png parser（文字叠加），现产物 `libffmpeg.so`
> 8,761,608 B（以 BUILD-INFO.txt 为准），DT_NEEDED 仅
> libm/libz/libdl/libc，无 `libc++_shared.so`。

## 版本与来源

- FFmpeg **9.1 "Gauss"**（2026-11-20 发布，2026-12-25 于 ffmpeg.org 查证为最新稳定版，
  含 2026-11 安全修复主线；改版须同步更新脚本中的 SHA256 并重新验签）。
- 官方源码包：`https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz`
- 校验：官方 PGP 签名已于 2026-12-25 核验通过（密钥指纹
  `FCF9 86EA 15E6 E293 A564 4F10 B432 2F04 D676 58D8`），tarball SHA256 钉版为
  `1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433`，脚本构建前强制校验。
- 目标：`arm64-v8a`、API level 21（低于 App minSdk 23，产物兼容 minSdk 23 设备）、NDK r30（30.0.16248370；
  r31 起最低 API 升到 23 编不出 API 21 产物，勿跟 latest；r28+ 默认 16KB 页对齐）。
- 未修改 FFmpeg 源码（无补丁）。
- zimg **3.0.6**（2026-12-25 查证为最新稳定版，GitHub `sekrit-twc/zimg` 的
  `release-3.0.6` 标签包，SHA256 钉版
  `be89390f13a5c9b2388ce0f44a5e89364a20c1c57ce46d382b1fcc3967057577`，脚本强制校验；
  graphengine 已并入 `src/zimg/graph`，无外部依赖）。构建脚本先交叉编译其静态库
  （arm64/API 21，关 testapp/example/unit-test），FFmpeg 再静态链入；C++ 运行时
  用 NDK 的 `libc++_static` 静态链接，产物不依赖 `libc++_shared.so`。注意
  `libc++_static` 引用 API 23+ 的 `pthread_atfork`，脚本带一个运行时转发垫片
  （API>=23 转发系统实现，API 21/22 返回 0；本程序不 fork，无影响），
  否则 API 21 目标链接失败。未修改 zimg 源码。

## 构建方法

本地（Linux/macOS）：

```bash
ANDROID_NDK_HOME=/path/to/ndk/30.0.16248370 ./third_party/ffmpeg/build-ffmpeg.sh
# 可选：API_LEVEL / JOBS / OUTPUT / FFMPEG_VERSION+FFMPEG_SHA256 /
#       ZIMG_VERSION+ZIMG_SHA256 / ENABLE_LTO=1
# 本地构建另需 autoconf/automake/libtool/pkg-config（zimg 标签包须 autoreconf）
```

或在 GitHub Actions 手动运行 `Build FFmpeg (arm64-v8a)` workflow
（`.github/workflows/build-ffmpeg.yml`，修改构建脚本推到 main 也会自动触发）：
构建后校验架构/依赖/体积，上传 artifact，并把 `libffmpeg.so` 回提交到 main。
注意 bot 用默认 GITHUB_TOKEN 回提交**不会自动触发** Android CI，验证打包需
手动 Run `android.yml`（workflow_dispatch）。

产物：`app/src/main/jniLibs/arm64-v8a/libffmpeg.so`（已 strip，16KB 页对齐）；
构建信息（版本、完整 configure 参数、DT_NEEDED、哈希）写入同目录 `BUILD-INFO.txt`。

## configure 参数（全文以 build-ffmpeg.sh 为准）

核心思路 `--disable-everything` 后按需启用，`--disable-autodetect` 保证不因构建机
装了什么库就多链什么：

```
--target-os=android --arch=aarch64 --cpu=armv8-a --enable-cross-compile
--enable-static --disable-shared --enable-pic --enable-pthreads
--enable-runtime-cpudetect --enable-asm
--enable-gpl --disable-nonfree --disable-version3 --disable-autodetect  # 路线 B，见「许可」
--enable-zlib
--enable-libzimg --pkg-config-flags=--static  # zscale（App 已调用）；pkg-config 指向自编 zimg 静态库
--enable-ffmpeg --disable-ffplay --disable-ffprobe
--disable-doc --disable-debug --disable-network --disable-iconv
--disable-avdevice --disable-indevs --disable-outdevs
--enable-avcodec --enable-avformat --enable-avfilter --enable-avutil
--enable-swscale --enable-swresample
--disable-everything
--enable-protocol=file,pipe
--enable-demuxer=mov,matroska,avi,mpegts,mpegps,flv,asf,ogg,ivf,gif,rm,mxf,image2
--enable-decoder=h264,hevc,vp8,vp9,av1,vvc,mpeg4,mpeg2video,mpeg1video,mjpeg,h263,flv,vp6f,vc1,wmv3,theora,prores,dnxhd,gif,png,qtrle,cinepak,rawvideo
--enable-parser=h264,hevc,vp8,vp9,av1,vvc,mpeg4video,mpegvideo,mjpeg,vc1,png,aac,ac3,mpegaudio,opus,vorbis,flac
--enable-muxer=yuv4mpegpipe
--enable-encoder=wrapped_avframe
--enable-bsf=extract_extradata,av1_frame_merge,vp9_superframe,null
--enable-filter=buffer,buffersink,format,null,trim,setpts,fps,concat,crop,scale,zscale,setsar,transpose,hflip,vflip,eq,hue,colorchannelmixer,hqdn3d,unsharp,deband,gradfun,overlay
--extra-cflags="-O3 -I<zimg-prefix>/include -ffile-prefix-map=... -Wdate-time"
--extra-ldflags="-L<zimg-prefix>/lib -Wl,-z,max-page-size=16384 -Wl,--build-id=none"
（另含 --prefix/--sysroot/--cc/--cxx/--ar/--ranlib/--strip 等工具链参数）
```

### 保留清单与理由

代码实际命令（`MediaProcessor.kt`）：
单片段 `-ss/-t -progress pipe:2 -filter_threads -i <本地文件> -an -vf <滤镜链>
-f yuv4mpegpipe -`；多片段 `-filter_complex` 用 `trim/setpts/fps/concat` 拼接。
滤镜链：`crop → fps → zscale(filter=<算法>:dither=<抖动>:rangein=input:range=input)`
或回退 `scale(flags=<算法>)`（二选一）`→ setsar → eq/hue/colorchannelmixer →
hqdn3d → unsharp → deband → gradfun`（调色/降噪/锐化/去色带/gradfun 按设置可选）。
选片入口是 `video/*`，任意来源视频都可能进来。

| 类别 | 保留 | 理由 |
|---|---|---|
| 协议 | `file,pipe` | 本地文件输入；stdout 管道输出 + `-progress pipe:2`。无网络需求 |
| 容器 | `mov` | mp4/mov/m4v/3gp，手机与相机主力 |
| | `matroska` | mkv/webm，下载与录屏常见 |
| | `avi,flv,asf` | 老视频/下载站存量（wmv 走 asf） |
| | `mpegts,mpegps` | ts/m2ts 录制、mpg/vob |
| | `ogg,ivf,gif` | ogv、裸 vp8/vp9、动图转 GIF；体积小 |
| | `image2` | 读 App Canvas 渲染的透明 PNG 文字图层（第二输入，配合 `overlay` 叠加；png 解码器已有，file 协议已有） |
| 解码 | `h264,hevc` | 手机/相机绝对主力（含 10bit） |
| | `vp8,vp9,av1` | webm 与新平台下载视频；av1 软解慢但能打开 |
| | `vvc` | H.266 新兴，先保留防打不开（体积代价待 CI 实测评估） |
| | `mpeg4,mpeg2video,mpeg1video,h263,flv,vp6f` | avi/flv/3gp 等老编码存量 |
| | `vc1,wmv3` | wmv/asf 存量 |
| | `mjpeg` | 相机/行车记录仪 avi/mov |
| | `prores` | iPhone ProRes mov，手机场景真实存在 |
| | `dnxhd,theora,gif,rawvideo` | 专业/ogg/动图/未压缩 avi，小众但便宜 |
| 解析器 | `h264,hevc,vp8,vp9,av1,vvc,mpeg4video,mpegvideo,mjpeg,vc1`（另含 aac/ac3 等音频解析器，见上 configure 行） | mpegts 等裸流补帧边界；容器内多不依赖，保留作保险 |
| | `png` | image2 的 PNG 文字图层在解码前给出尺寸/像素格式 |
| 输出 | `yuv4mpegpipe` muxer + `wrapped_avframe` encoder | 代码 `-f yuv4mpegpipe -` 管道喂 gifski 的唯一输出。注意该 muxer 的默认视频编码器是 `wrapped_avframe` 而非 `rawvideo`，代码未传 `-c:v`，漏启用会报 "Encoder not found"（退出码 8，2026-12-25 真机实证后修正）；`rawvideo` 只保留 decoder |
| BSF | `extract_extradata,av1_frame_merge,vp9_superframe,null` | 个别容器 extradata 转换保险，体积可忽略 |
| 滤镜 | 代码所用全部：`trim,setpts,fps,concat,crop,scale,zscale,setsar,eq,hue,colorchannelmixer,hqdn3d,unsharp,deband,gradfun,overlay` | 与命令拼装逐项对应；缩放默认走 `zscale`，`scale` 作回退 |
| | `overlay` | 文字功能：把透明 PNG 文字图层叠到视频上（framesync 随 overlay 自动带入，格式转换靠已有 `format`/`scale`；不编 drawtext/freetype，文字由 App Canvas 渲染、可调颜色） |
| | `transpose,hflip,vflip` | 代码里没有，但 ffmpeg CLI autorotate 会自动插入处理竖屏旋转/镜像元数据，缺了竖屏视频会横过来 |
| | `buffer,buffersink,format,null` | 滤镜图基础设施与像素格式自动转换 |
| zscale | `zscale` 滤镜 + libzimg 3.0.6 静态库 | **App 已调用**：默认 spline36，spline36/spline64/lanczos/spline16/bicubic/bilinear/point 7 档 + none/ordered/random/error_diffusion 4 档抖动可选；色彩范围保持透传（`rangein=input:range=input`），未做色彩空间转换/线性光/HDR tonemap |
| scale 算法 | lanczos/spline/bicubic/gauss/sinc/bilinear/area/neighbor 全保留 | 它们是 libswscale 的 `flags` 选项而非独立滤镜，随 swscale 全量编译，App 设置页作回退保留 8 档 |

### 裁剪清单与风险

- **全部音频解码/编码/滤镜、字幕**：命令恒 `-an`，无字幕需求。风险：无。
- **网络协议与 openssl/gnutls**：只读本地文件。顺带消除 nonfree 许可问题。风险：无。
- **GPL 外部库（libx264 等）与 libpostproc**：从未使用。风险：无。
  （libzimg 是唯一编入的外部库，WTFPL、静态链接，见保留清单 zscale 行。）
  （内置 GPL 滤镜 eq/hqdn3d 是代码实际用到的，见「许可」路线说明。）
- **ffplay/ffprobe**：探测走 Android `MediaMetadataRetriever`，代码无 ffprobe 调用。风险：无。
- **冷门容器/编码**（swf、ffv1/huffyuv 无损、jpeg2000、rv30/40、hap 等）：
  手机/相机/常见下载场景覆盖不到。风险：极少数文件打不开，报错路径与现行一致；
  如有用户反馈再按需加回一行即可。
- **bzlib/lzma**：mkv 轨道压缩极少用 bzip2/xz（zlib 已保留）。风险：极低。
- **文档、调试符号**：`--disable-doc --disable-debug` + strip。风险：无（崩溃栈可读性下降）。

### 为什么不启用 MediaCodec 硬解

- FFmpeg 的 `*_mediacodec` 解码器经 JNI 调 Java MediaCodec，必须由宿主先调用
  `av_jni_set_java_vm()` 注册 JavaVM。本项目是纯命令行可执行文件经 ProcessBuilder
  独立进程运行，没有 JVM 可注册，解码器打开时会报
  "No Java virtual machine has been registered" 而失败。
- 代码从未传 `-hwaccel mediacodec` 或 `-c:v h264_mediacodec`，现构建链入的
  `libmediandk.so/libcamera2ndk.so/libandroid.so/libc++_shared.so` 实际闲置。
  去掉后预计 `DT_NEEDED` 只剩 `libc/libm/libdl/libz`；而 libgifski.so 本就不依赖
  `libc++_shared.so`，届时仓库里 9.24MB 的 `libc++_shared.so` 可整删（APK 内
  strip 后约 1.25MB），需在新 .so 落地并核对两者 DT_NEEDED 后再删。
- 真要硬解，路线是改走 JNI 库形态（FFmpegKit 式）或 Kotlin 侧 MediaCodec 解码喂帧，
  属架构改造，不在本精简范围内。软解对 4K/hevc 的耗时靠 fps 抽帧前置、缩放前置
  等既有链路缓解。

### 性能取舍

- **NEON/汇编**：aarch64 的 NEON 是架构基线，FFmpeg 汇编优化默认开启，
  `--enable-neon` 是 32 位 ARM 的开关，此处不传；显式 `--enable-asm
  --enable-runtime-cpudetect` 锁定默认行为。`--cpu=armv8-a` 不冒进 armv8.2
  （dotprod 等），保老设备兼容。
- **不用 `--enable-small`**：它以速度换体积（关内联等），本项目瓶颈是解码/滤镜
  耗时，性能优先；体积收益靠砍组件获得。默认 `-O3`。
- **LTO 默认关**：`ENABLE_LTO=1` 可实验开启。FFmpeg 的 `--enable-lto` 与手写汇编、
  静态链接组合偶有链接问题，收益通常个位数百分比且拉长构建，先不上 CI 默认。

## 许可

App 实际用到的 `eq`（色彩调整）与 `hqdn3d`（降噪）是 FFmpeg 的 GPL 滤镜
（9.1 `LICENSE.md` 明列 `vf_eq.c`、`vf_hqdn3d.c`），无 `--enable-gpl` 编不进去，
因此「纯 LGPL」与「保留现有两项设置功能」不可兼得。两条都可合法再分发的路线：

- **路线 B（已选定）**：`--enable-gpl` 保留 eq/hqdn3d 原样，
  整体 **GPL-2.0-or-later**；禁用 nonfree/version3，不引入 openssl/x264
  等外部库。唯一外部库 zimg 为 **WTFPL** 宽松许可（全文见同目录
  `COPYING.zimg`，构建时从 zimg 源码包复制），不需要 nonfree/version3，
  不改变 GPL 结论。FFmpeg 是独立进程可执行文件、与 MIT 的 App 代码不链接，GPL 主要
  约束该二进制本身。许可全文见同目录 `COPYING.GPLv2` 与 `COPYING.LGPLv2.1`
  （构建时从官方源码包复制）及 `LICENSE.md`。
- **路线 A（纯 LGPL-2.1-or-later）**：去掉 `--enable-gpl`，eq 用
  curves/colorlevels/exposure 等近似、hqdn3d 用 nlmeans/atadenoise 等替代，
  需同步改设置代码与参数映射，效果与现行会有差异，须 A/B 后再定。

无论哪条路线，分发时都须：随仓库/Release 提供与二进制严格对应的 FFmpeg 源码
（官方 tarball 同放 GitHub Release 长期保留）、本 README、许可全文、构建脚本与
`BUILD-INFO.txt`（完整 configure 参数）；用户可按配方重编并替换 `libffmpeg.so`。
FFmpeg 是 Fabrice Bellard 的商标；本项目与 FFmpeg 官方无关，不暗示官方背书。
H.264/HEVC 等编码的专利许可与版权许可相互独立，本说明不构成法律意见。
