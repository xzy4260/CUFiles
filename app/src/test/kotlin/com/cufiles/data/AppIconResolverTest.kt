package com.cufiles.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * `Android/data` 应用图标链路的纯逻辑测试。
 *
 * 覆盖三块**不依赖真实 Android 运行时**的决定性逻辑：
 *
 * 1. [AndroidAppDirs] —— 哪个目录名算包名（判错的后果是给普通文件夹贴错图标）；
 * 2. [IconCacheCore] 的缓存与线程语义 —— 命中不重查、未命中要记住、
 *    加载必须在 IO 调度器上（判错的后果是主线程 Binder 往返导致掉帧）；
 * 3. [AppIconResolver.scaledBounds] —— 等比缩放几何（判错的后果是图标形变）。
 *
 * ## 为什么测 [IconCacheCore] 而不是直接测 `AppIconResolver.icon`
 *
 * 后者的产物是 `android.graphics.Bitmap`，而 JVM 单测里 `android.jar` 全是桩：
 * `Bitmap.createBitmap` 返回 null、`Canvas` 什么都不画。直接测它只能测到「返回 null」，
 * 而「命中不重查」这类**真正会出错**的语义恰好被这条 null 掩盖。把产物抽成类型
 * 参数后，缓存 / 线程 / 失败回退三条都能断言。
 *
 * 真实 `PackageManager.getApplicationIcon` 的端到端验收放在
 * `docs/T2-APPICONS-DHIZUKU.md` 的设备截图里 —— 那是本机唯一能证明
 * 「Chrome 图标真的画出来了」的形式。
 */
class AppIconResolverTest {

    // ---------------------------------------------------------------------
    // 1. AndroidAppDirs：目录名 → 包名
    // ---------------------------------------------------------------------

    @Test
    fun `android data and obb children are treated as package names`() {
        assertEquals(
            "com.android.chrome",
            AndroidAppDirs.packageNameFor("/storage/emulated/0/Android/data", "com.android.chrome"),
        )
        assertEquals(
            "com.example.game",
            AndroidAppDirs.packageNameFor("/storage/emulated/0/Android/obb", "com.example.game"),
        )
        // 末尾斜杠、SD 卡卷都要认得。
        assertEquals(
            "com.android.chrome",
            AndroidAppDirs.packageNameFor("/storage/emulated/0/Android/data/", "com.android.chrome"),
        )
        assertEquals(
            "com.foo.bar",
            AndroidAppDirs.packageNameFor("/storage/1234-5678/Android/data", "com.foo.bar"),
        )
    }

    @Test
    fun `other directories never produce an app package`() {
        // 同层但不是应用数据根：普通文件夹，绝不能被当成包名。
        assertNull(AndroidAppDirs.packageNameFor("/storage/emulated/0/Download", "com.android.chrome"))
        assertNull(AndroidAppDirs.packageNameFor("/storage/emulated/0/Android", "data"))
        // `Android/media` 刻意排除（媒体目录，图标按包名贴会误导）。
        assertNull(AndroidAppDirs.packageNameFor("/storage/emulated/0/Android/media", "com.android.chrome"))
        // 更深的层级不处理：`Android/data/com.android.chrome/files` 的 `files` 不是包名。
        assertNull(
            AndroidAppDirs.packageNameFor("/storage/emulated/0/Android/data/com.android.chrome", "files"),
        )
        // 名字相近但不是：`Android/datax` 不是应用数据根。
        assertNull(AndroidAppDirs.packageNameFor("/storage/emulated/0/Android/datax", "com.android.chrome"))
    }

    @Test
    fun `names that are not package-shaped are rejected before any lookup`() {
        // 真实的 ROM 会出现这类残留：不是包名，别浪费一次 PackageManager 查询。
        for (name in listOf("", "tmp", "~", ".trash", "files", "com", "com.", ".com.foo", "com..foo")) {
            assertNull(
                "「$name」不该被当作包名",
                AndroidAppDirs.packageNameFor("/storage/emulated/0/Android/data", name),
            )
        }
        // 下划线与数字在包名里合法（`com.android.chrome_1`、`com.a1.b2`）。
        assertNotNull(AndroidAppDirs.packageNameFor("/storage/emulated/0/Android/data", "com.android.chrome_1"))
        assertNotNull(AndroidAppDirs.packageNameFor("/storage/emulated/0/Android/data", "com.a1.b2"))
    }

    @Test
    fun `isAppDataRoot matches only the two data roots`() {
        assertTrue(AndroidAppDirs.isAppDataRoot("/storage/emulated/0/Android/data"))
        assertTrue(AndroidAppDirs.isAppDataRoot("/storage/emulated/0/Android/obb"))
        assertTrue(AndroidAppDirs.isAppDataRoot("/storage/emulated/0/Android/obb/"))
        assertTrue(!AndroidAppDirs.isAppDataRoot("/storage/emulated/0/Android"))
        assertTrue(!AndroidAppDirs.isAppDataRoot("/storage/emulated/0/Android/data/com.android.chrome"))
        assertTrue(!AndroidAppDirs.isAppDataRoot("/storage/emulated/0/AndroidDatable"))
    }

    // ---------------------------------------------------------------------
    // 2. IconCacheCore：缓存 / 线程 / 失败回退
    // ---------------------------------------------------------------------

    @Test
    fun `successful load is cached and the second call does not touch the loader`() = runBlocking {
        val calls = AtomicInteger()
        val cache = IconCacheCore<String>(
            ioDispatcher = Dispatchers.Unconfined,
            load = { calls.incrementAndGet(); FakeDrawable() },
            rasterize = { _, sizePx -> "icon@${sizePx}px" },
        )

        val first = cache.get("com.android.chrome", 64)
        assertEquals("icon@64px", first)
        assertEquals(1, calls.get())

        val second = cache.get("com.android.chrome", 64)
        assertEquals("第二次必须命中缓存", first, second)
        assertEquals("缓存命中不该再查包", 1, calls.get())
        assertEquals(1, cache.loadCount)
        assertEquals(1, cache.hitCount)
    }

    @Test
    fun `different pixel sizes are cached separately`() = runBlocking {
        val calls = AtomicInteger()
        val cache = IconCacheCore<String>(
            ioDispatcher = Dispatchers.Unconfined,
            load = { calls.incrementAndGet(); FakeDrawable() },
            rasterize = { _, sizePx -> "icon@${sizePx}px" },
        )
        cache.get("com.android.chrome", 56)
        cache.get("com.android.chrome", 84)
        assertEquals("尺寸不同 = 不同的位图，必须各查一次", 2, calls.get())
    }

    @Test
    fun `missing package is remembered so it is not looked up twice`() = runBlocking {
        // 模拟「此包已卸载，但仍留有 Android/data 目录」。
        val calls = AtomicInteger()
        val cache = IconCacheCore<String>(
            ioDispatcher = Dispatchers.Unconfined,
            load = { calls.incrementAndGet(); null },
            rasterize = { _, _ -> "never" },
        )

        assertNull("拿不到图标必须返回 null（调用方回退文件夹图标）", cache.get("com.gone.app", 64))
        assertNull(cache.get("com.gone.app", 64))
        assertEquals("未命中也要缓存，别每帧抛一次 NameNotFoundException", 1, calls.get())
    }

    @Test
    fun `a throwing rasterizer degrades to null instead of propagating`() = runBlocking {
        val calls = AtomicInteger()
        val cache = IconCacheCore<String>(
            ioDispatcher = Dispatchers.Unconfined,
            load = { calls.incrementAndGet(); FakeDrawable() },
            rasterize = { _, _ -> throw IllegalStateException("ROM 的 Drawable 画不出来") },
        )
        assertNull("图标是装饰，异常绝不能冒泡到列表", cache.get("com.android.chrome", 64))
        // 失败也要记住，避免每帧重试。
        assertNull(cache.get("com.android.chrome", 64))
        assertEquals(1, calls.get())
    }

    @Test
    fun `illegal arguments short circuit without loading`() = runBlocking {
        val calls = AtomicInteger()
        val cache = IconCacheCore<String>(
            ioDispatcher = Dispatchers.Unconfined,
            load = { calls.incrementAndGet(); FakeDrawable() },
            rasterize = { _, sizePx -> "icon@${sizePx}px" },
        )
        assertNull(cache.get("", 64))
        assertNull(cache.get("com.android.chrome", 0))
        assertNull(cache.get("com.android.chrome", -8))
        assertEquals(0, calls.get())
    }

    @Test
    fun `loads happen on the injected io dispatcher not on the caller thread`() = runBlocking {
        // `Dispatchers.Unconfined` 会在调用线程上直接跑，测不出线程语义；
        // 这里用真实的 IO 调度器，并记录加载器被调用时所在的线程。
        val loaderThread = arrayOfNulls<Thread>(1)
        val cache = IconCacheCore<String>(
            ioDispatcher = Dispatchers.IO,
            load = {
                loaderThread[0] = Thread.currentThread()
                FakeDrawable()
            },
            rasterize = { _, sizePx -> "icon@${sizePx}px" },
        )
        cache.get("com.android.chrome", 64)
        val thread = loaderThread[0]
        assertNotNull("加载器必须真的被调用", thread)
        assertTrue(
            "图标加载必须在 IO 线程上，不能在调用（主）线程上跑：${thread!!.name}",
            thread != Thread.currentThread(),
        )
        assertTrue(
            "应落在 Dispatchers.IO 的线程池里，实际 ${thread.name}",
            thread.name.contains("DefaultDispatcher") || thread.name.contains("IO"),
        )
    }

    @Test
    fun `clear drops both caches`() = runBlocking {
        val calls = AtomicInteger()
        val cache = IconCacheCore<String>(
            ioDispatcher = Dispatchers.Unconfined,
            load = { calls.incrementAndGet(); FakeDrawable() },
            rasterize = { _, sizePx -> "icon@${sizePx}px" },
        )
        cache.get("com.android.chrome", 64)
        cache.clear()
        cache.get("com.android.chrome", 64)
        assertEquals("clear 之后必须重新加载", 2, calls.get())
    }

    // ---------------------------------------------------------------------
    // 3. SimpleLruCache：淘汰语义（缓存真值，不依赖 android.jar 桩）
    // ---------------------------------------------------------------------

    @Test
    fun `lru cache evicts the least recently used entry`() {
        val cache = SimpleLruCache<String, Int>(2)
        cache.put("a", 1)
        cache.put("b", 2)
        // 访问 a，让 b 变成「最久未使用」。
        assertEquals(1, cache.get("a"))
        cache.put("c", 3)
        assertEquals("a 刚被访问过，不该被淘汰", 1, cache.get("a"))
        assertNull("b 才是 LRU，应被淘汰", cache.get("b"))
        assertEquals(3, cache.get("c"))
        assertEquals(2, cache.size)
    }

    @Test
    fun `cache key includes the pixel size`() {
        assertEquals(
            "同样的输入必须得到同样的键（否则缓存永远不命中）",
            AppIconResolver.keyOf("com.android.chrome", 64),
            AppIconResolver.keyOf("com.android.chrome", 64),
        )
        assertTrue(
            "同一包名不同尺寸必须是不同的键",
            AppIconResolver.keyOf("com.android.chrome", 64) != AppIconResolver.keyOf("com.android.chrome", 84),
        )
    }

    // ---------------------------------------------------------------------
    // 4. scaledBounds：等比缩放几何
    // ---------------------------------------------------------------------

    @Test
    fun `a square icon fills the target box`() {
        val bounds = AppIconResolver.scaledBounds(48, 48, 64)!!
        assertEquals(0, bounds[0])
        assertEquals(0, bounds[1])
        assertEquals(64, bounds[2])
        assertEquals(64, bounds[3])
    }

    @Test
    fun `a wide icon is letterboxed vertically and centered`() {
        // 200×100 → 目标 64：宽贴合 64、高 32，上下各留 16。
        val bounds = AppIconResolver.scaledBounds(200, 100, 64)!!
        assertEquals(0, bounds[0])
        assertEquals(16, bounds[1])
        assertEquals(64, bounds[2])
        assertEquals(48, bounds[3])
    }

    @Test
    fun `a tall icon is pillarboxed horizontally and centered`() {
        // 100×200 → 目标 64：高贴合 64、宽 32，左右各留 16。
        val bounds = AppIconResolver.scaledBounds(100, 200, 64)!!
        assertEquals(16, bounds[0])
        assertEquals(0, bounds[1])
        assertEquals(48, bounds[2])
        assertEquals(64, bounds[3])
    }

    @Test
    fun `drawables without intrinsic size fill the box`() {
        val bounds = AppIconResolver.scaledBounds(0, 0, 64)!!
        assertEquals(0, bounds[0])
        assertEquals(0, bounds[1])
        assertEquals(64, bounds[2])
        assertEquals(64, bounds[3])
        // 只有一维缺失也要铺满（不做等比，因为没有比例可言）。
        assertEquals(64, AppIconResolver.scaledBounds(0, 100, 64)!![2])
    }

    @Test
    fun `scaled bounds never collapse to zero pixels`() {
        // 100000×1 这种极端比例：高度会舍入成 0，必须兜到 1px，否则整条不可见。
        val bounds = AppIconResolver.scaledBounds(100_000, 1, 64)!!
        val height = bounds[3] - bounds[1]
        assertTrue("高度至少 1px，实际 $height", height >= 1)
        assertTrue("宽度不能超出目标，实际 ${bounds[2]}", bounds[2] <= 64)
    }

    @Test
    fun `illegal target size yields null`() {
        assertNull(AppIconResolver.scaledBounds(48, 48, 0))
        assertNull(AppIconResolver.scaledBounds(48, 48, -1))
    }

    /** 一个只有尺寸的假 `Drawable`；`android.jar` 是桩，构造本身不会真的分配资源。 */
    private class FakeDrawable(
        private val width: Int = 48,
        private val height: Int = 48,
    ) : android.graphics.drawable.Drawable() {
        override fun draw(canvas: android.graphics.Canvas) = Unit

        override fun setAlpha(alpha: Int) = Unit

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) = Unit

        @Deprecated("Deprecated on newer SDKs, but still abstract in the stub")
        override fun getOpacity(): Int = 255

        override fun getIntrinsicWidth(): Int = width

        override fun getIntrinsicHeight(): Int = height
    }
}
