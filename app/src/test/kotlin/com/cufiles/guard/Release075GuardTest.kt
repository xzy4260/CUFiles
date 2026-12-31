package com.cufiles.guard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.75 守门：
 * - 属性弹窗关闭时保留内容直到退场动画播完（propertiesShow / onDismissFinished）；
 * - 设置授权分组三条通道图标全部改用矢量 drawable，旧位图移除。
 */
class Release075GuardTest {

    private fun read(rel: String): String {
        val cwd = File(System.getProperty("user.dir"))
        val f = listOf(File(cwd, rel), File(cwd, "app/$rel")).firstOrNull { it.isFile }
            ?: error("找不到 $rel")
        return f.readText()
    }

    private fun stripComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var inBlock = false
        while (i < source.length) {
            if (inBlock) {
                if (source.startsWith("*/", i)) {
                    inBlock = false
                    i += 2
                } else {
                    i++
                }
            } else if (source.startsWith("/*", i)) {
                inBlock = true
                i += 2
            } else if (source.startsWith("//", i)) {
                val nl = source.indexOf('\n', i)
                if (nl < 0) break
                out.append('\n')
                i = nl + 1
            } else {
                out.append(source[i])
                i++
            }
        }
        return out.toString()
    }

    @Test
    fun `properties dialog keeps content mounted through close animation`() {
        val screen = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt"))
        assertTrue("属性显隐与目标分离", screen.contains("var propertiesShow by remember"))
        assertTrue("打开属性时 show 置 true", screen.contains("propertiesShow = true"))
        assertTrue("关闭请求只把 show 置 false（不立即卸载）", screen.contains("onDismiss = { propertiesShow = false }"))
        assertTrue("退场完成回调里才清 target", screen.contains("propertiesShow = false\n                        propertiesTarget = null"))
        val props = screen.substringAfter("private fun PropertiesDialog(").substringBefore("private fun PropertyRow(")
        assertTrue("PropertiesDialog 接收 show", props.contains("show: Boolean"))
        assertTrue("透传 onDismissFinished", props.contains("onDismissFinished = onDismissFinished"))
        assertTrue("使用 show 驱动弹窗", props.contains("show = show"))

        val overlays = stripComments(read("src/main/kotlin/com/cufiles/ui/glass/GlassOverlays.kt"))
        val glassDialog = overlays.substringAfter("fun CuGlassDialog(").substringBefore("fun BoxScope.CuBottomSheet(")
        assertTrue("CuGlassDialog 暴露必填 onDismissFinished（不得给空默认）", glassDialog.contains("onDismissFinished: () -> Unit,") && !glassDialog.contains("onDismissFinished: () -> Unit = {}"))
        assertTrue("GlassDialog 透传 onDismissFinished", glassDialog.contains("onDismissFinished = onDismissFinished"))
        assertTrue("非 glass 回退路径延时通知收尾", glassDialog.contains("delay(220)") && glassDialog.contains("onDismissFinished()"))
    }

    @Test
    fun `three grant channel icons are crisp vector drawables`() {
        listOf("native", "shizuku", "root").forEach { n ->
            val v = File(System.getProperty("user.dir"), "app/src/main/res/drawable/ic_grant_$n.xml").let {
                if (it.isFile) it else File("src/main/res/drawable/ic_grant_$n.xml")
            }
            assertTrue("缺少矢量图标 ic_grant_$n.xml", v.isFile)
            val text = v.readText()
            assertTrue("必须为 vector drawable", text.contains("<vector") && text.contains("android:pathData="))
            assertFalse("旧位图 ic_grant_$n.png 必须移除，避免高密度目录覆盖矢量", File(v.parentFile!!.parentFile, "drawable-xxhdpi/ic_grant_$n.png").exists())
        }
        assertTrue("原生图标为 Android 机器人路径", read("src/main/res/drawable/ic_grant_native.xml").contains("M17.6,9.49"))
        assertTrue("Shizuku 图标为官方单色矢量路径", read("src/main/res/drawable/ic_grant_shizuku.xml").contains("M64,57.5"))
        assertTrue("Root 图标为矢量终端框+提示符", read("src/main/res/drawable/ic_grant_root.xml").contains("strokeWidth=\"2\"") && read("src/main/res/drawable/ic_grant_root.xml").contains("M7.5,16.5"))
        val widgets = read("src/main/kotlin/com/cufiles/ui/grant/GrantWidgets.kt")
        assertTrue("三条通道仍走统一 painterResource + tint", widgets.contains("painterResource(method.grantIconRes())") && widgets.contains("tint = tint"))
        listOf("ic_grant_native", "ic_grant_shizuku", "ic_grant_root").forEach { assertTrue(widgets.contains("R.drawable.$it")) }
    }
}
