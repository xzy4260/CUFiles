package com.cufiles.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **远端条目 `mimeType` 的守门测试**（0.1.24 t42）。
 *
 * ## 它守的那个验收阻断（用户可见）
 *
 * 验收实测：
 * ```
 * 远端 remote-test.png（5773B）点击：
 *   ✅ staging 成功（cache/open_staging/ 有 5773B）
 *   ✅ chooser 拉起
 *   🔴 chooser 显示「没有应用可执行此操作」
 * 而同一张图在本地 ⇒ chooser 有 Google Photos ⇒ Photos 正确显示
 * ```
 *
 * 根因：`RemoteFileRepository.toFileEntry()` 里 `mimeType = null` **硬编码**
 * ⇒ `ExternalOpenHost` 落到 `application/octet-stream` ⇒ 系统找不到处理程序。
 *
 * ## 影响面（比"外部打开"更广，所以值得一条源码级守门）
 *
 * | # | 影响 |
 * |---|---|
 * | ① | 门槛 9 远端分包 FAIL |
 * | ② | **列表图标**：远端所有文件都显示"文本图标" |
 * | ③ | 将来按 MIME 分流：远端永远走错 |
 *
 * ## ⚠️ 反例验证（本轮硬门槛）
 *
 * 把 `mimeType = if (isDirectory) null else MimeTypes.of(name)` 改回 `mimeType = null`
 * ⇒ 本文件的多条会红。证据见 `docs/T42-REMOTE-MIME.md`。
 */
class RemoteMimeGuardTest {

    private fun sourceFile(relPath: String): File {
        val candidates = listOf(
            File(System.getProperty("user.dir"), "src/main/kotlin/com/cufiles/$relPath"),
            File(System.getProperty("user.dir"), "app/src/main/kotlin/com/cufiles/$relPath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: throw AssertionError(
                "找不到源码 $relPath（user.dir=${System.getProperty("user.dir")}）—— " +
                    "扫描路径失效会让本守门**永远绿**，所以这里必须硬失败",
            )
    }

    private fun remoteRepoSource(): String = sourceFile("data/remote/RemoteFileRepository.kt").readText()

    // ════════════════════════════════════════════════════════════════
    //  ① 源码级：远端不得再硬编码 mimeType = null
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `the remote entry construction never hardcodes a null mimeType`() {
        val source = remoteRepoSource()
        // ⚠️ 只找**代码行**（行首不是 `*` / `//`）—— 因为改动说明的 KDoc 里
        // 会出现 `mimeType = null` 这几个字（"改前这里是…"），那是注释不是代码。
        // **不剥注释**（剥了行号会变，且正则跨行容易误伤），只判行前缀。
        val codeLines = source.lines().withIndex().filter { (_, line) ->
            val trimmed = line.trimStart()
            // ⚠️ 这里**不能**写字面量 "/*" —— 它会在这个 KDoc/字符串里多开一层注释，
            // 导致文件末尾 "Unclosed comment"（我第一版就是这样红的）。
            // ⇒ 用字符判断代替。
            !trimmed.startsWith("*") && !trimmed.startsWith("//") &&
                !(trimmed.length >= 2 && trimmed[0] == '/' && trimmed[1] == '*')
        }.map { (index, line) -> (index + 1) to line }

        val offending = codeLines.filter { (_, line) ->
            line.contains("mimeType = null")
        }
        assertTrue(
            buildString {
                appendLine("远端**不得**再把 `mimeType` 硬编码成 null（那会让所有远端文件都变成")
                appendLine("`application/octet-stream` ⇒ chooser 无处理程序 + 列表图标全错）。")
                appendLine()
                appendLine("命中位置：")
                offending.forEach { (lineNo, line) -> appendLine("  :${lineNo}  ${line.trim()}") }
                appendLine()
                appendLine("正确写法（与本地 `NativeFileRepository` 同口径）：")
                appendLine("  mimeType = if (isDirectory) null else MimeTypes.of(name)")
            },
            offending.isEmpty(),
        )
    }

    @Test
    fun `the remote entry construction calls MimeTypes_of`() {
        val source = remoteRepoSource()
        assertTrue(
            "远端 FileEntry 构造**必须**调 `MimeTypes.of(...)` —— 否则远端 MIME 永远是 null，" +
                "chooser 拿不到处理程序（验收阻断）",
            source.contains("MimeTypes.of("),
        )
        assertTrue(
            "且必须 `import com.cufiles.data.MimeTypes`（否则编译不过 —— 但值得单独钉住，" +
                "因为有人可能改成全限定名后忘了语义）",
            source.contains("import com.cufiles.data.MimeTypes"),
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  ② 语义级：目录仍为 null（不能"顺手"给目录编 MIME）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `a directory keeps a null mimeType`() {
        // 源码级判据：那一行必须是 `if (isDirectory) null else ...` 的形态，
        // **不能**无条件 `MimeTypes.of(name)`（目录名带扩展名时会给目录编出 MIME）。
        val source = remoteRepoSource()
        val line = source.lines().firstOrNull { it.contains("MimeTypes.of(") }
        assertNotNull("应当能找到 MimeTypes.of( 那一行", line)
        assertTrue(
            "MIME 必须**按目录与否分流**（目录恒 null —— 与本地同口径）：${line!!.trim()}",
            line.contains("isDirectory") && line.contains("null"),
        )
    }

    @Test
    fun `remote and local use the same judgement`() {
        // 跨文件一致性：本地用 `if (stat.isDirectory) null else MimeTypes.of(displayName)`，
        // 远端用 `if (isDirectory) null else MimeTypes.of(name)` —— **两者必须是同一套判据**，
        // 否则"同一张图在本地能开、在远端开不了"会再次出现（正是本缺陷的形态）。
        val local = sourceFile("data/NativeFileRepository.kt").readText()
        val remote = remoteRepoSource()
        val localLine = local.lines().firstOrNull { it.contains("MimeTypes.of(") }
        val remoteLine = remote.lines().firstOrNull { it.contains("MimeTypes.of(") }
        assertNotNull("本地应当有 MimeTypes.of( 调用", localLine)
        assertNotNull("远端应当有 MimeTypes.of( 调用", remoteLine)
        // 两者都必须是「目录 ⇒ null，否则 ⇒ of(...)」这一形状
        for ((who, line) in listOf("本地" to localLine!!, "远端" to remoteLine!!)) {
            assertTrue(
                "$who 的 MIME 判据必须是「目录 ⇒ null，否则 ⇒ of(...)」：${line.trim()}",
                line.contains("null") && line.contains("isDirectory"),
            )
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ③ `MimeTypes` 本身的行为（钉住"它真的能给出图片 MIME"）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `MimeTypes knows the common image and media extensions`() {
        // 这条不是守远端代码，而是守"我们依赖的那个函数真的会给答案"。
        // 若哪天有人把 MAP 改坏，远端修复会"看起来做了但没用"。
        assertEquals("PNG 必须映射到 image/png", "image/png", com.cufiles.data.MimeTypes.of("a.png"))
        assertEquals("JPG 必须映射到 image/jpeg", "image/jpeg", com.cufiles.data.MimeTypes.of("b.JPG"))
        assertEquals("MP4 必须映射到 video/mp4", "video/mp4", com.cufiles.data.MimeTypes.of("c.mp4"))
        assertEquals("TXT 必须映射到 text/plain", "text/plain", com.cufiles.data.MimeTypes.of("d.txt"))
    }

    @Test
    fun `MimeTypes returns null for unknown or extensionless names`() {
        assertNull("无扩展名 ⇒ null（不猜）", com.cufiles.data.MimeTypes.of("noext"))
        assertNull("未知扩展名 ⇒ null（不猜）", com.cufiles.data.MimeTypes.of("x.zzzunknown"))
        // ⚠️ 目录名带点但无扩展名的情况：`of()` 只看扩展名，所以给 null —— 正确。
        assertNull("形如 dir.d 但不是已知类型 ⇒ null", com.cufiles.data.MimeTypes.of("dir.zzz"))
    }
}
