# 正式签名密钥（加密副本）

`release-keystore.p12.enc.b64` 是小萌GIF 正式签名 keystore（PKCS12）的
AES-256-CBC 加密副本（OpenSSL `enc` 格式，PBKDF2 600,000 次迭代、随机盐），
再经 base64 编码以文本形式存入仓库。明文 keystore 不进仓库。

- 包名：`com.zly2391.xiaomenggif`
- Key alias：`xiaomeng-gif-9tkbgz`
- 证书 SHA-256 指纹：`9E:8E:9E:33:B6:DF:CD:D7:B6:F9:05:55:9F:D2:A2:E7:E1:6A:DE:64:1D:B7:DE:B4:26:C7:D4:3E:D4:DC:53:6A`
- 证书有效期至：2054-05-16
- 加密文件（base64 解码后）SHA-256：`61e14d247d57e7faed641c5461fef98c9181dc8cf841f5271a3397f1f978a570`

解密口令只保存在 GitHub Actions Secrets 的 `KEYSTORE_PASSWORD`
（与 keystore 的 store/key 密码相同），不写进仓库、聊天或日志。
CI 正式签名构建（`.github/workflows/android.yml` 的 signed 模式）用该
口令在 runner 临时目录解密，构建后即删除明文。

这是应用的正式签名身份：口令与 keystore 同时丢失，将无法再给已发布
应用发升级包，只能换包名重发。作者另有离线备份，请勿删除本文件或
轮换口令而不更新此加密副本。
