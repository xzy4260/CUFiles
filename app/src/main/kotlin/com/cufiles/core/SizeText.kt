package com.cufiles.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 文件区副标题的文本口径（1.7.0 用户第 ④ 条）。
 *
 * ## 用户原话
 *
 * > 主界面文件区域的文件夹小字那里区域（包含文件）不显示文件夹，改为显示
 * > **26-12-06 12:04 6.73MB** 这样的格式（文件大小自动决定单位 B，KB，MB，GB，TB，
 * > 文件夹大小统计总大小）
 *
 * 于是副标题从「文件夹 / 12.3 MB · 12-05 11:00」改成 **`日期 + 空格 + 大小`** 一条口径，
 * 文件与文件夹**用同一条格式**，区别只在「大小」从哪来：
 *
 * | 条目 | 日期 | 大小 |
 * |---|---|---|
 * | 文件 | `lastModified` | `size`（字节） |
 * | 文件夹 | `lastModified` | **递归统计的总大小**（异步，见 `core/DirectorySize.kt`） |
 *
 * ## 为什么单位是 1024 进制（不是 1000）
 *
 * 用户举的例子是 `6.73MB`。同一批文件在系统「设置 → 存储」与所有主流文件管理器
 * （MIUI 文件管理 / MT / Solid / CX）里都按 **1024** 进位，用户的直觉也来自那里 ——
 * 若这里改成 1000，同一张 1 MiB 的图片会显示 `1.05MB`，与用户在别处看到的 `1MB`
 * 对不上，只会显得"这个应用算错了"。
 *
 * 因此：**1KB = 1024B、1MB = 1024KB、… 1TB = 1024GB**。单位文字仍写 KB/MB/GB/TB
 * （用户原话给的就是这几个），**不写 KiB/MiB** —— 那是 IEC 的严格写法，
 * 会与用户习惯的界面文案冲突。
 *
 * ## 小数位（为什么 `6.73MB` 是两位、而 47MB 没有小数）
 *
 * 这条是为了**总字符宽度稳定**：副标题是单行 + 省略号，栏宽只有 192dp，
 * `26-12-06 12:04` 已经占掉 14 个字符的一半宽度。规则：
 *
 * | 数值 | 小数位 | 例 |
 * |---|---|---|
 * | < 1024B | 整数 + `B` | `512B`、`0B` |
 * | < 10 | **2** | `6.73MB`、`1.5KB` → `1.5KB`（见下） |
 * | < 100 | **1** | `47.3MB` |
 * | ≥ 100 | **0** | `128MB`、`1023KB` |
 *
 * 并且**去掉末尾的 0**：`1.50KB` → `1.5KB`、`47.0MB` → `47MB`、`1.00MB` → `1MB`。
 * 保留 0 只会让 4 个字符的宽度换 0 个信息量。
 *
 * ## 四舍五入的进位修正（一个真实的边界）
 *
 * `1048575B` 是「1MB − 1B」。用 KB 表示是 `1023.999KB`，按「≥100 → 0 位小数」规则
 * 会渲染成 **`1024KB`** —— 一个既难读、又和"1MB"重复的字符串。所以渲染前若四舍五入
 * 的结果达到 1024，就**升一级单位**再渲染 ⇒ `1MB`。这条同时保证「显示值永远不会
 * 出现 1024 开头」，测试里钉了 `1048575 → 1MB`。
 *
 * ## 与 `data/FileEntry.humanSize()` 的关系（为什么没有直接改它）
 *
 * `humanSize` 已被别的调用点和既有单测钉住（`"300 B"` / `"1.0 KB"` 带空格），
 * 而本轮的格式要求是**紧凑、无空格、带两位年**。两者是**不同语义的两个函数**：
 * - `humanSize`：宽松的"人类可读"，给需要空格的旧位置用；
 * - [formatSize]：列表副标题的紧凑格式（本文件）。
 *
 * 合并它们会同时破坏既有断言与旧位置的观感，所以并存，并在文档里写明新代码一律用
 * [formatSize]。
 *
 * ## 全部是纯函数
 *
 * [formatSize] / [formatTimestamp] / [formatEntrySubtitle] 都不碰 Android API、
 * 不读全局状态（时区/语言显式可传），因此可以在 JVM 单测里逐条钉边界值。
 */
object SizeText {

    /** 大小未知时的占位（文件夹仍在统计中、或条目大小不可得）。 */
    const val UNKNOWN: String = "—"

    /** 单位表；`PB` 只是溢出兜底（用户只要求到 TB，但 1024TB 不该显示成 `1024TB`）。 */
    private val UNITS = arrayOf("B", "KB", "MB", "GB", "TB", "PB")

    /** 副标题的日期格式：两位年、两位月、两位日、两位时、两位分（用户举例 `26-12-06 12:04`）。 */
    const val TIMESTAMP_PATTERN: String = "yy-MM-dd HH:mm"

    /**
     * 把字节数格式化成 [UNKNOWN] 或 `6.73MB` 这样的紧凑文本。
     *
     * @param bytes 字节数；**负数表示未知**（目录在 `FileEntry.size` 里是 `-1`），
     *   返回 [UNKNOWN]（`—`）。
     */
    fun formatSize(bytes: Long): String {
        if (bytes < 0L) return UNKNOWN
        if (bytes < 1024L) return bytes.toString() + UNITS[0]
        var value = bytes.toDouble() / 1024.0
        var unit = 1
        while (value >= 1024.0 && unit < UNITS.lastIndex) {
            value /= 1024.0
            unit++
        }
        // 四舍五入可能把 1023.999KB 变成 1024KB —— 升一级再渲染（见类文档）。
        while (unit < UNITS.lastIndex && scaledInt(value) >= 1024L) {
            value /= 1024.0
            unit++
        }
        return render(value, decimalsFor(value)) + UNITS[unit]
    }

    /**
     * 副标题的日期部分：`26-12-06 12:04`。
     *
     * @param epochMillis 修改时间；`<= 0` 视为未知，返回**空串**（副标题里那一半直接
     *   不出现，而不是留一个 `--` 占位：未知时间在真实设备上几乎只出现在"目录刚被
     *   创建还没 stat 到"的瞬间，摆一个假日期更误导）。
     */
    fun formatTimestamp(epochMillis: Long): String {
        if (epochMillis <= 0L) return ""
        val formatter = defaultFormatter.get() ?: return ""
        return try {
            formatter.format(Date(epochMillis))
        } catch (_: IllegalArgumentException) {
            ""
        }
    }

    /**
     * 测试 / 诊断用的定点时区重载：结果只由 [epochMillis] 与 [zone] 决定。
     *
     * 生产路径不用它（那会为每行造一个 `SimpleDateFormat`），但它让 §"26-12-06 12:04"
     * 这条格式可以在任意机器上断言。
     */
    fun formatTimestamp(
        epochMillis: Long,
        zone: TimeZone,
        locale: Locale = Locale.US,
    ): String {
        if (epochMillis <= 0L) return ""
        return try {
            SimpleDateFormat(TIMESTAMP_PATTERN, locale).apply { timeZone = zone }
                .format(Date(epochMillis))
        } catch (_: IllegalArgumentException) {
            ""
        }
    }

    /**
     * 拼出完整副标题：`26-12-06 12:04 6.73MB`。
     *
     * 时间与大小任一缺失时只留另一半（都缺就是空串 ⇒ 调用方可以让 `Text` 空着，
     * 行高仍由标题撑住，不会塌）。
     */
    fun formatEntrySubtitle(epochMillis: Long, sizeText: String): String {
        val time = formatTimestamp(epochMillis)
        return when {
            time.isEmpty() -> sizeText
            sizeText.isEmpty() -> time
            else -> time + " " + sizeText
        }
    }

    // ---------------------------------------------------------------- 内部实现

    /**
     * 小数位规则（见类文档的表格）。
     *
     * 表格是"数值越小、小数位越多"，这样 `1.5KB` 与 `47MB` 的**字符数**接近，
     * 副标题在栏宽里不会忽长忽短。
     */
    private fun decimalsFor(value: Double): Int = when {
        value < 10.0 -> 2
        value < 100.0 -> 1
        else -> 0
    }

    /** 按当前小数位四舍五入后的整数值（用于判断是否需要升一级单位）。 */
    private fun scaledInt(value: Double): Long {
        var scale = 1L
        repeat(decimalsFor(value)) { scale *= 10L }
        return Math.round(value * scale)
    }

    /**
     * 定点渲染 + 去尾 0。
     *
     * **不用 `String.format("%.2f")`**：它依赖默认 Locale（某些 Locale 用逗号做小数点，
     * 那会让副标题里的 `6,73MB` 与日期里的逗号混在一起），而且每次都要解析格式串。
     * 这里全部是整数运算，逐行调用也没有分配压力。
     */
    private fun render(value: Double, decimals: Int): String {
        if (decimals <= 0) return Math.round(value).toString()
        var scale = 1L
        repeat(decimals) { scale *= 10L }
        val scaled = Math.round(value * scale)
        val intPart = scaled / scale
        val frac = scaled % scale
        if (frac == 0L) return intPart.toString()
        val fracText = frac.toString().padStart(decimals, '0').trimEnd('0')
        return if (fracText.isEmpty()) intPart.toString() else intPart.toString() + "." + fracText
    }

    /**
     * `SimpleDateFormat` **不是线程安全的**，而列表可能在不同线程上组合（预览 / 测试）。
     *
     * 与 `BrowserPane` 原来的做法一致：用 `ThreadLocal` 复用一份实例 —— 既不加锁，
     * 也不为每一行 `new` 一个。时区取系统默认（用户看的是本地时间）。
     */
    private val defaultFormatter: ThreadLocal<SimpleDateFormat> = ThreadLocal.withInitial {
        SimpleDateFormat(TIMESTAMP_PATTERN, Locale.getDefault())
    }
}
