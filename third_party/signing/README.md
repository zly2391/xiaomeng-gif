# 正式签名密钥（加密副本）

`release-keystore.p12.gpg.b64` 是小萌GIF 正式签名 keystore（PKCS12）的
GPG 对称加密副本（AES-256、S2K 迭代 65,011,712 次、SHA-512、
带 MDC 完整性校验），再经 base64 编码以文本形式存入仓库。
明文 keystore 不进仓库。

- 包名：`com.zly2391.xiaomenggif`
- Key alias：`xiaomeng-gif-9tkbgz`
- 证书 SHA-256 指纹：`9E:8E:9E:33:B6:DF:CD:D7:B6:F9:05:55:9F:D2:A2:E7:E1:6A:DE:64:1D:B7:DE:B4:26:C7:D4:3E:D4:DC:53:6A`
- 证书有效期至：2054-05-16
- 加密文件（base64 解码后）SHA-256：`38c82e5ac724a6023853e3fc74ca9f752d51885e8d9d30feb8001ce650d82703`

## 口令分离（2026-12-31 起）

解密口令与 keystore 的 store/key 口令**相互独立**：

- 解密口令：只保存在 GitHub Actions Secrets 的
  `KEYSTORE_DECRYPT_PASSWORD`（48 字符随机串），仅用于解开本文件。
- store/key 口令：保存在 Secrets 的 `KEYSTORE_PASSWORD` /
  `KEY_PASSWORD`，仅用于打开解密后的 keystore。

任一口令单独泄露都不足以签名：拿到解密口令只能得到仍被
store 口令保护的 keystore；拿到 store 口令没有 keystore 文件。
口令不写进仓库、聊天或日志。

CI 正式签名构建（`.github/workflows/android.yml` 的 signed 模式）在
runner 临时目录解密，properties 也写在临时目录，构建结束或失败都
经 trap 清理明文。

旧版 `release-keystore.p12.enc.b64`（OpenSSL AES-256-CBC、解密口令
与 store 口令相同）在新 workflow 与新 secret 生效后删除；删除前
signed 构建仍走旧通路，勿提前删。

这是应用的正式签名身份：口令与 keystore 同时丢失，将无法再给已发布
应用发升级包，只能换包名重发。作者另有离线备份，请勿删除本文件或
轮换口令而不更新此加密副本。
