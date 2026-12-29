#!/usr/bin/env bash
# 小萌GIF 精简版 FFmpeg 可复现构建脚本（草案，未经本地编译验证）
#
# 产物：arm64-v8a / minSdk 21 的 ffmpeg 可执行文件，改名为 libffmpeg.so
#       （App 经 ProcessBuilder 从 nativeLibraryDir 直接执行，见 BinaryManager.kt）
# 用法：
#   ANDROID_NDK_HOME=/path/to/ndk/30.0.16248370 ./third_party/ffmpeg/build-ffmpeg.sh
# 可选环境变量：
#   API_LEVEL=21            目标 API（默认 21，与 app minSdk 一致，勿随意抬高）
#   FFMPEG_VERSION=9.1      覆盖版本（必须同时给出对应 FFMPEG_SHA256）
#   FFMPEG_SHA256=<sha256>  覆盖校验值
#   ZIMG_VERSION=3.0.6      覆盖 zimg 版本（必须同时给出对应 ZIMG_SHA256）
#   ZIMG_SHA256=<sha256>    覆盖 zimg 校验值
#   JOBS=8                  并行度（默认 nproc）
#   OUTPUT=/path/libffmpeg.so  产物路径（默认 app/src/main/jniLibs/arm64-v8a/libffmpeg.so）
#   ENABLE_LTO=1            实验：开启 LTO（默认关，见 README 取舍说明）
set -euo pipefail

# ---------------------------------------------------------------- 基本参数
# 版本来源：ffmpeg.org 2026-12-25 查证，最新稳定版 9.1 "Gauss"（2026-11-20 发布）。
# 版本调研结论：9.1 为当前最新稳定版且含 2026-11 安全修复主线；首次构建若失败
# 回退 8.1.4 对照定位（改版本必须同步改 SHA256 并重新验签）。
FFMPEG_VERSION="${FFMPEG_VERSION:-9.1}"
# 官方只发布 PGP 签名、不发布 SHA256 清单。此值于 2026-12-25 下载官方 tarball、
# 用 ffmpeg-devel.asc 验签通过（指纹 FCF9 86EA 15E6 E293 A564 4F10 B432 2F04
# D676 58D8）后计算钉版；改版本必须重新验签并同步改此值。
FFMPEG_SHA256="${FFMPEG_SHA256:-1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433}"
FFMPEG_URL="https://ffmpeg.org/releases/ffmpeg-${FFMPEG_VERSION}.tar.xz"

# zimg（libzimg，提供 zscale 滤镜）：2026-12-25 查证最新稳定版 3.0.6
# （GitHub sekrit-twc/zimg 的 release-3.0.6 标签）。App 已实际调用 zscale
# （15 档缩放中的 zimg 档，scale 8 档作回退保留）。许可 WTFPL（见 COPYING.zimg），
# 不需要 nonfree/version3，不改变路线 B 的 GPL-2.0-or-later 结论。
# SHA256 于 2026-12-25 下载官方标签包计算钉版，并与 FreeBSD ports
# distinfo 记录一致；改版本必须同步改此值。包内 graphengine 已并入
# src/zimg/graph，无外部依赖（唯一 submodule 是测试用 googletest，不需要）。
ZIMG_VERSION="${ZIMG_VERSION:-3.0.6}"
ZIMG_SHA256="${ZIMG_SHA256:-be89390f13a5c9b2388ce0f44a5e89364a20c1c57ce46d382b1fcc3967057577}"
ZIMG_URL="https://github.com/sekrit-twc/zimg/archive/refs/tags/release-${ZIMG_VERSION}.tar.gz"

API_LEVEL="${API_LEVEL:-21}"
ABI="arm64-v8a"
TARGET_TRIPLE="aarch64-linux-android"
JOBS="${JOBS:-$(nproc 2>/dev/null || echo 4)}"
ENABLE_LTO="${ENABLE_LTO:-0}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
OUTPUT="${OUTPUT:-${REPO_ROOT}/app/src/main/jniLibs/${ABI}/libffmpeg.so}"
WORK_DIR="${WORK_DIR:-${SCRIPT_DIR}/build}"
CACHE_DIR="${SCRIPT_DIR}/.cache"
TARBALL="${CACHE_DIR}/ffmpeg-${FFMPEG_VERSION}.tar.xz"
SRC_DIR="${WORK_DIR}/ffmpeg-${FFMPEG_VERSION}"
BUILD_DIR="${WORK_DIR}/build-${ABI}-api${API_LEVEL}"
BUILD_INFO="${SCRIPT_DIR}/BUILD-INFO.txt"
ZIMG_TARBALL="${CACHE_DIR}/zimg-${ZIMG_VERSION}.tar.gz"
ZIMG_SRC_DIR="${WORK_DIR}/zimg-release-${ZIMG_VERSION}"
ZIMG_PREFIX="${WORK_DIR}/zimg-install-${ABI}-api${API_LEVEL}"

log() { printf '\n==> %s\n' "$*"; }
die() { printf '错误：%s\n' "$*" >&2; echo "::error::$*"; exit 1; }
# 失败时把关键日志以 GitHub Actions ::error:: 注解打出（无登录也能从
# annotations 看到根因，不必翻完整日志）；本地运行时只是普通输出。
fail_with_log() {
  # 注解数量有限（每步约 10 条），按重要性排序：先 ERROR 行，再链接错误
  local title="$1"; shift
  echo "::error::${title}"
  local file
  for file in "$@"; do
    [ -f "${file}" ] || continue
    grep -hE '^ERROR|error:' "${file}" | tail -n 3 \
      | while IFS= read -r line; do echo "::error::${line}"; done
  done
  for file in "$@"; do
    [ -f "${file}" ] || continue
    grep -hiE 'undefined|not found|no such|cannot find|ld: error|clang.*error' "${file}" \
      | grep -vE 'windows\.h|_MSC_FULL_VER|test_host_cpp' \
      | tail -n 5 | while IFS= read -r line; do echo "::error::${line}"; done
  done
  exit 1
}

# ---------------------------------------------------------------- 工具链定位
NDK_HOME="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-${NDK_HOME:-}}}"
[ -n "${NDK_HOME}" ] || die "未设置 ANDROID_NDK_HOME（NDK 根目录，如 .../ndk/30.0.16248370）"
[ -d "${NDK_HOME}" ] || die "NDK 目录不存在：${NDK_HOME}"

# NDK 仅有 linux-x86_64 / darwin-* 预编译工具链；CI 为 ubuntu，本地按 uname 选
case "$(uname -s)" in
  Linux)  HOST_TAG="linux-x86_64" ;;
  Darwin) HOST_TAG="darwin-x86_64" ;;
  *) die "不支持的构建主机：$(uname -s)（请用 Linux/macOS 或 GitHub Actions）" ;;
esac
TOOLCHAIN="${NDK_HOME}/toolchains/llvm/prebuilt/${HOST_TAG}"
[ -d "${TOOLCHAIN}" ] || die "NDK 工具链不存在：${TOOLCHAIN}"
SYSROOT="${TOOLCHAIN}/sysroot"
CC="${TOOLCHAIN}/bin/${TARGET_TRIPLE}${API_LEVEL}-clang"
CXX="${TOOLCHAIN}/bin/${TARGET_TRIPLE}${API_LEVEL}-clang++"
AR="${TOOLCHAIN}/bin/llvm-ar"
RANLIB="${TOOLCHAIN}/bin/llvm-ranlib"
STRIP="${TOOLCHAIN}/bin/llvm-strip"
READELF="${TOOLCHAIN}/bin/llvm-readelf"
STRINGS="${TOOLCHAIN}/bin/llvm-strings"
for tool in "${CC}" "${CXX}" "${AR}" "${RANLIB}" "${STRIP}"; do
  [ -x "${tool}" ] || die "工具不存在或不可执行：${tool}（API_LEVEL=${API_LEVEL} 是否被该 NDK 支持？）"
done
NDK_REVISION="$(sed -n 's/^Pkg.Revision *= *//p' "${NDK_HOME}/source.properties" 2>/dev/null || echo unknown)"

log "FFmpeg ${FFMPEG_VERSION} / ${ABI} / API ${API_LEVEL} / NDK ${NDK_REVISION} / jobs=${JOBS}"

# ---------------------------------------------------------------- 下载与校验
mkdir -p "${CACHE_DIR}" "${WORK_DIR}"
if [ ! -f "${TARBALL}" ]; then
  log "下载 ${FFMPEG_URL}"
  curl -fL --retry 3 -o "${TARBALL}.part" "${FFMPEG_URL}"
  mv "${TARBALL}.part" "${TARBALL}"
else
  log "使用缓存 tarball：${TARBALL}"
fi

if [ "${FFMPEG_SHA256}" = "TODO_FILL_SHA256_OF_FFMPEG_TARBALL" ]; then
  if [ "${ALLOW_UNVERIFIED_TARBALL:-0}" = "1" ]; then
    echo "警告：SHA256 未填且 ALLOW_UNVERIFIED_TARBALL=1，跳过校验（仅限本地试验）" >&2
    sha256sum "${TARBALL}" || true
  else
    die "FFMPEG_SHA256 尚未填入。请下载官方 tarball 并核对 PGP 签名后，把 sha256sum 结果填入脚本或以环境变量传入。"
  fi
else
  log "校验 SHA256"
  echo "${FFMPEG_SHA256}  ${TARBALL}" | sha256sum -c -
fi

# 解压（幂等：源码目录已存在则复用，configure 每次重跑保证参数生效）
if [ ! -f "${SRC_DIR}/configure" ]; then
  log "解压源码"
  rm -rf "${SRC_DIR}"
  tar -xf "${TARBALL}" -C "${WORK_DIR}"
fi
[ -f "${SRC_DIR}/configure" ] || die "源码解压异常：${SRC_DIR}/configure 不存在"

# 许可文本：从源码包复制，保证与所用版本一致（随仓库分发，见 README）
cp -f "${SRC_DIR}/COPYING.LGPLv2.1" "${SCRIPT_DIR}/COPYING.LGPLv2.1"
cp -f "${SRC_DIR}/COPYING.GPLv2" "${SCRIPT_DIR}/COPYING.GPLv2"
[ -f "${SRC_DIR}/LICENSE.md" ] && cp -f "${SRC_DIR}/LICENSE.md" "${SCRIPT_DIR}/LICENSE.md" || true

# ---------------------------------------------------------------- zimg 静态库
# 先交叉编译 zimg 静态库，FFmpeg 再以 --enable-libzimg 静态链入（App 已调用 zscale）。
if [ ! -f "${ZIMG_TARBALL}" ]; then
  log "下载 ${ZIMG_URL}"
  curl -fL --retry 3 -o "${ZIMG_TARBALL}.part" "${ZIMG_URL}"
  mv "${ZIMG_TARBALL}.part" "${ZIMG_TARBALL}"
else
  log "使用缓存 tarball：${ZIMG_TARBALL}"
fi
log "校验 zimg SHA256"
echo "${ZIMG_SHA256}  ${ZIMG_TARBALL}" | sha256sum -c -

if [ ! -f "${ZIMG_SRC_DIR}/configure.ac" ]; then
  log "解压 zimg 源码"
  rm -rf "${ZIMG_SRC_DIR}"
  tar -xf "${ZIMG_TARBALL}" -C "${WORK_DIR}"
fi
[ -f "${ZIMG_SRC_DIR}/configure.ac" ] || die "zimg 源码解压异常：${ZIMG_SRC_DIR}"
# zimg 许可文本随仓库分发（WTFPL）；与 FFmpeg 许可同目录
cp -f "${ZIMG_SRC_DIR}/COPYING" "${SCRIPT_DIR}/COPYING.zimg"

if [ ! -f "${ZIMG_PREFIX}/lib/libzimg.a" ]; then
  # GitHub 标签包不带生成的 configure，须 autoreconf（需 autoconf/automake/libtool）。
  # GitHub Actions ubuntu runner 预装；本地缺失时尝试 apt 安装，仍不行就明确报错。
  if [ ! -f "${ZIMG_SRC_DIR}/configure" ]; then
    if ! command -v autoreconf >/dev/null 2>&1; then
      if command -v apt-get >/dev/null 2>&1; then
        log "安装 autotools（autoreconf 缺失）"
        sudo -n apt-get update -qq && sudo -n apt-get install -y -qq autoconf automake libtool pkg-config \
          || die "autoreconf 缺失且 apt 安装失败，请手动安装 autoconf automake libtool pkg-config"
      else
        die "autoreconf 缺失，请先安装 autoconf automake libtool pkg-config"
      fi
    fi
    log "zimg autoreconf"
    (cd "${ZIMG_SRC_DIR}" && autoreconf --install --force)
  fi
  log "编译 zimg ${ZIMG_VERSION} 静态库（${ABI} / API ${API_LEVEL}）"
  # STL_LIBS 写进 zimg.pc 的 Libs.private：FFmpeg 以 --pkg-config-flags=--static
  # 读取时带上 NDK 的 libc++ 静态库，避免最终产物依赖 libc++_shared.so
  # （该文件已从仓库删除，绝不能加回来）。libc++ 必须写 .a 全路径，
  # 不能靠 -L sysroot/usr/lib/<triple> 找：该目录同时有静态 libc.a/libm.a，
  # 链接器逐目录先找 .so 再找 .a，会把 libc/libm 也静态链入，产物变全静态
  # （Build #11 实证 DT_NEEDED 为空，真机风险不接受）。末尾 -lm 不能省：zimg 用
  # modf/cos/nextafter 等数学函数，FFmpeg configure 的 pkg-config 探测
  # 链接不带 -lm 会报 undefined symbol 而误判 zimg 不存在（Build #9 实证）。
  # testapp/example/unit-test 默认关，这里显式写明防上游改默认值。
  (
    cd "${ZIMG_SRC_DIR}"
    CC="${CC}" CXX="${CXX}" AR="${AR}" RANLIB="${RANLIB}" STRIP="${STRIP}" \
    CFLAGS="-O3 -fPIC" CXXFLAGS="-O3 -fPIC" \
    STL_LIBS="${SYSROOT}/usr/lib/${TARGET_TRIPLE}/libc++_static.a ${SYSROOT}/usr/lib/${TARGET_TRIPLE}/libc++abi.a -lm" \
    ./configure \
      --host="${TARGET_TRIPLE}" \
      --prefix="${ZIMG_PREFIX}" \
      --disable-shared \
      --enable-static \
      --disable-testapp \
      --disable-example \
      --disable-unit-test \
      || fail_with_log "zimg configure 失败" config.log
    make -j"${JOBS}" || fail_with_log "zimg make 失败" config.log
    make install || fail_with_log "zimg make install 失败" config.log
  )
fi
[ -f "${ZIMG_PREFIX}/lib/libzimg.a" ] || die "zimg 静态库未生成：${ZIMG_PREFIX}/lib/libzimg.a"
[ -f "${ZIMG_PREFIX}/lib/pkgconfig/zimg.pc" ] || die "zimg.pc 未生成：${ZIMG_PREFIX}/lib/pkgconfig/zimg.pc"
log "zimg 静态库就绪：${ZIMG_PREFIX}/lib/libzimg.a"

# ---------------------------------------------------------------- configure
# 设计原则：--disable-everything 后只按 App 实际命令 + 常见手机/相机格式按需启用。
# 组件清单及保留/裁剪理由见同目录 README.md。改清单前先对照 MediaProcessor.kt
# 的命令拼装（单片段 -vf、多片段 trim/setpts/fps/concat、-an、yuv4mpegpipe 输出）。
CONFIGURE_ARGS=(
  --prefix="${BUILD_DIR}/install"
  --target-os=android
  --arch=aarch64
  --cpu=armv8-a
  --enable-cross-compile
  --sysroot="${SYSROOT}"
  --cc="${CC}"
  --cxx="${CXX}"
  --ar="${AR}"
  --ranlib="${RANLIB}"
  --strip="${STRIP}"
  # 静态链接 FFmpeg 自身库，产物是单个 PIE 可执行文件（伪装 .so 执行）
  --enable-static
  --disable-shared
  --enable-pic
  --enable-pthreads
  --enable-runtime-cpudetect
  --enable-asm
  # 许可路线（待用户最终拍板，默认路线 B）：App 实际用到的 eq（色彩调整）与
  # hqdn3d（降噪）是 FFmpeg 的 GPL 滤镜（9.1 LICENSE.md 明列 vf_eq.c/vf_hqdn3d.c），
  # 无 --enable-gpl 编不进去。路线 B 保留两滤镜原样、整体 GPL-2.0-or-later，
  # 去掉 nonfree/openssl/version3 后可合法再分发；纯 LGPL（路线 A）须把
  # eq/hqdn3d 换成近似滤镜并改设置代码，行为会变。无论哪条路线都禁用
  # nonfree/version3，不引入 openssl/x264 等外部库。唯一外部库是 zimg
  # （WTFPL，静态链入，zscale 滤镜已被 App 缩放档位实际调用）。
  # --disable-autodetect 防止 CI 机器上装了什么就链什么，保证可复现。
  --enable-gpl
  --disable-nonfree
  --disable-version3
  --disable-autodetect
  --enable-zlib
  # libzimg：提供 zscale 滤镜（App 已调用）。pkg-config 指向上面自编的静态库，
  # --static 让 Libs.private 里的 libc++ 静态库一并链入（见 zimg 编译段）。
  --enable-libzimg
  --pkg-config-flags=--static
  # 只构建 ffmpeg 程序；代码用 MediaMetadataRetriever 探测，不用 ffprobe/ffplay
  --enable-ffmpeg
  --disable-ffplay
  --disable-ffprobe
  --disable-doc
  --disable-debug
  --disable-network
  --disable-iconv
  --disable-avdevice
  --disable-indevs
  --disable-outdevs
  # 注：FFmpeg 9.1 已移除 libpostproc，无 --disable-postproc 选项（写了会报 Unknown option）
  # 核心库（swresample 是 libavfilter/ffmpeg CLI 的链接依赖，-an 也需保留）
  --enable-avcodec
  --enable-avformat
  --enable-avfilter
  --enable-avutil
  --enable-swscale
  --enable-swresample
  # ---- 按需组件（--disable-everything 之后逐项启用）----
  --disable-everything
  # 协议：本地文件输入、pipe 输出（含 -progress pipe:2 与 stdout 的 "-"）
  --enable-protocol=file,pipe
  # 容器：mov 覆盖 mp4/mov/m4v/3gp，matroska 覆盖 mkv/webm；image2 读
  # App Canvas 渲染的透明 PNG 文字图层（第二输入，配合 overlay 叠加；
  # png 解码器已在下方清单，file 协议已启用，无需额外 protocol）
  --enable-demuxer=mov,matroska,avi,mpegts,mpegps,flv,asf,ogg,ivf,gif,rm,mxf,image2
  # 视频解码（-an，无任何音频解码器）：手机/相机/下载视频常见编码
  --enable-decoder=h264,hevc,vp8,vp9,av1,vvc,mpeg4,mpeg2video,mpeg1video,mjpeg,h263,flv,vp6f,vc1,wmv3,theora,prores,dnxhd,gif,png,qtrle,cinepak,rawvideo
  # 解析器：主要为 mpegts 等裸流场景补帧边界/extradata，容器内场景多不依赖；
  # png parser 供 image2 的 PNG 文字图层在解码前给出尺寸/像素格式
  --enable-parser=h264,hevc,vp8,vp9,av1,vvc,mpeg4video,mpegvideo,mjpeg,vc1,png,aac,ac3,mpegaudio,opus,vorbis,flac
  # 输出：yuv4mpegpipe muxer + wrapped_avframe encoder（代码 -f yuv4mpegpipe - 管道喂 gifski）
  # 注意：yuv4mpegpipe 的默认视频编码器是 wrapped_avframe（libavformat/yuv4mpegenc.c
  # .video_codec = AV_CODEC_ID_WRAPPED_AVFRAME），不是 rawvideo；代码未传 -c:v，
  # 只启用 rawvideo encoder 会报 "Encoder not found"（退出码 8，2026-12-25 真机实证）。
  # rawvideo encoder 无其他用途，不启用；rawvideo decoder 仍保留（未压缩 avi 等输入）。
  --enable-muxer=yuv4mpegpipe
  --enable-encoder=wrapped_avframe
  --enable-bsf=extract_extradata,av1_frame_merge,vp9_superframe,null
  # 滤镜：代码实际用到的全部 + CLI 自动插入的 transpose/hflip/vflip（autorotate
  # 处理竖屏旋转元数据，代码里看不到但缺了竖屏视频会横过来）+ 图基础设施
  # buffer/buffersink/format/null + zscale（libzimg，App 15 档缩放已实际
  # 调用）+ overlay（把透明 PNG 文字图层叠到视频上；framesync.o 由
  # libavfilter/Makefile 随 overlay 自动带入，格式转换靠已有 format/scale
  # 自动插入，无需额外滤镜；不编 drawtext/freetype，文字由 App Canvas 渲染）。
  # scale 的 lanczos/spline/bicubic/gauss/sinc/bilinear/area/neighbor 是
  # swscale 的 flags 选项，随 libswscale 全量保留，不是独立滤镜，无需逐项启用。
  --enable-filter=buffer,buffersink,format,null,trim,setpts,fps,concat,crop,scale,zscale,setsar,transpose,hflip,vflip,eq,hue,colorchannelmixer,hqdn3d,unsharp,deband,gradfun,overlay
  # 性能优先：不用 --enable-small（体积换速度，本项目解码/滤镜是瓶颈）。
  # -O3 为 FFmpeg 默认优化等级，这里显式写明；16KB 页对齐满足新设备要求。
  # -I/-L 指向自编 zimg（与 pkg-config 结果一致，双保险防 pkg-config 路径差异）。
  --extra-cflags="-O3 -I${ZIMG_PREFIX}/include -ffile-prefix-map=${SRC_DIR}=ffmpeg-src -Wdate-time"
  # 注意不要加 -L sysroot/usr/lib/<triple> 找 libc++_static：会连带把
  # libc/libm 静态链入（见 STL_LIBS 处说明），libc++ 已写 .a 全路径。
  --extra-ldflags="-L${ZIMG_PREFIX}/lib -Wl,-z,max-page-size=16384 -Wl,--build-id=none"
)
if [ "${ENABLE_LTO}" = "1" ]; then
  CONFIGURE_ARGS+=(--enable-lto)
fi
# 注意：不启用 mediacodec/jni。纯命令行可执行文件没有 JavaVM，
# av_jni_set_java_vm 无从调用，h264_mediacodec 等解码器运行时会因
# "No Java virtual machine has been registered" 打开失败；且代码从未传
# -hwaccel/-c:v *_mediacodec，现构建链入的 libmediandk/libc++_shared 属闲置。
# 评估细节见 README「为什么不启用 MediaCodec 硬解」。

log "configure"
printf '  %s\n' "${CONFIGURE_ARGS[@]}"
# pkg-config 只看自编 zimg 的 .pc，不混入构建机系统库（可复现）
export PKG_CONFIG_LIBDIR="${ZIMG_PREFIX}/lib/pkgconfig"
export PKG_CONFIG_PATH="${ZIMG_PREFIX}/lib/pkgconfig"
command -v pkg-config >/dev/null 2>&1 || die "pkg-config 缺失（--enable-libzimg 需要），请先安装 pkg-config"
log "pkg-config zimg: $(pkg-config --modversion zimg 2>&1) / $(pkg-config --static --cflags --libs zimg 2>&1)"
# pthread_atfork 兼容垫片：NDK 的 libc++_static 引用 pthread_atfork（bionic
# API 23+ 才有），目标 API 21 直接链接会报 undefined symbol。垫片在运行时
# 用 dlsym(RTLD_NEXT) 转发到系统实现（API>=23 语义不变），API 21/22 上
# 无系统实现则返回 0（不注册 fork 回调；本程序不 fork，libc++ 仅用它做
# fork 后互斥量重置，无 fork 即无影响）。不用它就只能抬高 API 或改回
# libc++_shared，两者都不接受。
cat > "${WORK_DIR}/pthread_atfork_stub.c" <<'EOF'
#define _GNU_SOURCE
#include <dlfcn.h>
typedef int (*pthread_atfork_fn)(void (*)(void), void (*)(void), void (*)(void));
int pthread_atfork(void (*prepare)(void), void (*parent)(void), void (*child)(void)) {
    static pthread_atfork_fn real_fn;
    if (!real_fn) {
        real_fn = (pthread_atfork_fn)dlsym(RTLD_NEXT, "pthread_atfork");
        if (real_fn == pthread_atfork) real_fn = 0;
    }
    return real_fn ? real_fn(prepare, parent, child) : 0;
}
EOF
"${CC}" -O2 -fPIC -c "${WORK_DIR}/pthread_atfork_stub.c" \
  -o "${WORK_DIR}/pthread_atfork_stub.o"
"${AR}" rcs "${WORK_DIR}/libpthread_atfork_stub.a" "${WORK_DIR}/pthread_atfork_stub.o"
"${RANLIB}" "${WORK_DIR}/libpthread_atfork_stub.a"
CONFIGURE_ARGS+=("--extra-libs=-L${WORK_DIR} -lpthread_atfork_stub -lm")
# 独立链接自检：与 FFmpeg configure 的 libzimg 探测等价，失败时错误行直接可见
printf '#include <zimg.h>\nint main(void){unsigned a,b;zimg_get_api_version(&a,&b);return (int)a;}\n' \
  > "${WORK_DIR}/zimg-link-test.c"
# shellcheck disable=SC2046
if ! "${CC}" "${WORK_DIR}/zimg-link-test.c" -o "${WORK_DIR}/zimg-link-test" \
      $(pkg-config --static --cflags --libs zimg) \
      -L"${WORK_DIR}" -lpthread_atfork_stub -lm 2>"${WORK_DIR}/zimg-link-test.log"; then
  fail_with_log "zimg 链接自检失败" "${WORK_DIR}/zimg-link-test.log"
fi
log "zimg 链接自检通过"
mkdir -p "${BUILD_DIR}"
# 在独立构建目录 out-of-tree 构建，源码目录保持干净、可重复执行
(
  cd "${BUILD_DIR}"
  "${SRC_DIR}/configure" "${CONFIGURE_ARGS[@]}" 2>&1 | tee configure.log \
    || fail_with_log "FFmpeg configure 失败" configure.log ffbuild/config.log
  # configure 末尾会打印 License 行，断言与所选许可路线一致，防止参数误改后悄悄变性；
  # 若改走纯 LGPL 路线 A，这里改断言 LGPL 且须先替换 eq/hqdn3d 滤镜
  grep -qi 'License: GPL' configure.log || die "configure 报告的许可不是 GPL（路线 B 预期），请检查参数"
  if grep -qi 'nonfree and unredistributable' configure.log; then
    die "configure 报告 nonfree 不可再分发，请检查参数（zimg 不应引入 nonfree）"
  fi
)

# ---------------------------------------------------------------- 编译与产物
log "make -j${JOBS}"
make -C "${BUILD_DIR}" -j"${JOBS}" ffmpeg 2>&1 | tee "${WORK_DIR}/make.log" \
  || fail_with_log "make 失败" "${WORK_DIR}/make.log"

[ -f "${BUILD_DIR}/ffmpeg" ] || die "构建产物不存在：${BUILD_DIR}/ffmpeg"
"${STRIP}" --strip-all "${BUILD_DIR}/ffmpeg"

# 产物断言：zscale/overlay 滤镜与 image2 demuxer 必须真的编进去
# （组件名出现在二进制字符串中），
# 且不得依赖 libc++_shared.so（zimg 的 C++ 运行时须静态链入）。
# 先落临时文件再 grep：strings | grep -q 在 pipefail 下会因 grep 提前
# 退出让 strings 吃 SIGPIPE，断言误报失败（Build #10 疑似此因）。
if [ -x "${STRINGS}" ]; then
  "${STRINGS}" "${BUILD_DIR}/ffmpeg" > "${WORK_DIR}/ffmpeg.strings"
else
  strings "${BUILD_DIR}/ffmpeg" > "${WORK_DIR}/ffmpeg.strings"
fi
grep -qx 'zscale' "${WORK_DIR}/ffmpeg.strings" \
  || die "产物中找不到 zscale 滤镜，libzimg 未正确编入"
grep -qx 'overlay' "${WORK_DIR}/ffmpeg.strings" \
  || die "产物中找不到 overlay 滤镜，文字图层叠加未正确编入"
grep -qx 'image2' "${WORK_DIR}/ffmpeg.strings" \
  || die "产物中找不到 image2 demuxer，PNG 文字图层输入未正确编入"
if [ -x "${READELF}" ]; then
  "${READELF}" -d "${BUILD_DIR}/ffmpeg" > "${WORK_DIR}/ffmpeg.dynamic"
  if grep -q 'libc++_shared' "${WORK_DIR}/ffmpeg.dynamic"; then
    die "产物依赖 libc++_shared.so（应静态链 libc++），请检查 STL_LIBS/pkg-config --static"
  fi
  # 必须是动态链接 bionic（DT_NEEDED 含 libc.so）；全静态说明 -L 误加
  # sysroot 静态库目录把 libc.a 链进来了（Build #11 实证），真机风险不接受。
  grep -q 'Shared library: \[libc\.so\]' "${WORK_DIR}/ffmpeg.dynamic" \
    || die "产物 DT_NEEDED 无 libc.so（疑似全静态链接），请检查 extra-ldflags 的 -L 路径"
fi
log "断言通过：zscale/overlay/image2 已编入、无 libc++_shared 依赖、动态链接 libc"

mkdir -p "$(dirname "${OUTPUT}")"
install -m 0755 "${BUILD_DIR}/ffmpeg" "${OUTPUT}"
log "产物已写入 ${OUTPUT}（$(stat -c%s "${OUTPUT}" 2>/dev/null || stat -f%z "${OUTPUT}") bytes）"

# ---------------------------------------------------------------- 构建信息
# 供核对/随仓库提交：版本、工具链、完整 configure 行、产物依赖与哈希。
# 注意 configuration 字符串里含本机路径，不同机器构建该行会不同，属正常。
{
  echo "FFmpeg version: ${FFMPEG_VERSION}"
  echo "Source: ${FFMPEG_URL}"
  echo "Source SHA256: ${FFMPEG_SHA256}"
  echo "zimg version: ${ZIMG_VERSION} (libzimg, zscale filter, WTFPL)"
  echo "zimg source: ${ZIMG_URL}"
  echo "zimg source SHA256: ${ZIMG_SHA256}"
  echo "ABI: ${ABI}  API level: ${API_LEVEL}  NDK: ${NDK_REVISION}"
  echo "Configure args:"
  printf '  %s\n' "${CONFIGURE_ARGS[@]}"
  echo "Output: app/src/main/jniLibs/${ABI}/libffmpeg.so"
  echo "Output size: $(stat -c%s "${OUTPUT}" 2>/dev/null || stat -f%z "${OUTPUT}") bytes"
  echo "Output SHA256: $(sha256sum "${OUTPUT}" | awk '{print $1}')"
  if [ -x "${READELF}" ]; then
    echo "DT_NEEDED:"
    "${READELF}" -d "${OUTPUT}" | sed -n 's/.*Shared library: \[\(.*\)\]/  \1/p'
  fi
} > "${BUILD_INFO}"
cat "${BUILD_INFO}"
log "完成。真机验证：adb shell 下或 App 内跑 libffmpeg.so -version 核对 configuration 行，"
log "并用格式回归矩阵（mp4/h264、mov/hevc 竖屏、mkv、webm/vp9、avi、ts、多片段、各滤镜开关）冒烟。"
