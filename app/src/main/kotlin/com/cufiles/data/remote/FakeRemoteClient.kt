package com.cufiles.data.remote

/**
 * 一个**纯内存**的 [RemoteClient]，用于单测。
 *
 * ## 为什么它必须住在 `main/` 而不是 `test/`
 *
 * 它被三处使用：
 * 1. `app/src/test/` 的协议层单测（`RemoteRepositoryTest` / `RemoteConnectionManagerTest`）；
 * 2. 「验证连接」按钮的**离线演示模式**（用户没填真实服务器时，界面上不提供它 ——
 *    但诊断页面需要一条不联网的自检路径）；
 * 3. 将来的界面预览（Compose Preview 不能连网）。
 *
 * 只有 (1) 是真的必要，(2)(3) 是顺带的。放 `test/` 的话，(2)(3) 就做不到，
 * 而它只有 100 行、不引入任何依赖，放 `main/` 的代价可以忽略。
 *
 * ## 行为
 *
 * 它维护一棵**内存文件树**，六个操作全部按真实语义实现（含「目标已存在」
 * 「目录非空」这类错误），因此仓库层的排序 / 过滤 / 错误翻译逻辑能被真实覆盖，
 * 而不是被一个永远返回成功的桩掩盖掉。
 */
class FakeRemoteClient(
    override val config: RemoteConfig,
    /** 连接是否应该失败（模拟网络 / 认证错误）。 */
    private val failConnect: RemoteError? = null,
    /** 每个操作要模拟的失败（key = 操作名，见 [failOn] 的常量）。 */
    private val failures: Map<String, RemoteError> = emptyMap(),
) : RemoteClient {

    /** 内存文件树：路径 → 条目。根目录 `/` 恒存在。 */
    private val tree = sortedMapOf<String, RemoteEntry>().apply {
        put("/", RemoteEntry(name = "/", path = "/", isDirectory = true))
    }

    private var connected = false

    /** 连接时服务器给的根目录（可模拟 chroot）。 */
    private var root: String = config.normalizedRoot

    /** 见 [requireExistingRoot]。默认 `false` = 配置的根目录默认存在。 */
    private var requireExistingRoot: Boolean = false

    /** 预置一批条目（测试构造场景用）。 */
    fun seed(vararg entries: RemoteEntry): FakeRemoteClient {
        entries.forEach { entry ->
            tree[RemoteConfig.normalizeRemote(entry.path)] = entry
            // 自动补齐所有祖先目录，否则 `list` 会漏掉它们。
            var parent = RemoteConfig.parentOfRemote(entry.path)
            while (parent != null) {
                tree.getOrPut(parent) {
                    RemoteEntry(
                        name = RemoteConfig.nameOfRemote(parent),
                        path = parent,
                        isDirectory = true,
                    )
                }
                parent = RemoteConfig.parentOfRemote(parent)
            }
        }
        return this
    }

    /** 覆盖服务器返回的实际根目录（模拟 vsftpd 的 chroot）。 */
    fun withRoot(newRoot: String): FakeRemoteClient {
        root = RemoteConfig.normalizeRemote(newRoot)
        return this
    }

    /**
     * 让 `connect()` 要求配置的根目录**必须已经存在于树里**（否则返回
     * `RemoteError.NotFound`）。
     *
     * ## 为什么需要这个开关（默认关闭）
     *
     * 默认行为（`requireExistingRoot = false`）是「配置的根目录默认存在，
     * 不存在就自动补一条」—— 因为真实服务器上你配置的目录通常就在那儿，
     * 而让每条测试都先 `seed("/sdcard")` 会把断言变成
     * **「我先告诉 fake 那个目录存在，然后断言能连上」**，那测的是 fake 的
     * seed 能力，不是"配置根目录 → 连接成功"这条产品链路。
     *
     * 但这样一来「根目录不存在 ⇒ 连接失败」这条**错误路径**就没法测了。
     * 所以保留这个显式开关：需要验证 NotFound 分支的测试把它打开，
     * 语义就恢复成「服务器上没有这个目录」。
     */
    fun requireExistingRoot(required: Boolean = true): FakeRemoteClient {
        this.requireExistingRoot = required
        return this
    }

    /** 当前内存树（测试断言用）。 */
    fun snapshot(): Map<String, RemoteEntry> = tree.toSortedMap()

    override suspend fun connect(): Result<String> {
        if (failConnect != null) return Result.failure(failConnect)
        connected = true
        val target = config.normalizedRoot
        // [withRoot] 显式覆盖了服务器根 ⇒ 模拟「服务器把我 chroot 到了别处」：
        // 配置里的路径在服务器上根本不存在，而真实服务器的 `pwd` 仍会回有效路径。
        // 这种情况不需要补目录，也不需要检查。
        val overridden = root != target
        if (!overridden) {
            if (requireExistingRoot) {
                // 显式要求"根目录必须已存在"：这是**唯一**能测 NotFound 分支的路径。
                if (!tree.containsKey(target)) {
                    return Result.failure(RemoteError.NotFound(target))
                }
            } else {
                // 默认：配置的根目录**默认存在**。
                //
                // 真实服务器上你配置的目录通常就在那儿；而如果测试必须先
                // `seed("/sdcard")` 才能连上，那条断言就变成了
                // 「我先告诉 fake 它存在，再断言能连上」—— 测的是 fake，
                // 不是产品行为（"配置根目录 → 连接成功"）。
                ensureDirectory(target)
            }
        }
        return Result.success(root)
    }

    /**
     * 保证 [path] 在树里是一条**目录**，并把它的祖先链一起补齐。
     *
     * 与 [seed] 的补齐逻辑**同一约定**（那里也是「自动补所有祖先目录」）——
     * 两处不一致会让 `list()` 的父级链出现空洞。
     *
     * 已存在但**不是目录**时不覆盖（那是调用方有意 seed 的文件，覆盖会掩盖真实场景）。
     */
    private fun ensureDirectory(path: String) {
        val normalized = RemoteConfig.normalizeRemote(path)
        var cursor: String? = normalized
        while (cursor != null) {
            val existing = tree[cursor]
            if (existing != null) {
                // 已存在：不覆盖。若是文件，保持文件（调用方有意为之）。
                break
            }
            tree[cursor] = RemoteEntry(
                name = RemoteConfig.nameOfRemote(cursor),
                path = cursor,
                isDirectory = true,
            )
            cursor = RemoteConfig.parentOfRemote(cursor)
        }
    }

    override suspend fun list(path: String): Result<List<RemoteEntry>> {
        failureOrNull(OP_LIST)?.let { return Result.failure(it) }
        if (!connected) return Result.failure(RemoteError.Connect("尚未连接服务器"))
        val target = RemoteConfig.normalizeRemote(path)
        val self = tree[target] ?: return Result.failure(RemoteError.NotFound(target))
        if (!self.isDirectory) return Result.failure(RemoteError.NotFound("不是目录：$target"))
        val children = tree.values.filter { entry ->
            entry.path != target && RemoteConfig.parentOfRemote(entry.path) == target
        }
        return Result.success(children)
    }

    override suspend fun stat(path: String): Result<RemoteEntry> {
        failureOrNull(OP_STAT)?.let { return Result.failure(it) }
        if (!connected) return Result.failure(RemoteError.Connect("尚未连接服务器"))
        val target = RemoteConfig.normalizeRemote(path)
        val entry = tree[target] ?: return Result.failure(RemoteError.NotFound(target))
        return Result.success(entry)
    }

    override suspend fun createDirectory(path: String): Result<RemoteEntry> {
        failureOrNull(OP_MKDIR)?.let { return Result.failure(it) }
        if (!connected) return Result.failure(RemoteError.Connect("尚未连接服务器"))
        val target = RemoteConfig.normalizeRemote(path)
        if (tree.containsKey(target)) {
            return Result.failure(RemoteError.Denied("目标已存在：$target"))
        }
        val parent = RemoteConfig.parentOfRemote(target)
        if (parent != null && tree[parent]?.isDirectory != true) {
            return Result.failure(RemoteError.NotFound("父目录不存在：$parent"))
        }
        val entry = RemoteEntry(
            name = RemoteConfig.nameOfRemote(target),
            path = target,
            isDirectory = true,
        )
        tree[target] = entry
        return Result.success(entry)
    }

    override suspend fun createFile(path: String): Result<RemoteEntry> {
        failureOrNull(OP_CREATE_FILE)?.let { return Result.failure(it) }
        if (!connected) return Result.failure(RemoteError.Connect("尚未连接服务器"))
        val target = RemoteConfig.normalizeRemote(path)
        if (tree.containsKey(target)) {
            return Result.failure(RemoteError.Denied("目标已存在：$target"))
        }
        val parent = RemoteConfig.parentOfRemote(target)
        if (parent != null && tree[parent]?.isDirectory != true) {
            return Result.failure(RemoteError.NotFound("父目录不存在：$parent"))
        }
        val entry = RemoteEntry(
            name = RemoteConfig.nameOfRemote(target),
            path = target,
            isDirectory = false,
            size = 0L,
        )
        tree[target] = entry
        return Result.success(entry)
    }

    override suspend fun delete(path: String): Result<Unit> {
        failureOrNull(OP_DELETE)?.let { return Result.failure(it) }
        if (!connected) return Result.failure(RemoteError.Connect("尚未连接服务器"))
        val target = RemoteConfig.normalizeRemote(path)
        val entry = tree[target] ?: return Result.failure(RemoteError.NotFound(target))
        if (entry.isDirectory) {
            val hasChildren = tree.values.any { it.path != target && RemoteConfig.parentOfRemote(it.path) == target }
            if (hasChildren) {
                return Result.failure(RemoteError.Denied("目录非空，无法删除：$target"))
            }
        }
        tree.remove(target)
        return Result.success(Unit)
    }

    override suspend fun rename(from: String, to: String): Result<Unit> {
        failureOrNull(OP_RENAME)?.let { return Result.failure(it) }
        if (!connected) return Result.failure(RemoteError.Connect("尚未连接服务器"))
        val source = RemoteConfig.normalizeRemote(from)
        val destination = RemoteConfig.normalizeRemote(to)
        val entry = tree[source] ?: return Result.failure(RemoteError.NotFound(source))
        if (tree.containsKey(destination)) {
            return Result.failure(RemoteError.Denied("目标已存在：$destination"))
        }
        tree.remove(source)
        tree[destination] = entry.copy(
            name = RemoteConfig.nameOfRemote(destination),
            path = destination,
        )
        return Result.success(Unit)
    }

    override fun close() {
        connected = false
    }

    override fun isAlive(): Boolean = connected

    private fun failureOrNull(operation: String): RemoteError? = failures[operation]

    companion object {
        const val OP_LIST = "list"
        const val OP_STAT = "stat"
        const val OP_MKDIR = "mkdir"
        const val OP_CREATE_FILE = "createFile"
        const val OP_DELETE = "delete"
        const val OP_RENAME = "rename"

        /** 一条简单的测试配置（FTP，指向一个不存在的主机 —— 因为根本不会连网）。 */
        fun testConfig(
            id: String = "test-config",
            protocol: RemoteProtocol = RemoteProtocol.FTP,
            rootDir: String = "/",
        ): RemoteConfig = RemoteConfig.draft(protocol, id = id).copy(
            // 1.6.0：凭证不再进 config，因此这里只填"非密"字段，
            // 并声明凭证状态（Fake 不校验密码，所以只影响必填校验的观感）。
            host = "127.0.0.1",
            port = protocol.defaultPort,
            user = "user",
            common = RemoteCommon(name = "测试存储", startDir = rootDir),
            credentialState = CredentialState(hasPassword = true, hasSecretKey = true),
        ).let { config ->
            // SMB / S3 的必填项在 spec 里：给一份能"看起来完整"的默认值，
            // 让既有测试（它们断言的是仓库/管理器的逻辑，不是校验）不受影响。
            when (config.protocol) {
                RemoteProtocol.SMB -> config.copy(spec = ProtocolSpec.Smb(share = "public", subPath = rootDir))
                RemoteProtocol.S3 -> config.copy(
                    spec = ProtocolSpec.S3(bucket = "test-bucket", prefix = rootDir),
                    accessKey = "AKIA-TEST",
                )
                else -> config
            }
        }

        /** 一个创建 fake 客户端的工厂（注入 [RemoteConnectionManager.clientFactory]）。 */
        fun factory(
            failConnect: RemoteError? = null,
            failures: Map<String, RemoteError> = emptyMap(),
        ): RemoteClientFactory = RemoteClientFactory { config ->
            FakeRemoteClient(config, failConnect, failures)
        }
    }
}
