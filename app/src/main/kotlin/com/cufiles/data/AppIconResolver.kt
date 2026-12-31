package com.cufiles.data

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.Drawable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * `Android/data` / `Android/obb` 下的「应用目录 → 该应用的图标」解析器。
 *
 * ## 为什么需要它
 *
 * `Android/data/com.android.chrome` 这一层，目录名**就是包名**。系统文件管理器在这里
 * 显示的是对应 App 的图标（Chrome 是 Chrome 的彩色图标，不是一个通用文件夹），
 * 用户一眼就能认出「这是哪个应用的数据」。只显示文件夹图标的话，`com.android.chrome`
 * 与 `com.google.android.gms` 在视觉上没有任何区别，只能逐字读包名。
 *
 * 参照实现是 MP-Manager（`util/misc/PackageMetaCache.java`）：它用
 * `pm.getApplicationIcon(packageName)` 拿图标并缓存。我们做同样的事，但把三件事
 * 做严：
 *
 * 1. **绝不在主线程调 `getApplicationIcon`**。那是一次 Binder 往返 + 一次
 *    ResTable 解析，一屏 20 行就是 20 次 Binder；在列表滚动时必然掉帧。
 *    本类的 [icon] 一律在 [ioDispatcher] 上执行。
 * 2. **缩放发生在加载线程内**。系统给的 App 图标常见是 108–192dp 的自适应图标
 *    （foreground 甚至 512px），直接把 Drawable 交给绘制层，等于让每一帧都去缩放。
 *    这里一次性画进 [sizePx]² 的 Bitmap，绘制期只做贴图。
 * 3. **未命中也要缓存**。`Android/data` 里存在大量**不是包名**的目录
 *    （被删除应用留下的残留、某些 ROM 的临时目录）。对它们每次组合都去
 *    `getApplicationIcon` 抛一次 `NameNotFoundException`，异常构造本身就是开销。
 *    因此「查不到」也进 [missCache]。
 *
 * ## 缓存
 *
 * 两张 LRU（见 [SimpleLruCache]），默认 [DEFAULT_CACHE_SIZE] / [DEFAULT_MISS_CACHE_SIZE] 条
 * —— 与 MP-Manager 的 `ICON_CACHE_SIZE = 128` 同量级。键是 `包名@像素尺寸`：
 * 同一包名在不同尺寸下是不同的位图，不能共用。
 *
 * ## 为什么不用 `android.util.LruCache`
 *
 * MP-Manager 用的是 `android.util.LruCache`，语义上等价（按条目数淘汰的 LRU），
 * 但它在 **JVM 单测**里是**假的**：本工程的 `testOptions.unitTests.isReturnDefaultValues = true`
 * 让所有 android.jar 桩方法返回默认值，于是 `get()` 恒为 null、`put()` 静默丢弃 ——
 * 缓存看起来"接上了"，实际一条都没存。缓存命中 / 未命中是这里最需要钉死的两条路径
 * （未命中必须回退文件夹图标、命中必须不再查包），因此改用一份纯 JVM 的
 * [SimpleLruCache]：语义与 `android.util.LruCache` 一致，且能真被测到。
 *
 * ## 为什么返回 [Bitmap] 而不是 `Drawable`
 *
 * `Drawable` 是「还没栅格化的图」：它的 `draw()` 每次都要重新走一遍向量 / 位图
 * 缩放。把它交给 Compose 意味着**每一帧**都在缩放。返回已按目标尺寸画好的
 * [Bitmap]，绘制期就只剩一次贴图。
 *
 * 也刻意**不**返回 `ImageBitmap`：那是 Compose 的类型，`data/` 层不引入 UI 依赖。
 * UI 侧用 `remember(bitmap) { bitmap.asImageBitmap() }` 转一次即可（纯包装，零拷贝）。
 *
 * @param packageManager 平台包管理器；为 `null` 时（单测 / 无 Context）一切查询返回 `null`。
 * @param ioDispatcher 加载调度器，默认 [Dispatchers.IO]；单测可注入。
 * @param iconLoader 图标来源，默认走 `PackageManager.getApplicationIcon`。
 *   单测注入假实现即可覆盖缓存与缩放路径。
 */
class AppIconResolver(
    private val packageManager: PackageManager?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val iconLoader: ((String) -> Drawable?)? = null,
    private val rasterizer: (Drawable, Int) -> Bitmap? = { drawable, sizePx -> toScaledBitmap(drawable, sizePx) },
) {

    /**
     * 不依赖 `Bitmap` 的缓存内核：加载 → 栅格化 → 记账全在这里，`Bitmap` 只是它的
     * 产物类型参数。
     *
     * 单独拆出来是为了**真的能测**：JVM 单测里 `android.jar` 全是桩，
     * `Bitmap.createBitmap` 返回 null，于是任何以 `Bitmap` 为断言对象的路径都测不到。
     * 用 `Any` 当产物类型时，缓存 / 线程 / 失败回退三条决定性的语义都能被钉死。
     */
    private val core: IconCacheCore<Bitmap> = IconCacheCore(
        ioDispatcher = ioDispatcher,
        load = { packageName ->
            try {
                iconLoader?.invoke(packageName) ?: packageManager?.getApplicationIcon(packageName)
            } catch (_: Exception) {
                // 权限 / 资源损坏 / ROM 自定义实现抛什么都行：图标是装饰，绝不影响列表。
                null
            }
        },
        rasterize = rasterizer,
    )

    /** 实际加载次数（诊断日志用，不参与业务判定）。 */
    val loadCount: Int get() = core.loadCount

    /** 缓存命中次数（诊断日志用）。 */
    val hitCount: Int get() = core.hitCount

    /**
     * 取 [packageName] 的图标，等比缩放到 [sizePx] 见方。
     *
     * **一定在 [ioDispatcher] 上执行**，调用方（Compose）不需要也不应该自己切线程。
     *
     * @param packageName 包名（例如 `com.android.chrome`）。
     * @param sizePx 目标边长（像素）。调用方按 `dp × density` 换算后传入。
     * @return 已缩放的图标；包不存在 / 拿不到图标 / 参数非法时返回 `null`
     *   —— **调用方必须回退到文件夹图标**，不能显示空白。
     */
    suspend fun icon(packageName: String, sizePx: Int): Bitmap? = core.get(packageName, sizePx)

    /** 清空缓存（安装在运行期发生变化时调用；本应用目前不监听安装广播，保留接口）。 */
    fun clear() {
        core.clear()
    }

    internal companion object {

        /** 默认缓存条目数（与 MP-Manager 的 `ICON_CACHE_SIZE = 128` 同量级）。 */
        const val DEFAULT_CACHE_SIZE: Int = 128

        /** 「查不到」记录的条目数；远小于成功缓存，因为残留目录名重复率低。 */
        const val DEFAULT_MISS_CACHE_SIZE: Int = 256

        /** 缓存键：同名不同尺寸是不同的位图。 */
        fun keyOf(packageName: String, sizePx: Int): String = "$packageName@$sizePx"

        /** 进程级单例，避免每个列表行各建一份缓存（缓存只有在共享时才有意义）。 */
        @Volatile
        private var shared: AppIconResolver? = null

        /** 取（并懒建）绑定到 [context] 的包管理器的共享实例。 */
        fun get(context: Context): AppIconResolver {
            shared?.let { return it }
            return synchronized(this) {
                shared ?: AppIconResolver(context.applicationContext.packageManager).also { shared = it }
            }
        }

        /** 单测复位用。 */
        internal fun resetForTest() {
            synchronized(this) { shared = null }
        }

        /**
         * 把任意 `Drawable` 等比画进 [sizePx]² 的透明画布（居中）。
         *
         * 几何计算全部委托给纯函数 [scaledBounds]（可被 JVM 单测钉死），这里只做
         * `Bitmap` 创建与绘制两个 Android 动作。任何一步失败都返回 `null`
         * —— 图标缺失必须回退成文件夹图标，绝不能把异常抛进列表。
         */
        internal fun toScaledBitmap(drawable: Drawable, sizePx: Int): Bitmap? {
            if (sizePx <= 0) return null
            val bounds = scaledBounds(drawable.intrinsicWidth, drawable.intrinsicHeight, sizePx)
                ?: return null
            val bitmap = try {
                Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            } catch (_: Throwable) {
                // OutOfMemoryError / IllegalArgumentException / 单测里的桩实现都在这里收口。
                return null
            }
            val canvas = Canvas(bitmap)
            try {
                drawable.bounds = Rect(bounds[0], bounds[1], bounds[2], bounds[3])
                drawable.draw(canvas)
            } catch (_: Throwable) {
                return null
            }
            return bitmap
        }

        /**
         * 等比缩放后的绘制矩形（纯函数，零 Android 依赖）。
         *
         * 规则：
         * - 宽高**都**大于 0 时按 `min(targetW/w, targetH/h)` 等比缩；
         * - 任一维 `<= 0`（无固有尺寸的 Drawable，例如某些 `ColorDrawable`）
         *   直接铺满 `[0, 0, size, size]`；
         * - 结果**居中**，且宽高至少 1px（避免舍入成 0 后什么都不画）。
         *
         * @return `IntArray(4)` = `[left, top, right, bottom]`；[sizePx] 非法时 `null`。
         */
        internal fun scaledBounds(intrinsicWidth: Int, intrinsicHeight: Int, sizePx: Int): IntArray? {
            if (sizePx <= 0) return null
            if (intrinsicWidth <= 0 || intrinsicHeight <= 0) {
                return intArrayOf(0, 0, sizePx, sizePx)
            }
            val scale = min(sizePx.toFloat() / intrinsicWidth, sizePx.toFloat() / intrinsicHeight)
            val width = max(1, (intrinsicWidth * scale).roundToInt()).coerceAtMost(sizePx)
            val height = max(1, (intrinsicHeight * scale).roundToInt()).coerceAtMost(sizePx)
            val left = (sizePx - width) / 2
            val top = (sizePx - height) / 2
            return intArrayOf(left, top, left + width, top + height)
        }
    }
}

/**
 * 「加载 → 栅格化 → 记账」的缓存内核，**与具体图形类型无关**。
 *
 * @param T 栅格化后的产物（生产环境是 `android.graphics.Bitmap`，单测里可以是任意占位）。
 *
 * 为什么单独立一个类而不是写在 [AppIconResolver] 里：JVM 单测中 `android.jar`
 * 全是桩 —— `Bitmap.createBitmap` 返回 null，任何以 `Bitmap` 为断言对象的路径
 * 都断言不了。把产物抽成类型参数后，「命中不重查」「未命中要记住」「只在 IO 线程
 * 加载」三条决定性语义都能用假产物钉死。
 *
 * 语义（三条硬规则）：
 * 1. **命中缓存不重查**：命中次数计入 [hitCount]，`load` 不会被调用第二次；
 * 2. **未命中也要记住**：`load` 返回 null 或 `rasterize` 返回 null，都进 [missCache]，
 *    避免每帧抛一次 `NameNotFoundException`；
 * 3. **只在 [ioDispatcher] 上加载**：命中在调用线程上直接返回（省一次调度），
 *    未命中一律 `withContext(ioDispatcher)`，并用双重检查避免并发重复加载。
 *
 * @param load 取原始 `Drawable`（可能返回 null）。
 * @param rasterize 把 `Drawable` 画成目标尺寸的产物；返回 null 视为「这个包没有可用图标」。
 */
internal class IconCacheCore<T : Any>(
    private val ioDispatcher: CoroutineDispatcher,
    private val load: (String) -> Drawable?,
    private val rasterize: (Drawable, Int) -> T?,
) {

    /** 成功产物，键为 `包名@像素尺寸`。 */
    private val iconCache = SimpleLruCache<String, T>(AppIconResolver.DEFAULT_CACHE_SIZE)

    /** 已知查不到的键。`LruCache` 语义不接受 null value，所以单开一张表。 */
    private val missCache = SimpleLruCache<String, Boolean>(AppIconResolver.DEFAULT_MISS_CACHE_SIZE)

    /** 实际加载次数（诊断日志用）。 */
    @Volatile
    var loadCount: Int = 0
        private set

    /** 缓存命中次数（诊断日志用）。 */
    @Volatile
    var hitCount: Int = 0
        private set

    /** 取产物；参数非法、包不存在、栅格化失败一律返回 null。 */
    suspend fun get(packageName: String, sizePx: Int): T? {
        if (packageName.isEmpty() || sizePx <= 0) return null
        val key = AppIconResolver.keyOf(packageName, sizePx)
        // 快路径在切线程之前：命中缓存时不值得再排一次 IO 任务。
        iconCache.get(key)?.let {
            hitCount++
            return it
        }
        if (missCache.get(key) == true) {
            hitCount++
            return null
        }
        return withContext(ioDispatcher) {
            // 双重检查：并发的两行可能同时没命中，先到的那次已经写好了缓存。
            iconCache.get(key)?.let { return@withContext it }
            if (missCache.get(key) == true) return@withContext null
            loadCount++
            val scaled = load(packageName)?.let { drawable ->
                try {
                    rasterize(drawable, sizePx)
                } catch (_: Exception) {
                    null
                }
            }
            if (scaled == null) {
                missCache.put(key, true)
                null
            } else {
                iconCache.put(key, scaled)
                scaled
            }
        }
    }

    /** 清空两张表。 */
    fun clear() {
        iconCache.evictAll()
        missCache.evictAll()
    }
}

/**
 * 最小 LRU 缓存：`LinkedHashMap(accessOrder = true)` + 自加锁。
 *
 * 语义与 `android.util.LruCache` 等价（按**条目数**淘汰、访问即刷新顺序），
 * 但纯 JVM 可测（原因见 [AppIconResolver] 类注释）。
 *
 * 线程安全由内部锁保证：Compose 会在主线程读（快路径），加载线程会写，
 * 两边并发访问同一份缓存是常态。
 *
 * @param maxSize 最多缓存多少个条目（必须 > 0）。
 */
internal class SimpleLruCache<K : Any, V : Any>(private val maxSize: Int) {

    private val map = object : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean =
            size > maxSize
    }

    private val lock = Any()

    /** 取；不存在返回 `null`。命中会把它移到「最近使用」端。 */
    fun get(key: K): V? = synchronized(lock) { map[key] }

    /** 存；超过容量时自动淘汰最久未使用的那个。 */
    fun put(key: K, value: V) {
        synchronized(lock) { map[key] = value }
    }

    /** 当前条目数（单测用）。 */
    val size: Int get() = synchronized(lock) { map.size }

    /** 清空。 */
    fun evictAll() {
        synchronized(lock) { map.clear() }
    }
}

/**
 * `Android/data` / `Android/obb` 子目录名 → 包名的**纯函数**判定（无 Android 依赖，可单测）。
 *
 * 规则只有一条：**父目录是 `Android/data` 或 `Android/obb` 时，子项名字就是包名。**
 *
 * 为什么要把「像不像包名」也校验一遍：这两层目录里除了真实包名，还会出现
 * - 应用卸载后残留的目录（名字仍是包名，`getApplicationIcon` 会抛
 *   `NameNotFoundException`，由 [AppIconResolver] 吞掉并回退文件夹图标）；
 * - 某些 ROM 自己的临时目录（名字不是包名，例如 `~`、`tmp`、`.trash`）。
 *
 * 对第二类直接返回 `null`，省掉一次必然失败的 `PackageManager` 查询。
 *
 * **只认这两个父目录**：`Android/media` 虽然也是「一包一目录」，但它自 Android 11 起
 * 对所有应用可读，属于「媒体目录」而不是「应用数据目录」，用户在这里期待的是
 * 媒体文件，图标按包名贴上去反而会误导。
 */
object AndroidAppDirs {

    /** `Android/data` 的完整后缀。 */
    private const val DATA_SUFFIX = "/Android/data"

    /** `Android/obb` 的完整后缀。 */
    private const val OBB_SUFFIX = "/Android/obb"

    /**
     * 合法的包名形态：至少两段，每段以字母开头，只含字母 / 数字 / 下划线。
     *
     * 刻意比 `PackageManager` 的实际规则宽松一点点（不校验段长、不校验
     * `android`/`com` 前缀），因为目标只是「值不值得去查一次」，查不到自然回退。
     */
    private val PACKAGE_PATTERN = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    /**
     * 若 [parentPath] 是应用数据根、且 [childName] 是合法包名，返回该包名；否则 `null`。
     *
     * @param parentPath 被列目录的**规整后**绝对路径（`/storage/emulated/0/Android/data`）。
     * @param childName 该目录下某个子项的名字（`com.android.chrome`）。
     */
    fun packageNameFor(parentPath: String, childName: String): String? {
        if (childName.isEmpty()) return null
        val parent = parentPath.trimEnd('/')
        if (!isAppDataRoot(parent)) return null
        return childName.takeIf { PACKAGE_PATTERN.matches(it) }
    }

    /** [path] 是否就是 `…/Android/data` 或 `…/Android/obb`（忽略末尾斜杠）。 */
    fun isAppDataRoot(path: String): Boolean {
        val normalized = path.trimEnd('/')
        return normalized.endsWith(DATA_SUFFIX) || normalized.endsWith(OBB_SUFFIX)
    }
}
