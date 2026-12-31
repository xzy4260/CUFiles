package com.cufiles.ui.picker

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.cufiles.core.Paths
import com.cufiles.provider.DocumentIds
import com.cufiles.provider.DocumentMime
import com.cufiles.provider.DocumentRoot

/**
 * **返回值**的构造：把用户选中那些条目翻译成调用方期待的 `Intent`。
 *
 * ============================================================================
 * ## 为什么必须是 `content://` URI
 * ============================================================================
 *
 * 调用方拿到的 URI 会被它**真的去读**（`ContentResolver.openInputStream`）。三条路可走：
 *
 * | 方案 | 可用性 | 结论 |
 * |---|---|---|
 * | 返回 `file:///storage/emulated/0/DCIM/a.jpg` | Android 7+ 起 `FileUriExposedException`（`StrictMode` 直接抛），而且目标应用**没有**该文件的读权限 | ❌ 不可用 |
 * | 自建 `FileProvider`（`androidx.core.content.FileProvider`） | 可用，但要为**每个**选中文件 `getUriForFile`，且语义与 SAF 不一致 | ⚠️ 能跑，但不是 SAF |
 * | 返回本工程 `DocumentsProvider` 的 document URI | **正确**：`content://<authority>/document/<encoded id>`，与系统选择器返回的形态**逐字节同构** | ✅ |
 *
 * 所以走第三条 —— 这也是为什么 [CuFilePickerActivity] 与 provider 必须**用同一套**
 * [DocumentIds] 编码：界面里那一行是什么 id，返回出去的就是那个 id 的 URI。
 * 两者不一致时界面照常工作，但调用方 `openInputStream` 会 `FileNotFoundException`
 * ——**只在跨应用时才暴露**，同进程自测发现不了。
 *
 * ============================================================================
 * ## 单选 vs 多选：`setData` / `setClipData` **两个都要**
 * ============================================================================
 *
 * SAF 的返回值协议有一处很容易漏：
 *
 * - **单选** ⇒ `Intent.setData(uri)`；
 * - **多选** ⇒ `Intent.setClipData(...)` **且仍然要** `setData(第一个 uri)`；
 * - 两种都要 `addFlags(FLAG_GRANT_READ_URI_PERMISSION)`。
 *
 * ### 为什么多选时 `setData` 也必须有
 *
 * 部分调用方（含若干系统应用与第三方选择器封装库）在 `onActivityResult` 里只读
 * `data.data`，完全不看 `clipData`。只设 clipData 的后果是"用户选了 5 个，
 * 应用只收到 1 个" —— 而且**静默**，不报错。
 *
 * ### 为什么 `FLAG_GRANT_READ_URI_PERMISSION` 必须有
 *
 * 我们的 provider 被 `android:permission="MANAGE_DOCUMENTS"` 保护，**普通应用进不来**。
 * URI grant 是唯一的放行方式（这正是 SAF 的设计：provider 只认"用户亲手选中 +
 * 系统发的 grant"）。少了这个 flag，即使 URI 格式完全正确，调用方一读就是
 * `SecurityException`。
 *
 * ============================================================================
 * ## ClipData 为什么用构造器而不是 `ClipData.newUri(resolver, …)`
 * ============================================================================
 *
 * `newUri` 要用 `ContentResolver.getType(uri)` 去填 `ClipDescription` 的 MIME 数组，
 * 也就是**为了造一个返回值，要先去问自己 provider 要类型**（一次 Binder 往返）。
 * 我们**已经知道**类型（[DocumentMime]，与列表里 `COLUMN_MIME_TYPE` 同源），
 * 没有理由再问一遍。用 `ClipData(label, mimeTypes, item)` 三参构造器直接把它写进去，
 * 于是返回值不依赖任何 resolver 状态。
 */
object PickerResult {

    /** 返回给调用方的结果。 */
    data class Encoded(
        /** 要 `setResult(RESULT_OK, intent)` 的那个 Intent。 */
        val intent: Intent,
        /** 这次一共给了几个 URI（单选也是 1）。 */
        val count: Int,
        /** 给 logcat / 验收用的一句话摘要。 */
        val summary: String,
    )

    /**
     * 把选中的绝对路径编码成结果 Intent。
     *
     * @param root 这些路径所属的根（见 [PickerRoots]）。
     * @param paths 用户选中的绝对路径，**按界面里的顺序**（多选时顺序对用户有意义）。
     * @param authority provider 的 authority（见 [PickerContract.resolveAuthority]）。
     * @return 编码结果；`paths` 里没有一条能编码（全越界 / 空）时返回 `null`
     *   （调用方应当作"没得选"，而不是返回一个空的多选）。
     */
    fun encode(
        root: DocumentRoot,
        paths: List<String>,
        authority: String,
    ): Encoded? {
        val uris = ArrayList<Uri>(paths.size)
        val mimes = ArrayList<String>(paths.size)
        for (path in paths) {
            if (!PickerRoots.readable(root, path, directory = false)) return null
            val documentId = DocumentIds.encode(root, path) ?: return null
            uris.add(DocumentsContract.buildDocumentUri(authority, documentId))
            mimes.add(DocumentMime.of(Paths.name(path)))
        }
        if (uris.isEmpty()) return null
        val intent = Intent()
        // ── 单选 / 多选两种形态都要摆好（见类文档） ──
        // setType 会清空已经设置的 data，必须在一次调用中交付两者。
        intent.setDataAndType(uris.first(), if (uris.size > 1) DocumentMime.MIME_WILDCARD else mimes.first())
        if (uris.size > 1) {
            val clip = ClipData(
                LABEL,
                // MIME 数组：首项跟着 `setData` 那个来，其余逐个填。
                // `ClipDescription` 要求至少一项，且长度与 item 数一致（系统据此
                // 判断"这批结果里有几种类型"）。
                mimes.toTypedArray(),
                ClipData.Item(uris.first()),
            )
            for (index in 1 until uris.size) {
                clip.addItem(ClipData.Item(uris[index]))
            }
            intent.clipData = clip
        }
        // ⚠️ 无论单选多选都要这个 flag：provider 受 MANAGE_DOCUMENTS 保护，
        // 只有 URI grant 能让调用方读进来。见类文档。
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Encoded(
            intent = intent,
            count = uris.size,
            summary = "返回 " + uris.size + " 项，首项 " + paths.first(),
        )
    }

    /** 返回所选目录的树 URI。调用方可以保留只读权限并使用树 URI 访问子项。 */
    fun encodeTree(
        root: DocumentRoot,
        path: String,
        authority: String,
    ): Encoded? {
        if (!PickerRoots.readable(root, path, directory = true)) return null
        val documentId = DocumentIds.encode(root, path) ?: return null
        val intent = Intent()
        intent.setDataAndType(DocumentsContract.buildTreeDocumentUri(authority, documentId), DocumentMime.MIME_TYPE_DIR)
        intent.addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
        )
        return Encoded(
            intent = intent,
            count = 1,
            summary = "返回目录树 " + path,
        )
    }

    /**
     * 取消时用的空 Intent。
     *
     * 契约上取消**不需要** data。这里给一个干净的 `Intent()`、**不带任何 grant flag** ——
     * 给一个带 grant flag 却没有 URI 的 Intent 在部分 ROM 上会被系统当成
     * "授权了空集合"并记一条警告。
     */
    fun cancelled(): Intent = Intent()

    /** `ClipData` 的 label（用户在"最近使用"里看到的那行字）。 */
    const val LABEL: String = "CUFiles 选择结果"
}
