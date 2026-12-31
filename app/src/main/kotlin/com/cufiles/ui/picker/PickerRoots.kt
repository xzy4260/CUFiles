package com.cufiles.ui.picker

import android.content.Context
import com.cufiles.R
import com.cufiles.core.FileLocation
import com.cufiles.core.Paths
import com.cufiles.provider.DocumentIds
import com.cufiles.provider.DocumentRoot
import com.cufiles.provider.DocumentRootsResource
import java.io.File
import java.net.URI
import java.net.URLDecoder

/**
 * 选择器浏览的是**哪一个根** —— 与 provider 用**同一份** `res/xml/documents_provider.xml`。
 *
 * ============================================================================
 * ## 为什么必须同源
 * ============================================================================
 *
 * 界面里用户点的那一行，最后要变成一个 `content://com.cufiles.documents/document/<id>`
 * 交给调用方（见 [PickerResult]）。而那个 id 是 `DocumentIds.encode(root, path)` 算出来的 ——
 * **`root` 必须与 provider 内部用的那个 `DocumentRoot` 逐字段相同**。
 *
 * 如果界面自己另外写一份"根路径"，一旦两者不一致（改了一处忘了另一处），后果是：
 * 界面照常工作、URI 也照常构造出来，但调用方 `openInputStream` 时 provider 那边
 * `DocumentIds.resolve` 找不到那个根 ⇒ `FileNotFoundException`。
 * **这是一个只在"跨应用"时才暴露的故障**，实机自测（同一个 app 里选、自己读）根本发现不了。
 *
 * 所以这里走**同一个函数**（[DocumentRootsResource.roots]），与
 * `CuFilesDocumentsProvider.loadRoots()` 是同一句调用 —— 不是"两份长得像的代码"，
 * 而是**字面上同一次解析**。
 *
 * ⚠️ 也正因为同源，`res/xml` 那个"必须用 XmlPullParser 读"的坑这里一并避开了
 * （见 [DocumentRootsResource] 的类文档）。
 *
 * ============================================================================
 * ## 为什么不支持网络存储 / 多卷
 * ============================================================================
 *
 * 用户的需求是「可在安卓原生文件选择那选 CUFiles」—— 那说的是设备存储。
 * 网络存储（FTP/SMB/…）是 CUFiles 自己的功能，把它塞进 SAF 有两个硬问题：
 * 1. `openDocument` 要把整条协议栈塞进 provider（Binder 线程里同步拉流）；
 * 2. 网络盘在系统选择器里会变成"一个随时可能连不上的根"，用户点进去报错的概率极高。
 *
 * 因此**只导出设备存储**（见 `docs/T2-FILE-PICKER.md` §5「明确不做的」）。
 * 多卷（可移动 SD）同理：`documentreport.xml` 里只声明了 `primary`，
 * 加卷要先有一条可靠的"卷是否存在"的探测 —— 那是 provider 的事，
 * 不是选择器界面的事。
 */
object PickerRoots {
    /** 仅把本应用及系统共享存储的目录 ID 还原成本地路径。 */
    internal fun initialLocation(raw: String?, authority: String, roots: List<DocumentRoot>): String? {
        if (raw == null || raw.startsWith('/')) return raw
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (uri.scheme == "file" && uri.authority.isNullOrEmpty()) return uri.path
        if (uri.scheme != "content" || uri.authority !in setOf(authority, "com.android.externalstorage.documents")) return null
        val parts = uri.rawPath?.trim('/')?.split('/') ?: return null
        if (parts.size !in listOf(2, 4) || parts[0] !in listOf("tree", "document")) return null
        if (parts.size == 4 && (parts[0] != "tree" || parts[2] != "document")) return null
        val id = URLDecoder.decode(parts.last().replace("+", "%2B"), "UTF-8")
        return DocumentIds.resolve(id, roots)?.absolute
    }

    internal fun readable(root: DocumentRoot, path: String, directory: Boolean): Boolean = runCatching {
        val file = File(path)
        DocumentIds.relativeTo(root, file.canonicalPath) != null && file.canRead() &&
            if (directory) file.isDirectory && file.list() != null else file.isFile
    }.getOrDefault(false)

    internal fun writableDirectory(root: DocumentRoot, path: String): File? = runCatching {
        File(path).canonicalFile.takeIf {
            it.path == path && DocumentIds.relativeTo(root, it.path) != null && it.isDirectory && it.canRead() && it.canWrite()
        }
    }.getOrNull()

    /**
     * 读出根列表（与 provider 同源）。
     *
     * @return 解析出的根；资源读不到时返回**空列表**（调用方据此显示"无法访问存储"，
     *   而不是编一个默认根 —— 编出来的根会让返回的 URI 解析不了）。
     */
    fun load(context: Context): List<DocumentRoot> =
        DocumentRootsResource.roots(context.resources, R.xml.documents_provider)

    /**
     * 选择器实际使用的那个根：**第一个**。
     *
     * 目前 `documents_provider.xml` 只声明了一个（内部存储）。将来有多卷时，
     * 这里要变成"侧栏式根切换"—— 那是一个真实的功能增量（需要 UI + 状态），
     * 不是改一行能了事。`docs/T2-FILE-PICKER.md` §5 记了这条边界。
     */
    fun primary(roots: List<DocumentRoot>): DocumentRoot? = roots.firstOrNull()

    /**
     * 把一个绝对路径落进某个根。
     *
     * @return 该路径所属的根；不在任何根内时返回 `null`（调用方不该显示这条路径）。
     */
    fun rootOf(roots: List<DocumentRoot>, absolutePath: String): DocumentRoot? =
        roots.firstOrNull { DocumentIds.relativeTo(it, absolutePath) != null }

    /**
     * 起始位置的**绝对路径**：请求给的、能落进某个根的就用，否则用根的路径。
     *
     * 为什么要求"能落进某个根"：请求里的 `initialPath` 来自**别的应用**的
     * `EXTRA_INITIAL_URI`（见 [PickerRequest.pathOf]，那里已经过滤过一次），
     * 但仍然可能是 `/storage/emulated/10/...`（第二用户 / SD 卡）这类我们没导出的卷。
     * 落到那里会让列表立刻报"无法读取"，而用户莫名其妙 —— 回落到根更诚实。
     */
    fun startPath(roots: List<DocumentRoot>, requested: String?): String? {
        val root = primary(roots) ?: return null
        val candidate = requested?.takeIf { it.isNotEmpty() } ?: return root.path
        return if (DocumentIds.relativeTo(root, candidate) != null) candidate else root.path
    }

    /**
     * 顶栏下面那行灰色小字要显示的路径。
     *
     * 用户原话：「标题下面显示灰色小字当前路径，**直接显示路径就行，无其他作用**」。
     *
     * 所以这里**不做任何美化**（不加"内部存储/"前缀、不把 `/storage/emulated/0` 缩短成
     * "内部存储"）—— 用户明确说了"直接显示路径"。唯一做的处理是：
     * - 空路径 ⇒ 空串（不显示占位的 `/`）；
     * - 保留**完整**绝对路径（用户可能正是要靠它确认自己在哪一层）。
     */
    fun displayPath(location: FileLocation?): String = when (location) {
        null -> ""
        is FileLocation.LocalPath -> Paths.normalize(location.path)
        is FileLocation.RemotePath -> location.path
        is FileLocation.SafUri -> location.docId
    }
}
