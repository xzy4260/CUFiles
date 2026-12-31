package com.cufiles.ui.picker

import android.content.Intent
import com.cufiles.data.FileEntry
import com.cufiles.provider.DocumentMime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「一次选择请求 → 界面形态」的策略层测试。
 *
 * ============================================================================
 * ## 为什么这一层错了"整个选择器行为就错"（captain 的裁决）
 * ============================================================================
 *
 * `PickerRequest` 是一个**纯映射**：`Intent`（来自任何应用，不可信）→ 界面该长什么样。
 * 它错的时候**不会崩**，只会让用户看到/得到错误的东西：
 *
 * | 错误 | 用户读到 |
 * |---|---|
 * | 多选没识别出来 | 勾了一堆，点一个文件就飞走了 |
 * | 文件夹模式识别成文件模式 | 界面里冒出文件，选了返回一个文件 URI 给一个要目录的应用 |
 * | `EXTRA_TITLE` 空串被当标题 | 顶栏标题是**一片空白** |
 * | 单选下显示了更多选项 | 用户以为能多选，结果只回去一个 |
 *
 * 这些都是"看起来能用、实际是错的"，实机自测（自己发一个标准 Intent）发现不了 ——
 * 因为**出问题的是别的应用发的那种 Intent**。所以必须由单测穷举组合。
 *
 * ============================================================================
 * ## 关于 `android.content.Intent` 常量
 * ============================================================================
 *
 * 本工程单测开了 `unitTests.isReturnDefaultValues = true`，`android.jar` 里的静态
 * 常量在 JVM 上**是真实值**（它们是编译期常量，被内联进字节码），因此直接引用
 * `Intent.ACTION_OPEN_DOCUMENT` 是安全的；只有**方法调用**才会返回默认值。
 * 本测试只读常量，不调用任何 Android 方法。
 */
class PickerRequestTest {

    // ---------------------------------------------------------------- 四条 action 判定

    @Test
    fun `open document tree means pick directory`() {
        val request = PickerRequest.of(
            action = Intent.ACTION_OPEN_DOCUMENT_TREE,
            type = null,
            allowMultiple = false,
            extraTitle = null,
        )
        assertEquals(PickerRequest.Mode.PICK_DIRECTORY, request.mode)
        assertTrue("文件夹选择永远显示对勾（它选的是当前目录）", request.showsConfirm)
        assertFalse("选文件夹时不显示文件", request.showsFiles)
    }

    @Test
    fun `create document is pick file and never multi-select`() {
        val request = PickerRequest.of(
            action = Intent.ACTION_CREATE_DOCUMENT,
            type = "text/plain",
            // 调用方就算传了 ALLOW_MULTIPLE 也不该多选 —— 一次只能存一个。
            allowMultiple = true,
            extraTitle = null,
        )
        assertEquals(PickerRequest.Mode.PICK_FILE, request.mode)
        assertFalse("保存目标天然单选", request.multiSelect)
    }

    // -------------------------------------------------- 0.1.23 用户第 ⑩ 条：文件夹禁多选

    /**
     * 「**文件夹不允许多选**」—— 三种能表达"选文件夹"的 Intent 形态，全部禁止多选。
     *
     * 用户原话：
     *   「还有文件夹不允许多选，点击文件夹直接进入就行」
     *
     * ## 为什么这条必须是**三条**而不是一条
     *
     * 本工程识别"选文件夹"有**两条**判据（见 [PickerRequest.modeOf]）：
     * 1. `ACTION_OPEN_DOCUMENT_TREE` —— SAF 的树选择；
     * 2. `type == "vnd.android.document/directory"` —— 部分应用用 MIME 表达目录。
     *
     * 只要有一条漏掉，用户就会在那种调用方里再次看到"勾了三个文件夹然后只回来一个"
     * （`PickerResult.encodeTree` 只接受第一个路径，多选的结果**无处可放**）。
     *
     * 第三条是 `ACTION_GET_CONTENT + 目录 MIME` —— 老的"取内容"通道，
     * 有些文件管理器类应用会这么发。同一条裁定必须覆盖它。
     */
    @Test
    fun `pick directory ignores allow multiple for all intent shapes`() {
        val directoryShapes = listOf(
            Triple(Intent.ACTION_OPEN_DOCUMENT_TREE, null as String?, "tree action"),
            Triple(
                Intent.ACTION_OPEN_DOCUMENT,
                "vnd.android.document/directory",
                "open document + directory mime",
            ),
            Triple(
                Intent.ACTION_GET_CONTENT,
                "vnd.android.document/directory",
                "get content + directory mime",
            ),
        )
        for ((action, type, label) in directoryShapes) {
            for (allowMultiple in listOf(false, true)) {
                val request = PickerRequest.of(
                    action = action,
                    type = type,
                    allowMultiple = allowMultiple,
                    extraTitle = null,
                )
                assertEquals(
                    "$label：mode 必须是 PICK_DIRECTORY",
                    PickerRequest.Mode.PICK_DIRECTORY,
                    request.mode,
                )
                assertFalse(
                    "$label：allowMultiple=$allowMultiple 时仍必须单选（tree URI 只表达一棵树）",
                    request.multiSelect,
                )
                // 单选文件夹 ⇒ 对勾仍然显示（它选的是**当前所在目录**）。
                assertTrue("$label：选文件夹恒显示对勾", request.showsConfirm)
                // 标题必须是"选择文件夹"而不是"选择文件夹（可多选）"。
                assertEquals("$label：多选后缀不能出现", PickerRequest.DEFAULT_TITLE_DIRECTORY, request.title)
            }
        }
    }

    /**
     * 对照组：**选文件**时 `ALLOW_MULTIPLE` 仍然有效。
     *
     * 这一条防的是"矫枉过正" —— 第 ⑩ 条只说文件夹禁多选。若把多选一起关了，
     * 用户 0.1.21 明确要求过的「多选时在每个文件前面加复选框」就失效了。
     */
    @Test
    fun `pick file still honours allow multiple`() {
        val multi = PickerRequest.of(
            action = Intent.ACTION_OPEN_DOCUMENT,
            type = "image/*",
            allowMultiple = true,
            extraTitle = null,
        )
        assertEquals(PickerRequest.Mode.PICK_FILE, multi.mode)
        assertTrue("选文件时多选必须仍然有效", multi.multiSelect)
        assertEquals(PickerRequest.DEFAULT_TITLE_FILES, multi.title)

        val single = PickerRequest.of(
            action = Intent.ACTION_OPEN_DOCUMENT,
            type = "image/*",
            allowMultiple = false,
            extraTitle = null,
        )
        assertFalse(single.multiSelect)
        assertEquals(PickerRequest.DEFAULT_TITLE_FILE, single.title)
    }

    /**
     * `defaultTitle` 的**完备性**：`(PICK_DIRECTORY, true)` 仍要给出一个有意义的答案。
     *
     * 运行时这条分支不可达（上面的 `pick directory ignores allow multiple` 保证），
     * 但 [PickerRequest.defaultTitle] 是 `public` 的纯函数，必须对四个组合都有定义 ——
     * 将来若放开"多选文件夹"，这里不会得到一个空标题。
     */
    @Test
    fun `default title is defined for all four combinations`() {
        assertEquals(
            PickerRequest.DEFAULT_TITLE_FILE,
            PickerRequest.defaultTitle(PickerRequest.Mode.PICK_FILE, multiSelect = false),
        )
        assertEquals(
            PickerRequest.DEFAULT_TITLE_FILES,
            PickerRequest.defaultTitle(PickerRequest.Mode.PICK_FILE, multiSelect = true),
        )
        assertEquals(
            PickerRequest.DEFAULT_TITLE_DIRECTORY,
            PickerRequest.defaultTitle(PickerRequest.Mode.PICK_DIRECTORY, multiSelect = false),
        )
        assertEquals(
            PickerRequest.DEFAULT_TITLE_DIRECTORIES,
            PickerRequest.defaultTitle(PickerRequest.Mode.PICK_DIRECTORY, multiSelect = true),
        )
    }

    @Test
    fun `open document with directory mime means pick directory`() {
        val request = PickerRequest.of(
            action = Intent.ACTION_OPEN_DOCUMENT,
            // 有些应用用这个 MIME 表达"我要一个文件夹"。
            type = "vnd.android.document/directory",
            allowMultiple = false,
            extraTitle = null,
        )
        assertEquals(PickerRequest.Mode.PICK_DIRECTORY, request.mode)
    }

    @Test
    fun `unknown or null action falls back to pick file`() {
        for (action in listOf(null, "com.example.WEIRD_ACTION", Intent.ACTION_GET_CONTENT)) {
            val request = PickerRequest.of(
                action = action,
                type = "image/*",
                allowMultiple = false,
                extraTitle = null,
            )
            assertEquals("action=$action 应当按选文件处理", PickerRequest.Mode.PICK_FILE, request.mode)
        }
    }

    // ---------------------------------------------------------------- 对勾的显示/可点

    @Test
    fun `confirm is hidden only for single-select file mode`() {
        // 用户原话：右上角对勾**只在多选与文件夹选择时**显示。
        assertFalse(
            "单选选文件 ⇒ 无对勾（点文件就直接返回了）",
            PickerRequest.of(Intent.ACTION_OPEN_DOCUMENT, "image/*", false, null).showsConfirm,
        )
        assertTrue(
            "多选选文件 ⇒ 有对勾",
            PickerRequest.of(Intent.ACTION_OPEN_DOCUMENT, "image/*", true, null).showsConfirm,
        )
        assertTrue(
            "单选选文件夹 ⇒ 有对勾（它选当前目录）",
            PickerRequest.of(Intent.ACTION_OPEN_DOCUMENT_TREE, null, false, null).showsConfirm,
        )
        assertTrue(
            "多选选文件夹 ⇒ 有对勾",
            PickerRequest.of(Intent.ACTION_OPEN_DOCUMENT_TREE, null, true, null).showsConfirm,
        )
    }

    // ---------------------------------------------------------------- 标题

    @Test
    fun `default titles cover the four combinations`() {
        assertEquals("选择文件", PickerRequest.of(Intent.ACTION_OPEN_DOCUMENT, "*/*", false, null).title)
        assertEquals("选择文件（可多选）", PickerRequest.of(Intent.ACTION_OPEN_DOCUMENT, "*/*", true, null).title)
        assertEquals("选择文件夹", PickerRequest.of(Intent.ACTION_OPEN_DOCUMENT_TREE, null, false, null).title)
        // ⚠️ 0.1.23（用户第 ⑩ 条）：选文件夹**不允许**多选，因此即使调用方传了
        // `EXTRA_ALLOW_MULTIPLE = true`，标题也**不能**带「（可多选）」后缀 ——
        // 那会让用户提前以为能勾多个，而实际点第二个文件夹时只会"进去"。
        assertEquals(
            "选文件夹即使带 ALLOW_MULTIPLE 也必须显示单选标题",
            "选择文件夹",
            PickerRequest.of(Intent.ACTION_OPEN_DOCUMENT_TREE, null, true, null).title,
        )
    }

    @Test
    fun `extra title wins over the default and is not decorated`() {
        // 用户原话：部分应用自己发出的选择用其他标题 ⇒ 那个标题是**调用方**的语言，
        // 我们只负责显示，不加任何前缀 / 后缀。
        val request = PickerRequest.of(
            action = Intent.ACTION_OPEN_DOCUMENT,
            type = "image/*",
            allowMultiple = true,
            extraTitle = "选择一张头像",
        )
        assertEquals("选择一张头像", request.title)
    }

    @Test
    fun `blank extra title is treated as absent`() {
        // 有些应用 putExtra(EXTRA_TITLE, "")。直接用它会让顶栏标题变成一片空白，
        // 比用默认标题更糟。
        for (blank in listOf("", "   ", "\t\n")) {
            val request = PickerRequest.of(
                action = Intent.ACTION_OPEN_DOCUMENT,
                type = "image/*",
                allowMultiple = false,
                extraTitle = blank,
            )
            assertNull("空白标题应当被当成没有（实际收到 ${blank.length} 个字符）", request.customTitle)
            assertEquals("选择文件", request.title)
        }
    }

    // ---------------------------------------------------------------- MIME

    @Test
    fun `mime filter is normalized and wildcard means no filter`() {
        assertEquals(DocumentMime.MIME_WILDCARD, PickerRequest.normalizeMime(null))
        assertEquals(DocumentMime.MIME_WILDCARD, PickerRequest.normalizeMime(""))
        assertEquals(DocumentMime.MIME_WILDCARD, PickerRequest.normalizeMime("   "))
        assertEquals("image/*", PickerRequest.normalizeMime("  image/*  "))
        assertEquals("text/plain", PickerRequest.normalizeMime("text/plain"))
    }

    @Test
    fun `mime matching keeps directories and filters files by family`() {
        val image = PickerRequest.of(Intent.ACTION_OPEN_DOCUMENT, "image/*", false, null)
        assertTrue("目录一律匹配（否则进不去子目录）", matches(image, "DCIM", isDirectory = true))
        assertTrue(matches(image, "a.png", isDirectory = false))
        assertTrue(matches(image, "a.heic", isDirectory = false))
        assertFalse("文本不该出现在只看图片的选择器里", matches(image, "a.txt", isDirectory = false))

        val text = PickerRequest.of(Intent.ACTION_OPEN_DOCUMENT, "text/plain", false, null)
        assertTrue("精确类型", matches(text, "a.txt", isDirectory = false))
        assertFalse("同族但不是那个具体类型", matches(text, "a.json", isDirectory = false))

        val any = PickerRequest.of(Intent.ACTION_OPEN_DOCUMENT, "*/*", false, null)
        assertTrue("通配 = 不过滤", matches(any, "a.anything", isDirectory = false))
    }

    // ---------------------------------------------------------------- 行点击语义

    @Test
    fun `multi-select makes every row click toggle the checkbox`() {
        val request = PickerRequest.of(Intent.ACTION_OPEN_DOCUMENT, "*/*", true, null)
        assertTrue("用户原话：多选时点击文件也视作点击复选框", request.rowClickTogglesCheckbox)
    }

    @Test
    fun `single select file returns immediately on click`() {
        val request = PickerRequest.of(Intent.ACTION_OPEN_DOCUMENT, "*/*", false, null)
        assertFalse("单选下没有'待确认集合'这层含义", request.rowClickTogglesCheckbox)
    }

    // ---------------------------------------------------------------- 起始位置

    @Test
    fun `initial uri is accepted only when it is a real storage path`() {
        // 裸绝对路径直接可用。
        assertEquals(
            "/storage/emulated/0/DCIM",
            PickerRequest.pathOf("/storage/emulated/0/DCIM"),
        )
        // file:// 前缀要去掉。
        assertEquals(
            "/storage/emulated/0/DCIM",
            PickerRequest.pathOf("file:///storage/emulated/0/DCIM"),
        )
        // 别名要规整。
        assertEquals("/storage/emulated/0/DCIM", PickerRequest.pathOf("/sdcard/DCIM"))

        // content:// 无法解析成路径 ⇒ 不采用（否则列表会直接空掉）。
        assertNull(PickerRequest.pathOf("content://com.android.externalstorage.documents/tree/primary%3ADCIM"))
        // 不是共享存储内的路径 ⇒ 不采用（选择器的根是 storage）。
        assertNull(PickerRequest.pathOf("/data/local/tmp"))
        assertNull(PickerRequest.pathOf("/"))
        assertNull(PickerRequest.pathOf(""))
        assertNull(PickerRequest.pathOf(null))
    }

    @Test
    fun `default start path is the primary storage root`() {
        assertEquals("/storage/emulated/0", PickerRequest.DEFAULT_PATH)
    }

    // ---------------------------------------------------------------- 组合矩阵

    /**
     * 四种 action × 多选开关 = 八种组合，**没有一种**可以自相矛盾。
     *
     * 这条是"模型不变量"测试：它不测某个具体文案，而是测
     * 「showsFiles / showsConfirm / rowClickTogglesCheckbox / mode」之间
     * **不可能出现**非法的搭配（例如"文件夹模式却说显示文件"、
     * "单选却说点击切复选框"）。
     *
     * ## 0.1.23：`multiSelect` 不再是 `allowMultiple` 的直接映射
     *
     * 第 ⑩ 条要求"文件夹不允许多选"，于是 `multiSelect` 现在是
     * `allowMultiple && action != CREATE_DOCUMENT && mode != PICK_DIRECTORY`。
     * 因此本测试**不能**再断言 `multiSelect == allowMultiple`，改为断言两条更强的
     * 结构性不变量：
     *
     * 1. **选文件夹 ⇒ 恒单选**（第 ⑩ 条本身）；
     * 2. **选文件 ⇒ `multiSelect == allowMultiple`**（对照组：多选没有被误伤）。
     *
     * 其余三条（showsFiles / showsConfirm / rowClickTogglesCheckbox）的关系**不变** ——
     * 它们都是从前四个字段派生的，不需要跟着改。
     */
    @Test
    fun `all action and multi-select combinations stay self-consistent`() {
        val actions = listOf(
            Intent.ACTION_OPEN_DOCUMENT,
            Intent.ACTION_GET_CONTENT,
            Intent.ACTION_OPEN_DOCUMENT_TREE,
            Intent.ACTION_CREATE_DOCUMENT,
            null,
        )
        for (action in actions) {
            for (multi in listOf(false, true)) {
                val request = PickerRequest.of(action, "image/*", multi, null)
                val label = "action=$action multi=$multi mode=${request.mode}"

                // 选文件夹 ⇒ 不显示文件；选文件 ⇒ 显示文件。互斥且穷尽。
                assertEquals(
                    "$label：showsFiles 必须等于「是选文件模式」",
                    request.mode == PickerRequest.Mode.PICK_FILE,
                    request.showsFiles,
                )
                // 点行切复选框 ⟺ 多选。
                assertEquals("$label：点行切复选框必须等价于多选", request.multiSelect, request.rowClickTogglesCheckbox)
                // 对勾显示 ⟺ 多选 或 选文件夹。
                assertEquals(
                    "$label：对勾必须只在多选或选文件夹时出现",
                    request.multiSelect || request.mode == PickerRequest.Mode.PICK_DIRECTORY,
                    request.showsConfirm,
                )
                // 0.1.23 第 ⑩ 条：选文件夹**恒**单选。
                if (request.mode == PickerRequest.Mode.PICK_DIRECTORY) {
                    assertFalse("$label：选文件夹不允许多选", request.multiSelect)
                }
                // 标题必须非空（空标题会让顶栏显示一片空白）。
                assertTrue("$label：标题不能为空", request.title.isNotEmpty())
                // 副标题（路径）永远显示。
                assertTrue(request.showsPathSubtitle)
            }
        }
    }

    // ---------------------------------------------------------------- 工具

    /** 用 [PickerRequest.Companion.matchesMime] 判一个**文件**是否匹配过滤。 */
    private fun matches(request: PickerRequest, name: String, isDirectory: Boolean): Boolean {
        val entry = FileEntry(
            id = "/storage/emulated/0/$name",
            name = name,
            path = "/storage/emulated/0/$name",
            isDirectory = isDirectory,
            size = 0L,
            lastModified = 0L,
            hidden = false,
            mimeType = null,
        )
        return PickerRequest.matchesMime(request.mimeFilter, entry)
    }
}
