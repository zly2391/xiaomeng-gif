# Gifski 第三方声明

本项目随应用分发 Gifski 的预编译可执行文件
`app/src/main/jniLibs/arm64-v8a/libgifski.so`（arm64-v8a），
由应用以独立进程方式调用（FFmpeg 输出 yuv4mpegpipe 管道给 Gifski 编码 GIF），
不与应用代码链接。

- 组件：Gifski 1.34.0（版本以二进制自报为准，2026-12-27 拆包核实）
- 作者：Kornel Lesiński / ImageOptim 项目
- 许可：GNU Affero General Public License v3.0 or later（AGPL-3.0-or-later）
- 许可全文：`COPYING.AGPLv3`（本目录，取自 gnu.org 官方文本）
- 内含 libimagequant 4.4.1（imagequant crate）：GPL-3.0-or-later
- 项目主页：https://gif.ski/

## 二进制记录

- 文件：`app/src/main/jniLibs/arm64-v8a/libgifski.so`
- 大小：1,319,992 B
- SHA-256：`2af094551744b60b7d3463e43aa0bca2f2f438aec6415a4a612cd129240140a9`
- 来源：仓库早期引入的预编译产物，原始构建环境未记录（未核实项）；
  版本自报 1.34.0 与上游 1.34.0 对应。上游 1.34.0 发布无 Android
  arm64 预编译资产（仅桌面 CLI 包与源码），该 .so 必然为自建产物；
  后续重编须在此记录构建环境、命令（建议
  `--no-default-features --features gifsicle`，避免 CLI 依赖进包）
  与新哈希，并同步对应源码。

## 对应源码（Corresponding Source）

- 上游发布页：https://github.com/ImageOptim/gifski/releases/tag/1.34.0
- 源码包：https://github.com/ImageOptim/gifski/archive/refs/tags/1.34.0.tar.gz
- 上游源码 tarball：`gifski-1.34.0.tar.xz`，SHA-256
  `b9b6591aa163123d737353d9c8581efdf3234d28eeaa45329b31da905cd5a996`
  （上游 Release 资产，2026-12-31 核实）
- 依赖清单：上游仓库 `Cargo.toml` / `Cargo.lock`（tag 1.34.0）

AGPL-3.0 要求分发二进制时同时提供对应源码或获取对应源码的方式，
并保留许可与版权声明。接收者可从上述上游地址取得与所分发版本
（1.34.0）对应的完整源码，并按 AGPL-3.0 条款使用、修改与再分发。
本项目未修改 Gifski 源码；如后续修改，修改后的对应源码须一并提供。

## Rust 依赖许可枚举

以下为上游 tag 1.34.0 的 `Cargo.lock` 全部 102 个依赖包
（不含 gifski 本体；含构建期与 Windows 专用包，实际编入
Android arm64 二进制的为其子集），许可字段于 2026-12-31 逐个
经 crates.io API 核对：

| 包 | 版本 | 许可 |
|---|---|---|
| adler2 | 2.0.1 | 0BSD OR MIT OR Apache-2.0 |
| aho-corasick | 1.1.3 | Unlicense OR MIT |
| anstream | 0.6.19 | MIT OR Apache-2.0 |
| anstyle | 1.0.11 | MIT OR Apache-2.0 |
| anstyle-parse | 0.2.7 | MIT OR Apache-2.0 |
| anstyle-query | 1.1.3 | MIT OR Apache-2.0 |
| anstyle-wincon | 3.0.9 | MIT OR Apache-2.0 |
| arrayvec | 0.7.6 | MIT OR Apache-2.0 |
| autocfg | 1.5.0 | Apache-2.0 OR MIT |
| bindgen | 0.64.0 | BSD-3-Clause |
| bitflags | 1.3.2 | MIT/Apache-2.0 |
| bytemuck | 1.23.1 | Zlib OR Apache-2.0 OR MIT |
| cc | 1.2.29 | MIT OR Apache-2.0 |
| cexpr | 0.6.0 | Apache-2.0/MIT |
| cfg-if | 1.0.1 | MIT OR Apache-2.0 |
| clang-sys | 1.8.1 | Apache-2.0 |
| clap | 4.5.41 | MIT OR Apache-2.0 |
| clap_builder | 4.5.41 | MIT OR Apache-2.0 |
| clap_lex | 0.7.5 | MIT OR Apache-2.0 |
| colorchoice | 1.0.4 | MIT OR Apache-2.0 |
| crc32fast | 1.5.0 | MIT OR Apache-2.0 |
| crossbeam-channel | 0.5.15 | MIT OR Apache-2.0 |
| crossbeam-deque | 0.8.6 | MIT OR Apache-2.0 |
| crossbeam-epoch | 0.9.18 | MIT OR Apache-2.0 |
| crossbeam-utils | 0.8.21 | MIT OR Apache-2.0 |
| dunce | 1.0.5 | CC0-1.0 OR MIT-0 OR Apache-2.0 |
| either | 1.15.0 | MIT OR Apache-2.0 |
| ffmpeg-next | 6.1.1 | WTFPL |
| ffmpeg-sys-next | 6.1.0 | WTFPL |
| flate2 | 1.1.2 | MIT OR Apache-2.0 |
| gif | 0.13.3 | MIT OR Apache-2.0 |
| gif-dispose | 5.0.1 | MIT OR Apache-2.0 |
| glob | 0.3.2 | MIT OR Apache-2.0 |
| hermit-abi | 0.5.2 | MIT OR Apache-2.0 |
| imagequant | 4.4.1 | GPL-3.0-or-later |
| imgref | 1.11.0 | CC0-1.0 OR Apache-2.0 |
| is_terminal_polyfill | 1.70.1 | MIT OR Apache-2.0 |
| lazy_static | 1.5.0 | MIT OR Apache-2.0 |
| lazycell | 1.3.0 | MIT/Apache-2.0 |
| libc | 0.2.174 | MIT OR Apache-2.0 |
| libloading | 0.8.8 | ISC |
| libz-rs-sys | 0.5.1 | Zlib |
| lodepng | 3.12.1 | Zlib |
| loop9 | 0.1.5 | MIT |
| memchr | 2.7.5 | Unlicense OR MIT |
| minimal-lexical | 0.2.1 | MIT/Apache-2.0 |
| miniz_oxide | 0.8.9 | MIT OR Zlib OR Apache-2.0 |
| natord | 1.0.9 | MIT |
| nom | 7.1.3 | MIT |
| num-traits | 0.2.19 | MIT OR Apache-2.0 |
| num_cpus | 1.17.0 | MIT OR Apache-2.0 |
| once_cell | 1.21.3 | MIT OR Apache-2.0 |
| once_cell_polyfill | 1.70.1 | MIT OR Apache-2.0 |
| ordered-channel | 1.2.0 | MIT OR Apache-2.0 |
| pbr | 1.1.1 | MIT |
| peeking_take_while | 0.1.2 | Apache-2.0/MIT |
| pkg-config | 0.3.32 | MIT OR Apache-2.0 |
| proc-macro2 | 1.0.95 | MIT OR Apache-2.0 |
| quick-error | 2.0.1 | MIT/Apache-2.0 |
| quote | 1.0.40 | MIT OR Apache-2.0 |
| rayon | 1.10.0 | MIT OR Apache-2.0 |
| rayon-core | 1.12.1 | MIT OR Apache-2.0 |
| regex | 1.11.1 | MIT OR Apache-2.0 |
| regex-automata | 0.4.9 | MIT OR Apache-2.0 |
| regex-syntax | 0.8.5 | MIT OR Apache-2.0 |
| resize | 0.8.8 | MIT |
| rgb | 0.8.51 | MIT |
| rustc-hash | 1.1.0 | Apache-2.0/MIT |
| shlex | 1.3.0 | MIT OR Apache-2.0 |
| strsim | 0.11.1 | MIT |
| syn | 1.0.109 | MIT OR Apache-2.0 |
| thread_local | 1.1.9 | MIT OR Apache-2.0 |
| unicode-ident | 1.0.18 | (MIT OR Apache-2.0) AND Unicode-3.0 |
| utf8parse | 0.2.2 | Apache-2.0 OR MIT |
| vcpkg | 0.2.15 | MIT/Apache-2.0 |
| weezl | 0.1.10 | MIT OR Apache-2.0 |
| wild | 2.2.1 | Apache-2.0 OR MIT |
| winapi | 0.3.9 | MIT/Apache-2.0 |
| winapi-i686-pc-windows-gnu | 0.4.0 | MIT/Apache-2.0 |
| winapi-x86_64-pc-windows-gnu | 0.4.0 | MIT/Apache-2.0 |
| windows-sys | 0.59.0 | MIT OR Apache-2.0 |
| windows-targets | 0.52.6 | MIT OR Apache-2.0 |
| windows-targets | 0.53.2 | MIT OR Apache-2.0 |
| windows_aarch64_gnullvm | 0.52.6 | MIT OR Apache-2.0 |
| windows_aarch64_gnullvm | 0.53.0 | MIT OR Apache-2.0 |
| windows_aarch64_msvc | 0.52.6 | MIT OR Apache-2.0 |
| windows_aarch64_msvc | 0.53.0 | MIT OR Apache-2.0 |
| windows_i686_gnu | 0.52.6 | MIT OR Apache-2.0 |
| windows_i686_gnu | 0.53.0 | MIT OR Apache-2.0 |
| windows_i686_gnullvm | 0.52.6 | MIT OR Apache-2.0 |
| windows_i686_gnullvm | 0.53.0 | MIT OR Apache-2.0 |
| windows_i686_msvc | 0.52.6 | MIT OR Apache-2.0 |
| windows_i686_msvc | 0.53.0 | MIT OR Apache-2.0 |
| windows_x86_64_gnu | 0.52.6 | MIT OR Apache-2.0 |
| windows_x86_64_gnu | 0.53.0 | MIT OR Apache-2.0 |
| windows_x86_64_gnullvm | 0.52.6 | MIT OR Apache-2.0 |
| windows_x86_64_gnullvm | 0.53.0 | MIT OR Apache-2.0 |
| windows_x86_64_msvc | 0.52.6 | MIT OR Apache-2.0 |
| windows_x86_64_msvc | 0.53.0 | MIT OR Apache-2.0 |
| y4m | 0.8.0 | MIT |
| yuv | 0.1.9 | BSD-2-Clause |
| zlib-rs | 0.5.1 | Zlib |

应用本体（小萌GIF）以 MIT License 发布；Gifski 作为独立程序随应用
分发，其许可不因聚合分发而改变，接收者对 Gifski 的权利以 AGPL-3.0 为准。
