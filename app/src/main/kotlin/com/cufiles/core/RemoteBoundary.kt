package com.cufiles.core

import com.cufiles.core.FileLocation.RemotePath

/**
 * **网络存储的浏览边界**：某条连接**实际对用户开放的远端根**（0.1.24 t8 用户第 ③ 条）。
 *
 * ## 用户原话（本文件的全部依据）
 *
 * > 「边界是该连接**实际对用户开放的远端根**，不一定是字符串 `/`。例如配置只开放
 * > 某个共享目录或路径前缀，**该位置就是这次浏览的根**。从后台恢复到子目录时，
 * > 也不能误把该子目录重新当成根。」
 *
 * ## 为什么不能"算到 `/` 为止"
 *
 * `DualPaneNavigator.parentLocation` 用的是纯词法父目录（`Paths.parentOrNull`）。
 * 对本地路径那是**对的**（1.4.0 用户明确要求 `/storage/emulated/0` 能继续往上）。
 * 但对网络存储，**词法上的父目录在服务端可能根本不存在、或不让进**：
 *
 * | 配置 | 用户看到的根 | 词法父目录 | 真实结果 |
 * |---|---|---|---|
 * | SMB 共享 `//nas/share/docs` | `/docs` | `/` | 服务端 `/` 通常是个"共享列表"或直接拒绝 |
 * | SFTP chroot 到家目录 | `/`（服务器回的 `pwd`） | 无父级 | 已到根，正确 |
 * | FTP 配了 `rootDir=/sdcard` | `/sdcard` | `/` | 跳到 `<ftp-root>/`，越界 |
 *
 * 所以"能不能再上一级"的判据**必须是这次连接实际开放的根**，而不是字符串 `/`。
 *
 * ## 三种根要分清（别混）
 *
 * | 名字 | 是什么 | 谁给 |
 * |---|---|---|
 * | **配置根** `config.rootDir` | 用户填的那条路径 | 用户输入 |
 * | **实际根**（本文件管） | 连接成功后服务器回的 `pwd`（chroot 后可能与配置根不同） | `RemoteConnectionManager` 的 `RemoteConnection.root` |
 * | **子目录** | 用户点进去的某一层 | 导航栈 |
 *
 * 用户特别强调第三行那一句「**从后台恢复到子目录时，也不能误把该子目录重新当成根**」——
 * 意思是：恢复会话时若把"当前所在目录"当根，用户就再也退不回真正的根了。
 * 因此边界**只能**由连接信息给出，**绝不能**由"当前 path"推。
 *
 * ## 为什么这个类在 `core/` 而不是 `data/remote/`
 *
 * `core/` 不依赖任何数据层实现（`DualPaneNavigator` 的可测性靠这一点）。
 * 所以这里只定义一个**纯函数接口**：调用方（`BrowserState`）把"某条路径属于哪条配置、
 * 那条配置的实际根是什么"这两个事实**喂进来**，本文件只做判断。
 */
object RemoteBoundary {

    /**
     * 把一个远端位置解析成"**它在本次会话里对应的根路径**"；`null` = 没有边界信息。
     *
     * ## 契约（实现方必须满足）
     *
     * 1. **只对远端位置**返回值；本地 / SAF 一律 `null`（本地路径的边界是 1.4.0 定的
     *    `/`，与网络存储无关，不许被这里影响）。
     * 2. 返回的必须是**这次连接实际开放的根**（`RemoteConnection.root`），
     *    **不是**配置里的 `rootDir`（chroot 时两者不同），**更不是**当前目录。
     * 3. 找不到对应连接（已断开 / 从未连上）时返回 `null` —— 让调用方退回词法父级，
     *    而不是凭空造一个边界（造边界会让"上一级"莫名其妙变灰）。
     *
     * ## 为什么是 `fun interface` 而不是直接读数据层
     *
     * 它让 `DualPaneNavigator` 在**单测里可以用一个手写 lambda** 完整覆盖边界逻辑，
     * 不需要起 `RemoteConnectionManager`、不需要连服务器 —— 与本工程"纯函数下沉、
     * 真机只验接线"的既有分工一致。
     */
    fun interface RootResolver {
        /**
         * @param location 待判断的位置。
         * @return 该位置所属连接的**实际开放根**；`null` = 不是远端 / 没有连接信息。
         */
        fun rootPathOf(location: FileLocation): String?
    }

    /** 不做任何边界判断的 resolver（本地单栏 / 旧调用点）。 */
    val UNBOUNDED: RootResolver = RootResolver { null }

    /**
     * [location] 是否**已经处在这条连接的根**上（⇒ 「上一级」必须置灰）。
     *
     * ## 归一化：根与位置都要过同一套规整
     *
     * 服务器回的根可能是 `/`、`/sdcard`、`/share/`、甚至 `/share//docs`（个别实现会带尾斜杠
     * 或双斜杠）。比较前两边都用 [PathBreadcrumb.normalizeRemotePath]（**只去冗余、不套本地别名**）
     * —— 与面包屑同一口径，避免"面包屑显示 `/share` 但按钮还能往上"这种两套判据。
     *
     * @return `true` = 在根上（不能往上）；`false` = 不在根上，或**没有边界信息**
     *   （无信息时返回 `false`，让上层退回词法父级，保持 1.4.0 的本地行为）。
     */
    fun isAtRoot(location: FileLocation, resolver: RootResolver = UNBOUNDED): Boolean {
        if (location !is RemotePath) return false
        val root = resolver.rootPathOf(location) ?: return false
        return samePath(location.path, root)
    }

    /**
     * 「上一级」的**目标**；`null` = 不允许上（已在根上 / 没有父级 / SAF）。
     *
     * ## 与 [PathBreadcrumb.normalizeRemotePath] 的分工
     *
     * 本函数只管"**允许不允许**"与"父目录文本"，**不碰导航状态**。
     * `DualPaneNavigator` 据此构造 `RemotePath` 并走它正常的 `navigateTo` ——
     * 于是"上一级"仍然是一次**普通导航**（入 back 栈、清 forward），
     * 与 1.4.0 起的语义逐位相同，**没有引入第二种导航路径**。
     *
     * ## 为什么在根上返回 `null` 而不是返回根自己
     *
     * 返回根自己会让 `navigateTo` 判成"同目录 ⇒ 无变化 ⇒ false"，看起来也能工作；
     * 但那把"越界"和"无处可去"混成同一个返回值，调用方无法区分
     * 「真的到顶了」与「点了但目标就是当前」（后者该提示"已在当前目录"）。
     * 所以这里明确返回 `null` = **到顶**。
     *
     * @return 父目录的**远程路径文本**（已规整）；`null` = 不允许继续往上。
     */
    fun parentOf(location: FileLocation, resolver: RootResolver = UNBOUNDED): String? {
        if (location !is RemotePath) return null
        // ① 到根 ⇒ 到顶（用户第 ③ 条的核心）。
        if (isAtRoot(location, resolver)) return null
        // ② 词法父级；`/` 没有上级。
        val normalized = PathBreadcrumb.normalizeRemotePath(location.path)
        if (normalized == "/") return null
        val index = normalized.lastIndexOf('/')
        val parent = if (index <= 0) "/" else normalized.substring(0, index)
        // ③ **父级不得跨过根**：万一根不是 `/` 而词法父级跑到了根之上（例如根是 `/share`、
        //    位置是 `/share` 的兄弟 `/other`），按根裁掉 —— 宁可到顶，也不许越界。
        val root = resolver.rootPathOf(location)
        if (root != null && !isWithin(parent, root)) return null
        return parent
    }

    /** [path] 是否等于 [root]（两边都按远程口径规整后比较）。 */
    private fun samePath(path: String, root: String): Boolean =
        PathBreadcrumb.normalizeRemotePath(path) == PathBreadcrumb.normalizeRemotePath(root)

    /** [path] 是否在 [root] 之下或等于它（按**段**比较，不是字符串前缀）。 */
    private fun isWithin(path: String, root: String): Boolean {
        val p = PathBreadcrumb.normalizeRemotePath(path)
        val r = PathBreadcrumb.normalizeRemotePath(root)
        if (r == "/") return true
        if (p == r) return true
        // 按段：`/sharex` 不是 `/share` 的子树。
        return p.startsWith("$r/")
    }
}
