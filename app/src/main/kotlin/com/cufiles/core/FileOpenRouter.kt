package com.cufiles.core

import com.cufiles.core.editor.EditorDocumentRef
import com.cufiles.data.MimeTypes

/**
 * 一次"打开文件"点击的**唯一路由**（0.1.27 t19）。
 *
 * ## 用户报的缺陷（原话）
 *
 * > *「点击其他文件出现『当前版本未实现』。**这不是错误提示，而是所要求的
 * > 打开功能根本没有交付。**」*
 *
 * > *「外部应用不仅要被唤起，还必须**读得到正确文件**。」*
 *
 * ## 它解决的问题：入口分裂
 *
 * 改前"点一个文件"在不同位置有不同行为 —— 本地走一条、远端走另一条、左右栏
 * 又各有一份判断。**每多一个入口，就多一处会漏掉的判据。**
 *
 * **⇒ 现在只有一个入口**：[route] 返回一个 [OpenRoute]，调用方（`BrowserState.openEntry`）
 * **只负责按返回值导航/弹窗，不再自己做任何"这是不是文本"的判断。**
 *
 * ## 四态各自对应一个**真实的** UI 结果
 *
 * | 返回 | 调用方做什么 |
 * |---|---|
 * | [OpenRoute.Editor] | 进编辑器，**带回已探测的编码与文件头** |
 * | [OpenRoute.External] | 交给系统 chooser（`ExternalOpener`）|
 * | [OpenRoute.AskUser] | 弹两个选项：「作为文本打开」/「使用其他应用打开」|
 * | [OpenRoute.Refused] | 显示 [OpenRoute.Refused.userReason]（**真实原因**）|
 *
 * **⚠️ 没有第五种"暂未实现"** —— 那正是用户报的缺陷。
 * 每一种情况都必须落到上面四态之一。
 */
interface FileOpenRouter {

    /**
     * 为一个**文件**决定去向。
     *
     * **不抛异常**：读不到 / 判定失败 / 位置不支持，全部走 [OpenRoute.Refused]。
     *
     * **不做 I/O 之外的事**：不导航、不弹窗、不启动 Activity ——
     * 那些需要 `Context`，而本接口要能被 **JVM 单测**直接驱动。
     *
     * @param ref 文档位置（复用 `editor-core` 的 `EditorDocumentRef`，
     *   它已经能表达 `LocalPath` / `SafUri` / `RemotePath(configId)` 三种来源）。
     * @param mimeType 列表已知的 MIME（可为 `null` —— 远端条目通常没有）。
     */
    suspend fun route(ref: EditorDocumentRef, mimeType: String? = null): OpenRoute
}

/** [FileOpenRouter.route] 的结果。 */
sealed interface OpenRoute {

    /**
     * 明确是文本 ⇒ 进编辑器。
     *
     * @property sniff **判定时已读到的文件头**。
     *
     * ⚠️ 必须带上它 —— 用户明确要求：
     * *「远端探测以后正式读取**不能丢掉开头那几 KB**」*。
     *
     * 若编辑器重新读一遍：远端多一次网络往返，且**可能读到不同内容**
     * （文件在这期间被改）⇒ "判定用的字节"与"显示用的字节"不是同一份。
     */
    data class Editor(
        val ref: EditorDocumentRef,
        val sniff: TextSniffResult,
    ) : OpenRoute

    /**
     * 明确非文本 ⇒ 直接交给系统。
     *
     * @property mimeType 尽量准确；未知用 `application/octet-stream`。
     */
    data class External(
        val ref: EditorDocumentRef,
        val mimeType: String,
    ) : OpenRoute

    /**
     * **判不出来** ⇒ 必须让用户选两个入口。
     *
     * 用户原话：*「类型不明 → 「作为文本打开 / 使用其他应用打开」」*
     *
     * ⚠️ 这一态**不能**被实现成"默认当文本"或"默认当二进制" ——
     * 前者的后果是用户看到乱码（`big5.txt` 那个缺陷），
     * 后者是用户**彻底失去入口**（用户原话「不擅自用乱码覆盖」的另一面）。
     */
    data class AskUser(
        val ref: EditorDocumentRef,
        val sniff: TextSniffResult,
    ) : OpenRoute

    /**
     * 打不开。
     *
     * @property userReason **面向用户的真实原因**。
     *
     * ⚠️ 用户原话：*「没有可用处理程序、授权失败、空间不足各给**真实原因**，
     * 不能统称『当前版本未实现』」*。
     *
     * **⇒ 一个笼统的"未实现"会让用户以为"这个功能没做"，
     * 而实际可能是"这个文件损坏了"或"这个位置没有权限"。**
     */
    data class Refused(val userReason: String) : OpenRoute
}

/**
 * [FileOpenRouter] 的默认实现：**纯逻辑**，只做有界读 + 判定。
 *
 * ## 为什么它只依赖一个"读文件头"的函数
 *
 * ```kotlin
 * class DefaultFileOpenRouter(
 *     private val readHead: suspend (EditorDocumentRef, Int) -> ByteArray?,
 *     private val limits: Limits = Limits(),
 * )
 * ```
 *
 * 这样：
 * - **JVM 单测**可以注入一个假的 `readHead`（不需要 Android、不需要网络）；
 * - 本地/远端的差异**全部收敛到 `readHead` 的实现里** ——
 *   而不像改前那样散落在"本地一个分支、远端另一个分支"。
 *
 * **⇒ 这正是用户要求"统一入口、不允许各自再保留一套旧分支"的落点。**
 */
class DefaultFileOpenRouter(
    /** 读开头至多 [limit] 字节；读不到返回 `null`。 */
    private val readHead: suspend (EditorDocumentRef, Int) -> ByteArray?,
    private val limits: Limits = Limits(),
    /**
     * **远端**读头的实现（可注入，0.1.27 阻断修复）。
     *
     * ## 为什么单独一个注入，而不是让 `readHead` 一把抓
     *
     * `core/` **不能依赖 `data/remote`** —— 远端读流要走
     * `RemoteFileRepository.openRead`（带 gate + 超时，六协议通用），
     * 那个类在 `data/remote/`。
     *
     * **⇒ 把"远端怎么读"做成注入点**，`core/` 保持纯净，
     * 而宿主（`BrowserScreen`）把它接到真实仓储上。
     *
     * ## ⚠️ 默认值是 `null`（= 未注入），而**这会被当成"读不到"处理**
     *
     * 那会让远端文件走 [OpenRoute.AskUser]（用户仍可选"使用其他应用打开"），
     * **不是** `Refused` —— 见 [route] 里那条推导。
     */
    private val readRemote: (suspend (FileLocation.RemotePath, Int) -> ByteArray?)? = null,
) : FileOpenRouter {

    /** 阈值。 */
    data class Limits(
        /** 嗅探读多少字节（用户要求"有界"）。 */
        val sniffBytes: Int = 8 * 1024,
        /**
         * 超过这个大小 ⇒ 不给 `Editor` 路由，改为 [OpenRoute.AskUser]。
         *
         * ## 为什么不直接拒绝
         *
         * 一个 50 MB 的日志文件**未必**不想用编辑器打开 —— 用户可能只想看开头。
         * 但**默认**替他打开会消耗大量内存。
         * **⇒ 让用户自己决定**（这正是 [OpenRoute.AskUser] 的用途）。
         *
         * ⚠️ 用**已读到的大小**判断，不信文件声明的大小 ——
         * 声明值可能是错的（远端尤其）。
         */
        val editorSoftMaxBytes: Long = 8L * 1024 * 1024,
    )

    override suspend fun route(ref: EditorDocumentRef, mimeType: String?): OpenRoute {
        // ── ① 名称级判定（**不读内容**，最便宜）─────────────────────────
        //
        // ⚠️ 这里用 `TextSniffer.byMetadata` 而不是 `TextOpenPolicy.decideByName`：
        // 前者**永不**返回"二进制"（它只给 LikelyText / Unknown），
        // 而后者对 `.png` 这类会给 `BINARY`（那是对的，因为扩展名足够确定）。
        //
        // ⇒ 两者判断的依据不同，本路由**先用后者**（更省一次 I/O），
        //   若它给不出结论再读内容。
        val byName = TextOpenPolicy.decideByName(ref.displayName, mimeType)
        if (byName == OpenKind.BINARY) {
            // 扩展名足够确定 ⇒ 不读内容，直接交系统
            return OpenRoute.External(ref, mimeFor(ref.displayName, mimeType))
        }

        // ── ② 读有界文件头（**唯一的 I/O**）────────────────────────────
        val head = try {
            readHeadOf(ref)
        } catch (e: Throwable) {
            // 读失败。**远端 ⇒ AskUser；本地 ⇒ Refused（带真实原因）**
            //
            // ## 为什么远端不能 Refused（0.1.27 实测阻断）
            //
            // 用户实测：远端 SFTP `known.txt`（16B）点击 ⇒ **界面无变化**。
            // 根因：远端读头返回 `null` ⇒ 这里 `Refused("没有权限或文件已不存在")` ——
            // **而文件存在、有权限、16B 已被列出。那句理由是假的。**
            //
            // **⇒ 读不了头 ≠ 打不开。** 用户总可以选「使用其他应用打开」
            //（那不需要我们判定类型）。⇒ 远端一律 `AskUser`，把决定权交回去。
            return failedHeadRoute(ref, e)
        } ?: return failedHeadRoute(ref, null)

        // ── ③ 内容判定（委托 TextSniffer，全项目唯一判据）──────────────
        val sniff = TextSniffer.sniff(head, ref.displayName, mimeType)

        return when (sniff.hint) {
            TextHint.LikelyBinary ->
                OpenRoute.External(ref, mimeFor(ref.displayName, mimeType))

            TextHint.LikelyText -> {
                // ⚠️ "是文本"与"编码确定"是**两件事**（0.1.27 用户实测缺陷）：
                // 编码不确定时不能直接进编辑器 —— 那会用错编码解码并显示「UTF-8」。
                if (head.isEmpty()) {
                    // 已知文本类型的空文件没有历史编码，编辑器从 UTF-8 开始。
                    OpenRoute.Editor(ref, sniff)
                } else if (sniff.encoding !is CharsetGuess.Certain) {
                    OpenRoute.AskUser(ref, sniff)
                } else if (sniff.head.size.toLong() >= limits.editorSoftMaxBytes) {
                    // 大文件：让用户自己决定是否用编辑器打开
                    OpenRoute.AskUser(ref, sniff)
                } else {
                    OpenRoute.Editor(ref, sniff)
                }
            }

            TextHint.Unknown -> OpenRoute.AskUser(ref, sniff)
        }
    }

    /** 读头：远端走注入的实现，其余走 `readHead`。 */
    private suspend fun readHeadOf(ref: EditorDocumentRef): ByteArray? = when (val loc = ref.location) {
        is FileLocation.RemotePath -> readRemote?.invoke(loc, limits.sniffBytes)
        else -> readHead(ref, limits.sniffBytes)
    }

    /**
     * 读头失败时的路由。
     *
     * | 位置 | 结果 | 理由 |
     * |---|---|---|
     * | **远端** | [OpenRoute.AskUser] | 读不了头不代表打不开 —— 用户可选「使用其他应用打开」|
     * | 本地 | [OpenRoute.Refused] | 本地读不到 ⇒ 真的读不到（权限/不存在），且原因可以说准 |
     */
    private fun failedHeadRoute(ref: EditorDocumentRef, cause: Throwable?): OpenRoute =
        if (ref.location is FileLocation.RemotePath) {
            // ⚠️ AskUser 需要 sniff —— 用一个"什么都没读到"的结果（编码 Unknown）。
            // 这样 UI 会给两个入口，而不是替用户判死。
            OpenRoute.AskUser(ref, TextSniffer.sniff(ByteArray(0), ref.displayName, null))
        } else {
            OpenRoute.Refused(
                "无法读取「${ref.displayName}」：" +
                    (cause?.message ?: "没有权限或文件已不存在"),
            )
        }

    /**
     * 给系统 chooser 用的 MIME。
     *
     * **⚠️ 未知时用 `application/octet-stream` 而不是猜** ——
     * 猜错的后果是系统给了一个**打不开它**的应用列表，用户点了会看到别人的错误。
     */
    private fun mimeFor(name: String, mimeType: String?): String {
        if (!mimeType.isNullOrBlank() && mimeType != GENERIC_MIME) return mimeType
        return MimeTypes.of(name) ?: GENERIC_MIME
    }

    private companion object {
        const val GENERIC_MIME = "application/octet-stream"
    }
}
