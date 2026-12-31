package com.cufiles.guard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.65 用户十条反馈的源码级守门。
 *
 * 这些改动大多是“接线 / 结构”型修复（超时兜底、启动校验、图标替换、键盘收放、
 * 箭头旋转、空 anchorContent、去掉灰字），没有 Compose UI test 时只能靠源码断言
 * 防止下一个人重构时悄悄改回去。每条失败信息都指向对应用户原话。
 */
class Release065GuardTest {

    private val repoRoot: File = File("..").takeIf { File(it, "app/src/main").exists() }
        ?: File(".")

    private fun read(relative: String): String {
        val f = File(repoRoot, relative)
        assertTrue("源码文件不存在：${f.absolutePath}", f.exists())
        return f.readText(Charsets.UTF_8)
    }

    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//.*$"""), "")
            .replace(Regex("""(?m)\s+//.*$"""), "")

    private fun source(relative: String): String =
        stripComments(read("app/src/main/kotlin/com/cufiles/$relative"))

    // ---------------------------------------------- ①⑤ 转圈 / 失败目录不再无限加载

    @Test
    fun `browser state has timeout and exception safety for directory loads`() {
        val state = source("ui/browser/BrowserState.kt")
        assertTrue("load 必须走带超时与异常兜底的 safeList", state.contains("safeList("))
        assertTrue("目录读取必须 withTimeout 才不会再无限转圈", state.contains("withTimeout(loadTimeoutMs)"))
        assertTrue("超时必须落成 IoFailure", state.contains("DirectoryLoadTimeoutFailure"))
        assertTrue("必须捕获 TimeoutCancellationException", state.contains("TimeoutCancellationException"))
        assertTrue("必须捕获仓库抛出的 Throwable", Regex("""catch\s*\(\s*t\s*:\s*Throwable\s*\)""").containsMatchIn(state))
        assertTrue("load/refreshBoth/refreshPane 都走 safeList", state.split("safeList(").size >= 4)
    }

    @Test
    fun `hybrid repository catches level exceptions and container hangs`() {
        val repo = source("data/HybridFileRepository.kt")
        assertTrue("每一级调用必须走 safeCall 异常兜底", repo.contains("safeCall("))
        assertTrue("异常不能冒泡到 BrowserState", Regex("""catch\s*\(\s*t\s*:\s*Throwable\s*\)""").containsMatchIn(repo))
        assertTrue("容器读取（/storage 与 /storage/emulated）要有硬超时", repo.contains("withTimeoutOrNull(CONTAINER_LIST_TIMEOUT_MS)"))
        assertTrue("容器超时/失败按虚拟子文件夹兜底", repo.contains("virtualFallback()") && repo.contains("fallbackChildName"))
    }

    // ---------------------------------------------- ② 授权器启动校验 + 失效提示

    @Test
    fun `startup authorization health check is wired end to end`() {
        val probe = source("ui/grant/GrantProbe.kt")
        val store = source("data/GrantStateStore.kt")
        val nav = source("ui/AppNavHost.kt")
        val settings = source("ui/settings/SettingsGrantSection.kt")

        assertTrue("GrantProbe 必须提供启动检查", probe.contains("checkAuthorizedOnStart("))
        assertTrue("启动检查必须只探测曾授权通道", probe.contains("GrantStateStore.authorizedMethods"))
        assertTrue("启动检查必须等待 Shizuku binder 宽限窗口，不能误报", probe.contains("ShizukuBinderBridge.GRACE_WINDOW_MS"))
        assertTrue("GrantProbe.refresh 必须把 Root 结论写回 RootAvailabilityCache", probe.contains("RootAvailabilityCache.update("))
        assertTrue("授权探测后必须对账健康度", probe.contains("GrantStateStore.recordHealth("))

        assertTrue("授权状态必须持久化曾授权集合", store.contains("KEY_AUTHORIZED"))
        assertTrue("授权状态必须持久化失效集合", store.contains("KEY_INVALID"))
        assertTrue("失效集合要有响应式 StateFlow", store.contains("val invalidMethods: StateFlow"))
        assertTrue("必须有纯函数对账规则", store.contains("fun reconcileHealth("))
        assertTrue("Connected 不能算失效", store.contains("is GrantAvailability.Connecting -> Unit"))

        assertTrue("每次进入 app（ON_RESUME）必须触发已授权检查", nav.contains("LifecycleEventEffect(Lifecycle.Event.ON_RESUME)"))
        assertTrue("启动检查必须在 AppNavHost 调用", nav.contains("GrantProbe.checkAuthorizedOnStart("))
        assertTrue("失效时必须提示", nav.contains("grant_startup_expired"))
    }

    @Test
    fun `settings shows expired label and a reauthorize button`() {
        val settings = source("ui/settings/SettingsGrantSection.kt")
        assertTrue("设置页必须订阅失效集合", settings.contains("GrantStateStore.invalidMethods.collectAsState()"))
        assertTrue("卡片必须接收 expired 状态", Regex("""expired\s*=\s*method\s+in\s+invalidMethods""").containsMatchIn(settings))
        assertTrue("设置页必须渲染「授权失效」文案资源", settings.contains("R.string.settings_grant_status_expired"))
        assertTrue("失效时按钮文案应为重新授权", settings.contains("R.string.settings_grant_action_renew"))
        assertTrue("必须把 expired 传给 actionLabel", Regex("""actionLabel\s*\(\s*firstProbe\s*,\s*busy\s*,\s*showExpired\s*\)""").containsMatchIn(settings))
    }

    // ---------------------------------------------- ③④ 图标统一 + 授权按钮重做

    @Test
    fun `three grant icons are custom monochrome assets used by both screens`() {
        // 0.1.75：三条通道图标由 144px 位图升级为可缩放矢量 XML（任意密度清晰）。
        listOf(
            "ic_grant_native.xml",
            "ic_grant_shizuku.xml",
            "ic_grant_root.xml",
        ).forEach { name ->
            val f = File(repoRoot, "app/src/main/res/drawable/$name")
            assertTrue("缺少授权图标矢量资源：$name", f.isFile && f.length() > 0)
            val text = f.readText()
            assertTrue("$name 必须是 vector drawable", text.contains("<vector"))
            assertTrue("$name 必须包含 pathData", text.contains("android:pathData="))
            val legacyPng = File(repoRoot, "app/src/main/res/drawable-xxhdpi/${name.removeSuffix(".xml")}.png")
            assertTrue("旧位图 ${legacyPng.name} 必须移除，避免密度目录继续覆盖矢量", !legacyPng.exists())
        }
        val widgets = source("ui/grant/GrantWidgets.kt")
        assertTrue("图标必须通过 painterResource 加载并可 tint", widgets.contains("painterResource(method.grantIconRes())") && widgets.contains("tint = tint"))
        assertTrue("原生图标改用定制资源", widgets.contains("R.drawable.ic_grant_native"))
        assertTrue("Shizuku 图标使用官方 logo 反色处理的资源", widgets.contains("R.drawable.ic_grant_shizuku"))
        assertTrue("Root 图标改用定制资源", widgets.contains("R.drawable.ic_grant_root"))
        assertTrue("引导使用统一授权图标", source("ui/grant/GuideAccess.kt").contains("GrantMethodIcon("))
        assertTrue("设置页使用统一图标组件", source("ui/settings/SettingsGrantSection.kt").contains("GrantMethodIcon("))
    }

    @Test
    fun `grant action buttons share a real press animation implementation`() {
        val widgets = source("ui/grant/GrantWidgets.kt")
        val screen = source("ui/grant/GuideAccess.kt")
        val settings = source("ui/settings/SettingsGrantSection.kt")
        assertTrue("按钮必须监听按压态", widgets.contains("collectIsPressedAsState()"))
        assertTrue("按钮必须用弹簧缩放", widgets.contains("grantActionButtonPressScale") && widgets.contains("Motion.folme("))
        assertTrue("按钮必须有 graphicsLayer 缩放", widgets.contains("scaleX = pressScale"))
        assertTrue("按钮标签切换要有过渡动画", widgets.contains("AnimatedContent(") && widgets.contains("grantActionButtonLabel"))
        assertTrue("授权页必须使用共享按钮", screen.contains("GrantActionButton("))
        assertTrue("设置页必须使用共享按钮", settings.contains("GrantActionButton("))
        assertFalse(
            "移除旧的静态 0.97 缩放（不随按压变化、看着奇怪）",
            settings.contains("0.97f"),
        )
    }

    // ---------------------------------------------- ⑥ 去掉语言/风格/主题灰字

    @Test
    fun `language style theme rows no longer render grey summaries`() {
        val screen = source("ui/settings/SettingsScreen.kt")
        assertFalse("语言行下方灰字必须去掉", screen.contains("settings_language_summary"))
        assertFalse("风格行下方灰字必须去掉", screen.contains("settings_style_summary") || screen.contains("styleSummary"))
        assertFalse("主题行下方灰字必须去掉", screen.contains("settings_theme_summary"))
        assertTrue("文件名行数说明应保留（不在本次去除范围内）", screen.contains("settings_file_name_lines_summary"))
    }

    // ---------------------------------------------- ⑦ 键盘切换面板跳动

    @Test
    fun `sheet popup animates ime inset with the same spring as panel height`() {
        val sheet = source("ui/glass/CuSheetPopup.kt")
        assertTrue("底部安全区必须走动画目标", sheet.contains("targetSafeBottomPx"))
        assertTrue("safeBottomPx 必须 animateFloatAsState", Regex("""val\s+safeBottomPx\s+by\s+animateFloatAsState\(""").containsMatchIn(sheet))
        assertTrue("安全区与面板高度必须用同一条弹簧", Regex("""label\s*=\s*"cuSheetPopupSafeBottom"""").containsMatchIn(sheet) && sheet.contains("Motion.sheetSlideProgress()"))
        assertTrue("目标高度必须按目标安全区计算，避免嵌套弹簧", sheet.contains("targetSafeHeight") && sheet.contains("hostHeight - safeTopPx - targetSafeBottomPx"))
        assertTrue("topPx 必须同时使用动画后的 safeBottomPx 与 heightAnim", Regex("""topPx\s*=\s*hostOrigin[^\n]*safeBottomPx\s*-\s*heightAnim""").containsMatchIn(sheet))
    }

    // ---------------------------------------------- ⑧ 选择器关闭不再弹输入法

    @Test
    fun `picker rows dismiss focus and ime before and after the dialog`() {
        val row = source("ui/remote/RemoteFormRow.kt")
        val start = row.indexOf("internal fun RemoteFormPickerRow(")
        val end = row.indexOf("internal fun RemoteFormSwitchRow(", start)
        assertTrue("找不到 RemoteFormPickerRow", start >= 0 && end > start)
        val block = row.substring(start, end)
        assertTrue("必须获取 LocalFocusManager", block.contains("LocalFocusManager.current"))
        assertTrue("必须强制清焦点", block.contains("clearFocus(force = true)"))
        assertTrue("必须获取 LocalSoftwareKeyboardController", block.contains("LocalSoftwareKeyboardController.current"))
        assertTrue("必须隐藏输入法", block.contains(".hide()"))
        assertTrue("展开/收起都要收键盘", block.contains("onExpandedChange ="))
        assertTrue("关闭后补帧再收一次，覆盖 Dialog 窗口焦点恢复", block.contains("withFrameNanos"))
        assertTrue("选择选项时也要先收键盘", block.contains("onSelectedIndexChange ="))
    }

    // ---------------------------------------------- ⑨ 高级设置箭头动画

    @Test
    fun `advanced settings arrow rotates with an animation`() {
        val row = source("ui/remote/RemoteFormRow.kt")
        val form = source("ui/remote/RemoteCredentialForm.kt")
        val start = row.indexOf("internal fun RemoteFormActionRow(")
        assertTrue("找不到 RemoteFormActionRow", start >= 0)
        val block = row.substring(start, minOf(row.length, start + 2200))
        assertTrue("ActionRow 必须接收旋转参数", block.contains("symbolRotation"))
        assertTrue("旋转必须走 animateFloatAsState", block.contains("animateFloatAsState("))
        assertTrue("图标必须用 graphicsLayer rotationZ 旋转", Regex("""graphicsLayer\s*\{\s*rotationZ\s*=\s*animatedRotation\s*\}""").containsMatchIn(block))
        assertTrue("高级设置必须传旋转角度", form.contains("symbolRotation = if (handle.state.advancedExpanded) -90f else 0f"))
        assertFalse("高级设置不得再直接切换 up 符号", Regex("""CuSymbols\.up\s+else\s+CuSymbols\.chevronForward""").containsMatchIn(form))
    }

    // ---------------------------------------------- ⑩ 侧栏加号保留形变动画（0.1.66 更正）

    @Test
    fun `protocol morph menu renders the plus icon copy with geometry linked alpha`() {
        val picker = source("ui/remote/RemoteProtocolPicker.kt")
        val callStart = picker.indexOf("CuGlassMorphPanel(")
        val anchorStart = picker.indexOf("anchorContent =", callStart)
        val brace = picker.indexOf("{", anchorStart)
        var depth = 0
        var end = brace
        for (i in brace until picker.length) {
            when (picker[i]) {
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) { end = i; break } }
            }
        }
        assertTrue("找不到 CuProtocolMorphMenu 的 anchorContent 块", callStart >= 0 && anchorStart > callStart && end > brace)
        val block = picker.substring(brace + 1, end)
        assertTrue("加号 anchorContent 必须绘制 MiuixIcons.Symbol.Add，实际=${block.take(80)}", block.contains("MiuixIcons.Symbol.Add"))
        assertTrue("协议面板必须传 anchorAlpha = 0f", picker.contains("anchorAlpha = 0f"))
    }
}
