<p align="center">
  <img src="app/src/main/res/drawable-xxhdpi/ic_about_logo.png" width="96" alt="CUFiles 图标">
</p>

# CUFiles

CUFiles 是一款开源的 Android 双栏文件管理器。左右两栏各自记住当前位置，可以一边浏览手机存储，一边打开另一份目录、压缩包或网络存储。

**Android 7.0 及以上** · Kotlin · Jetpack Compose · [Miuix](https://github.com/compose-miuix-ui/miuix) · [AGPL-3.0](LICENSE)

[下载最新 APK](https://github.com/xzy4260/CUFiles/releases/latest) · [全部发行版](https://github.com/xzy4260/CUFiles/releases) · [构建记录](https://github.com/xzy4260/CUFiles/actions/workflows/android.yml) · [问题反馈](https://github.com/xzy4260/CUFiles/issues)

<p align="center">
  <img src="docs/images/browser.png" alt="双栏文件管理" width="30%">
  <img src="docs/images/font.png" alt="可变字体预览" width="30%">
  <img src="docs/images/details.png" alt="外部文件详情" width="30%">
</p>

## 上手

在[最新发行版](https://github.com/xzy4260/CUFiles/releases/latest)的 Assets 中下载 `CUFiles-版本号.apk`。这是通用安装包，同时支持 `arm64-v8a`、`armeabi-v7a`、`x86` 和 `x86_64`，无需按设备选择。已有官方版本的用户可直接覆盖安装。需要核对下载文件时，可使用同目录的 `CUFiles-版本号.apk.sha256`。

1. 在一栏打开源目录，在另一栏打开目标目录。
2. 长按文件，点“复制到右栏”或“移动到左栏”。也可以把文件拖到另一栏。
3. 要一次处理多个文件，在文件行向右滑动，再点选其他文件。

第一次使用时，授予一项可用的文件访问权限即可继续。日常整理共享存储可以使用系统原生权限。访问受限目录时，CUFiles 会依次尝试已授权的 Shizuku 和 Root。可以同时授予多项权限，也可以随时在设置中查看状态。

## 功能

| 场景 | 可以做什么 |
| --- | --- |
| 文件管理 | 搜索、排序、重命名、跨栏传输、多选分享，或把文件夹打包为 ZIP 分享 |
| 本地存储 | 通过 Android 系统文件夹选择器接入本机目录及其他应用公开的文档树，在侧栏和 `/storage` 管理访问记录 |
| 网络存储 | 连接 FTP（可选 TLS）、SFTP、SMB、WebDAV、S3 兼容存储和 OneDrive，支持跨栏传输 |
| 本地 FTP | 将选定目录共享给局域网内的 FTP 客户端，显示收发速度和连接数 |
| MCP | 通过 Streamable HTTP 向客户端提供目录、文件、归档和媒体工具，支持逐项授权和后台确认 |
| APK 提取 | 浏览用户应用和系统应用，将安装包提取到本地目录 |
| 压缩包 | 浏览、解压 ZIP、7Z、RAR、TAR 等格式，创建压缩包 |
| 文本与代码 | 查看行号和语法着色，搜索替换、撤销重做、转换编码与换行符，恢复草稿，预览 HTML 和 Markdown |
| 安装包 | 读取 APK 和 APKS、XAPK、APKM 分包信息，查看应用图标、包名、版本、权限、架构、DEX 数和签名证书 |
| 字体 | 预览多语言文字，调整可变轴，查找 Unicode 字符，编辑字体信息并另存副本 |
| 图片 | 双指缩放、双击放大或还原、拖动查看细节、左右滑动切图，查看尺寸、色彩空间、拍摄参数和 EXIF |
| 视频 | 拖动进度、调整视频音量和倍速、单片循环、双指缩放、切换内嵌文字字幕，查看容器、编码、帧率、声道和位深 |
| 音频 | 预览音频、查看歌词和音频参数。曲名旁以金色 Hi-Res 和紫色 SQ 区分两档无损规格 |
| 打开和分享 | 在其他应用中选择 CUFiles 查看文件详情、定位目录或保存副本。可使用内置工具预览媒体、查看 APK 信息，或交给其他应用打开 |

本地文件在设备上处理。连接网络存储时，数据会发送到你配置的服务器。通过系统文件选择器提供给其他应用的文件和目录仅授予读取权限。可在 **设置 → 使用声明与隐私** 中查看说明。

## 本地存储

点侧栏加号中的「本地存储」，通过 Android 系统文件夹选择器选取目录。可选来源取决于系统和已安装的文档提供方。授权成功后，当前栏会打开所选目录，侧栏的「本地存储」会新增入口。CUFiles 在 `/storage` 中用编号显示虚拟记录，灰色小字显示提供方返回的文件夹名。实际文件由原提供方管理。

侧栏里可右滑或长按记录，选择编辑或删除。编辑仅修改侧栏名称，从任一入口删除记录会同时移除两个入口并释放该目录的持久授权。记录中的文件仍属于原目录，在目录内对文件进行的编辑、重命名或删除会作用于源文件，受提供方权限限制。

若提供方需要先启动，可点「启动」或取消并保留原目录。目录中提示「文件提供方未响应」时，点「打开软件」即可。两个入口都会在提供方自己的任务窗口打开应用，切回 CUFiles 后继续读取原栏的目录。

## 文件搜索

点「更多操作 → 搜索」，按名称筛选当前栏已列出的文件和文件夹。输入时即时匹配，忽略英文大小写和首尾空白。信息栏显示搜索范围和匹配数量。点键盘上的搜索键会收起键盘并保留结果。输入框内的叉号清空内容，右侧「取消」退出搜索并恢复原列表位置。

搜索期间的全选只作用于匹配项。切换栏位或进入其他目录会退出搜索。从文件预览返回原目录时可以接着搜索。

## 单文件 HTML 预览

打开侧栏的「工具 → 单文件 HTML 预览」，输入或粘贴 HTML 源码，点「确认」进入系统 WebView。顶栏跟随网页标题，未指定标题时显示工具名称。样式、脚本和图片可以直接嵌入 HTML。预览不读取本地目录，也不发起网络请求。返回后再次打开工具，可继续修改本次会话中上一次确认的源码。

## APK 提取

从侧栏「工具 → APK 提取」进入应用列表，可切换用户应用和系统应用，按应用名或包名筛选。在列表底部继续上滑，看到「松开刷新」后松手即可重新读取，搜索词和分类会保留。应用列表按已授权的 Root、Shizuku、系统原生的顺序读取。若系统只允许查看 CUFiles，请在应用设置中授予获取应用列表权限，然后返回刷新。

点应用查看信息，点「提取」，在内置目录选择器里勾选保存位置。单个安装包保留原始 APK，拆分安装的应用会将主包与分包一起保存为 APKS。同名文件会自动编号。任务面板可以关闭，进度仍可在任务管理器查看。保留面板到完成时，可以直接跳转到保存目录。

## 网络存储

点侧栏右上角的「＋」，选择协议。输入服务器地址或粘贴完整 URL 后，CUFiles 会在离开输入框时解析端口和路径。可先测试连接，也可以直接保存。长按或右滑侧栏记录可以编辑名称或移除连接。移除记录会清除本机保存的凭证，网盘中的文件会保留。

在 FTP 的「连接 → 加密模式」选择不加密、显式 TLS 或隐式 TLS。切换时默认端口会随模式调整，手动指定的非默认端口会保留。旧版保存的 FTPS 连接沿用原有加密模式，可从同一个 FTP 页面编辑。

在两栏中打开源目录和目标目录。长按文件或文件夹可改名、删除、复制或移动。跨存储移动会在核对目标后再删除源文件。S3 的改名通过复制对象再删除源对象实现，中断时可能同时保留两份。列表只为大小已知且不超过 2 MiB 的网络文件读取缩略图，点开更大或大小未知的文件前会询问。未加密的 FTP 和 HTTP 会以明文传输凭证和文件，建议使用启用 TLS 的 FTP、SFTP 或 HTTPS。

### OneDrive 登录

CUFiles 已预置 Microsoft 应用程序 ID。点「OneDrive」并确认，应用会通过浏览器提供的授权标签页打开微软登录页面。切换到 Microsoft Authenticator 确认后，回到原登录页即可继续。授权成功后窗口自动关闭，侧栏加载网盘并显示 Microsoft 帐户名称。同一网盘再次登录会更新凭证，保留自定义名称。刷新令牌通过 Android Keystore 加密保存。撤销 Microsoft 授权后需重新登录。

浏览器不支持授权标签页时会使用兼容的自定义标签页。没有兼容浏览器时会打开内置登录页。若浏览器中的登录中断，关闭标签页后可在 CUFiles 选择重新登录或改用内置登录页。

独立构建可在 [Microsoft Entra 应用注册](https://entra.microsoft.com/#view/Microsoft_AAD_RegisteredApps/ApplicationsListBlade) 中建立自己的公共客户端。

1. 选择支持所需帐户的类型。若需同时支持工作、学校和个人帐户，选择任何组织目录及个人 Microsoft 帐户。
2. 在「身份验证」中添加「移动和桌面应用程序」平台，设置自定义重定向 URI `cufiles://oauth`。CUFiles 会校验回调地址和本次登录的 `state`，过期或无关的回调无法完成登录。
3. 使用 Microsoft Graph 委托权限 `User.Read`、`Files.ReadWrite` 和 `offline_access`。复制概述中的「应用程序（客户端）ID」。无需创建或填写客户端密码。
4. 构建时可设置环境变量 `CUFILES_ONEDRIVE_CLIENT_ID` 或 Gradle 属性 `-Pcufiles.oneDriveClientId=应用程序ID`。登录采用[授权码与 PKCE](https://learn.microsoft.com/entra/identity-platform/v2-oauth2-auth-code-flow)。部分组织的条件访问策略可能限制嵌入式登录。

## 本地 FTP

连接可信局域网或开启热点，在「工具 → 本地 FTP」中点「启动」，在另一台设备的 FTP 客户端中输入面板上的地址。默认端口为 2121，使用被动模式和 UTF-8 编码，匿名只读共享下载目录。FTP 明文传输，账号和密码均可留空。点设置图标可更换共享目录，设置账号、密码、端口、主动或被动模式、文件名编码，并分别控制读取和写入权限。写入权限允许客户端创建、覆盖、重命名和删除共享目录内的文件。

点「取消」仅关闭面板，服务器继续运行。点系统通知可重新打开 FTP 面板，查看地址、连接数和传输速度。需要结束共享时，在面板或系统通知里点「停止」。运行中保存的配置在下次启动时生效。网络地址变化或系统结束后台传输时，需要重新启动服务。

## MCP

在「设置 → MCP」打开看板。右上角齿轮进入连接设置和工具管理。端口与鉴权令牌直接在页面输入，点对勾或返回保存。鉴权留空时允许免鉴权访问，包括监听 `0.0.0.0` 时。设置令牌后，客户端应发送请求头 `Authorization: Bearer <令牌>`。升级会保留原来启用的令牌。

点「启动服务」，在客户端选择 Streamable HTTP。默认地址为 `http://127.0.0.1:8765/mcp`，仅本机可访问。使用 `0.0.0.0` 时，客户端连接设备实际 IPv4 地址。此时留空令牌，网络内能访问端口的客户端均可提交请求。HTTP 明文传输，请在可信网络内使用。离开页面后服务继续运行，可在看板或常驻通知中停止。

MCP 使用系统原生权限，只能访问选定的设备共享存储目录及其子目录。默认范围是设备共享存储。相对路径以当前活动栏的本地目录为准，活动栏超出访问范围时使用设置的根目录。目标必须是新路径，不覆盖现有文件。工具列表和权限可在服务运行期间修改。

| 分组 | 工具 |
| --- | --- |
| 目录 | `current_directory`、`list_folders`、`enter_directory`、`list_files`（含隐藏项目，按 `nextOffset` 翻页） |
| 文件 | `move`、`copy`、`rename_file`、`rename_folder`、`compress`、`extract`、`delete` |
| 解析 | `apk_info`、`image_info`、`video_info`、`audio_info` |
| FFmpeg | `ffmpeg` 支持探测音轨 `probe`、解码并截取 `wav`、无损转封装 `remux`、提取第一条音轨 `extract_audio`、移除音轨 `mute_video`、播放 `play` 和停止 `stop`。播放需单独开启 |
| 应用 | `app_settings` 可读取和修改主题、语言、轻量渲染和文件名行数，`open_source` 返回源码与许可证信息 |

默认每次调用都询问。「安全操作允许」会放行浏览、查询、停止播放以及符合条件的单文件复制。移动、改名、删除、修改设置等操作仍需确认。「全部同意」放行已启用的工具，保留内置目录保护与批量删除确认。点击工具行可在当前位置选择跟随默认、询问、安全操作允许、全部同意或禁用。MCP 工具无法修改自己的配置。

FFmpeg 使用结构化参数。`action` 指定操作，`path` 指定输入文件，导出时另传 `destination`。WAV 支持 `startMs` 和 `durationMs`。流复制保留原始编码，目标容器须与音视频轨道兼容，支持 MP4、MOV、MKV、MKA、M4A、WebM、AAC、MP3、FLAC、OGG 和 WAV。`stop` 无需路径。

**涉及受保护目录或超过 2 层、32 个子项的删除始终需确认。** 非空目录必须显式传 `recursive: true`。授权弹窗或通知显示路径和影响范围。等待时间可选 30 秒、1 分钟、2 分钟、5 分钟、10 分钟或 30 分钟，默认 1 分钟。拒绝、超时或目标树变化时不执行原请求。详见 [内置保护范围及依据](docs/MCP.md)。

开启「按需加载工具」后先用 `search_tools` 查询名称和输入格式，再用 `call_tool` 传入 `name` 和 `arguments`。开启「代码模式」后，`run_code` 的 `code` 参数可包含至多 16 条以分号分隔的工具调用。用 `let` 保存结果，在 JSON 字符串中用 `$变量.字段` 读取值，数组下标同样用点分隔。每条调用独立检查权限，失败时停止后续操作，已完成的操作保留。

```text
let dir = current_directory({});
list_files({"path":"$dir.path","limit":50});
```

## 编辑器预览与文件列表

编辑 HTML 或 Markdown 时，点「上一步」左侧的眼睛图标，系统 WebView 会从文件信息栏开始展开。预览读取当前编辑内容，包括尚未保存的改动。点右上角的「更多操作 → 搜索」可以查找预览中显示的文字，点上下箭头切换匹配项。关闭搜索后，再次点击眼睛图标或按返回键即可回到编辑区。Markdown 支持表格、任务列表、删除线和代码块。

文件主页右上角的「更多操作」可切换「显示隐藏文件」，默认关闭。点「排序」打开二级悬浮面板，选择名称、大小、时间或类型，再选择升序或降序。按名称升序时，数字开头的名称排在英文字母之前，中文名称随后按拼音排列。连续数字按数值比较，英文忽略大小写。降序时文件夹与文件各自倒序，文件夹仍置顶。

预览会阻止网络请求。本地文件可以通过相对路径引用当前目录及其子目录中的图片、样式和字体。HTML 可运行内嵌脚本和同目录脚本，Markdown 中的原始 HTML 按文本显示。

双栏列表与文件选择器按需显示应用图标、图片缩略图、视频画面、音频内嵌封面和 PDF 首页。为限制后台读取，网络条目超过 2 MiB、压缩包条目超过 16 MiB 或无法解码时保留类型图标。

点开 ZIP 格式的 APKS、XAPK 或 APKM 可查看主包与同包名、同版本的分包清单。架构、DEX 和权限按这组 APK 汇总，签名证书来自主包。分包提供只读信息页，也可选择压缩包浏览。加密容器需要先在支持其格式的工具中解密。

## 图片、视频与音频

在双栏点开图片或视频，或从外部文件详情页进入同一个查看器。点画面可隐藏控制栏，点右上角信息按钮可查看元数据、选择内嵌文字字幕。查看器只读取源文件。远程文件和压缩包条目需要先准备本机临时副本。

- 双击视频左右两侧可后退或前进 10 秒。双指捏合可缩放画面，点右上角的复位按钮恢复原始比例。
- 点音量或倍速按钮，按钮会展开成悬浮滑块，关闭时收回原位。每个视频的音量默认 100%，可调至 0%–200%，不改变系统音量。超过 100% 时对解码音频进行增益和峰值限制。播放速度支持 0.25×–8×。点中间带「1」的双箭头即可开关单个视频的循环播放。
- 音质标签按源文件的编码、采样率和位深判断，参考[日本音频协会列出的 JEITA 规格示例](https://www.jas-audio.or.jp/hi-res/definition)。可确认的无损 PCM 或无损压缩音频至少需达到 44.1 kHz 和 16 bit。采样率高于 48 kHz 或位深高于 16 bit 时显示金色 Hi-Res，其余达标文件显示紫色 SQ。DSD64 及以上也显示金标。每次只显示一枚标签。
- 有损、低规格或参数不足的音频不显示标签。标签反映文件的技术规格，无法据此确认母带来源、是否经过升频或设备实际输出质量。

- 图片使用 Android 图像解码器、AndroidSVG 和 FFmpeg。常见格式包括 JPEG、PNG、GIF、WebP、BMP、SVG、SVGZ、TIFF、PSD 合成图、QOI、TGA、PCX、JPEG 2000 和部分 Netpbm 格式。HEIF、AVIF、动图和部分相机原始格式取决于系统支持。无法解码的部分 RAW 文件可显示内嵌预览。大图按内存预算采样，符合条件的 JPEG、PNG、WebP 可在放大时加载局部细节。
- 视频使用 AndroidX Media3，支持 MP4、MOV、M4V、MKV、WebM、3GP、FLV、MPEG-PS、MPEG-TS 和部分 AVI。封装格式与音视频编码是两个独立条件，实际播放能力取决于设备的解码器。若 `.ts` 被识别为 TypeScript，可从打开方式中选择视频播放器。
- [媒体扩展接口](app/src/main/kotlin/com/cufiles/ui/media/MediaSource.kt) 提供 `MediaDocument`、`MediaProperties` 和 `MediaTrack`。在应用内通过 `LocalMediaInfoProviders` 注册 `MediaInfoProvider`，即可在信息面板中添加字段组。提供者从 `openStream()` 获取新的只读流，使用后应关闭。未知属性为 `null`。目前仅支持显式集成的进程内提供者，未实现外部插件加载和编辑功能。

## 构建

使用 JDK 21、Android SDK Platform 37.2 和仓库中的 Gradle Wrapper。设置 `ANDROID_HOME` 或在 `local.properties` 中填写 `sdk.dir`。Linux 和 macOS 可执行以下命令，Windows 使用 `gradlew.bat`。

```sh
git clone https://github.com/xzy4260/CUFiles.git
cd CUFiles
sdkmanager "platforms;android-37.2" "build-tools;37.0.0" "build-tools;36.0.0"
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

调试包在 `app/build/outputs/apk/debug/`。首次构建需要联网下载 Gradle、AndroidX 等依赖。部分网络集成测试需要独立的测试服务器，未配置时会跳过。

项目在 `gradle/local-repo/` 和 `app/libs/` 中保留固定版本的组件，并包含四种 ABI 的原生库。如果要修改原生代码，请在 Linux x86-64 上将 `ANDROID_NDK_HOME` 指向 NDK r28c。音频和图片库的重建步骤见 [FFmpeg 构建说明](third_party/ffmpeg/README.md)。字体库可用 Python 3.12 或更高版本和仓库中的源码包重建。

```sh
python3 tools/build-font.py third_party/font/freetype-2.15.0.tar.xz third_party/font/brotli-1.2.1.tar.gz
```

## 构建与源码对应关系

[Android 工作流](.github/workflows/android.yml) 在推送到 `main`、推送 `v` 开头的标签或手动触发时运行。测试和构建成功后，[Release 工作流](.github/workflows/release.yml) 从该次运行下载未签名 APK，核验产物摘要与提交，在 GitHub 的独立发布环境中签名并上传安装包和 SHA-256 校验文件。

发行版标题只显示应用版本号。点击发行说明中的 GitHub Actions 链接可查看运行记录。在 **设置 → 关于** 点击版本号上方的短提交码可打开对应提交。下方的“GitHub 仓库”和“提交 Issues”分别打开源码首页和新建问题页面。“开放源代码许可”可离线查阅本项目与第三方组件的许可原文。

本地打包时，可用 `-Pcufiles.commit=<完整的 40 位 SHA>` 指明已核对的源码提交。未指定时隐藏提交码。从 GitHub 克隆时，仓库链接会跟随 `origin`。从源码压缩包构建时，链接默认指向 [xzy4260/CUFiles](https://github.com/xzy4260/CUFiles)。如需指定其他仓库，可添加 Gradle 参数 `-Pcufiles.repository=OWNER/REPOSITORY`。

## 反馈与许可

请在仓库的 **Issues** 中附上应用版本、构建代号、Android 版本和复现步骤。截图或日志中请遮盖私人文件名、服务器地址和凭据。

CUFiles 依据 [GNU Affero General Public License v3.0](LICENSE) 发布。第三方组件按各自的许可证分发，详见 [组件许可](app/src/main/assets/licenses/)、[本地依赖说明](app/libs/README.md) 和各组件的元数据。
