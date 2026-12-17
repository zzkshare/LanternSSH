# LanternSSH · 内网灯塔

通过 SSH 隧道在手机里直接浏览内网站点。一条 SSH 连接可以同时承载多个 TCP 端口映射，支持保存多台服务器并切换使用。

| 平台 | 要求 | 客户端 | 构建 |
| --- | --- | --- | --- |
| Android | Android 8.0+ | Java、Android Views、系统 WebView、JSch | [Gradle](#android-构建) |
| iPhone / iPad | iOS / iPadOS 17.0+ | SwiftUI、WKWebView、Go SSH 静态库 | [GitHub Actions 未签名 IPA](https://github.com/zzkshare/LanternSSH/actions/workflows/ios.yml) |

## iOS 下载与自签

1. 登录 GitHub，打开 [iOS 构建记录](https://github.com/zzkshare/LanternSSH/actions/workflows/ios.yml)，选择最近一次绿色成功的运行。在 **Artifacts** 中下载 `LanternSSH-unsigned.ipa`。运行摘要包含 SHA-256 校验值。
2. 将 IPA 交给自己的自签工具签名并安装。默认 Bundle ID 为 `com.zzkshare.LanternSSH`。更新时保持签名团队、应用标识和钥匙串访问组一致，避免原有登录信息无法读取。构建不需要向 GitHub 提供 Apple 证书、描述文件或 SSH 凭据。
3. 首次打开时新建连接。应用不会内置服务器或私钥，Android 与 iOS 的本机数据互相独立。

推送 `main` 上的 `ios/` 或 [工作流](.github/workflows/ios.yml) 变更会触发构建。也可以在 Actions 页面选择 **Run workflow** 重新编译。

## 使用

1. 点击 **新建连接**，填写连接名称、SSH 主机、SSH 端口和用户名。默认端口为 22，主机一栏只填写 IP 或域名。
2. 在 **内网站点** 中填写目标主机和目标端口。这里的地址由 SSH 服务器访问。网页就在 SSH 服务器上时，可以填写 `127.0.0.1`。本地端口留空或填 0 会自动分配，也可以填写 1024 至 65535 之间未被占用的端口。
3. 有多个网页时，点 **添加站点**。每条映射可单独设置 HTTP 或 HTTPS、路径、查询参数和片段。例如下表中两条规则可以同时生效。

| 名称 | 协议 | 目标主机 | 目标端口 | 起始路径 | 手机本地端口 |
| --- | --- | --- | --- | --- | --- |
| 管理后台 | HTTP | 127.0.0.1 | 1688 | / | 自动 |
| 监控 | HTTPS | metrics.example.internal | 443 | /dashboard | 18443 |

4. 点 **保存**，回到首页后直接点目标站点，或点 **打开浏览器** 选择站点。首次登录可选 **密码** 或 **私钥**，私钥通过系统文件选择器读取，支持输入口令。首次使用请通过可信渠道核对服务器 SHA-256 指纹。
5. 登录后自动在应用内打开所选站点。点顶部地址栏可修改路径或输入已映射的网址。底栏支持后退、前进和切换站点。关闭网页回到连接页，SSH 会话继续保留。
6. 点 **断开连接** 释放全部端口。未连接时可编辑、切换或删除配置。

## 浏览时添加新端口

- 打开未映射的 HTTP 或 HTTPS 链接时，浏览器会显示目标主机、协议及端口。核对目标后点 **添加并打开**，即可在当前 SSH 会话中追加映射、保存站点并打开原网址。取消不修改配置。原网址的查询参数和片段只用于这次跳转，不会自动写入起始路径。
- 地址栏可以输入完整网址、`主机:端口`、单独的端口号或站内路径。例如在 `http://127.0.0.1:1688/` 输入 `8080` 会尝试打开 `http://127.0.0.1:8080/`。单独输入端口号会沿用当前主机和协议。
- 对同一主机上使用了未映射端口的网页资源，浏览器也可提示 **添加端口**。Android 依赖系统 WebView 的请求回调，iOS 检测主页面中图片、脚本等元素的加载失败事件。后台 API 请求、站点图标等可能无法触发提示，可在地址栏输入端口手动添加。已映射的端口如果服务未启动或不可达，不会重复添加。
- **站点名称** 可留空。初始显示 `Web · 端口号`，第一次成功加载且取得有效网页标题时自动保存名称。错误页、空标题不会占用这次命名机会。手动指定的名称、已自动命名的站点不会随网页标题变化。要重新取名，可以在 **管理站点** 中清空站点名称后保存。
- Android 旧版没有单独记录名称来源，升级时会将恰好等于 `Web · 当前端口号` 的旧名称识别为占位名。新版本会区分留空与手动填写这一名称。

## iOS 浏览器兼容模式

在 **编辑连接 → 内置浏览器** 中切换 **Chrome 兼容模式**。每条连接单独保存，新建和已有连接默认开启。关闭后该连接使用系统 WebKit 默认标识和请求策略。

- 兼容模式让 HTTP 请求和网页的 `navigator.userAgent` 使用 [Chrome iOS 的移动版标识](https://chromium.googlesource.com/chromium/src/+/main/docs/ios/user_agent.md)。本版随包内置 [Chrome iOS 160.0.8195.43](https://chromereleases.googleblog.com/2026/12/)，设备无需联网查询版本。页面渲染和网络协议仍由 WebKit 处理。
- 部分本机管理页的 POST 请求会在 WebKit 中携带 `Origin: null`，导致同源检查失败。对于回环地址主页面中显式选择同源、禁用凭据和重定向、指定 `no-referrer` 的 JSON POST，兼容模式将来源策略调整为 `origin`。浏览器自行计算真实来源，`Referer` 最多包含协议、主机与端口。跨源请求、子框架和普通网页请求保持原策略。

## iOS 选择私钥

点站点，选择 **私钥 → 选择私钥文件**。应用按内容识别 OpenSSH 和常见 PEM 私钥，允许 `.txt`、`.pem`、`.key` 或无后缀的普通文件，最大 128 KB。公钥 `.pub` 和 PuTTY PPK 不能直接使用，改后缀不会转换密钥格式。

若文件在系统选择器中变灰，先确认文件已下载到本机，再从“我的 iPhone”选择。也可以在可信设备上复制完整的私钥文本，包含首尾标记和原始换行，点 **粘贴私钥文本** 旁边的系统粘贴按钮。应用只在主动粘贴后接收文本，不回显私钥。粘贴后请清空剪贴板。不要把私钥发到聊天、在线转换工具或仓库。

## 记住 SSH 登录

- **记住登录凭据** 默认勾选。首次成功连接后，应用在本机加密保存 SSH 密码，或私钥文件内容及其口令。下次点选站点即可自动登录，无需重新选择原文件。取消勾选可仅使用一次。
- Android 使用 Keystore 管理 AES-256 密钥，通过 GCM 加密登录资料，密文放在不参与备份的私有目录。iOS 将凭据存入仅限本机解锁时访问的钥匙串，配置文件启用完整文件保护并排除备份。凭据与当前配置的 ID、主机、SSH 端口和用户名绑定。更改站点或连接名称可继续使用。更改 SSH 主机、端口、用户名或删除连接会清除原凭据。
- 断开后，在 Android **编辑连接** 或 iOS **连接菜单** 中清除凭据可保留站点配置并更换密码或密钥。如果服务器更换密钥，请先向管理员核实，再从 **查看主机指纹** 重置信任，这会同时清除对应主机和端口的凭据。
- 保存后，能打开此应用的人可以使用已保存的 SSH 身份。请使用手机锁屏，在共用设备上取消勾选。SSH 凭据与网站自身的登录状态分开管理。

## 行为和限制

- 安装要求为 Android 8.0 及以上，浏览器需要支持代理配置的 Android System WebView。调试版仅用于本地验收。
- 无需 root 权限、VPN 或系统代理。SSH 服务需允许本地 TCP 转发。**已连接** 只说明 SSH 登录和端口绑定成功，打开网页时才会建立到目标服务的 TCP 连接。
- 所有监听端口只绑定手机 `127.0.0.1`。本机其他有网络权限的应用也可能访问这些端口，使用完请主动断开。任一映射绑定失败会关闭整条会话，避免残留部分端口。
- Android WebView 根据目标主机和端口选取已绑定的本地映射。iOS WKWebView 对 `127.0.0.1` 使用本次 SSH 会话实际绑定的本地端口，其他目标使用这条会话的本机 SOCKS5 代理。站点若依赖其他域名的后台资源，需要配置对应映射。代理禁用直连回退。使用 HTTPS 时请填写证书对应的域名，证书错误会取消加载。
- iOS 上的 `127.0.0.1` 站点建议将本地端口留空或填 0。对于 1024 及以上的目标端口，应用优先尝试监听同号端口，保留原始 Host 和网页来源。例如 `http://127.0.0.1:1688/` 优先使用本机 1688。若同号端口已被占用，自动映射会分配其他端口，网页实际看到的端口会变化，严格检查 Host 的服务可能返回 403。此时请释放同号端口后重连。浏览器仍显示配置中的目标地址。
- 服务器地址、用户名、映射、路径和主机指纹保存在应用私有目录。密码、私钥内容和口令不会写入连接配置 JSON。请勿将长期有效的访问令牌写入起始路径。
- SSH 会话由当前应用进程维护。切换到后台后系统可能挂起或回收进程，当前没有常驻前台服务或自动重连。Android 主动断开时清理 WebView Cookie 和站点存储，iOS 使用临时网页数据区，关闭浏览器后再次打开需要重新登录网页。

## iOS 本地构建

在装有 Xcode、iPhoneOS SDK、Go 和 XcodeGen 的 Mac 上，从仓库根目录执行以下命令。GitHub 构建使用 Go 1.27.5。

```bash
(cd ios/engine && go mod verify && go test -race ./...)
bash ios/build.sh all
```

生成的真机项目在 `ios/LanternSSH.xcodeproj`，未签名 IPA 和校验值在 `ios/out/`。修改 Go 代码后须重新构建静态库。单独测试 SSH 转发核心可在 `ios/engine` 下运行 `go test ./engine`，仅使用临时回环服务及随机测试身份。

## Android 构建

使用 JDK 21、Android SDK Platform 36 和 Build Tools 36.0.0。用 Android Studio 打开根目录，或将 `ANDROID_HOME` 指向 SDK。项目提供 Gradle Wrapper。下面以 Windows PowerShell 为例。

```powershell
.\gradlew.bat assembleDebug testDebugUnitTest lintDebug
adb devices -l
adb -s <设备序列号> install -r app\build\outputs\apk\debug\app-debug.apk
```

验收 APK 位于 [app/build/outputs/apk/debug/app-debug.apk](app/build/outputs/apk/debug/app-debug.apk)。应用 ID 为 `dev.lantern.browser`。

## Android 回归测试

普通单元测试覆盖连接和映射参数验证。下列命令额外启用本机 SSH 集成测试，覆盖并发映射、固定和自动端口、错误密码、指纹拒绝、未映射目标、端口占用回滚及取消握手。仅在本机回环接口启动临时服务。

```powershell
python -m pip install "paramiko>=4,<5"
$env:LANTERN_INTEGRATION = "1"
.\gradlew.bat testDebugUnitTest
```

真机自动测试需要已授权的 USB 设备、支持 `responseStatus` 的新版 WebView 和可调试 APK。脚本通过 ADB 临时转接本机测试服务，使用随机密码登录，验证相对链接、后退、切换站点及保存密码后重新登录。在 Android 10 及以上，测试还会从两个初始站点出发，先取消再确认添加第三个端口，检查原会话、网页标题、参数和片段。运行前请退出应用中正在使用的会话。测试完成会清除临时凭据、恢复原有连接列表并移除临时端口。

```powershell
.\gradlew.bat assembleDebug assembleDebugAndroidTest
adb -s <设备序列号> install -r -t app\build\outputs\apk\debug\app-debug.apk
adb -s <设备序列号> install -r -t app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
python tools/test_device.py <设备序列号>
adb -s <设备序列号> uninstall dev.lantern.browser.test
```

也可以参考[多端口手动验收说明](tools/README.md)。测试服务、测试 APK 和生产连接配置彼此独立。不要把私钥放进源码、资源目录或 APK。
