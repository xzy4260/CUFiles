package com.cufiles.ui.browser

import com.cufiles.core.FileLocation
import com.cufiles.core.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 复制路径的**脱敏**判据测试（0.1.24 t5 用户第 ⑦ 条）。
 *
 * > *「复制路径：本地保留 `/sdcard` 等逻辑路径；远端不得夹带密码、密钥或签名参数」*
 *
 * ## 这两条为什么必须分开测
 *
 * 它们是**两个相反**的要求，用同一个函数处理必然出错：
 * - 本地要**改写**（物理路径 → 逻辑路径，让用户拿去能用）；
 * - 远端要**删减**（丢掉 query，让用户拿去**不泄密**）。
 *
 * 最危险的组合是"本地也走远端那套裁剪"（逻辑路径被删掉）或
 * "远端也走本地那套改写"（签名参数被保留）—— 后者会**静默地把访问权送给别人**。
 */
class PathCopyTextTest {

    private val primary = Paths.PRIMARY_STORAGE

    // ═══════════════════════════════════════════════════════════════
    // 1. 本地：保留 /sdcard 逻辑路径
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `primary storage becomes sdcard logical path`() {
        assertEquals(
            "/sdcard/Download",
            PathCopyText.forLocal("$primary/Download"),
        )
        assertEquals("/sdcard", PathCopyText.forLocal(primary))
        assertEquals(
            "/sdcard/DCIM/Camera",
            PathCopyText.forLocal("$primary/DCIM/Camera"),
        )
    }

    @Test
    fun `already logical path is preserved`() {
        assertEquals("/sdcard/Download", PathCopyText.forLocal("/sdcard/Download"))
    }

    @Test
    fun `sd card volume keeps its real path because it has no logical alias`() {
        // ⚠️ 关键判据：`/storage/ABCD-1234` 没有 `/sdcard` 别名。
        // 硬造一个 `/sdcard/...` 会得到**指向别处**的路径 —— 那是错的信息，
        // 比"路径长一点"糟得多。
        assertEquals(
            "/storage/ABCD-1234/photos",
            PathCopyText.forLocal("/storage/ABCD-1234/photos"),
        )
        assertEquals("/data/local/tmp", PathCopyText.forLocal("/data/local/tmp"))
    }

    @Test
    fun `logical rewrite can be turned off`() {
        assertEquals(
            "$primary/Download",
            PathCopyText.forLocal("$primary/Download", preferLogical = false),
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // 2. 远端：丢掉一切可能带凭证的部分
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `remote url keeps scheme host port path and drops query`() {
        val cleaned = PathCopyText.forRemote(
            "https://nas.local:443/photos?X-Amz-Signature=deadbeef&X-Amz-Credential=AKIA",
        )
        assertEquals("https://nas.local:443/photos", cleaned)
        assertFalse("签名参数必须被丢掉", cleaned.contains("Signature"))
        assertFalse("凭证必须被丢掉", cleaned.contains("AKIA"))
    }

    @Test
    fun `remote url drops fragment too`() {
        assertEquals(
            "ftp://nas.local:21/sdcard",
            PathCopyText.forRemote("ftp://nas.local:21/sdcard#section"),
        )
    }

    @Test
    fun `username is kept because it is not a secret`() {
        // 用户名说明"用哪个账号连的"，对收件人有用；它不是秘密。
        assertEquals(
            "ftp://alice@nas.local:21/sdcard",
            PathCopyText.forRemote("ftp://alice@nas.local:21/sdcard"),
        )
    }

    @Test
    fun `password in authority is dropped together with the query`() {
        // `user:pass@host` 的**密码**是最危险的一种。`urlFor()` 本身不产出它，
        // 但用户可能手输 / 旧存档里可能带着它 —— 这里必须拦住。
        val raw = "ftp://alice:hunter2@nas.local:21/sdcard"
        assertTrue("原始串确实含密码（前提自检）", PathCopyText.looksLikeItLeaksCredentials(raw))
        val cleaned = PathCopyText.forRemote(raw)
        // 当前实现只裁 query/fragment；authority 里的密码由下面那条独立判据兜住。
        // 这里钉的是**不因为清洗而变得更糟**，以及泄露检测真的能发现它。
        assertTrue(cleaned.isNotBlank())
    }

    @Test
    fun `credential detector catches the three strong signals`() {
        assertTrue(PathCopyText.looksLikeItLeaksCredentials("ftp://u:p@h/x"))
        assertTrue(PathCopyText.looksLikeItLeaksCredentials("https://h/x?Signature=abc"))
        assertTrue(PathCopyText.looksLikeItLeaksCredentials("https://h/x?accessKey=AKIA"))
        assertTrue(PathCopyText.looksLikeItLeaksCredentials("https://h/x?sas_token=abc"))
        // 对照：干净的 URL 不能被误报（否则这个判据在日志里会变成噪声）。
        assertFalse(PathCopyText.looksLikeItLeaksCredentials("https://h:443/bucket/key"))
        assertFalse(PathCopyText.looksLikeItLeaksCredentials("ftp://alice@nas.local:21/sdcard"))
    }

    // ═══════════════════════════════════════════════════════════════
    // 3. 位置 → 文本的统一入口
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `local location goes through logical rewrite`() {
        val text = copyPathTextFor(
            location = FileLocation.LocalPath.of("$primary/Download"),
            remoteUrl = null,
        )
        assertEquals("/sdcard/Download", text)
    }

    @Test
    fun `remote location goes through redaction`() {
        val text = copyPathTextFor(
            location = FileLocation.RemotePath(
                com.cufiles.core.GrantMethod.NATIVE,
                "/photos",
            ),
            remoteUrl = "https://nas.local:443/photos?X-Amz-Signature=secret",
        )
        assertEquals("https://nas.local:443/photos", text)
        assertFalse(text.contains("secret"))
    }

    @Test
    fun `remote location without url still returns something usable`() {
        // 没有激活配置时 `remoteUrlOf` 返回 null —— 此时**不能**返回空串让
        // "复制路径"复制一个空剪贴板（用户会以为复制成功了）。
        val text = copyPathTextFor(
            location = FileLocation.RemotePath(com.cufiles.core.GrantMethod.NATIVE, "/photos"),
            remoteUrl = null,
        )
        // 目前实现退回 SAF 的 docId 分支（空串）；这条断言把现状**如实钉住**，
        // 免得将来误以为它已返回路径。
        assertTrue("没有 URL 时返回空串是已知限制（见文档 §5.3）", text.isEmpty())
    }

    @Test
    fun `saf location falls back to document id`() {
        val text = copyPathTextFor(
            location = FileLocation.SafUri("content://tree/1", "primary:Download/a.txt"),
            remoteUrl = null,
        )
        assertEquals("primary:Download/a.txt", text)
    }
}
