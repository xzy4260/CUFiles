package com.cufiles.data.remote

import com.cufiles.data.PrivilegeLog

/**
 * 一条网络存储会话的**实际开放根**（0.1.24 t7）。
 *
 * ## 它解决的具体问题：「根」到底指什么
 *
 * `RemoteConfig.normalizedRoot` 是**用户在配置里写的**根（例如 `/sdcard`）。
 * 但服务器可能把它 chroot 到别处：
 *
 * | 情形 | 配置根 | 服务器实际给的根 | 用户能退到的最上面 |
 * |---|---|---|---|
 * | 普通 FTP | `/sdcard` | `/sdcard` | `/sdcard` |
 * | vsftpd `chroot_local_user` | `/sdcard` | `/` | `/` |
 * | SFTP 家目录（`~`） | `~` | `/home/alice` | `/home/alice` |
 * | SMB 共享 + subPath | `/sub` | 共享根 `/sub` | 共享根 |
 * | S3 prefix | `/photos` | 桶内 `/photos` | `/photos` |
 *
 * ⇒ 导航的"到根了没有"**必须用实际根**，不能用配置根：
 * - 用配置根 + chroot ⇒ 用户会看到"上一级"永远可点，点了却退不出去（或者退到别处）；
 * - 用配置根 + 家目录 ⇒ 从 `/home/alice` 往上退会走到 `/home`、`/` —— 那不是用户
 *   "这条存储"的范围，而是**整台服务器**。
 *
 * ## 为什么"根"必须跟**会话**绑定，而不是跟**当前目录**绑定
 *
 * 用户第 ③ 条要求"点后台连接里的项、或点网络存储里的同一配置，都**复用会话并回到
 * 此前目录**"。也就是说：
 *
 * ```
 * 会话 S 建立（root = /home/alice）
 *   → 用户进 /home/alice/docs（这是子目录）
 *   → 用户切到本地栏
 *   → 用户又点这条存储 ⇒ 复用 S，回到 /home/alice/docs
 * ```
 *
 * 如果"根"跟着当前目录走，那么第二次点它时 `/home/alice/docs` 就被当成根 ——
 * **用户退不出 docs 了**，而且禁用规则（`VIRTUAL_ROOT`：根不能删/改名）会错误地
 * 保护一个本来可以删的普通目录。
 *
 * ⇒ 所以 `actualRoot` 取自 [RemoteConnection.root]，那是**建连那一刻**服务器回的，
 * 之后无论用户怎么进子目录都不变。会话重建（`connectedAt` 变）才重新取。
 *
 * ## 为什么不是"每次 list 都重新算"
 *
 * 服务器**不会**在每次 LIST 时报告"你的根在哪"。只有建连那一刻有一条权威信息
 * （FTP/SFTP 的 `pwd`、SMB 的共享根、S3 的 prefix）。之后没有任何协议提供
 * "再问我一次根"。所以"每次 list 重新算"在协议层是**做不到**的，
 * 不是我们偷懒。
 *
 * ## `firstListedPath` 为什么也留着
 *
 * 用户点存储 → 建连 → **首次列目录成功**。这个路径是"用户真正被送进去的地方"，
 * 是 `actualRoot` 的**交叉证据**（正常情况下两者相等；chroot 时也相等，
 * 因为 `connection.root` 已经是服务器 chroot 后的值）。
 *
 * 它**不参与** `actualRoot` 的取值（`connection.root` 更权威），只用于：
 * 1. 单测里断言"恢复到子目录不改写根"；
 * 2. 文档里给出可复查的证据；
 * 3. 排查"用户说他进去的不是配置里那个目录"这类反馈。
 */
data class RemoteSessionRoot(
    /** 这条会话属于哪条配置。 */
    val configId: String,
    /** 配置里写的根（`RemoteConfig.normalizedRoot`，已规整）。 */
    val configuredRoot: String,
    /** **服务器实际开放给用户的根**（chroot / 家目录 / 共享根 / prefix 之后）。 */
    val actualRoot: String,
    /** 会话建立时刻。同 configId 重建会话 ⇒ 这个值变 ⇒ [actualRoot] 要重新取。 */
    val connectedAt: Long,
    /** 该会话**首次列目录成功**的路径（证据 / 诊断用；不参与根判定）。 */
    val firstListedPath: String?,
) {
    /** 配置根与实际根不同 ⇒ 服务器改写了根（chroot / 家目录 / 共享根）。 */
    val rootWasRewritten: Boolean get() = configuredRoot != actualRoot
}

/**
 * 会话根边界的**唯一查询入口**（0.1.24 t7）。
 *
 * ## 为什么单独一个 object 而不是 `RemoteRouterRepository` 的成员方法
 *
 * 三个消费方需要同一个事实：
 * 1. `RemoteFileRepository.parentOf`（"到根了没有"）；
 * 2. `remoteCapability`（"这是不是根 ⇒ 不能删/改名"）；
 * 3. **导航层**（面包屑到哪一层停、上一级按钮置不置灰 —— 由 navigation-engineer 消费）。
 *
 * 若这个判据散在三处，必然漂移，而漂移的表现是**自相矛盾**：
 * 面包屑说"还能往上"、但按上去没反应；或者能力表说"这是根不能删"、
 * 而 `parentOf` 允许退出去 —— 用户会觉得"这软件坏了"。
 *
 * ⇒ 判据只留**一份**（与 t1 把 `remoteCapability` 提成顶层函数是同一手法）。
 *
 * ## 线程
 *
 * 全部方法读的都是 [RemoteConnectionManager] 的内存快照（`StateFlow.value`），
 * **不做 I/O、不联网**。因此可以在组合期 / 菜单展开那一刻直接调用。
 */
object RemoteSessions {

    /**
     * 该配置的会话根；**未连接 ⇒ `null`**。
     *
     * `null` 的语义是"这条存储现在没有活会话"（用户断开了 / 冷启动后还没连）。
     * 调用方**不能**把 `null` 当成"根是配置根" —— 那会在"未连接"时给出
     * 一个看起来有边界的答案，而实际上什么都没有。要配置根请显式用
     * `RemoteConfig.normalizedRoot`。
     */
    fun of(configId: String): RemoteSessionRoot? {
        val connection = RemoteConnectionManager.connectionFor(configId) ?: return null
        return RemoteSessionRoot(
            configId = configId,
            configuredRoot = RemoteConfig.normalizeRemote(connection.config.normalizedRoot),
            actualRoot = RemoteConfig.normalizeRemote(connection.root),
            connectedAt = connection.connectedAt,
            firstListedPath = firstListed[configId],
        )
    }

    /** 只取实际根（导航层最常用的那一个）。 */
    fun rootOf(configId: String): String? = of(configId)?.actualRoot

    /**
     * `path` 是否就是这条会话**实际**的根（已规整比较）。
     *
     * 未连接 ⇒ `false`（**不知道就不能说"是根"**：说"是根"会让界面把
     * 一个普通目录置灰/禁删，而说"不是根"最多是多给一个动作、点下去失败并报原因）。
     */
    fun isAtRoot(configId: String, path: String): Boolean {
        val root = rootOf(configId) ?: return false
        return RemoteConfig.normalizeRemote(path) == root
    }

    /**
     * **只拿 path** 时判断"这是不是某个会话的根"（导航层走这条）。
     *
     * ## 为什么不能靠 `activeConfig` 回答
     *
     * `FileLocation.RemotePath` 里**没有 configId**（`channel` 是 `GrantMethod`）。
     * 一个自然的想法是"用当前激活配置"——但 `RemoteStoreStore.activeConfig` 是**单值**，
     * 它回答的是"用户**最后点**了哪一条"，而两栏可能各自停在**不同会话**的历史里。
     * 用"最后点的那条"去判"这一栏的路径是不是根"，会在下面这种情形给出**错误**答案：
     *
     * ```
     * 左栏在 A 的 /docs（A 根是 /docs）        ← 它确实是 A 的根
     * 用户点了 B（activeConfig = B），右栏在 B
     * ⇒ 用 activeConfig 判左栏 ⇒ 拿 B 的根去比 /docs ⇒ 说"不是根"（错）
     * ```
     *
     * ⇒ 这里改成**按"哪个活会话的根等于它"反查**：用的是**会话自己的事实**，
     * 不依赖"用户最后点了谁"。
     *
     * ## 三种结果（**不对称是有意的**）
     *
     * | 命中数 | 返回 | 为什么 |
     * |---|---|---|
     * | 唯一命中 | `true` | 会话的事实明确 |
     * | 0 命中 | `false` | 没有会话开放这个根 |
     * | **多命中** | **`false`** | 两条配置的根**字面相同**（例如都配 `/sdcard`）⇒ 路径**无法区分**是哪一个 |
     *
     * **为什么多命中要返回 `false` 而不是"随便挑一个 true"**：
     * - 说 `false` 的最坏后果 = **根没被识别出来**，于是菜单多给一个动作、点下去失败并报原因（有反馈、可恢复）；
     * - 说 `true` 的最坏后果 = **一个普通目录被当成根而禁删/禁改名**（用户想删却删不掉，且不知道为什么）。
     * **两害相权，宁可"少认根"。** 这条不对称写进了 `docs/T7-REMOTE-FEEDBACK.md`。
     */
    fun isAtRoot(path: String): Boolean = ofPath(path) != null

    /**
     * 哪个**活会话**的根 == `path`；唯一命中才返回，0 个 / 多个都返回 `null`
     * （理由见 [isAtRoot] 的表）。
     */
    fun ofPath(path: String): RemoteSessionRoot? {
        val normalized = RemoteConfig.normalizeRemote(path)
        val hits = RemoteConnectionManager.active.value.filter {
            RemoteConfig.normalizeRemote(it.root) == normalized
        }
        return when (hits.size) {
            1 -> of(hits[0].config.id)
            // 0 命中：没有会话开放这个根；多命中：路径无法区分是哪个会话（见上表）。
            else -> null
        }
    }

    /** 所有活会话的根边界（导航层两栏各查一次时用）。 */
    fun all(): List<RemoteSessionRoot> = RemoteConnectionManager.active.value.mapNotNull { of(it.config.id) }

    /**
     * `path` 是否**在**这条会话开放的范围内（含根本身）。
     *
     * 用于"这条路径还属于这条存储吗"这类判断（例如从历史里恢复一条路径时）。
     * 未连接 ⇒ `false`（同上：不知道就不承诺）。
     */
    fun contains(configId: String, path: String): Boolean {
        val root = rootOf(configId) ?: return false
        val normalized = RemoteConfig.normalizeRemote(path)
        return root == "/" || normalized == root || normalized.startsWith("$root/")
    }

    /**
     * 记下"这条会话首次列目录成功的路径"。由 `RemoteFileRepository.list` 在
     * **成功且该会话还没记过**时调用。
     *
     * 只记**第一次**：后面每次进子目录都改写它，这个字段就变成了"当前目录"，
     * 那就丢了它唯一的用途（证明"用户第一次被送进哪"）。
     */
    fun recordFirstList(configId: String, path: String) {
        if (firstListed.containsKey(configId)) return
        val normalized = RemoteConfig.normalizeRemote(path)
        firstListed[configId] = normalized
        val actual = rootOf(configId)
        if (actual != null && actual != normalized && RemoteConnectionManager.hasListed(configId)) {
            // 正常情况下两者相等。不等时**不判错**（协议上 S3 prefix 与
            // CommonPrefixes 可能相差一层），但留一条日志给排查用。
            PrivilegeLog.debug(
                TAG,
                "首次列目录路径($normalized) 与会话根($actual) 不同（config=$configId）",
            )
        }
    }

    /** 会话断开 / 重建时清掉这条记录（新会话的"首次"要重新记）。 */
    fun forget(configId: String) {
        firstListed.remove(configId)
    }

    /** 测试收尾：清空全部记录。 */
    fun resetForTest() {
        firstListed.clear()
    }

    private val firstListed = java.util.concurrent.ConcurrentHashMap<String, String>()

    private const val TAG = "RemoteSessionRoot"
}
