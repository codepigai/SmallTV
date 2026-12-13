# Release 发布指南

## 版本记录
- **v1.0**（versionCode 1）：2026-11-10 首个 release，验收 19 项 + 复验 A–F 全绿对应的版本。
- **v1.4**（versionCode 5）：2026-12-13。小屏适配（dimens 分档，边界 `sw720dp`）、多屏频道抽屉焦点修复、
  多屏并发冷启动让路 + 缓冲看门狗。98 寸真机验收通过（用户「目前 apk 可用，发布 1.4」）。
  已知遗留：多屏 2 格稳态并发仍会周期性缓冲（中继源并发能力，App 侧已能自愈）。
  （v1.1/v1.2/v1.3 见 `git tag -n`，当时未在此登记。）

## 签名库（⚠️ 请勿丢失）
- 密钥库：`keystore/iptv-release.jks`（别名 `iptv`，RSA 2048，有效期 10000 天）
- 口令：见项目根目录 `keystore.properties`（不在 git 仓库内）
- `keystore/` 与 `keystore.properties` 均已加入 `.gitignore`，**不会**随仓库提交。
- ⚠️ 发布后所有后续升级必须使用同一签名库；丢失则设备上必须卸载旧包重装（数据清空）才能更新。
- 请把 `keystore/iptv-release.jks` 和 `keystore.properties` 两个文件备份到仓库之外（网盘/移动硬盘），并妥善保存口令。
- 若换机器：把这两个文件放到新机器相同相对路径即可继续打包；缺失时 `assembleRelease` 会退化为未签名构建（产物名 `app-release-unsigned.apk`，无法直接安装）。

## 构建
```powershell
.\gradlew.bat assembleRelease
```
产物：`app/build/outputs/apk/release/app-release.apk`（已签名，可直接安装）

> **离线/代理不可用时**：`lintVitalAnalyzeRelease` 会去下载 `com.android.tools.lint:lint-gradle`
> （`gradle.properties` 里配的本机代理 127.0.0.1:7893 没起就解析失败）。加
> `-x lintVitalAnalyzeRelease -x lintVitalRelease` 跳过即可，产物签名不受影响。
> 首次联网构建过之后通常已缓存，不必再加。
>
> **验签**：`& "<sdk>\build-tools\34.0.0\apksigner.bat" verify --print-certs app-release.apk`
> 应显示 `CN=IPTV, OU=smallpig`；`aapt dump badging` 核对 versionCode/versionName。
> 那些 `META-INF/... not protected by signature` 是 WARNING，不影响安装。

## 安装到电视
```powershell
.\install.ps1 <电视IP> -Type release
```
注意：release 与 debug 包签名不同，电视上装过 debug 包后首次安装 release 时，`install.ps1` 会自动卸载旧包再装新包（应用内的订阅地址、收藏夹、观看记录会被清空）。

## 发版检查清单
1. 更新 `app/build.gradle` 中 `versionCode`（整数递增）与 `versionName`（面向用户）。
2. `.\gradlew.bat assembleRelease`，确认产物为 `app-release.apk`（非 unsigned）。
3. 真机安装验证（安装、启动、播放、断流重连）。
4. git 提交并打标签：`git tag -a vX.Y -m "vX.Y release"`，再 `git push SmallTV main` + `git push SmallTV vX.Y`。
5. 发布页（Gitea Releases）补版本条目 + 上传 APK 附件，见下节。

## 发布页（Gitea Releases）

页面：`http://10.0.0.88:3000/home/SmallTV/releases`。条目名 `SmallTV vX.Y`，tag 选 `vX.Y`，
附件命名 `iptv-vX.Y-release.apk`（与历史条目一致）。

网页上传最省事。命令行走 API 时注意两个坑：

- **凭据**：仓库是私有的，`curl` 要带认证。直接复用 git 已存的凭据：
  `("url=http://10.0.0.88:3000/home/SmallTV.git`n`n" | git credential fill)` 取 username/password。
- **PowerShell 5.1 的 `ConvertTo-Json` 会把长字符串包成 `{"value":"..."}`**（导致 Gitea 报
  `cannot unmarshal object into Go struct field CreateReleaseOption.Note`）。手写 JSON 或对 `$body`
  做转义后拼接；中文正文用 `[IO.File]::WriteAllText(..., UTF8 无 BOM)` 落盘再 `--data-binary "@file"`。

```powershell
# 建条目（body 见上：新增/修复/已知遗留/升级提示）
curl.exe -s -u "${user}:${pass}" -X POST -H "Content-Type: application/json; charset=utf-8" `
  --data-binary "@release.json" "http://10.0.0.88:3000/api/v1/repos/home/SmallTV/releases"   # 201 + id
# 挂附件（把 id 换成上一步返回的）
curl.exe -s -u "${user}:${pass}" -X POST -F "name=iptv-vX.Y-release.apk" `
  -F "attachment=@app/build/outputs/apk/release/app-release.apk" `
  "http://10.0.0.88:3000/api/v1/repos/home/SmallTV/releases/<id>/assets"
```

上传后**回读校验**：下载 `…/releases/download/vX.Y/iptv-vX.Y-release.apk`，SHA-256 必须与构建产物一致。
