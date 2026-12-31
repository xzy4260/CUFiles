package com.cufiles.ui.browser

import com.cufiles.core.Capability
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.data.FileEntry
import com.cufiles.data.FileRepository
import com.cufiles.data.FileResult
import com.cufiles.data.HybridFileRepository
import com.cufiles.data.ListFilter
import com.cufiles.data.ShizukuAccess
import com.cufiles.data.SortOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **能力查询必须是"每个动作各问一次"** 的守门测试（0.1.24）。
 *
 * ## ⚠️ 这个文件的历史：我曾按一个**被推翻的判断**写它
 *
 * 队长一度报「长按菜单里『重命名』一直显示*正在判定是否可重命名*，`caps` 永不回填」。
 * 我据此实测到"一次长按要问 8 次 `capabilityOf`，每次都重跑 `availableLevels()`
 * ⇒ 8 次 binder 探测"，并**加了一个 2 秒的级别缓存**去"修"它。
 *
 * **后来队长用截图证明 `caps` 回填完全正常**（7 项全部启用、没有"正在判定"）——
 * 他先前看到的「永不回填」是 **dump 过早 + 点击坐标偏**（`TextView` 的 bounds
 * 与父节点可点击区不同，点在了行间缝隙上）。
 *
 * **⇒ 所以那个缓存是为一个不存在的缺陷做的优化，已回退。**
 * 本文件因此**只剩一条真正的不变量**：每个动作的答案**本来就不同**，
 * 高效实现也**不能**为了省事把它们合并成一次查询。
 *
 * ## 为什么这条值得留
 *
 * `LocalCapabilities.of` 对同一位置给出**互相矛盾**的答案，而且那是**正确**的：
 *
 * | 动作 | 卷根 `/storage/emulated/0` |
 * |---|---|
 * | `WRITE_STREAM` / `CREATE` | ✅ 允许（往里放东西是正常的） |
 * | `RENAME` / `DELETE` / `MOVE` | ❌ 拒绝（`VIRTUAL_ROOT`） |
 *
 * 这正是 §7.8 修对的那条区分。**若有人为了性能把它合并成一次查询，
 * 就会把「卷根不可删但可写入」重新抹平** —— 而那会让「复制到右栏」在
 * 默认布局（右栏停在根）下永久不可用。
 */
class CapabilityPerActionTest {

    private val location = FileLocation.LocalPath.of("/storage/emulated/0/rep/a.txt")

    private fun nativeLevel(): FileRepository = object : FileRepository {
        override suspend fun list(location: FileLocation, sort: SortOrder, filter: ListFilter) =
            FileResult.ok(emptyList<FileEntry>())
        override suspend fun existsAsDirectory(location: FileLocation) = true
        override fun parentOf(location: FileLocation): FileLocation? = null
        override suspend fun create(parent: FileLocation, name: String, directory: Boolean) =
            FileResult.fail(com.cufiles.data.FileOperationError.Unsupported)
        override fun localPathOf(location: FileLocation): String? = null
        override suspend fun capabilityOf(
            location: FileLocation, action: FileAction, entry: FileEntry?,
        ): Capability = Capability.allow()
    }

    private fun hybridWithCountingBinder(): Pair<HybridFileRepository, IntArray> {
        val binderQueries = intArrayOf(0)
        val level = nativeLevel()
        val repo = HybridFileRepository(
            native = { level },
            shizuku = { level },
            root = { level },
            rootOnly = { false },
            shizukuPermission = {
                binderQueries[0]++
                ShizukuAccess.Unknown
            },
            rootAvailable = { false },
            nativeAvailable = { true },
        )
        return repo to binderQueries
    }

    /**
     * **记录现状，不作为性能要求**：8 次查询会问 8 次可用级别。
     *
     * 这条断言的作用是**防止将来有人悄悄改了语义而不知道**：
     * 若哪天真的加了缓存，这条会红，逼着改它的人读到上面那段历史
     * （"缓存曾为不存在的缺陷而加，已回退"）。
     */
    @Test
    fun `each capability query re-evaluates the available levels`() = runBlocking {
        val (repo, binderQueries) = hybridWithCountingBinder()
        FileAction.entries.forEach { repo.capabilityOf(location, it) }
        repo.capabilityOf(location, FileAction.WRITE_STREAM)
        assertEquals(
            "8 次 capabilityOf ⇒ 8 次 availableLevels（当前实现，无缓存）",
            8,
            binderQueries[0],
        )
    }

    /**
     * **真正的守门**：每个动作的答案不同，且卷根的区分不能被抹平。
     */
    @Test
    fun `per-action differences must not be flattened at a volume root`() {
        val caps = com.cufiles.core.LocalCapabilities.of(writable = true, isVirtualRoot = true)
        assertTrue("卷根可写（§7.8 的修复：往里复制是正常需求）", caps.getValue(FileAction.WRITE_STREAM).allowed)
        assertTrue("卷根里可以新建", caps.getValue(FileAction.CREATE).allowed)
        assertFalse("卷根不可改名", caps.getValue(FileAction.RENAME).allowed)
        assertFalse("卷根不可删除", caps.getValue(FileAction.DELETE).allowed)
        assertFalse("卷根不可移动", caps.getValue(FileAction.MOVE).allowed)
        assertEquals(
            "原因必须是 VIRTUAL_ROOT（用户要求区分「虚拟根」与「权限不足」）",
            com.cufiles.core.CapabilityDenial.VIRTUAL_ROOT,
            caps.getValue(FileAction.RENAME).denial,
        )
    }
}
