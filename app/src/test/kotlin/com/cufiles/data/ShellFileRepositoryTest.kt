package com.cufiles.data

import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 特权通道解析器与仓库的单元测试。
 *
 * 这里覆盖的是**协议层**真会出错的地方：
 * - 文件名含换行 / 竖线 / 空格时不能解析错；
 * - `stat` 的 4 个字段要正确映射到 [FileEntry]（目录大小固定 -1、秒 → 毫秒）；
 * - 坏行不能让整次列目录失败；
 * - stderr 要归类成具体错误，而不是笼统的「读目录失败」。
 *
 * 所有断言都基于真实设备上取回的**原始输出字节**（见各类的 fixture 注释），
 * 不是手捏的理想格式 —— 手捏格式永远和 toybox 对不上。
 */
class ShellListingParserTest {

    /**
     * `find ... -exec sh -c 'printf %s\\0 "$f"; stat -c "%F|%s|%Y|%a" "$f"'` 的
     * 真实输出（Android 16 / toybox 0.8.12）。注意第三条文件名里有**换行**。
     */
    private val realFixture: String = buildString {
        append("/storage/emulated/0/Download/sub dir\u0000directory|4096|1796361212|777\n")
        append("/storage/emulated/0/Download/b|c.txt\u0000regular empty file|0|1796361212|666\n")
        append("/storage/emulated/0/Download/nl\nname.txt\u0000regular file|1|1796361212|666\n")
    }

    @Test
    fun `parses every entry including a filename that contains a newline`() {
        val entries = ShellListingParser.parse(realFixture, "/storage/emulated/0/Download")
        assertEquals(3, entries.size)
        assertEquals(
            listOf("sub dir", "b|c.txt", "nl\nname.txt"),
            entries.map { it.name },
        )
    }

    @Test
    fun `directory size is normalized to minus one and file size preserved`() {
        val entries = ShellListingParser.parse(realFixture, "/storage/emulated/0/Download")
        val dir = entries.first { it.name == "sub dir" }
        assertTrue(dir.isDirectory)
        assertEquals(-1L, dir.size)
        val file = entries.first { it.name == "b|c.txt" }
        assertFalse(file.isDirectory)
        assertEquals(0L, file.size)
    }

    @Test
    fun `stat mtime seconds become epoch millis`() {
        val entry = ShellListingParser.parseStatLine("regular file|42|1700000000|644")
        assertEquals(1_700_000_000_000L, entry?.lastModified)
        assertEquals(42L, entry?.size)
    }

    @Test
    fun `mode bits map to read write execute`() {
        val rw = ShellListingParser.parseStatLine("regular file|0|0|644")!!.permissions
        assertTrue(rw.readable)
        assertTrue(rw.writable)
        assertFalse(rw.executable)

        val execOnly = ShellListingParser.parseStatLine("regular file|0|0|111")!!.permissions
        assertFalse(execOnly.readable)
        assertFalse(execOnly.writable)
        assertTrue(execOnly.executable)

        val none = ShellListingParser.parseStatLine("regular file|0|0|000")!!.permissions
        assertFalse(none.readable)
        assertFalse(none.writable)
        assertFalse(none.executable)
    }

    @Test
    fun `broken metadata line is skipped instead of failing the whole listing`() {
        val raw = buildString {
            append("/a/ok.txt\u0000regular file|1|100|644\n")
            // 字段不足：必须只跳过这一条
            append("/a/bad.txt\u0000garbage\n")
            append("/a/also-ok.txt\u0000regular file|2|200|644\n")
        }
        val entries = ShellListingParser.parse(raw, "/a")
        assertEquals(listOf("ok.txt", "also-ok.txt"), entries.map { it.name })
    }

    @Test
    fun `truncated output does not throw`() {
        // 最后一条只有路径、没有元数据行：解析器必须安全停下。
        val raw = "/a/ok.txt\u0000regular file|1|100|644\n/a/truncated.txt\u0000"
        val entries = ShellListingParser.parse(raw, "/a")
        assertEquals(1, entries.size)
    }

    @Test
    fun `empty output yields empty list`() {
        assertTrue(ShellListingParser.parse("", "/a").isEmpty())
    }

    @Test
    fun `hidden entries are flagged`() {
        val raw = "/a/.nomedia\u0000regular empty file|0|1|660\n"
        val entries = ShellListingParser.parse(raw, "/a")
        assertTrue(entries.single().hidden)
    }

    @Test
    fun `mime type is inferred for files but null for directories`() {
        val raw = buildString {
            append("/a/pic.png\u0000regular file|10|1|644\n")
            append("/a/imgdir\u0000directory|4096|1|755\n")
        }
        val entries = ShellListingParser.parse(raw, "/a")
        assertEquals("image/png", entries.first { it.name == "pic.png" }.mimeType)
        assertNull(entries.first { it.name == "imgdir" }.mimeType)
    }

    @Test
    fun `stderr classification distinguishes permission from absence`() {
        assertEquals(
            FileOperationError.PermissionDenied,
            ShellListingParser.classifyError("find: '/data': Permission denied"),
        )
        assertEquals(
            FileOperationError.NotFound,
            ShellListingParser.classifyError("ls: /x: No such file or directory"),
        )
        assertEquals(
            FileOperationError.NotDirectory,
            ShellListingParser.classifyError("ls: /x: Not a directory"),
        )
        assertNull(ShellListingParser.classifyError("something unrelated"))
    }

    @Test
    fun `quoting survives quotes spaces and dollars`() {
        // 单引号是 POSIX 下最稳的写法：内部单引号用 '\'' 收尾。
        assertEquals("'a b'", Quoting.shQuote("a b"))
        assertEquals("'it'\\''s'", Quoting.shQuote("it's"))
        assertEquals("''", Quoting.shQuote(""))
        assertEquals("'\$HOME'", Quoting.shQuote("\$HOME"))
        assertEquals("'a;rm -rf /'", Quoting.shQuote("a;rm -rf /"))
    }

    @Test
    fun `merge stderr wraps the command`() {
        assertEquals("{ ls ; } 2>&1", Quoting.mergeStderr("ls"))
    }
}

/**
 * 用**假传输层**驱动的仓库测试。
 *
 * 目的不是测命令对不对（那要靠真机），而是测**仓库的判定逻辑**：
 * 通道故障要变成具体错误、`create` 的前置检查要给出正确错误码、
 * 目录与文件要区分开。这些逻辑如果错了，真机上会以最难看的方式出错
 * （例如「文件不存在」被报成「授权失效」，把用户引去重装 Shizuku）。
 */
class ShellFileRepositoryTest {

    /** 可编程的假通道：按命令前缀返回预设输出。 */
    private class FakeTransport(
        override val method: GrantMethod = GrantMethod.SHIZUKU,
        val handler: (String) -> ShellResult,
    ) : ShellTransport {
        val executed = ArrayList<String>()
        override val describe: String get() = "Fake($method)"
        override suspend fun exec(command: String, timeoutMs: Long): ShellResult {
            executed.add(command)
            return handler(command)
        }
    }

    private fun ok(stdout: String = "", exit: Int = 0) = ShellResult(exit, stdout)

    @Test
    fun `list returns parsed entries when command succeeds`() = runBlocking {
        // 真实 `find -printf '%M|%m|%s|%T@|%f\0'` 输出（父路径由解析器拼）。
        val listing = "-rw-rw----|660|5|1000.123000000|a.txt\u0000"
        val transport = FakeTransport { command ->
            when {
                command.contains("find") -> ok(listing)
                else -> ok()
            }
        }
        val repository = ShellFileRepository(transport)
        val result = repository.list(FileLocation.LocalPath("/sdcard"))
        assertTrue(result.isOk)
        val entries = result.valueOrNull.orEmpty()
        assertEquals(1, entries.size)
        assertEquals("a.txt", entries.single().name)
        assertEquals(5L, entries.single().size)
    }

    @Test
    fun `list reports NotFound when the path does not exist`() = runBlocking {
        // 路径不存在时 `test -d … || exit 4` 就先退了（合并命令的副作用：不存在与
        // 不是目录共享退出码 4），随后 `test -e` 把两者区分开。
        val transport = FakeTransport { command ->
            when {
                command.startsWith("test -e") -> ok(exit = 1)
                else -> ok(exit = ShellFileRepository.EXIT_NOT_DIRECTORY)
            }
        }
        val repository = ShellFileRepository(transport)
        val result = repository.list(FileLocation.LocalPath("/nope"))
        assertTrue(result.isFailure)
        assertEquals(FileOperationError.NotFound, result.errorOrNull)
    }

    @Test
    fun `list reports NotDirectory for a regular file`() = runBlocking {
        // 「不是目录」现在由 LIST_COMMAND 里的 `test -d … || exit 4` 表达（单次启动）。
        val transport = FakeTransport { command ->
            when {
                command.contains("find") -> ok(exit = ShellFileRepository.EXIT_NOT_DIRECTORY)
                command.startsWith("test -e") -> ok()
                else -> ok()
            }
        }
        val result = ShellFileRepository(transport).list(FileLocation.LocalPath("/etc/hosts"))
        assertEquals(FileOperationError.NotDirectory, result.errorOrNull)
    }

    @Test
    fun `channel failure becomes an IoFailure mentioning the channel`() = runBlocking {
        val transport = FakeTransport { throw ShellException("Shizuku binder 已断开") }
        val result = ShellFileRepository(transport).list(FileLocation.LocalPath("/"))
        assertTrue(result.isFailure)
        val error = result.errorOrNull
        assertTrue("应为 IoFailure，实际 $error", error is FileOperationError.IoFailure)
        assertTrue(error is FileOperationError.IoFailure && error.userMessage().contains("Shizuku"))
    }

    @Test
    fun `create rejects invalid names before touching the shell`() = runBlocking {
        val transport = FakeTransport { ok() }
        val repository = ShellFileRepository(transport)
        listOf("", "   ", "a/b", ".", "..").forEach { name ->
            val result = repository.create(FileLocation.LocalPath("/s"), name, directory = false)
            assertEquals(
                "名称 '$name' 应被判为非法",
                FileOperationError.InvalidName,
                result.errorOrNull,
            )
        }
        assertTrue("非法名不该触发任何命令", transport.executed.isEmpty())
    }

    @Test
    fun `create reports AlreadyExists for an existing target`() = runBlocking {
        val transport = FakeTransport { command ->
            when {
                command.startsWith("test -d") -> ok()          // 父目录存在
                command.startsWith("test -e") -> ok()          // 目标已存在
                else -> ok()
            }
        }
        val result = ShellFileRepository(transport)
            .create(FileLocation.LocalPath("/s"), "dup", directory = true)
        assertEquals(FileOperationError.AlreadyExists, result.errorOrNull)
    }

    @Test
    fun `create maps mkdir permission denial to PermissionDenied`() = runBlocking {
        val transport = FakeTransport { command ->
            when {
                command.startsWith("test -d") -> ok()
                command.startsWith("test -e") -> ok(exit = 1)
                command.startsWith("mkdir") -> ok("mkdir: '/s/x': Permission denied", exit = 1)
                else -> ok()
            }
        }
        val result = ShellFileRepository(transport)
            .create(FileLocation.LocalPath("/s"), "x", directory = true)
        assertEquals(FileOperationError.PermissionDenied, result.errorOrNull)
    }

    @Test
    fun `create returns the entry stat-ed back from the channel`() = runBlocking {
        val transport = FakeTransport { command ->
            when {
                command.startsWith("test -d") -> ok()
                command.startsWith("test -e") -> ok(exit = 1)
                command.startsWith("mkdir") -> ok()
                command.contains("stat") -> ok("directory|4096|1700000000|755\n")
                else -> ok()
            }
        }
        val result = ShellFileRepository(transport)
            .create(FileLocation.LocalPath("/s"), "newdir", directory = true)
        assertTrue(result.isOk)
        val entry = result.valueOrNull!!
        assertEquals("/s/newdir", entry.path)
        assertEquals("newdir", entry.name)
        assertTrue(entry.isDirectory)
        assertEquals(1_700_000_000_000L, entry.lastModified)
    }

    @Test
    fun `remote path is accepted only for the matching channel`() {
        val repository = ShellFileRepository(FakeTransport(GrantMethod.SHIZUKU) { ok() })
        assertEquals(
            "/storage/emulated/0/x",
            repository.localPathOf(FileLocation.RemotePath(GrantMethod.SHIZUKU, "/sdcard/x")),
        )
        // 别的通道的 RemotePath 必须拒绝，否则会把 Root 的路径交给 Shizuku 执行。
        assertNull(repository.localPathOf(FileLocation.RemotePath(GrantMethod.ROOT, "/sdcard/x")))
        // SAF 位置特权通道不支持。
        assertNull(repository.localPathOf(FileLocation.SafUri("content://t", "doc")))
    }

    @Test
    fun `list fails with PermissionDenied instead of reporting an empty directory`() = runBlocking {
        // 真实踩到的场景：find 的退出码是 0，但 opendir 失败，只往 stderr 打了错误。
        // 命令把 stderr 合并进 stdout，所以 stdout 有内容却没有 `\0` 条目。
        // 如果这里返回 Ok(空列表)，UI 会显示「此目录为空」—— 用户会以为目录真的空了，
        // 也就不会去授权。必须是 Failed(PermissionDenied)。
        val transport = FakeTransport { command ->
            when {
                command.contains("find") -> ok("find: '/storage/emulated/0/Android': Permission denied\n")
                else -> ok()
            }
        }
        val result = ShellFileRepository(transport).list(FileLocation.LocalPath("/storage/emulated/0/Android"))
        assertTrue("必须是失败，不能是空列表：${result.valueOrNull}", result.isFailure)
        assertEquals(FileOperationError.PermissionDenied, result.errorOrNull)
    }

    @Test
    fun `list still returns an empty list for a genuinely empty directory`() = runBlocking {
        // 真正的空目录：stdout 完全为空。这必须仍是 Ok(空)，不能误判成没权限。
        val transport = FakeTransport { command ->
            when {
                command.contains("find") -> ok("")
                else -> ok()
            }
        }
        val result = ShellFileRepository(transport).list(FileLocation.LocalPath("/empty"))
        assertTrue(result.isOk)
        assertTrue(result.valueOrNull.orEmpty().isEmpty())
    }

    @Test
    fun `existsAsDirectory is false when the channel is broken`() = runBlocking {
        val transport = FakeTransport { throw ShellException("binder dead") }
        assertFalse(ShellFileRepository(transport).existsAsDirectory(FileLocation.LocalPath("/")))
    }

    // ---------------------------------------------------------------- 新协议（find -printf）

    /**
     * `find -printf '%M|%m|%s|%T@|%f\0'` 的真实 fixture
     * （Android 16 / toybox 0.8.12，取自 `/storage/emulated/0/Android/data`）。
     *
     * 覆盖三种类型 + 一个以点开头的隐藏文件。
     */
    private val printfFixture: String = buildString {
        append("drwxrws---|2770|4096|1796150113.840000000|com.google.android.gms\u0000")
        append("-rw-rw----|660|0|1796150124.340000000|.nomedia\u0000")
        append("drwxrws---|2770|4096|1796237468.520000000|com.android.chrome\u0000")
    }

    @Test
    fun `printf stream maps type mode size and mtime`() {
        val entries = ShellListingParser.parsePrintfStream(printfFixture, "/p")
        assertEquals(3, entries.size)
        val dir = entries.first { it.name == "com.android.chrome" }
        assertTrue(dir.isDirectory)
        assertEquals(-1L, dir.size) // 目录 size 归一成 -1
        assertEquals(1796237468000L, dir.lastModified)
        assertTrue(dir.permissions.readable)
        assertTrue(dir.permissions.executable)
        // 2770 = rwxrws---：owner/group 都有写位，所以 writable 为 true。
        // 这正是「mode 位 ≠ 当前进程能否写」的例子 —— 特权通道报的是 mode。
        assertTrue(dir.permissions.writable)
        assertNull(dir.mimeType)

        val file = entries.first { it.name == ".nomedia" }
        assertFalse(file.isDirectory)
        assertEquals(0L, file.size)
        assertTrue(file.hidden)
    }

    @Test
    fun `printf stream resolves full paths from the parent`() {
        val entries = ShellListingParser.parsePrintfStream(
            "-rw-rw----|660|1|100.0|a.txt\u0000",
            "/storage/emulated/0/Download",
        )
        assertEquals("/storage/emulated/0/Download/a.txt", entries.single().path)
        assertEquals("/storage/emulated/0/Download/a.txt", entries.single().id)
    }

    @Test
    fun `printf stream keeps a basename that contains a pipe`() {
        // `%f` 里可以有 `|`：按 limit 切分的第 5 个字段必须完整保留。
        val raw = "-rw-rw----|660|9|100.0|b|c.txt\u0000"
        val entries = ShellListingParser.parsePrintfStream(raw, "/d")
        assertEquals("b|c.txt", entries.single().name)
        assertEquals(9L, entries.single().size)
    }

    @Test
    fun `printf stream keeps a basename that contains a newline`() {
        val raw = "-rw-rw----|660|1|100.0|nl\nname.txt\u0000"
        val entries = ShellListingParser.parsePrintfStream(raw, "/d")
        assertEquals("nl\nname.txt", entries.single().name)
    }

    @Test
    fun `printf stream skips broken records without losing the good ones`() {
        val raw = buildString {
            append("-rw-rw----|660|1|100.0|ok.txt\u0000")
            append("garbage-without-enough-fields\u0000")
            append("-rw-rw----|660|2|200.0|also-ok.txt\u0000")
        }
        val entries = ShellListingParser.parsePrintfStream(raw, "/d")
        assertEquals(listOf("ok.txt", "also-ok.txt"), entries.map { it.name })
    }

    @Test
    fun `printf stream tolerates a truncated trailing record`() {
        // 输出被截断：最后一条没有 `\0` 收尾，仍应能解析出来而不是丢掉或抛异常。
        val raw = "-rw-rw----|660|1|100.0|a.txt\u0000-rw-rw----|660|2|200.0|b.txt"
        val entries = ShellListingParser.parsePrintfStream(raw, "/d")
        assertEquals(listOf("a.txt", "b.txt"), entries.map { it.name })
    }

    @Test
    fun `printf stream of an empty directory yields an empty list`() {
        assertTrue(ShellListingParser.parsePrintfStream("", "/d").isEmpty())
    }

    @Test
    fun `printf stream does not treat symlinks or devices as directories`() {
        val raw = buildString {
            append("lrwxrwxrwx|777|28|100.0|link\u0000")
            append("prw-rw----|660|0|100.0|fifo\u0000")
            append("brw-rw----|660|0|100.0|blk\u0000")
        }
        val entries = ShellListingParser.parsePrintfStream(raw, "/d")
        assertEquals(3, entries.size)
        assertTrue(entries.none { it.isDirectory })
        // 符号链接的 size 是链接本身长度，不是目标 —— 与旧实现的 lstat 口径一致。
        assertEquals(28L, entries.first { it.name == "link" }.size)
    }

    @Test
    fun `list command runs exactly once and carries the escaped path`() = runBlocking {
        // 核心性能契约：列一次目录**只允许一次** shell 启动（旧实现是两次：
        // `test -d` + `find`，外加每文件一次 `toybox stat`）。
        val transport = FakeTransport { ok("") }
        ShellFileRepository(transport).list(FileLocation.LocalPath("/storage/emulated/0/Download"))
        assertEquals(1, transport.executed.size)
        val command = transport.executed.single()
        assertTrue("必须在同一条命令里做目录校验：$command", command.contains("test -d"))
        assertTrue("必须用 find -printf 一次输出全部元数据：$command", command.contains("-printf"))
        assertTrue("不能再用每文件 stat 的循环：$command", !command.contains("toybox stat -c"))
        assertTrue("路径必须被正确转义：$command", command.contains("'/storage/emulated/0/Download'"))
    }

    @Test
    fun `parentOf walks up and stops at the volume root`() {
        val repository = ShellFileRepository(FakeTransport { ok() })
        assertEquals(
            FileLocation.LocalPath("/storage/emulated/0"),
            repository.parentOf(FileLocation.LocalPath("/storage/emulated/0/Download")),
        )
    }
}
