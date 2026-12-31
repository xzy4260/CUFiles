package com.cufiles.ui

/** 引导和设置共用同一份随版本保存的说明。 */
object AgreementText {
    const val VERSION = "2.0"
    const val EFFECTIVE_DATE = "2026-12-31"

    data class Section(val title: String, val body: String, val showRepository: Boolean = false)

    val use = listOf(
        Section("免费与开源", "CUFiles 依据 GNU AGPL-3.0 发布，无需注册或付费。你可以使用、研究、修改和再分发本应用。"),
        Section("使用与分发", "请只操作你有权访问的内容。分发修改版时，须按许可证保留声明、标明修改并提供对应源码。通过网络向用户提供修改版服务时，也须按许可提供源码。"),
        Section("获取源码", "项目源码和构建说明见 GitHub 仓库。第三方组件适用各自的许可，开源条款以 AGPL-3.0 原文为准。", showRepository = true),
    )
    val privacy = listOf(
        Section("保存在设备上", "设置、授权记录、编辑草稿和预览缓存存放在本机。选择记住的网络凭据会加密保存。应用不含广告或行为统计。"),
        Section("网络与分享", "连接网络存储时，目录、凭据和文件会按操作发送到所选服务器。打开方式会查询已安装的应用。分享文件或目录后，接收方可以读取并保留内容。"),
        Section("由你控制", "通知用于显示任务进度和结果，可按需开启。安装 APK 需系统另行许可。你可以在系统设置中撤销权限，在应用设置中管理授权方式。"),
    )
    val risks = listOf(
        Section("重要文件请先备份", "删除、覆盖和移动可能无法撤销。跨栏操作前请核对来源和目标目录，远程传输完成后请检查文件是否完整。"),
        Section("谨慎使用高权限", "Shizuku 和 Root 可能允许修改受保护的文件。误操作可能导致应用异常、数据丢失或系统无法启动。请仅连接可信服务器。"),
        Section("无担保与责任范围", "本应用按现状提供。法律允许的范围内，作者和贡献者不对使用造成的损失承担责任。法律规定不得排除的责任仍然适用。"),
    )
}
