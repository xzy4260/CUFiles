package com.cufiles.ui.sidebar

import androidx.compose.ui.unit.dp

import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.core.PathBreadcrumb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.5.0 用户第 ⑧ ⑩ 条的**纯函数约束**（侧栏网络分组 / 远程面包屑 / 紧凑间距）。
 *
 * 与 [SidebarMetricsTest] 同一套思路：不测像素，只把"改动的边界"钉住，
 * 防止后来的人一次随手调整就把用户这一轮的反馈改回去。
 */
class SidebarNetworkTest {

    // ------------------------------------------------- ⑩ 远程面包屑

    /**
     * 远程路径**必须原样分段**，不能被本地别名表改写。
     *
     * 这是用户第 ⑩ 条「面包屑按实际获取到的远程根目录显示」的核心：
     * `Paths.normalize("/sdcard")` 会返回 `/storage/emulated/0`（那是**本机**的路径），
     * 而 FTP 服务器上的 `/sdcard` 就是它自己的 `/sdcard`。两者混用会让面包屑
     * 显示一个远程上根本不存在的目录。
     */
    @Test
    fun `remote path keeps its own segments instead of local aliases`() {
        val segments = PathBreadcrumb.split(
            FileLocation.RemotePath(GrantMethod.NATIVE, "/sdcard"),
        )
        assertEquals(1, segments.size)
        assertEquals("/sdcard", segments[0].name)
        // 关键断言：**没有**被改写成「内部存储」。
        assertFalse(
            "远程 /sdcard 被本地别名表改写成了「${segments[0].name}」",
            segments[0].name == PathBreadcrumb.ROOT_NAME,
        )
    }

    /** 远程多级路径逐段可点，且每一段都留在**同一条远程通道**上。 */
    @Test
    fun `remote breadcrumb segments stay on the remote channel`() {
        val segments = PathBreadcrumb.split(
            FileLocation.RemotePath(GrantMethod.NATIVE, "/share/media/music"),
        )
        assertEquals(listOf("/share", "media", "music"), segments.map { it.name })
        val locations = segments.map { it.location }
        assertTrue(
            "远程面包屑的分段位置必须都是 RemotePath",
            locations.all { it is FileLocation.RemotePath },
        )
        assertEquals(
            listOf("/share", "/share/media", "/share/media/music"),
            locations.map { (it as FileLocation.RemotePath).path },
        )
    }

    /** 远程根 `/` 只显示一段 `/`，不是「设备根目录」。 */
    @Test
    fun `remote root is a single root segment`() {
        val segments = PathBreadcrumb.split(
            FileLocation.RemotePath(GrantMethod.NATIVE, "/"),
        )
        assertEquals(1, segments.size)
        assertEquals("/", segments[0].name)
    }

    /** 远程路径的去冗余仍然生效（多余的 `/`、`.`、`..`），但**不做别名映射**。 */
    @Test
    fun `remote normalize collapses redundancy without aliasing`() {
        assertEquals("/a/b", PathBreadcrumb.normalizeRemotePath("/a//b/"))
        assertEquals("/a", PathBreadcrumb.normalizeRemotePath("/a/b/.."))
        assertEquals("/", PathBreadcrumb.normalizeRemotePath(""))
        // 别名**不**展开 —— 这是与 `Paths.normalize` 的唯一差别。
        assertEquals("/sdcard/x", PathBreadcrumb.normalizeRemotePath("/sdcard/x"))
        assertEquals(
            "/storage/emulated/0",
            com.cufiles.core.Paths.normalize("/sdcard/x").removeSuffix("/x"),
        )
    }

    /** 本地路径的显示**不受影响**（回归守卫：`/storage/emulated/0` 仍是「内部存储」）。 */
    @Test
    fun `local breadcrumb still uses the friendly storage name`() {
        val segments = PathBreadcrumb.split(FileLocation.LocalPath.of("/storage/emulated/0"))
        assertEquals(1, segments.size)
        assertEquals(PathBreadcrumb.ROOT_NAME, segments[0].name)
    }

    // ------------------------------------------------- ⑧ 面包屑紧凑

    /**
     * 段宽上限必须**比 1.4.0 的 148dp 更紧**，同时不能紧到读不出目录名。
     *
     * 132dp 的推导见 `Dimens.breadcrumbItemMaxWidth` 的注释：一栏 192dp 时
     * 148dp 让第二段只剩 44dp，132dp 后有 60dp（放得下 `DCIM` / `p01`）。
     */
    @Test
    fun `breadcrumb item max width is tighter but still readable`() {
        val max = com.cufiles.ui.Dimens.breadcrumbItemMaxWidth.value
        assertTrue("breadcrumbItemMaxWidth=$max 没有收窄（应 < 148dp）", max < 148f)
        assertTrue("breadcrumbItemMaxWidth=$max 太窄，4 字符目录名会被省略号吃掉", max >= 120f)
    }

    /** 横条自身的内边距必须是**减小**的方向（12dp 库默认 → 2dp@1.4.0 → 本轮更小）。 */
    @Test
    fun `breadcrumb inside margin is tighter than the library default`() {
        val h = com.cufiles.ui.Dimens.breadcrumbInsideHorizontal.value
        assertTrue("breadcrumbInsideHorizontal=$h 没有比库默认 12dp 更紧", h < 12f)
        assertTrue("breadcrumbInsideHorizontal=$h 不能为负：负 padding 会让触摸矩形溢出到 L 徽标上", h >= 0f)
        val v = com.cufiles.ui.Dimens.breadcrumbInsideVertical.value
        assertTrue("breadcrumbInsideVertical=$v 没有比库默认 8dp 更紧", v < 8f)
    }

    // ------------------------------------------------- ⑩ 侧栏网络分组

    /** 「后台连接」分组的显隐判据：**空列表时整体不渲染**（用户：连接上时才新增分组）。 */
    @Test
    fun `background connection group only shows when something is connected`() {
        assertFalse(hasBackgroundConnections(emptyList()))
        assertTrue(hasBackgroundConnections(listOf(fakeConnection())))
    }

    /** 两个空列表常量必须是**同一个实例**（避免每次重组都新建一个 List）。 */
    @Test
    fun `empty list constants are stable`() {
        assertTrue("NoNetworkConnections 不是单例", NoNetworkConnections === NoNetworkConnections)
        assertTrue("NoNetworkStores 不是单例", NoNetworkStores === NoNetworkStores)
        assertTrue(NoNetworkConnections.isEmpty())
        assertTrue(NoNetworkStores.isEmpty())
    }

    @Test
    fun `compact two line rows keep a touch target and room for the address`() {
        assertTrue(SidebarRowHeight.value in 48f..50f)
        val addressWidth = sidebarPanelWidth(360) - SidebarGroupHorizontalPadding * 2 - SidebarDividerInset - 10.dp
        assertTrue(addressWidth >= 170.dp)
    }

    private fun fakeConnection(): com.cufiles.data.remote.RemoteConnection {
        val config = com.cufiles.data.remote.RemoteConfig.draft(
            com.cufiles.data.remote.RemoteProtocol.FTP,
            id = "test",
        )
        return com.cufiles.data.remote.RemoteConnection(
            config = config,
            client = com.cufiles.data.remote.FakeRemoteClient(config),
            root = "/sdcard",
            connectedAt = 0L,
        )
    }
}
