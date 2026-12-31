package com.cufiles.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `documentId` 编解码与**越界校验**测试。
 *
 * ============================================================================
 * ## 为什么这个测试类是最重要的一个（captain 的裁决）
 * ============================================================================
 *
 * `DocumentIds` 的错误有一个共同特征：**静默**。
 *
 * | 错误 | 表现 | 会不会报错 |
 * |---|---|---|
 * | 前缀比较没带分隔符（`startsWith("/storage/emulated/0")`） | 兄弟路径 `/storage/emulated/0X` 被判成"在根内"，**越界访问** | ❌ 不报 |
 * | `..` 没被拦住 | 一个 `primary:../../../data/system` 就能读到根外 | ❌ 不报 |
 * | 根 id 不在列表里却照旧解码 | 别的应用编一个 id，我们把它当真的 | ❌ 不报 |
 * | 相对路径带前导 `/`（`primary:/DCIM`） | 同一个目录有**两个 id**，系统把它们当两个文档 | ❌ 不报 |
 *
 * 这四条**都不会抛异常、不会进 logcat**，只会在某个调用方读文件时给出
 * 一个**错的**结果（读到错误的文件 / 读不到 / 越权）。所以必须由单测钉死。
 *
 * 其余五个类（`DocumentRoots` / `DocumentMime` / `SafCursors` / `PickerRequest` /
 * `PickerState`）的错误会在实机上立刻暴露（枚举不到根、MIME 不对、状态机不响应），
 * 因此优先级低于本类 —— 见 `docs/T2-FILE-PICKER.md` §13。
 */
class DocumentIdsTest {

    /** 一个典型的根：与 `res/xml/documents_provider.xml` 里的 primary 一致。 */
    private val primary = DocumentRoot(
        id = "primary",
        path = "/storage/emulated/0",
        title = "内部存储",
        summary = null,
        icon = null,
    )

    private val roots = listOf(primary)

    @Test fun `tree path starts at the chosen parent and never includes its ancestors`() {
        val child = DocumentIds.resolve("primary:Download/A/B/file.txt", roots)!!
        assertEquals(listOf("primary:Download/A", "primary:Download/A/B", "primary:Download/A/B/file.txt"),
            DocumentIds.pathFrom("primary:Download/A", child))
        assertEquals(listOf("primary:Download/A/B/file.txt"), DocumentIds.pathFrom("primary:Download/A/B/file.txt", child))
        assertNull(DocumentIds.pathFrom("primary:Download/AB", child))
        assertNull(DocumentIds.pathFrom("sdcard:Download/A", child))
        assertEquals("primary:", DocumentIds.pathFrom(null, child)!!.first())
    }

    // ---------------------------------------------------------------- 编码

    @Test
    fun `encode puts root id then relative path without a leading slash`() {
        assertEquals("primary:", DocumentIds.encode(primary, "/storage/emulated/0"))
        assertEquals("primary:DCIM", DocumentIds.encode(primary, "/storage/emulated/0/DCIM"))
        assertEquals(
            "primary:DCIM/Camera",
            DocumentIds.encode(primary, "/storage/emulated/0/DCIM/Camera"),
        )
    }

    @Test
    fun `encode normalizes the path before encoding`() {
        // 多余的 `/`、`.`、`..`、以及 `/sdcard` 别名都要先被 Paths.normalize 吃掉。
        assertEquals(
            "primary:DCIM",
            DocumentIds.encode(primary, "/storage/emulated/0//./DCIM/"),
        )
        assertEquals(
            "primary:Download",
            DocumentIds.encode(primary, "/sdcard/Download"),
        )
    }

    @Test
    fun `encode rejects paths outside the root`() {
        assertNull("根之外", DocumentIds.encode(primary, "/storage/emulated"))
        assertNull("/ 不在根内", DocumentIds.encode(primary, "/"))
        assertNull("/data 不在根内", DocumentIds.encode(primary, "/data/system"))
        // 别名 /storage/self/primary 会被规整成 /storage/emulated/0，因此在根内。
        assertEquals("primary:", DocumentIds.encode(primary, "/storage/self/primary"))
    }

    /**
     * **前缀兄弟**：`/storage/emulated/0X` 与根**前缀相同**，但它不是根的一部分。
     *
     * 这是文件管理器类应用最经典的一处越界。裸 `startsWith(root)` 会把它判成"在根内"。
     * `relativeTo` 用 `== root` 或 `startsWith(root + "/")` 两条判定，中间不允许别的字符。
     */
    @Test
    fun `sibling path sharing the root prefix is not inside the root`() {
        assertNull(
            "0X 不是 0 的子目录",
            DocumentIds.relativeTo(primary, "/storage/emulated/0X"),
        )
        assertNull(
            "0X 下的目录同样不在根内",
            DocumentIds.relativeTo(primary, "/storage/emulated/0X/secret"),
        )
        assertNull(DocumentIds.encode(primary, "/storage/emulated/0X/secret"))
        // 对照：真正的子目录是在根内的。
        assertEquals("DCIM", DocumentIds.relativeTo(primary, "/storage/emulated/0/DCIM"))
    }

    // ---------------------------------------------------------------- 解码

    @Test
    fun `resolve round-trips through encode`() {
        for (path in listOf(
            "/storage/emulated/0",
            "/storage/emulated/0/DCIM",
            "/storage/emulated/0/DCIM/Camera",
            "/storage/emulated/0/a/b/c/d/e/f/deep.jpg",
        )) {
            val id = DocumentIds.encode(primary, path)!!
            val resolved = DocumentIds.resolve(id, roots)
            assertNotNull("应当能解回：$id", resolved)
            assertEquals(path, resolved!!.absolute)
        }
    }

    @Test
    fun `resolve marks the root itself and gives it the root title`() {
        val resolved = DocumentIds.resolve("primary:", roots)!!
        assertTrue(resolved.isRoot)
        assertEquals("", resolved.relative)
        assertEquals("/storage/emulated/0", resolved.absolute)
        assertEquals("根本身显示根的标题", "内部存储", resolved.displayName)
        assertNull("根没有父（SAF 契约）", resolved.parentDocumentId())
    }

    @Test
    fun `resolve rejects ids without a separator or with an unknown root`() {
        assertNull("没有分隔符", DocumentIds.resolve("primary", roots))
        assertNull("空串", DocumentIds.resolve("", roots))
        assertNull("根 id 不存在", DocumentIds.resolve("secondary:DCIM", roots))
        assertNull("根 id 大小写不同也不行", DocumentIds.resolve("PRIMARY:DCIM", roots))
    }

    /**
     * **越界防线**：别的应用可以编任意 documentId 传进来（`content://` 是公开的），
     * 所以"解码之后仍在根内"必须是**结构性**成立的，而不是靠调用方自觉。
     */
    @Test
    fun `resolve rejects dot-dot escapes`() {
        // 一层层往上爬：无论如何都不许走出根。
        assertNull("爬到 /storage/emulated", DocumentIds.resolve("primary:..", roots))
        assertNull("爬到 /storage", DocumentIds.resolve("primary:../..", roots))
        assertNull("爬到 /", DocumentIds.resolve("primary:../../..", roots))
        assertNull(
            "目标是 /data/system",
            DocumentIds.resolve("primary:../../../data/system", roots),
        )
        // 先下去再爬回来：`..` 只在根内被吃掉，**不许**穿出根。
        val escaped = DocumentIds.resolve("primary:DCIM/../../data", roots)
        assertNull("DCIM/../../data 应被拒绝", escaped)
    }

    /**
     * `primary:/DCIM`（相对部分带前导斜杠）与 `primary:DCIM` **必须解出同一个目录**。
     *
     * 若两者都合法，同一个目录就有两个 id —— `DocumentsContract` 会把它们当成两个
     * 文档，于是"最近使用"里同一目录出现两次、系统缓存两份元数据。
     * 本实现让**带前导斜杠的那个也被解成同一个绝对路径**（`Paths.join` 会规整掉多余 `/`），
     * 因此两者得到的 `Resolved` 相等，不会出现两个身份。
     */
    @Test
    fun `leading slash in the relative part does not create a second identity`() {
        val a = DocumentIds.resolve("primary:DCIM", roots)!!
        val b = DocumentIds.resolve("primary:/DCIM", roots)!!
        assertEquals(a.absolute, b.absolute)
        assertEquals(a.relative, b.relative)
        assertEquals(
            "编码之后必须回到同一个规范形态",
            DocumentIds.encode(primary, b.absolute),
            DocumentIds.encode(primary, a.absolute),
        )
    }

    @Test
    fun `parent document id walks up and stops at the root`() {
        val camera = DocumentIds.resolve("primary:DCIM/Camera", roots)!!
        assertEquals("primary:DCIM", camera.parentDocumentId())

        val dcim = DocumentIds.resolve("primary:DCIM", roots)!!
        assertEquals("primary:", dcim.parentDocumentId())

        // 根之上没有父 —— 返回 null，而不是编一个越界的 id。
        assertNull(DocumentIds.resolve("primary:", roots)!!.parentDocumentId())
    }

    @Test
    fun `display name uses the last path segment`() {
        assertEquals("Camera", DocumentIds.resolve("primary:DCIM/Camera", roots)!!.displayName)
        assertEquals("a.jpg", DocumentIds.resolve("primary:Photos/a.jpg", roots)!!.displayName)
    }

    // ---------------------------------------------------------------- 子文档

    @Test
    fun `child document id matches what listing would produce`() {
        val root = DocumentIds.resolve("primary:", roots)!!
        val dcim = DocumentIds.resolve("primary:DCIM", roots)!!
        // 创建时用 child(parent, name)，列表时用 encode(root, absolute) —— 两者必须逐字节相同，
        // 否则系统会把刚创建的东西再显示成一条新的。
        assertEquals(
            DocumentIds.encode(primary, "/storage/emulated/0/NewFolder"),
            DocumentIds.child(root, "NewFolder"),
        )
        assertEquals(
            DocumentIds.encode(primary, "/storage/emulated/0/DCIM/NewFolder"),
            DocumentIds.child(dcim, "NewFolder"),
        )
    }

    @Test
    fun `child document id rejects names that escape the root`() {
        val root = DocumentIds.resolve("primary:", roots)!!
        assertNull("'..' 会指向根之上", DocumentIds.child(root, ".."))
        assertNull("'../../data' 越界", DocumentIds.child(root, "../../data"))
        assertNull("带斜杠的名字等于一条路径", DocumentIds.child(root, "/etc/passwd"))
        // 正常名字照常工作（含空格与中文）。
        assertNotNull(DocumentIds.child(root, "我的 文件.txt"))
    }

    // ---------------------------------------------------------------- 根 id 合法性

    @Test
    fun `root id charset is restricted`() {
        assertTrue(DocumentIds.relativeTo(primary, "/storage/emulated/0") != null)
        assertTrue(DocumentRoots.isValidRootId("primary"))
        assertTrue(DocumentRoots.isValidRootId("sd_card_2"))
        assertFalse("不允许大写", DocumentRoots.isValidRootId("Primary"))
        assertFalse("不允许连字符", DocumentRoots.isValidRootId("sd-card"))
        assertFalse("不允许冒号（它是 documentId 分隔符）", DocumentRoots.isValidRootId("a:b"))
        assertFalse(DocumentRoots.isValidRootId(""))
    }

    /**
     * 分隔符是 `:` —— 而 Linux 文件名里**可以**出现 `:`。
     * 因此解码时只按**第一个** `:` 切分，后面的全部属于相对路径。
     */
    @Test
    fun `colon inside a file name is kept in the relative part`() {
        val id = DocumentIds.encode(primary, "/storage/emulated/0/12:30:45.mp4")!!
        assertEquals("primary:12:30:45.mp4", id)
        val resolved = DocumentIds.resolve(id, roots)!!
        assertEquals("12:30:45.mp4", resolved.relative)
        assertEquals("/storage/emulated/0/12:30:45.mp4", resolved.absolute)
    }
}
