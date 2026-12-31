package com.cufiles.data.remote

import com.cufiles.core.Capability
import com.cufiles.core.CapabilityDenial
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.core.ProtocolCapabilities
import com.cufiles.data.DirectorySizeLimits
import com.cufiles.data.DirectorySizeResult
import com.cufiles.data.FileEntry
import com.cufiles.data.FileOperationError
import com.cufiles.data.FileRepository
import com.cufiles.data.FileResult
import com.cufiles.data.ListFilter
import com.cufiles.data.RemoteStoreStore
import com.cufiles.data.SortOrder

/**
 * 一个**同时服务两栏**的仓库：按位置类型把调用分派给本地仓库或某条网络存储。
 *
 * ## 为什么需要它（而不是给每栏各造一个仓库）
 *
 * 浏览器的两栏共用一个 `repository` 实例（`BrowserScreen(repository = …)` 传一次，
 * 两个 `BrowserState` 各用各的位置）。而网络存储是**多条**的：用户可能左栏开
 * 设备存储、右栏开一台 NAS，甚至两栏开两条不同的网络存储。
 *
 * 如果按「当前选中的网络存储」造仓库，切换网络存储就要重建 `BrowserState`
 * （列表、滚动位置、选中项全丢）。而位置本身就是路由键 —— `RemotePath` 里
 * 的路径已经能唯一确定「这条路径属于哪条网络存储」吗？**不能**：两条网络存储
 * 可能都有 `/photos`。
 *
 * 因此这里用 [activeConfigProvider]：它回答「当前激活栏位正在看哪条网络存储」。
 * 一旦用户点了侧栏里的某条网络存储，`activeConfig` 被设成它，随后两栏里所有
 * `RemotePath` 都归它处理。这是**本轮的口径**，也是用户描述的交互
 * （*「点击网络分组保存的网络存储后当前激活栏位切到那个网络存储分组」* ——
 * 一次只有一条网络存储在被浏览）。
 *
 * 更强的多路复用（按 id 编码进路径）会污染路径语义、且与面包屑的
 * 「按实际远程根目录显示」冲突，本轮不做。文档里如实标注。
 *
 * ## 与本地仓库的关系
 *
 * `LocalPath` / `SafUri` 原样转给 [local]。这保证**同一个实例**既能开本地目录
 * 又能开网络目录，界面完全无感。
 */
class RemoteRouterRepository(
    /** 本地通道的仓库（原生 / Shizuku / Root 由调用方决定，这里不关心）。 */
    private val local: FileRepository,
    /**
     * 当前正在浏览的网络存储配置；`null` 表示还没选中任何网络存储。
     *
     * 用 provider 而不是固定值：用户切换网络存储时不需要重建本对象。
     *
     * ## 1.7.x：**临时连接**也要能路由
     *
     * 面包屑里直接输 `ftp://user@host` 连上的那条（见 [RemoteTempConnect]）**不落
     * `RemoteStoreStore`** —— 用户要的是"连接一次、显示在后台连接分组"，不是"替我
     * 存成一条网络存储"。但两栏的列目录 / 上传 / 新建都走这里拿配置，若只读
     * `activeConfig`，临时连接一连上就会报「还没有选择网络存储」。
     *
     * 因此补一条**只读**兜底：没有激活的已保存存储时，若后台连接里恰好有一条
     * `temporary = true` 的连接，就用它。
     *
     * 三条约束（都不能省）：
     * - 只取**第一条**临时连接：临时连接的语义是"我现在就在看的这一条"，
     *   并列多条没有意义（真要多条，用户该把它存成正式存储）；
     * - **不**碰 `RemoteStoreStore.activeConfig`：把临时配置写进那里等于偷偷落盘
     *   （`setActive` 会写 SharedPreferences），下次启动就复活了；
     * - 兜底只在"没有正式激活项"时生效：用户点过一条已保存的存储之后，
     *   临时连接不该抢它的路由。
     */
    private val activeConfigProvider: () -> RemoteConfig? = {
        RemoteStoreStore.activeConfig.value
            ?: RemoteConnectionManager.active.value.firstOrNull { it.config.isTemporary }?.config
    },
    /**
     * 协议客户端工厂。
     *
     * `null`（默认）= **沿用 [RemoteConnectionManager.clientFactory]**。
     * 这是生产环境的正确行为（管理器已经配好 `DefaultRemoteClientFactory`），
     * 也是单测能生效的前提：测试只需设一次
     * `RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()`，
     * 路由仓库与直接调用 `connect()` 都会走同一个 fake。
     *
     * 若这里写死 `DefaultRemoteClientFactory`，测试里路由仓库就会绕过 fake
     * 去造**真实**客户端 —— 在 JVM 里立刻失败，而且失败点离"忘了注入"很远，
     * 排查成本很高（本轮实际踩到）。
     */
    private val clientFactory: RemoteClientFactory? = null,
) : FileRepository {

    override suspend fun list(
        location: FileLocation,
        sort: SortOrder,
        filter: ListFilter,
    ): FileResult<List<FileEntry>> {
        if (location !is FileLocation.RemotePath) return local.list(location, sort, filter)
        val config = activeConfigProvider() ?: return FileResult.fail(noActiveStore())
        // ── 0.1.24 用户第 ① 条：这一层**不再**自己计时 ────────────────────────
        //
        // 超时统一在 [RemoteFileRepository.list] 里做（它与 `clientProvider` 在
        // 同一个类里，超时后才能关掉那条挂住的连接 —— 在这里套 `withTimeout`
        // 只会在"等一个不会返回的挂起点"，既关不掉 socket，也分不清段名）。
        //
        // 这一层的职责是**路由**：把位置分给本地 / 某条网络存储。超时从这里删掉
        // 不是"少做一层保护"，而是**把保护放到唯一能做对的地方**。
        return repositoryFor(config).list(location, sort, filter)
    }

    override suspend fun existsAsDirectory(location: FileLocation): Boolean {
        if (location !is FileLocation.RemotePath) return local.existsAsDirectory(location)
        val config = activeConfigProvider() ?: return false
        return repositoryFor(config).existsAsDirectory(location)
    }

    override fun parentOf(location: FileLocation): FileLocation? {
        if (location !is FileLocation.RemotePath) return local.parentOf(location)
        // 远程位置的父目录只依赖路径与实际根，不需要已连接 —— 用当前配置算即可。
        val config = activeConfigProvider() ?: return null
        return repositoryFor(config).parentOf(location)
    }

    override suspend fun create(
        parent: FileLocation,
        name: String,
        directory: Boolean,
    ): FileResult<FileEntry> {
        if (parent !is FileLocation.RemotePath) return local.create(parent, name, directory)
        val config = activeConfigProvider() ?: return FileResult.fail(noActiveStore())
        return repositoryFor(config).create(parent, name, directory)
    }

    override fun localPathOf(location: FileLocation): String? {
        if (location !is FileLocation.RemotePath) return local.localPathOf(location)
        // 网络存储没有本地路径。
        return null
    }

    // ---------------- 删除 / 重命名（0.1.24 补：漏覆盖的默认值陷阱）----------------
    //
    // `FileRepository` 把 `delete` / `rename` 给了**默认实现**
    // （`= FileResult.fail(FileOperationError.Unsupported)`），于是"漏实现"从
    // **编译错误**降级成**运行期恒失败**：
    //
    // ```
    // 用户点删除 → 确认框 → repository.delete(...) → Unsupported
    //   ⇒ 文件仍在，snackbar「该通道不支持此操作」
    // ```
    //
    // ⚠️ 这是**两层**漏点：本类漏了转发，`RemoteFileRepository` 也漏了实现。
    // 只补一层仍然恒 `Unsupported`（转下去照样落默认实现）。
    //
    // ⚠️ 而且**本地路径也必须转发**：本类服务两栏，左栏可能在本机。漏掉
    // `local.delete` 的话，本地文件也删不掉 —— 那正是用户看到的现象。
    override suspend fun deleteConfirmedDirectory(location: FileLocation): FileResult<Unit> =
        if (location is FileLocation.LocalPath) local.deleteConfirmedDirectory(location) else delete(location)

    override suspend fun delete(location: FileLocation): FileResult<Unit> {
        if (location !is FileLocation.RemotePath) return local.delete(location)
        val config = activeConfigProvider() ?: return FileResult.fail(noActiveStore())
        return repositoryFor(config).delete(location)
    }

    override suspend fun rename(
        location: FileLocation,
        newName: String,
    ): FileResult<FileEntry> {
        if (location !is FileLocation.RemotePath) return local.rename(location, newName)
        val config = activeConfigProvider() ?: return FileResult.fail(noActiveStore())
        return repositoryFor(config).rename(location, newName)
    }

    /**
     * 内容口径签名（1.7.1 用户第 ⑤ 条）：本地那一半跟着本地仓库的签名，
     * 再加一条"当前激活的网络存储"。用户切换网络存储后，`RemotePath` 里的
     * `path` 可能相同（两条存储都有 `/photos`），旧列表不能被当成新存储的内容。
     */
    override fun contentSignature(): String {
        val remote = activeConfigProvider()?.id ?: "-"
        return "router|local=" + local.contentSignature() + "|remote=" + remote
    }

    override suspend fun isReadable(location: FileLocation): Boolean {
        if (location !is FileLocation.RemotePath) return local.isReadable(location)
        val config = activeConfigProvider() ?: return false
        return repositoryFor(config).isReadable(location)
    }

    /**
     * 递归统计总体积（1.7.1 用户第 ⑦ 条）：与 [list] **同一条按位置路由**。
     *
     * ## 为什么要显式按位置分派（而不是全交给 local）
     *
     * 两栏共用一个仓库，左栏可能在本机、右栏在一台 NAS。若这里不去分辨
     * `RemotePath`，本地 `HybridFileRepository` 会拿一条 `ftp://…` 形式的路径去
     * 做 `java.io.File` 统计 —— 得到 0 或一个随机数字，而界面上会把它当成真值显示。
     *
     * ## 网络存储为什么**没有**结果（`Unsupported`）
     *
     * 递归列出一整棵 FTP / S3 树**没有语义上的上界**：一条 FTP 目录可能就是整个
     * 服务器（几十万文件、几百MB 的 LIST 输出）。而副标题只是一个参考信息。
     * 因此这里如实返回 [FileOperationError.Unsupported]，界面据此**什么都不显示**
     * （用户第 ⑦ 条「读取失败或不读时什么都不显示」）—— 而不是给一个假的 `0B`。
     */
    override suspend fun statTree(
        location: FileLocation,
        limits: DirectorySizeLimits,
    ): FileResult<DirectorySizeResult> {
        if (location !is FileLocation.RemotePath) return local.statTree(location, limits)
        return FileResult.fail(FileOperationError.Unsupported)
    }

    /**
     * 能力判定：**按位置路由**（0.1.24 t5，队长裁决只做这一条）。
     *
     * ## 为什么这里是"纯读路由"而不是 I/O
     *
     * 两栏共用一个仓库，左栏可能在本机、右栏在一台只读 NAS。若这里不区分
     * `RemotePath`，本地 `HybridFileRepository` 会拿一条远程路径去问
     * `File.canWrite()` —— 得到一个**无意义**的答案（那条路径在本机不存在，
     * `canWrite` 恒 `false`），于是界面把"远端可写"的条目全画成不可写。
     * 反过来更糟：远程路径恰好与某个本地路径同名时，`canWrite` 会返回 `true`
     * —— 那就是**假成功**。
     *
     * 因此分派必须精准。本方法**不发起任何网络 I/O**：它读的是
     * [ProtocolCapabilities] 的静态表 + 配置的 `readOnly` 标志 + 路径与根的
     * 字符串比较。长按菜单一展开就要问能力，那条路径上绝不能有一次往返。
     *
     * ## 三处判据（缺一都会误判）
     *
     * 1. **没有激活的网络存储** ⇒ 拒绝并说明"还没选择网络存储"。
     *    此时 `RemotePath` 是**孤儿**（用户断开/切换了存储），不是"这个位置不支持删"
     *    —— 两者给用户的动作完全不同；
     * 2. **只读模式**（`config.allowsWrites == false`）⇒ 所有写动作拒绝，
     *    原因 `READ_ONLY`。这是协议层的既有语义（`requireWritable()`），
     *    能力表必须与它**同口径**，否则界面给出可点的菜单、点下去必然 403；
     * 3. **远端根**（`normalizedRoot`）⇒ `VIRTUAL_ROOT`。共享根 / 桶根 / 协议根
     *    不是真实条目，改名删除它没有意义（S3 的桶根甚至不表现为对象）。
     *
     * @param entry 调用方已知的条目（含协议报的 `writable`）；
     *   `null` 时按协议表 + 配置判，**不额外 stat**。
     */
    override suspend fun capabilityOf(
        location: FileLocation,
        action: FileAction,
        entry: FileEntry?,
    ): Capability {
        if (location !is FileLocation.RemotePath) return local.capabilityOf(location, action, entry)
        val config = activeConfigProvider() ?: return Capability.deny(
            CapabilityDenial.CHANNEL_NOT_READY,
            "还没有选择网络存储：请从侧栏的网络分组里选一条",
        )
        return remoteCapabilityOf(config, location.path, action, entry)
    }

    /**
     * 远端能力判定的**纯函数**部分（可被 JVM 单测直接调用，不需要连接）。
     *
     * 拆出来是为了单测：`capabilityOf` 需要一个激活配置，而"配置 → 能力"这段
     * 逻辑与配置从哪来无关。这样六协议 × 七动作 × 只读/可写 × 根/非根
     * 可以在没有网络的情况下逐条钉死。
     */
    private fun remoteCapabilityOf(
        config: RemoteConfig,
        path: String,
        action: FileAction,
        entry: FileEntry?,
    ): Capability = remoteCapability(config, path, action, entry)

    /**
     * 为 [config] 造一个 [RemoteFileRepository]。
     *
     * 每次调用都新建（而不是缓存）：`RemoteFileRepository` 本身是**无状态**的
     * （所有状态都在 `RemoteConnectionManager` 里），新建的代价只是一个对象分配，
     * 而缓存会带来「配置被编辑后仍用旧凭证」的隐患。
     */
    private fun repositoryFor(config: RemoteConfig): RemoteFileRepository = RemoteFileRepository(
        config = config,
        clientProvider = { ensureClient(config) },
    )

    /**
     * 取（必要时建立）连接。
     *
     * 列目录时如果还没连接（用户从「后台连接」里取消了、或冷启动后直接进了
     * 远程路径），这里**自动重连一次**。这比让界面报「未连接」更符合直觉：
     * 用户点一个网络存储，期望的是"进去"，不是"请先连接"。
     */
    private suspend fun ensureClient(config: RemoteConfig): RemoteClient? {
        RemoteConnectionManager.connectionFor(config.id)?.let { return it.client }
        val factory = clientFactory
        val result = if (factory != null) {
            // 显式注入（测试 / 特殊场景）：临时替换管理器的工厂。
            RemoteConnectionManager.connectWith(factory, config)
        } else {
            // 生产：直接用管理器自己配好的工厂。
            RemoteConnectionManager.connect(config)
        }
        return when (result) {
            is RemoteConnectResult.Ok -> RemoteConnectionManager.connectionFor(config.id)?.client
            is RemoteConnectResult.Failed -> null
        }
    }

    private fun noActiveStore(): FileOperationError = FileOperationError.IoFailure(
        RemoteError.Connect("还没有选择网络存储：请从侧栏的网络分组里选一条"),
    )
}

/**
 * 网络存储的根位置（点侧栏里的一条网络存储后，把栏位导航到这里）。
 *
 * 用 `RemotePath(GrantMethod.NATIVE, rootDir)`：见 [RemoteFileRepository] 的
 * 类注释，`channel` 对网络存储没有语义，只是复用 `RemotePath` 这个变体。
 *
 * @param config 目标配置。
 * @param path 远程路径；`null`（默认）表示用配置的根目录。
 */
fun remoteRootLocation(config: RemoteConfig, path: String? = null): FileLocation =
    FileLocation.RemotePath(
        GrantMethod.NATIVE,
        RemoteConfig.normalizeRemote(path ?: config.normalizedRoot),
        // ── 0.1.24 t7：**必须带上 configId**（否则"断开花落"永不触发）──────
        //
        // ## 这一行在修什么（一个不报错的静默失效）
        //
        // `FileLocation.RemotePath` 的第三个字段是 `configId: String? = null`
        // （带默认值）。而 `BrowserState.belongsTo(location, configId)` 的判据是：
        // ```kotlin
        // (location as? RemotePath)?.configId == configId      // null == "e7560ca0…" ⇒ false
        // ```
        // ⇒ 这里不传，`belongsTo` **恒返回 false** ⇒ 用户断开某条存储时，
        // 「把停在该存储上的栏切回本地」这条**永不触发**，而且**不报错、不崩溃**。
        // 表现是：断开后栏位还停在一个已经没有会话的远端路径上（列表读不出来）。
        //
        // ## 为什么本函数是**最关键的那一处**
        //
        // 它是"把栏切到远端"的**唯一**入口：
        // - `RemoteStoreController.openStore`（点侧栏存储）→ 调它；
        // - 侧栏 / 面包屑 / 后台连接 全部最终走它。
        // 所以这里漏传 ⇒ 从"点存储进去"的**第一次导航**就没有 configId，
        // 后续 `DualPaneNavigator` / `PathBreadcrumb` 无论怎么传播都传播不出一个
        // 不存在的东西（`current.configId` 一直是 null）。
        //
        // ⚠️ 反过来：只补这里、不补那两个传播点（`DualPaneNavigator` 的逻辑父级 /
        // `PathBreadcrumb` 的段构造），**进子目录后又会丢**。四处必须一起补 ——
        // 但那两处是 `navigation-engineer` 的文件，已由队长转派。
        config.id,
    )

/**
 * 把 [FileLocation.RemotePath] 转成完整 URL（`协议://ip:port/目录`）。
 *
 * 用户原话：*「输入框时显示 协议名://ip:port/目录 如 `ftp://192.168.0.1:22/sdcard/`」*。
 *
 * @return 远程位置的 URL；非远程位置或没有激活配置时返回 `null`
 *   （调用方退回普通的本地路径显示）。
 */
fun remoteUrlOf(location: FileLocation, config: RemoteConfig?): String? {
    if (location !is FileLocation.RemotePath) return null
    val resolved = config ?: return null
    return resolved.urlFor(location.path)
}

/** 远端根上**禁止**的动作：改名 / 删除 / 移动（复制源、读取都不受限）。 */
private val ROOT_FORBIDDEN_ACTIONS = setOf(FileAction.RENAME, FileAction.DELETE, FileAction.MOVE)

/** 受「只读模式」与「条目不可写」约束的写动作。 */
private val WRITE_ACTIONS = setOf(
    FileAction.CREATE,
    FileAction.RENAME,
    FileAction.DELETE,
    FileAction.MOVE,
    FileAction.WRITE_STREAM,
)

/**
 * 远端能力判定的**纯函数**本体（0.1.24）。
 *
 * ## 为什么它是**顶层 internal 函数**，而不是某个类的私有成员
 *
 * 同一套判据被**两个**仓库需要：
 * - `RemoteRouterRepository`（路由层：决定这个位置归本地还是某条网络存储）；
 * - `RemoteFileRepository`（协议适配层：真正执行删除/改名前的能力判定）。
 *
 * 第一版只把它写在路由层里，**协议适配层就漏了 `capabilityOf` 的覆盖** ——
 * 被 `RepositoryOverrideGuardTest` 抓到（那条守门是对的：接口默认返回
 * `DENIED_UNKNOWN`，漏覆盖会让长按菜单**所有动作**静默禁用）。
 *
 * 两份实现必然漂移，而漂移的表现最恶劣：**路由层说能删、适配层说不能删** ——
 * 用户看到菜单可点、点下去没反应。所以判据只留**一份**，两边都调它。
 *
 * ## 三处判据（缺一都会误判）
 *
 * 1. **远端根**（`normalizedRoot`）⇒ `VIRTUAL_ROOT`：共享根 / 桶根 / 协议根
 *    不是真实条目，改名删除它没有意义（S3 的桶根甚至不表现为对象）。
 *    判据用配置根而不是服务器实际根（`resolvedRoot`）：后者要连接后才拿得到，
 *    而能力判定发生在**菜单展开那一刻**（可能还没连上）。用配置根是保守的：
 *    chroot 后实际根之下的条目会被判成"不是根"⇒ 仍可操作；反过来的误判
 *    会让用户**根本删不掉东西**。
 * 2. **只读模式**（`config.allowsWrites == false`）⇒ `READ_ONLY`：
 *    与协议层 `requireWritable()` **同口径**，否则界面给出可点的菜单、点下去必然 403。
 * 3. **条目自己说不可写**（`entry.permissions.writable == false`）⇒ `PERMISSION_DENIED`：
 *    只在**确实报了**时才用 —— `RemoteEntry.writable` 缺省是 `true`（FTP 的 LIST
 *    没有权限位），因此 `false` 是有依据的结论、`true` 只代表"协议没反对"。
 *
 * 最后落 [ProtocolCapabilities] 的**静态表**：不发起任何网络 I/O
 * （长按菜单一展开就要问能力，那条路径上绝不能有一次往返）。
 *
 * `internal`（不是 private）：JVM 单测直接调它就能把
 * 六协议 × 七动作 × 只读/可写 × 根/非根 逐条钉死，不需要连接、不需要设备。
 */
internal fun remoteCapability(
    config: RemoteConfig,
    path: String,
    action: FileAction,
    entry: FileEntry?,
): Capability {
        val normalized = RemoteConfig.normalizeRemote(path)
        val root = RemoteConfig.normalizeRemote(config.normalizedRoot)

        // ── ① 远端根：不是真实条目 ──────────────────────────────────
        //
        // 注意判据用 `normalizedRoot` 而不是服务器实际根（`resolvedRoot`）：
        // 后者要连接后才拿得到，而能力判定发生在**菜单展开那一刻**（可能还没连上）。
        // 用配置根是保守的：服务器 chroot 后的实际根之下的条目会被判成"不是根"，
        // 于是仍然可操作 —— 那个方向的误判是"多给一个菜单项、点下去可能失败"，
        // 而反过来（把真实条目判成根）会让用户**根本删不掉东西**。
        if (normalized == root && action in ROOT_FORBIDDEN_ACTIONS) {
            return Capability.deny(
                CapabilityDenial.VIRTUAL_ROOT,
                "「${RemoteConfig.nameOfRemote(normalized)}」是这条网络存储的根目录，不能改名或删除",
            )
        }

        // ── ② 只读模式：与协议层 `requireWritable()` **同口径** ──────────
        if (!config.allowsWrites && action in WRITE_ACTIONS) {
            return Capability.deny(
                CapabilityDenial.READ_ONLY,
                "这条网络存储处于只读模式，${action.label}已被阻止（可在存储设置里关掉只读）",
            )
        }

        // ── ③ 条目自己说不可写（协议报了 `writable = false`）────────────
        //
        // 只在**确实报了**时才用它：`RemoteEntry.writable` 的缺省是 `true`，
        // 因为 FTP 的 LIST 没有权限位（见 `RemoteEntry` 的注释）。
        // 因此这里 `false` 是**有依据的结论**，`true` 只代表"协议没反对"。
        if (entry != null && !entry.permissions.writable && action in WRITE_ACTIONS) {
            return Capability.deny(
                CapabilityDenial.PERMISSION_DENIED,
                "服务器标记「${entry.name}」为不可写，不能${action.label}",
            )
        }

        // ── ④ 协议静态能力表 ─────────────────────────────────────────
        return ProtocolCapabilities.of(config.protocol.toCapabilityRef())[action]
            ?: Capability.DENIED_UNKNOWN
}
