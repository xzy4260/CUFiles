package com.cufiles.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * 0.1.76 守门：Shizuku 授权通道图标用官方矢量路径，并等比归一化到 24x24 视口中心，
 * 不能再像 0.1.75 那样直接放在 108 视口里导致 22dp 显示时偏左下、又小又歪。
 */
class Release076GuardTest {

    private fun repoRoot(): File {
        val cwd = File(System.getProperty("user.dir"))
        return listOf(cwd, File(cwd, "..")).firstOrNull {
            File(it, "app/src/main/res/drawable/ic_grant_shizuku.xml").isFile
        } ?: error("找不到仓库根目录")
    }

    private fun icon(): File = File(repoRoot(), "app/src/main/res/drawable/ic_grant_shizuku.xml")

    private fun attr(xml: String, name: String): Float {
        val m = Regex("""android:$name="(-?[0-9.]+)"""").find(xml)
            ?: error("缺少 android:$name")
        return m.groupValues[1].toFloat()
    }

    @Test
    fun `shizuku vector is uniformly scaled and centered in the 24dp viewport`() {
        val xml = icon().readText()
        assertTrue("仍是 24x24 矢量 drawable", xml.contains("android:viewportWidth=\"24\"") && xml.contains("android:viewportHeight=\"24\""))
        assertTrue("必须有等比 group 归一化", xml.contains("<group"))
        val sx = attr(xml, "scaleX")
        val sy = attr(xml, "scaleY")
        val tx = attr(xml, "translateX")
        val ty = attr(xml, "translateY")
        assertEquals("scaleX / scaleY 必须相等（不能拉伸扭曲）", sx, sy, 0.0001f)
        assertTrue("缩放系数应为约 0.3386（20 单位宽）", abs(sx - 0.338624f) < 0.0015f)

        // 官方猫头剪影路径原始紧致边界（viewport 108 下实测）：x 4.8515625..63.9140625, y 40.5..95.9765625
        val left = 4.8515625f * sx + tx
        val right = 63.9140625f * sx + tx
        val top = 40.5f * sy + ty
        val bottom = 95.9765625f * sy + ty
        assertEquals("水平中心必须落在 12", 12f, (left + right) / 2f, 0.02f)
        assertEquals("垂直中心必须落在 12", 12f, (top + bottom) / 2f, 0.02f)
        assertEquals("宽度归一化到 20 单位，与旧版/其它通道图标光学大小一致", 20f, right - left, 0.05f)
        assertTrue("不得超出 24x24 视口", left >= 1f && right <= 23f && top >= 1f && bottom <= 23f)
        assertTrue("高度约 18.79 单位", abs((bottom - top) - 18.79f) < 0.08f)
    }

    @Test
    fun `shizuku icon keeps official paths and no raster fallback`() {
        val root = repoRoot()
        val xml = File(root, "app/src/main/res/drawable/ic_grant_shizuku.xml").readText()
        assertTrue("保留官方猫头剪影主路径（含两只眼睛镂空子路径）", xml.contains("M64,57.5") && xml.contains("M28.25,63.25") && xml.contains("M46.75,72"))
        assertFalse("去掉背后小尺寸下显扭曲的装饰六边形", xml.contains("M64.22,36.3"))
        assertFalse("不保留半透明辅助路径", xml.contains("android:fillAlpha"))
        assertFalse("不得回退 PNG 位图", xml.contains("<bitmap"))
        assertFalse("旧 xxhdpi 位图不得存在（会覆盖矢量）", File(root, "app/src/main/res/drawable-xxhdpi/ic_grant_shizuku.png").exists())
        val widgets = File(root, "app/src/main/kotlin/com/cufiles/ui/grant/GrantWidgets.kt").readText()
        assertTrue("三通道仍统一通过 painterResource + tint 渲染", widgets.contains("painterResource(method.grantIconRes())") && widgets.contains("tint = tint"))
        assertTrue("Shizuku 通道仍映射到 ic_grant_shizuku", widgets.contains("GrantMethod.SHIZUKU -> R.drawable.ic_grant_shizuku"))
    }
}
