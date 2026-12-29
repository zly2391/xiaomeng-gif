# Gifski 第三方声明

本项目随应用分发 Gifski 的预编译可执行文件
`app/src/main/jniLibs/arm64-v8a/libgifski.so`（arm64-v8a），
由应用以独立进程方式调用（FFmpeg 输出 yuv4mpegpipe 管道给 Gifski 编码 GIF），
不与应用代码链接。

- 组件：Gifski 1.34.0（含 libimagequant，版本以二进制自报为准）
- 作者：Kornel Lesiński / ImageOptim 项目
- 许可：GNU Affero General Public License v3.0 or later（AGPL-3.0-or-later）
- 许可全文：https://www.gnu.org/licenses/agpl-3.0.txt
- 对应源码：https://github.com/ImageOptim/gifski/releases/tag/1.34.0
  （上游 1.34.0 发布页；源码压缩包与依赖清单见该发布页及仓库内 Cargo.toml / Cargo.lock）
- 项目主页：https://gif.ski/

## 分发说明

AGPL-3.0 要求分发二进制时同时提供对应源码（Corresponding Source）或
获取对应源码的方式，并保留许可与版权声明。本声明与上游源码链接即为
本项目提供的获取方式：接收者可从上述上游发布页取得与所分发版本
（1.34.0）对应的完整源码，并按 AGPL-3.0 条款使用、修改与再分发。

如后续更换或重编该二进制，须同步更新本文件的版本与源码链接，
并确保对应源码（包括任何修改）可得。

应用本体（小萌GIF）以 MIT License 发布；Gifski 作为独立程序随应用
分发，其许可不因聚合分发而改变，接收者对 Gifski 的权利以 AGPL-3.0 为准。
