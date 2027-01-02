package com.cufiles.data.remote

/**
 * 按配置创建协议客户端。
 *
 * ## 为什么要一个工厂（而不是在管理器里 `when (protocol)`）
 *
 * 单测要用 [FakeRemoteClient] 替换真实客户端 —— 而真实的 FTP/SFTP/SMB 客户端
 * **不能**在 JVM 单测里跑（它们要真网络）。工厂把「选哪个实现」这件事集中到
 * 一处，测试就只需注入一个返回 fake 的工厂，而 [RemoteConnectionManager] 与
 * [RemoteFileRepository] 的全部逻辑（连接复用、取消、错误翻译、排序过滤）
 * 都能被真实覆盖。
 *
 * 生产实现见 [DefaultRemoteClientFactory]。
 */
fun interface RemoteClientFactory {
    /** 为 [config] 创建一个**尚未连接**的客户端。 */
    fun create(config: RemoteConfig): RemoteClient
}

/**
 * 生产用工厂：按协议分派到六个实现之一。
 *
 * 这里刻意**没有**任何 `try/catch`：客户端构造函数不做事（不连网、不解析），
 * 所有失败都发生在 `connect()`，因此构造永远不会抛。
 */
object DefaultRemoteClientFactory : RemoteClientFactory {
    override fun create(config: RemoteConfig): RemoteClient = when (config.protocol) {
        // FTP 与 FTPS 共用一份实现（见 FtpRemoteClient 的类注释）。
        RemoteProtocol.FTP, RemoteProtocol.FTPS -> FtpRemoteClient(config)
        RemoteProtocol.SFTP -> SftpRemoteClient(config)
        RemoteProtocol.SMB -> SmbRemoteClient(config)
        RemoteProtocol.WEBDAV -> WebDavRemoteClient(config)
        RemoteProtocol.S3 -> S3RemoteClient(config)
        RemoteProtocol.ONEDRIVE -> OneDriveClient(config)
    }
}
