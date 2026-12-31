package com.cufiles.core

import com.cufiles.core.editor.EditorDocumentRef
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * `FileOpenRouter` 的路由测试（0.1.27 t19）。
 *
 * ## 为什么这些测试**不需要 Android、不需要网络**
 *
 * `DefaultFileOpenRouter` 只依赖一个 `readHead` 函数 —— 测试注入假的实现即可。
 * **⇒ 这正是把"本地/远端差异收敛到一处"的收益**：
 * 路由逻辑本身可以纯 JVM 验证，"怎么读"由各自的实现负责。
 */
class FileOpenRouterTest {

    private fun ref(name: String) = EditorDocumentRef(
        location = FileLocation.LocalPath.of("/storage/emulated/0/rep/$name"),
        displayName = name,
    )

    /** 用给定的头部字节构造路由。 */
    private fun routerWith(head: ByteArray?, sniffBytes: Int = 8 * 1024): FileOpenRouter =
        DefaultFileOpenRouter(
            readHead = { _, _ -> head },
            limits = DefaultFileOpenRouter.Limits(sniffBytes = sniffBytes),
        )

    // ═══════════════════════════════════════════════════════════════
    // ① 明确文本 ⇒ Editor
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `valid utf8 text routes to editor`() = runBlocking {
        val head = "这是一段 UTF-8 文本".toByteArray(StandardCharsets.UTF_8)
        val route = routerWith(head).route(ref("a.kt"))
        assertTrue(
            "严格通过 UTF-8 的文本应直接进编辑器（编码确定）",
            route is OpenRoute.Editor,
        )
        val editor = route as OpenRoute.Editor
        assertEquals("必须带回已探测的文件头", head, editor.sniff.head)
        assertTrue("编码必须是确定的", editor.sniff.encoding is CharsetGuess.Certain)
    }

    @Test
    fun `bom text routes to editor with correct bom length`() = runBlocking {
        val head = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "hi".toByteArray()
        val route = routerWith(head).route(ref("a.txt"))
        assertTrue("有 BOM ⇒ 编码确定 ⇒ 进编辑器", route is OpenRoute.Editor)
        assertEquals(3, (route as OpenRoute.Editor).sniff.bomLength)
    }

    // ═══════════════════════════════════════════════════════════════
    // ② 明确非文本 ⇒ External
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `binary content routes to external`() = runBlocking {
        val head = ByteArray(200).also {
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A).copyInto(it)
        }
        val route = routerWith(head).route(ref("photo.png"))
        assertTrue("二进制必须交系统打开", route is OpenRoute.External)
    }

    /**
     * **用户实测缺陷 A**：`fake.txt`（200B 纯二进制）被当文本打开。
     *
     * ⇒ `.txt` 后缀**不能**覆盖二进制证据。
     */
    @Test
    fun `fake txt with NUL still routes to external not editor`() = runBlocking {
        val head = ByteArray(200)   // 全零 ⇒ 二进制
        val route = routerWith(head).route(ref("fake.txt"))
        assertTrue(
            "⚠️ 用户实测缺陷：《fake.txt》200B 纯二进制被当文本打开。" +
                "`.txt` 后缀不能覆盖明确的二进制证据 ⇒ 必须 External",
            route is OpenRoute.External,
        )
    }

    /** 扩展名足够确定（`.png`）⇒ **不读内容**也能判二进制（省一次 I/O）。 */
    @Test
    fun `known binary extension routes to external without reading`() = runBlocking {
        var readCalled = false
        val router = DefaultFileOpenRouter(
            readHead = { _, _ -> readCalled = true; ByteArray(0) },
        )
        val route = router.route(ref("a.png"))
        assertTrue("`.png` 足够确定 ⇒ 直接 External", route is OpenRoute.External)
        org.junit.Assert.assertFalse(
            "⚠️ 已知二进制扩展名**不该读内容** —— 那会让每点一个图片都多一次 I/O",
            readCalled,
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // ③ 判不出来 ⇒ AskUser（**两个入口**）
    // ═══════════════════════════════════════════════════════════════

    /**
     * **用户实测缺陷 B**：`big5.txt` 显示乱码，底栏却标「UTF-8」。
     *
     * 根因：Big5 字节 ⇒ 内容像文本 + 编码 `Unknown` ⇒ 若直接进 `Editor`，
     * 下游会回退 UTF-8 解码 ⇒ 乱码，而 UI 显示「UTF-8」（确定语气）。
     *
     * **⇒ 编码不确定必须走 AskUser（手选编码 + 预览）。**
     */
    @Test
    fun `unknown encoding routes to ask user not editor`() = runBlocking {
        val big5 = "中文測試".toByteArray(Charset.forName("Big5"))
        val route = routerWith(big5).route(ref("big5.txt"))
        assertTrue(
            "⚠️ 用户实测缺陷：《big5.txt》乱码却标「UTF-8」。" +
                "编码不确定时**不能**进 Editor（会用错编码解码）⇒ 必须 AskUser（手选 + 预览）",
            route is OpenRoute.AskUser,
        )
        assertTrue(
            "AskUser 必须带上 sniff（含 head），供 UI 预览",
            (route as OpenRoute.AskUser).sniff.head.isNotEmpty(),
        )
    }

    @Test
    fun `an empty text file can be edited immediately`() = runBlocking {
        assertTrue(routerWith(ByteArray(0)).route(ref("notes.txt")) is OpenRoute.Editor)
    }

    /** 未知后缀 + 无内容特征 ⇒ AskUser（不猜）。 */
    @Test
    fun `undetermined content routes to ask user`() = runBlocking {
        val route = routerWith(ByteArray(0)).route(ref("mystery.xyz"))
        assertTrue("空内容 + 未知后缀 ⇒ 让用户选", route is OpenRoute.AskUser)
    }

    /** **反例**：真 UTF-8 不能退化成 AskUser（否则每个文本文件都要用户手点）。 */
    @Test
    fun `real utf8 never degrades to ask user`() = runBlocking {
        val head = "plain english text".toByteArray(StandardCharsets.UTF_8)
        val route = routerWith(head).route(ref("notes.txt"))
        assertTrue(
            "反例：真 UTF-8 必须直接进编辑器（防「全都问用户」的过头修法）",
            route is OpenRoute.Editor,
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // ④ 读不到 ⇒ Refused（**真实原因**）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `unreadable file routes to refused with a reason`() = runBlocking {
        val route = routerWith(null).route(ref("a.txt"))
        assertTrue("读不到必须 Refused", route is OpenRoute.Refused)
        val reason = (route as OpenRoute.Refused).userReason
        assertTrue("原因必须提到文件名（可定位）", reason.contains("a.txt"))
        assertTrue(
            "⚠️ 原因必须是真实的（权限/不存在），不能是「当前版本未实现」（用户报的缺陷）",
            !reason.contains("未实现"),
        )
    }

    @Test
    fun `read exception routes to refused with the exception message`() = runBlocking {
        val router = DefaultFileOpenRouter(
            readHead = { _, _ -> throw IllegalStateException("网络断开") },
        )
        val route = router.route(ref("remote.txt"))
        assertTrue(route is OpenRoute.Refused)
        assertTrue(
            "应把真实错误带给用户",
            (route as OpenRoute.Refused).userReason.contains("网络断开"),
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // ⑤ 有界读取（用户要求：只在打开时探测、有界）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `sniffing reads at most the configured limit`() = runBlocking {
        var requested = -1
        val router = DefaultFileOpenRouter(
            readHead = { _, limit -> requested = limit; "text".toByteArray() },
            limits = DefaultFileOpenRouter.Limits(sniffBytes = 4096),
        )
        router.route(ref("a.txt"))
        assertEquals("必须把 limit 传给读取方（有界探测）", 4096, requested)
    }

    /**
     * **大文件 ⇒ AskUser**（让用户自己决定是否用编辑器打开）。
     *
     * 理由：一个 50 MB 日志**未必**不想用编辑器看开头，但默认替他打开会吃内存。
     */
    @Test
    fun `oversized file routes to ask user`() = runBlocking {
        val big = "a".repeat(100).toByteArray()
        val router = DefaultFileOpenRouter(
            readHead = { _, _ -> big },
            limits = DefaultFileOpenRouter.Limits(editorSoftMaxBytes = 50L),
        )
        val route = router.route(ref("big.log"))
        assertTrue(
            "超过软上限 ⇒ AskUser（不默认打开，也不拒绝——让用户决定）",
            route is OpenRoute.AskUser,
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // ⑥ MIME 判定
    // ═══════════════════════════════════════════════════════════════

    /**
     * MIME 尽量准确；**未知用 `application/octet-stream`**。
     *
     * 猜错的后果：系统给出一个**打不开它**的应用列表，用户点了会看到别人的错误。
     */
    @Test
    fun `unknown mime falls back to octet stream`() = runBlocking {
        val router = DefaultFileOpenRouter(
            readHead = { _, _ -> ByteArray(200) },
        )
        val route = router.route(ref("mystery.zzz"), mimeType = null)
        assertTrue(route is OpenRoute.External)
        assertEquals(
            "未知类型必须用 application/octet-stream（不能猜）",
            "application/octet-stream",
            (route as OpenRoute.External).mimeType,
        )
    }

    @Test
    fun `known mime is preserved`() = runBlocking {
        val router = DefaultFileOpenRouter(readHead = { _, _ -> ByteArray(200) })
        val route = router.route(ref("a.png"), mimeType = "image/png")
        assertEquals(
            "已知 MIME 必须原样保留（系统据此选应用）",
            "image/png",
            (route as OpenRoute.External).mimeType,
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // ⑦ 🔴 远端读头（0.1.27 实测阻断修复）
    // ═══════════════════════════════════════════════════════════════

    private fun remoteRef(name: String) = EditorDocumentRef(
        location = FileLocation.RemotePath(
            channel = com.cufiles.core.GrantMethod.NATIVE,
            path = "/share/$name",
            configId = "cfg-a",
        ),
        displayName = name,
    )

    /**
     * **远端读头必须真的读**（走注入的 `readRemote`）。
     *
     * 用户实测阻断：远端 SFTP `known.txt`（16B）点击 ⇒ **界面无变化**。
     * 根因：`TextOpenPolicy` 对远端返回 `null` ⇒ `Refused`。
     *
     * ⇒ 现在 `readRemote` 被注入后，远端应按**内容**路由。
     */
    @Test
    fun `remote head is read through the injected reader`() = runBlocking {
        var remoteCalls = 0
        val router = DefaultFileOpenRouter(
            readHead = { _, _ -> error("本地读不该被调到") },
            readRemote = { _, _ ->
                remoteCalls++
                "这篇是 UTF-8 文本".toByteArray(StandardCharsets.UTF_8)
            },
        )
        val route = router.route(remoteRef("known.txt"))
        assertEquals("⚠️ 必须走注入的远端读取器（不是返回 null）", 1, remoteCalls)
        assertTrue(
            "读到合法 UTF-8 头 ⇒ 应按内容路由成 Editor",
            route is OpenRoute.Editor,
        )
    }

    /**
     * **远端读头失败 ⇒ `AskUser`，不是 `Refused`**。
     *
     * ## 为什么这条是阻断的核心
     *
     * 旧行为：`null` ⇒ `Refused("没有权限或文件已不存在")`。
     * **而文件存在、有权限、16B 已被列出 —— 那句理由是假的。**
     *
     * ⇒ 读不了头 ≠ 打不开。用户总可以选「使用其他应用打开」。
     */
    @Test
    fun `remote head failure routes to ask user not refused`() = runBlocking {
        val router = DefaultFileOpenRouter(
            readHead = { _, _ -> null },
            readRemote = { _, _ -> null },
        )
        val route = router.route(remoteRef("known.txt"))
        assertTrue(
            "⚠️ 远端读头失败必须 AskUser —— 用户还能选「使用其他应用打开」。" +
                "判成 Refused 会让用户看到「没有权限或文件已不存在」，" +
                "而文件明明存在（这正是用户实测的阻断）",
            route is OpenRoute.AskUser,
        )
    }

    /** 远端读头抛异常 ⇒ 同样 `AskUser`（不因异常拒绝用户）。 */
    @Test
    fun `remote head exception routes to ask user`() = runBlocking {
        val router = DefaultFileOpenRouter(
            readHead = { _, _ -> null },
            readRemote = { _, _ -> throw IllegalStateException("网络断开") },
        )
        val route = router.route(remoteRef("known.txt"))
        assertTrue(
            "远端读头抛异常也必须 AskUser（网络问题不该让用户彻底失去入口）",
            route is OpenRoute.AskUser,
        )
    }

    /** **反例（本地）**：本地读失败仍应 `Refused`（本地读不到 = 真的读不到）。 */
    @Test
    fun `local head failure still routes to refused with the real reason`() = runBlocking {
        val router = DefaultFileOpenRouter(readHead = { _, _ -> null })
        val route = router.route(ref("local.txt"))
        assertTrue(
            "本地读不到 ⇒ 真的读不到（权限/不存在），应 Refused 且原因说得准",
            route is OpenRoute.Refused,
        )
        assertTrue(
            "原因必须提到文件名",
            (route as OpenRoute.Refused).userReason.contains("local.txt"),
        )
    }

    /** **反例**：未注入 `readRemote` 时，远端也应走 AskUser（不因配置缺失拒绝用户）。 */
    @Test
    fun `remote without an injected reader still asks the user`() = runBlocking {
        val router = DefaultFileOpenRouter(readHead = { _, _ -> null })   // 无 readRemote
        val route = router.route(remoteRef("known.txt"))
        assertTrue(
            "未注入远端读取器 ⇒ 仍应 AskUser（不能因为没接线就拒绝用户）",
            route is OpenRoute.AskUser,
        )
    }
}
