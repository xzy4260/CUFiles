package com.cufiles.core

/**
 * 文件系统中的一个「位置」。
 *
 * 导航栈、面包屑、仓库接口都只面向这个密封接口，从而让双栏状态机与具体的
 * 存储通道（本地路径 / SAF / Root、Shizuku 远程通道）解耦。
 */
sealed interface FileLocation {

    /** 本地绝对路径，例如 `/storage/emulated/0/Download`。 */
    data class LocalPath(val path: String) : FileLocation {
        companion object {
            /** 用 [Paths.normalize] 规整后构造，保证同一目录在栈里只对应一个相等的实例。 */
            fun of(rawPath: String): LocalPath = LocalPath(Paths.normalize(rawPath))
        }
    }

    /** SAF 文档树（`DocumentsContract`）位置，由 treeUri 与 documentId 共同确定。 */
    data class SafUri(
        val treeUri: String, val docId: String,
        val number: Long = 0, val trail: List<DocumentStep> = emptyList(),
    ) : FileLocation {
        val displayPath: String get() = if (number == 0L) docId else
            "/storage/$number" + trail.drop(1).joinToString("") { "/${it.name}" }
        val isRecord get() = number > 0 && trail.size == 1
        fun child(id: String, name: String) = copy(docId = id, trail = trail + DocumentStep(id, name))
        fun parent(): FileLocation? = when {
            trail.size > 1 -> copy(docId = trail[trail.lastIndex - 1].id, trail = trail.dropLast(1))
            isRecord -> LocalPath.of("/storage")
            else -> null
        }
    }

    data class DocumentStep(val id: String, val name: String)

    /**
     * 经由 Shizuku / Dhizuku / Root 通道访问的远程路径。
     *
     * ## ⚠️ 0.1.24 t8：`configId` 是**网络存储**的会话身份（别与 `channel` 混）
     *
     * `channel` 对网络存储**没有语义** —— 12 处构造点全是 `GrantMethod.NATIVE`
     * （`FileEntry` / `RemoteFileRepository` / `RemoteRouterRepository` 及三处 channel 透传）。
     * 因此改前**没有办法从一个 `RemotePath` 回答"它属于哪条网络存储"**，
     * 于是「断开配置 A 时该让哪一栏回落」只能拿 `path` 去比 —— 而两条配置
     * chroot 到同一个根时 `path` 完全相同 ⇒ **必然误伤另一栏**。
     *
     * `configId` 就是补上的那个身份。**默认 `null`** 因此所有既有构造点零改动。
     *
     * ## `null` 的语义只有一种（**不是两种**）
     *
     * | 情形 | `configId` |
     * |---|---|
     * | 本地路径 / SAF | 不适用（它们根本不是 `RemotePath`） |
     * | 网络存储，`config.id` 解析成功 | 该 id |
     * | 网络存储，**解析失败**（异常存档：`id` 里含 `/` 等） | **`null` = "不知道"** |
     *
     * ⚠️ **`null` 必须当作"不知道"，不得当作"没有配置"。**
     * 原因是：能走到这里就说明**它确实是远程路径**（`RemotePath` 这个类型已经表达了这一点），
     * 所以 `configId == null` 只可能是"解析不出来"。调用方（断开花落）
     * 遇到 `null` 的**正确动作是不动这一栏**（宁可不回落，也绝不错误地踢掉别的栏）。
     *
     * ## 为什么加进 `equals`（这是**修好**语义，不是改坏）
     *
     * 改前 `RemotePath(NATIVE, "/share")` 在两个不同配置上**相等** —— 但它们是
     * **两条不同服务器上的两个不同目录**。那是**假相等**（信息不足时给出了 `true`）。
     * 带上 `configId` 后它们不相等，`Set` / `Map` / 导航栈去重才开始说真话。
     */
    data class RemotePath(
        val channel: GrantMethod,
        val path: String,
        val configId: String? = null,
    ) : FileLocation
}

/** 用户授予文件访问权限的方式。 */
enum class GrantMethod {
    /** 原生：`java.io.File` + 运行时权限 / MANAGE_EXTERNAL_STORAGE。 */
    NATIVE,

    /** Shizuku Binder 通道。 */
    SHIZUKU,

    /** Dhizuku（Device Owner 委托）通道。 */
    DHIZUKU,

    /** Root（`su`）通道。 */
    ROOT,
}
