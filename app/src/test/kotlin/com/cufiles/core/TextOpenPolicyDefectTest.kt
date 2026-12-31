package com.cufiles.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/** 验证用户实测的两个缺陷是否已修（t19）。 */
class TextOpenPolicyDefectTest {

    /**
     * **缺陷 A**：`fake.txt`（200B 纯二进制）被当文本打开。
     *
     * 根因：`.txt` 命中白名单 ⇒ `decideByName` 直接返回 TEXT ⇒ **内容嗅探被完全跳过**。
     */
    @Test
    fun `a txt file with binary content is not forced to TEXT`() {
        // 200 字节：PNG 头 + 零填充（真实二进制）
        val bytes = ByteArray(200).also {
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A).copyInto(it)
        }
        assertEquals(
            "⚠️ 用户实测缺陷：《fake.txt》200B 纯二进制被当文本打开。" +
                "内容有明确二进制证据（NUL）⇒ 必须判 BINARY，`.txt` 后缀不能覆盖它",
            OpenKind.BINARY,
            TextOpenPolicy.classifySniffed(bytes, "fake.txt"),
        )
    }

    /**
     * **缺陷 B**：`big5.txt`（Big5 中文）显示乱码，底栏却标 `UTF-8`。
     *
     * 根因：无 BOM ⇒ 回退 UTF-8；而 `String(bytes, UTF_8)` **不抛异常**
     * （非法序列被静默替换成 U+FFFD）⇒ 兜底 `catch` 从未生效。
     *
     * ⇒ 修法：Big5 字节不是合法 UTF-8 ⇒ 必须 `UNKNOWN`（让用户手选），**不能报"确定 UTF-8"**。
     */
    @Test
    fun `big5 content is not reported as certain utf8`() {
        val big5 = "中文測試".toByteArray(Charset.forName("Big5"))
        assertEquals(
            "⚠️ 用户实测缺陷：《big5.txt》显示乱码而底栏标「UTF-8」（确定语气）。" +
                "Big5 字节不是合法 UTF-8 ⇒ 必须 UNKNOWN，由用户手选并预览",
            OpenKind.UNKNOWN,
            TextOpenPolicy.classifySniffed(big5, "big5.txt"),
        )
    }

    /** 反例：真正的 UTF-8 文本仍必须是 TEXT（防"全都判 UNKNOWN"的过头修法）。 */
    @Test
    fun `real utf8 text is still TEXT`() {
        val utf8 = "这是合法的 UTF-8 中文".toByteArray(StandardCharsets.UTF_8)
        assertEquals(
            "真 UTF-8 必须判 TEXT（否则修过头，所有文本都要用户手选）",
            OpenKind.TEXT,
            TextOpenPolicy.classifySniffed(utf8, "a.txt"),
        )
    }

    /** 反例：纯中文 UTF-16 文本不得被判 BINARY（用户点名的另一个坑）。 */
    @Test
    fun `pure chinese utf16 is not judged binary`() {
        val utf16 = "纯中文".toByteArray(StandardCharsets.UTF_16LE)
        org.junit.Assert.assertNotEquals(
            "含 NUL 的纯中文 UTF-16 不得判二进制（用户点名的坑）",
            OpenKind.BINARY,
            TextOpenPolicy.classifySniffed(utf16, "chinese.txt"),
        )
    }

    /** 全零字节（旧实现会被判 TEXT，因为 NUL 在 UTF-8 里合法）必须 BINARY。 */
    @Test
    fun `all zero bytes are binary not text`() {
        assertEquals(
            "⚠️ 全零字节在旧实现里被判 TEXT（NUL 在 UTF-8 里合法）。必须 BINARY",
            OpenKind.BINARY,
            TextOpenPolicy.classifySniffed(ByteArray(64), "zeros.txt"),
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // 缺陷 A 的**真正根因**：.txt 让调用方跳过嗅探
    // ═══════════════════════════════════════════════════════════════

    /**
     * **这才是 `fake.txt` 缺陷的根因**：
     * `.txt` 命中白名单 ⇒ `decideByName` 返回 `TEXT` ⇒ 调用方
     * （`BrowserState` 的 `decideOpenKind`）**直接 return，嗅探整段被跳过**。
     *
     * ⇒ 所以即使 `classifySniffed` 修得再对，**它永远不会被调到**。
     *
     * ⇒ 修法：弱扩展名返回 `null`（="我判不出来，请继续嗅探"）。
     */
    @Test
    fun `weak extensions must not short circuit sniffing`() {
        listOf("fake.txt", "a.log", "data.csv", "notes.md", "x.ini", "y.conf").forEach { name ->
            assertEquals(
                "⚠️ `$name` 的扩展名**可被任意内容伪造** ⇒ decideByName 必须返回 null，" +
                    "让调用方继续嗅探内容。返回 TEXT 会让 `fake.txt`（二进制）被当文本打开",
                null,
                TextOpenPolicy.decideByName(name, null),
            )
        }
    }

    /** **反例**：源码类扩展名保持快速通道（它们语法严格、误命名罕见，且数量多）。 */
    @Test
    fun `strong extensions still short circuit for performance`() {
        listOf("a.kt", "a.json", "a.xml", "a.py", "a.sh", "a.yaml").forEach { name ->
            assertEquals(
                "`$name` 语法严格、几乎不可能被误命名成二进制 ⇒ 保留快速通道（否则点开一堆源码会变慢）",
                OpenKind.TEXT,
                TextOpenPolicy.decideByName(name, null),
            )
        }
    }

    /** 二进制扩展名仍直接判 BINARY（省一次 I/O）。 */
    @Test
    fun `binary extensions still short circuit`() {
        listOf("a.png", "a.zip", "a.mp4", "a.apk").forEach { name ->
            assertEquals(
                "`$name` 确定不可能是文本 ⇒ 直接 BINARY，不读文件",
                OpenKind.BINARY,
                TextOpenPolicy.decideByName(name, null),
            )
        }
    }

    /** MIME 为 text/ 前缀时仍直接判文本（MIME 比扩展名权威）。 */
    @Test
    fun `text mime still short circuits`() {
        assertEquals(
            "MIME 明确是 text/ ⇒ 比扩展名权威（也省一次嗅探）",
            OpenKind.TEXT,
            TextOpenPolicy.decideByName("a.zzz", "text/plain"),
        )
    }
}
