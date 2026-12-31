package com.cufiles.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * **P0 数据丢失的回归测试**（0.1.24）。
 *
 * ## 现场（隔离目录复现两次）
 *
 * 把 `parent/` **移动进它自己的子目录** `parent/sub/`：
 * ```
 * 点击前：rep/parent/{a.txt, sub/b.txt}
 * 点击后：rep/                          ← 只剩空壳
 * find /sdcard -name 'b.txt' → 空       ← 整个设备都没有了
 * ```
 * **4 个条目（含 2 个文件）不可恢复地消失，零提示、零 toast、零 logcat 报错。**
 *
 * ## 三个叠加的缺陷（缺一都不会丢数据）
 *
 * | # | 缺陷 | 后果 |
 * |---|---|---|
 * | ① | `FileTransfer` 的**本地**路径也走 `assessRemote`（远程纯前缀比较） | `/sdcard/parent` 与 `/storage/emulated/0/parent/sub` 被判成**不相关** ⇒ 放行 |
 * | ② | `PathSafety.assess()`（唯一能处理 `/sdcard` 别名 + 段级祖先的那个）**零调用点** | 为此写的 16 条 `PathSafetyTest` **全绿但无效** |
 * | ③ | `FileOperationsLauncher.mountTypes` 缺省 `{ null }` ⇒ `sameEndpoint` 对本地恒 `false` | `if (sameEndpoint) { 判据 }` **整段被跳过** |
 *
 * ## 这条测试守什么
 *
 * 它走**真实的 `FileTransfer.move`**（不是直接调 `PathSafety`），
 * 并且用**故意不一致的路径写法**（源用 `/sdcard` 别名、目标用物理路径），
 * 因为那正是实机丢数据的形状。
 *
 * ⚠️ **关键**：断言"源文件全部还在"，而不只是"返回了拒绝" ——
 * 因为**返回拒绝但已经删了一半**同样是数据丢失。
 */
class P0SelfMoveRegressionTest {

    /** 内存端点：模拟一棵真实目录树。 */
    private class Mem(override val label: String = "local") : TransferEndpoint {
        val files = LinkedHashMap<String, ByteArray>()
        val dirs = LinkedHashSet<String>()

        /**
         * 把路径解析成**存储里的规范键**。
         *
         * 真实文件系统里 `/sdcard/x` 与 `/storage/emulated/0/x` 是同一个条目，
         * 而内存夹具默认只认字面量。**夹具也要模拟这个等价性**，
         * 否则"用别名写法读回来"会得到"不存在"——那不是产品的缺陷，是夹具太笨。
         */
        private fun resolve(path: String): String = Paths.normalize(path)

        fun addFile(path: String, content: String) {
            files[resolve(path)] = content.toByteArray()
            var parent = RemotePaths.parentOf(resolve(path))
            while (parent != null) {
                dirs += parent
                parent = RemotePaths.parentOf(parent)
            }
        }

        override suspend fun stat(path: String): TransferNode? {
            val n = resolve(path)
            if (n in dirs) return TransferNode(n, RemotePaths.nameOf(n), true)
            val c = files[n] ?: return null
            return TransferNode(n, RemotePaths.nameOf(n), false, c.size.toLong())
        }

        override suspend fun list(path: String): Result<List<TransferNode>> {
            val n = resolve(path)
            return Result.success(
                (dirs + files.keys)
                    .filter { it != n && RemotePaths.parentOf(it) == n }
                    .mapNotNull { stat(it) },
            )
        }

        override suspend fun openRead(path: String): Result<InputStream> {
            val c = files[resolve(path)]
                ?: return Result.failure(IllegalStateException("不存在"))
            return Result.success(ByteArrayInputStream(c))
        }

        override suspend fun createDirectory(path: String): Result<Unit> {
            dirs += resolve(path)
            return Result.success(Unit)
        }

        override suspend fun writeFile(path: String, size: Long, body: InputStream): Result<Unit> {
            files[resolve(path)] = body.readBytes()
            return Result.success(Unit)
        }

        override suspend fun renameInPlace(from: String, to: String): Result<Unit> {
            val content = files.remove(resolve(from))
                ?: return Result.failure(IllegalStateException("不存在"))
            files[resolve(to)] = content
            return Result.success(Unit)
        }

        override suspend fun delete(path: String): Result<Unit> {
            val n = resolve(path)
            files.remove(n)
            dirs.remove(n)
            return Result.success(Unit)
        }

        /** 目录树快照（用于"全部还在吗"的断言）。 */
        fun snapshot(): Set<String> = (files.keys + dirs).toSet()
    }

    /** 远程夹具：与原样保留路径（**不**做 `/sdcard` 别名映射）。 */
    private class RemoteMem(override val label: String = "remote") : TransferEndpoint {
        override val isRemote: Boolean get() = true
        val files = LinkedHashMap<String, ByteArray>()
        val dirs = LinkedHashSet<String>()

        fun addFile(path: String, content: String) {
            files[RemotePaths.normalize(path)] = content.toByteArray()
            var parent = RemotePaths.parentOf(path)
            while (parent != null) {
                dirs += parent
                parent = RemotePaths.parentOf(parent)
            }
        }

        override suspend fun stat(path: String): TransferNode? {
            val n = RemotePaths.normalize(path)
            if (n in dirs) return TransferNode(n, RemotePaths.nameOf(n), true)
            val c = files[n] ?: return null
            return TransferNode(n, RemotePaths.nameOf(n), false, c.size.toLong())
        }

        override suspend fun list(path: String): Result<List<TransferNode>> {
            val n = RemotePaths.normalize(path)
            return Result.success(
                (dirs + files.keys).filter { it != n && RemotePaths.parentOf(it) == n }.mapNotNull { stat(it) },
            )
        }

        override suspend fun openRead(path: String): Result<InputStream> {
            val c = files[RemotePaths.normalize(path)] ?: return Result.failure(IllegalStateException())
            return Result.success(ByteArrayInputStream(c))
        }

        override suspend fun createDirectory(path: String): Result<Unit> {
            dirs += RemotePaths.normalize(path)
            return Result.success(Unit)
        }

        override suspend fun writeFile(path: String, size: Long, body: InputStream): Result<Unit> {
            files[RemotePaths.normalize(path)] = body.readBytes()
            return Result.success(Unit)
        }

        override suspend fun renameInPlace(from: String, to: String): Result<Unit> {
            val c = files.remove(RemotePaths.normalize(from)) ?: return Result.failure(IllegalStateException())
            files[RemotePaths.normalize(to)] = c
            return Result.success(Unit)
        }

        override suspend fun delete(path: String): Result<Unit> {
            val n = RemotePaths.normalize(path)
            files.remove(n); dirs.remove(n)
            return Result.success(Unit)
        }
    }

    private val physical = Paths.PRIMARY_STORAGE   // /storage/emulated/0
    private val alias = "/sdcard"

    /**
     * **反证**：源用 `/sdcard` 别名、目标用物理路径 —— 这是实机丢数据的形状。
     */
    @Test
    fun `moving a directory into its own subdirectory is refused and nothing is lost`() = runBlocking {
        val repo = Mem()
        // 真实形状：rep/parent/{a.txt, sub/b.txt}
        repo.addFile("$physical/rep/parent/a.txt", "a")
        repo.addFile("$physical/rep/parent/sub/b.txt", "b")
        val before = repo.snapshot()

        val report = FileTransfer().move(
            source = repo,
            // ⚠️ 源用**别名**写法（实机上用户从 `/sdcard` 面板进来就是这个形状）
            sourcePath = "$alias/rep/parent",
            target = repo,
            targetDir = "$physical/rep/parent/sub",
            sameEndpoint = true,
            inPlaceAllowed = false,
        )

        assertTrue(
            "⚠️ P0：把目录移动进它自己的子目录**必须**被拒绝（实机此处丢了 4 项）",
            report.failures.isNotEmpty(),
        )
        assertFalse("拒绝时绝不能删源", report.sourceDeleted)
        assertEquals(
            "⚠️ P0：拒绝后目录树必须与操作前**完全相同**（一个条目都不许少）",
            before,
            repo.snapshot(),
        )
        // 逐项确认（错误消息里点名哪个丢了，比集合不等等更好查）
        assertTrue("a.txt 必须还在", repo.files.containsKey("$physical/rep/parent/a.txt"))
        assertTrue("sub/b.txt 必须还在", repo.files.containsKey("$physical/rep/parent/sub/b.txt"))
    }

    /**
     * 同一判据的**正向对照**：正常的跨目录移动必须照常成功。
     *
     * 没有这一条，上面那条就可以被"永远拒绝一切"蒙混过关。
     */
    @Test
    fun `a legitimate move into a sibling directory still works`() = runBlocking {
        val repo = Mem()
        repo.addFile("$physical/rep/parent/a.txt", "a")

        val report = FileTransfer().move(
            source = repo,
            sourcePath = "$alias/rep/parent",
            target = repo,
            targetDir = "$physical/rep/elsewhere",
            sameEndpoint = true,
            inPlaceAllowed = false,
        )

        assertTrue("正常的跨目录移动必须成功：${report.summary()}", report.isClean)
        assertTrue("干净成功后应当删源", report.sourceDeleted)
        // 移动一个**目录**时，目标是 targetDir + 源名（`cp -r src dst` 语义）：rep/elsewhere/parent/a.txt
        assertTrue(
            "目标必须有副本（实际内容：" + repo.files.keys.joinToString() + "）",
            repo.files.containsKey("$physical/rep/elsewhere/parent/a.txt"),
        )
    }

    /**
     * **远程端点不受本地别名逻辑影响**（反向保护：不能为了修本地而改坏远程）。
     */
    @Test
    fun `remote endpoint keeps plain prefix semantics and never maps sdcard`() = runBlocking {
        // 远程夹具：`isRemote = true`，且**不做别名映射**（服务器上的 /sdcard 就是真目录）
        val remote = RemoteMem()
        remote.addFile("/sdcard/photos/a.jpg", "x")

        val report = FileTransfer().move(
            source = remote,
            sourcePath = "/sdcard/photos",
            target = remote,
            targetDir = "/sdcard/photos/thumbs",
            sameEndpoint = true,
            inPlaceAllowed = false,
        )
        assertTrue("远程的自身子目录同样必须拒绝", report.failures.isNotEmpty())
        assertTrue(remote.files.containsKey("/sdcard/photos/a.jpg"))
    }

    /**
     * **同一个卷的本地路径**：`sameEndpoint` 必须为 true，否则判据被跳过。
     *
     * 这条钉的是第 ③ 个缺陷：`mountTypes` 缺省 `{ null }` 会让它恒 false。
     */
    @Test
    fun `same volume is detected from the real mount table default`() {
        // 用真实读取（不注入）—— 与生产路径一致。
        val mounts = com.cufiles.data.StoragePaths.mountTypes()
        assertTrue("真实挂载表必须非空（否则判据永远判不出来）", mounts.isNotEmpty())
        assertTrue(
            "同一卷必须被判定为同卷",
            Volumes.sameVolume("$physical/rep", "$physical/rep/parent", mounts),
        )
    }
}
