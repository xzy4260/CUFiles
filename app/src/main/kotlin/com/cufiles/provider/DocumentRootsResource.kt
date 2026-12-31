package com.cufiles.provider

import android.content.res.Resources
import android.content.res.XmlResourceParser
import com.cufiles.core.Paths
import com.cufiles.data.PrivilegeLog
import org.xmlpull.v1.XmlPullParser

/**
 * 从 `res/xml/documents_provider.xml` 读根列表。
 *
 * ============================================================================
 * ## ⚠️ 为什么**不能**把 `res/xml` 当文本读（这是本项目踩到的真 bug）
 *
 * AAPT 会把 `res/xml` 下的每个 XML 资源**编译成二进制 XML**（AXML）。于是：
 *
 * ```kotlin
 * context.resources.openRawResource(R.xml.documents_provider)
 *     .use { it.readBytes().decodeToString() }
 * ```
 *
 * 拿到的是**二进制**（开头是 AXML 的魔数，后面是字符串池 + 资源 id），
 * `decodeToString()` 出来的是一串 U+FFFD 与残留 ASCII。后果非常具体：
 *
 * - 我们的文本解析器 `indexOf("<root")` **一个都找不到**；
 * - 于是 `roots = []`、`problems = []` —— **零根、零错误**；
 * - 界面表现：provider 静默不出现在系统文件选择器里，选择器 Activity 立刻
 *   `RESULT_CANCELED` 退出。**没有任何一处日志说"读取失败"**，因为读文件本身成功了。
 *
 * 这条只会在**实机**上暴露（JVM 单测喂的是字符串，永远是对的）——正是
 * `docs/T2-FILE-PICKER.md` §8 记的那次事故。
 *
 * 正确入口只有两个：
 * - **运行时**：`Resources.getXml(id)` 拿到 [XmlResourceParser]（AAPT 编译后的
 *   二进制也能正常遍历，这正是它存在的意义）；
 * - **单测**：把 XML **文本**直接喂给 [DocumentRoots.parse]。
 *
 * 两条路径共用同一份校验（[DocumentRoots.fromBlocks]），所以"运行时"与"单测"
 * 校验的规则**不可能漂移**。
 *
 * ============================================================================
 * ## 为什么保留 `parse(xml: String)`（而不是只留 XmlPullParser）
 *
 * 它让"根配置的全部校验规则"可以在 **JVM 单测**里被完整覆盖（畸形 id、逃逸路径、
 * 重复 id、XML 实体…）。`XmlResourceParser` 需要 Android 运行时，单测里只有桩。
 */
object DocumentRootsResource {

    private const val TAG = "SafRoots"

    /**
     * 读根列表。
     *
     * @param resources 资源；`null`（理论上不会）⇒ 空结果。
     * @param xmlResId 通常是 `R.xml.documents_provider`。
     * @return 校验通过的根；解析失败时**不是空列表就是部分列表**，且原因进 logcat。
     */
    fun read(resources: Resources?, xmlResId: Int): DocumentRoots.ParseResult {
        if (resources == null) return DocumentRoots.ParseResult.EMPTY
        val blocks = try {
            resources.getXml(xmlResId).use { parser -> blocksOf(parser) }
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "无法打开根配置文件", t)
            return DocumentRoots.ParseResult.EMPTY
        }
        return DocumentRoots.fromBlocks(blocks)
    }

    /**
     * 遍历 XML，把每个 `<root>` 的属性收集成一个 [DocumentRoots.Attributes] 块。
     *
     * 只处理 `START_TAG`，并按 `depth` 判断"我是不是在 `<root>` 里"——
     * 于是 `<root>` 内部若有子标签（将来可能加 `<option>`），
     * 它们的属性**不会**被误当成根的属性（当前实现只取 `<root>` 自身的属性，
     * 因为 `START_TAG` 那一刻 `depth` 就是它的深度）。
     */
    private fun blocksOf(parser: XmlResourceParser): List<DocumentRoots.Attributes> {
        val blocks = ArrayList<DocumentRoots.Attributes>()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "root") {
                val attrs = LinkedHashMap<String, String>()
                for (index in 0 until parser.attributeCount) {
                    attrs[parser.getAttributeName(index)] = parser.getAttributeValue(index).orEmpty()
                }
                blocks.add(attrs)
            }
            event = parser.next()
        }
        return blocks
    }

    /**
     * 从资源里解析根列表，供 UI 侧（选择器）使用 —— 与 provider **同一份**配置。
     *
     * 与 `CuFilesDocumentsProvider.loadRoots()` 走同一个函数，因此"界面看到的根"
     * 与"provider 认的根"一定一致（见 `ui/picker/PickerRoots` 的整段说明）。
     */
    fun roots(resources: Resources?, xmlResId: Int): List<DocumentRoot> {
        val result = read(resources, xmlResId)
        for (problem in result.problems) PrivilegeLog.warn(TAG, "根配置问题：" + problem.reason)
        return result.roots
    }

    /** 便于诊断：一条根的完整路径（日志里用）。 */
    fun describe(root: DocumentRoot): String =
        root.id + "@" + Paths.normalize(root.path) + "（" + root.title + "）"
}
