# MCP 工具与目录保护

看板显示本次服务的请求数、工具调用数和已启用工具数。初始化、查询工具列表等协议消息计入请求数。代码模式按实际调用的每个工具分别统计。最近三条记录仅保存在本次服务的内存中，停止服务后清空。

## 授权规则

工具管理中的单项设置优先于默认授权。禁用的工具不会公布，也不能通过按需调用或代码模式执行。默认授权为「询问」。选择「安全操作允许」后按实际参数判断。

| 操作 | 安全操作允许 |
| --- | --- |
| 查看、进入或列出目录，查询开源信息、媒体和 APK 信息，读取应用外观设置 | 自动允许 |
| FFmpeg 探测音轨、停止本次播放 | 自动允许 |
| 复制单个普通文件到新路径 | 源文件不超过 64 MiB，源和目标都不在保护区或隐藏路径中时自动允许 |
| 复制目录、大文件或隐藏文件，移动、改名、压缩、解压、删除、修改设置 | 询问 |
| FFmpeg 导出、转封装、播放 | 询问。播放还需打开独立的音频播放权限 |

所有档位均禁止访问根目录之外的文件、删除访问根目录和覆盖已存在的目标。工具不能修改 MCP 设置。授权超时后原请求失效。升级时，旧超时值向上匹配最近的可选档位，例如 45 秒改为 1 分钟。

## 内置删除保护

保护按设备共享存储根目录下的完整路径段匹配，忽略大小写。换机带来的目录沿用相同保护。选择更深的 MCP 访问根目录不会改变匹配基准。旧版扩展名白名单和递归设置不再生效。

- 删除、移走或改名受保护的目录、其父目录或保护区内的文件，即使选择了「全部同意」也会询问。
- 对 `Documents`、`Download`、`Pictures`、`Movies`、`Music` 等公共目录本身保留保护。一般子文件按工具权限处理。例如 `Download/invoice.pdf` 不因 PDF 后缀触发强制确认，`DCIM/Camera/note` 没有扩展名也会触发。
- 删除非空目录必须传 `recursive: true`。删除目标计为第 0 层，最深子项超过 2 层，或子项总数超过 32 个，均强制询问。统计包含隐藏文件和子文件夹。等待期间目录树发生变化时，原确认失效。
- 前台显示授权面板，后台使用可展开的通知。关闭通知权限后，可以在截止前返回应用处理。可选时长为 30 秒、1 分钟、2 分钟、5 分钟、10 分钟和 30 分钟。

## 路径依据

| 来源 | 路径示例 |
| --- | --- |
| [Android 共享媒体](https://developer.android.com/training/data-storage/shared/media)及[存储限制](https://developer.android.com/about/versions/11/privacy/storage) | `Android`、`DCIM`、`Pictures/Screenshots`、`Recordings` |
| [小米支持](https://www.mi.com/global/support/article/KA-07847) | `MIUI/Backup/Allbackup`、`MIUI/sound_recorder`、`MIUI/Theme`、`download_rom` |
| [华为通话录音](https://consumer.huawei.com/cn/support/content/zh-cn00778766/)及[跨品牌迁移指南](https://consumer.huawei.com/cn/support/content/zh-cn16079092/) | 华为和荣耀 `Sounds/CallRecord`，vivo `Recordings/Record/Call`，OPPO `Music/Recordings`，摩托罗拉 `Music/Sound_recorder` 和 `Music/Recorder` |
| [OPPO 备份说明](https://gcss-robot.oppo.com/online/preview.html?sign=Y2FyZElkPTI3JnJvYm90SWQ9MSZ0ZW5hbnRDb2RlPW9wcG8&lang=zh)及[一加社区](https://bbs.oneplus.com/thread/5607145) | `Backup/Data`、`Android/data/com.coloros.backuprestore`、`opbackup` |
| [三星支持](https://www.samsung.com/ae/support/mobile-devices/how-to-record-play-back-and-share-voice-recordings-on-your-samsung-galaxy-phone/) | `Recordings/Voice Recorder` |

应用还保护部分旧版备份目录、聊天数据和私密相册路径。完整列表见 [McpProtection](../app/src/main/kotlin/com/cufiles/data/mcp/McpFiles.kt)。厂商版本、第三方应用和自定义路径各异，未匹配的目录仍按工具权限管理。可通过访问根目录缩小客户端的操作范围。
