package com.cufiles.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 语法高亮的**配色令牌**（0.1.26 t15）。
 *
 * ## 登记（本文件头）
 *
 * 本文件是 0.1.26 t15 **新增**的令牌文件。约定与 `CuSymlinkBadgeTokens.kt` /
 * `CuSelectionToolbarTokens.kt` / `CuSidebarLoadingTokens.kt` 相同：
 *
 * - 全部令牌都有默认值，不存在"忘了提供就崩"的路径；
 * - `ui/` 层不得出现字面色值 —— **本文件是允许出现字面色值的地方之一**；
 * - 浅色 / 深色（纯黑）各一套。
 *
 * ## 八类 token
 *
 * | token | 覆盖 |
 * |---|---|
 * | [keyword] | 关键字 / 保留字 |
 * | [string] | 字符串与字符字面量 |
 * | [number] | 数字字面量 |
 * | [comment] | 注释（**故意低对比**，见下） |
 * | [typeName] | 类型名 / 类名 |
 * | [functionName] | 函数名 / 方法名 |
 * | [annotation] | 注解 / 标签 / 属性键 |
 * | [plain] | 纯文本（默认，**未识别语言全用它**） |
 *
 * ## ⚠️ 判据是**算出来的**，不是"看着好看"
 *
 * ### 1. 对比度（WCAG 2.1）
 *
 * 高亮文字落在**四种**底上（激活栏卡片 / 非激活栏 / 选中行两种），
 * 校验口径取**最差的那一档**：
 *
 * | token 类 | 达标线 | 理由 |
 * |---|---|---|
 * | 关键字 / 字符串 / 数字 / 类型名 / 函数名 / 注解 / 纯文本 | **≥ 4.5:1** | WCAG AA 正文线 |
 * | **注释** | **≥ 3.0:1** | **故意低对比**：注释要"可读但退后"，它不是用户要读的主信息。**实现必须留余量**（见 [LightComment]） |
 *
 * **⚠️ 浅色注释第一版是 `#8A8D93`，按纯白底算得 3.01、按实际主题底 `#F2F3F5` 算得 2.997（已掉线）。**
 * 现取 `#7F8288` ⇒ **3.47（余量 0.47）**。**单测钉 `>= 3.0` 且不放宽**。
 *
 * ### 2. 纯黑主题的**两两可分**（不只看对比度）
 *
 * 纯黑主题下 8 类 token **容易撞成一片深灰** —— 对比度达标但**分不清是关键字还是注释**。
 *
 * **判据**：**任两类 token 满足其一即可**：
 * - `Δhue ≥ 30°`（色环最短距离）
 * - 或 `相对亮度差 ≥ 0.05`
 *
 * **本文件实测 28 对全部满足**（0 冲突）。
 *
 * ## 第一版配色曾经不达标（留档，避免重犯）
 *
 * 第一版用的是常见编辑器主题色，**实测 5 个浅色对比度不达标 + 1 对纯黑撞色**：
 *
 * ```
 * string     #3E8E41  3.69 < 4.5   FAIL
 * number     #986801  4.40 < 4.5   FAIL
 * type       #0184BC  3.78 < 4.5   FAIL
 * function   #2F6FE0  4.25 < 4.5   FAIL
 * annotation #B2591B  4.38 < 4.5   FAIL
 * type vs function      hue=20.4  lumDiff=0.0010   FAIL（撞色）
 * ```
 *
 * **⇒ 「常见编辑器配色」不能直接抄** —— 它们的底色假设（通常是深灰 `#282C34`）
 * 与本工程的**纯黑 / 白卡片**不同。
 */
@Immutable
data class CuSyntaxColors(
    val keyword: Color,
    val string: Color,
    val number: Color,
    val comment: Color,
    val typeName: Color,
    val functionName: Color,
    val annotation: Color,
    val plain: Color,
)

// ── 浅色 ──────────────────────────────────────────────────────────────────
//
// 取值全部经过四底色最差档校验（见文件头），不是"挑好看的"。

/** 浅色：关键字（最差 6.37:1）。 */
private val LightKeyword = Color(0xFF8E24AA)

/** 浅色：字符串（最差 4.64:1）。 */
private val LightString = Color(0xFF2E7D32)

/** 浅色：数字（最差 5.36:1）。 */
private val LightNumber = Color(0xFF8A5A00)

/**
 * 浅色：注释（最差 **3.47:1**，达标线 3.0，**余量 0.47**）。
 *
 * ## ⚠️ 这一档改过一次（留档）
 *
 * 第一版是 `#8A8D93`，我自算 3.01、队长用**实际主题底色**（`#F2F3F5` 而非纯白）
 * 重算得 **2.997 —— 其实已经掉到 3.0 以下**。
 *
 * **⇒ 教训：不能只按"纯白底"算对比度。** 本工程的页面底是 `#F2F3F5`（浅灰），
 * 它比纯白暗 ⇒ 浅色文字的对比度会**更低**。
 *
 * 而"余量为 0"是**工程问题**，与"故意低对比"这个**设计意图**是两件事：
 * 断言 `>= 3.0` 是真标准（**不放宽**），实现要给出余量。
 *
 * 现取 `#7F8288` ⇒ 3.47，余量 0.47。
 */
private val LightComment = Color(0xFF7F8288)

/** 浅色：类型名（最差 6.69:1）。 */
private val LightTypeName = Color(0xFF01579B)

/** 浅色：函数名（最差 5.20:1）。 */
private val LightFunctionName = Color(0xFF1565C0)

/** 浅色：注解 / 标签（最差 6.10:1）。 */
private val LightAnnotation = Color(0xFF8D4A00)

/** 浅色：纯文本（最差 17.34:1）。与 `onSurface` 同档，不引入新灰。 */
private val LightPlain = Color(0xFF0F0F0F)

// ── 深色（纯黑）──────────────────────────────────────────────────────────

/** 深色：关键字（最差 4.83:1）。 */
private val DarkKeyword = Color(0xFFC678DD)

/** 深色：字符串（最差 7.06:1）。 */
private val DarkString = Color(0xFF98C379)

/** 深色：数字（最差 5.77:1）。 */
private val DarkNumber = Color(0xFFD19A66)

/** 深色：注释（最差 4.43:1，达标线 3.0）。 */
private val DarkComment = Color(0xFF8B9099)

/** 深色：类型名（最差 6.87:1）。 */
private val DarkTypeName = Color(0xFF4FC3D9)

/**
 * 深色：函数名（最差 5.65:1）。
 *
 * ⚠️ 第一版是 `#61AFEF`，它与当时的类型名 `#56B6C2` **撞色**
 * （`hue=20.4°`、`lumDiff=0.0010`）—— **两者都过对比度，但读起来分不清**。
 * 调成 `#7AA2F7` 后与类型名拉开。
 */
private val DarkFunctionName = Color(0xFF7AA2F7)

/** 深色：注解 / 标签（最差 8.23:1）。 */
private val DarkAnnotation = Color(0xFFE5C07B)

/** 深色：纯文本（最差 12.70:1）。与 `onSurface` 同档。 */
private val DarkPlain = Color(0xFFF2F2F2)

/**
 * 语法高亮配色 —— 判深浅必须看**当前渲染的配色**。
 *
 * 与 `CuFilesIconTints` / `CuSwitchTrack` / `cuSymlinkBadgeColors` 同一口径：
 * **配色引擎可以独立于系统主题**（本应用「应用浅色 + 系统深色」是合法状态），
 * 所以不能用 `isSystemInDarkTheme()`。
 */
@Composable
fun cuSyntaxColors(): CuSyntaxColors {
    val dark = MiuixTheme.colorScheme.background.luminance() < 0.5f
    return if (dark) {
        CuSyntaxColors(
            keyword = DarkKeyword,
            string = DarkString,
            number = DarkNumber,
            comment = DarkComment,
            typeName = DarkTypeName,
            functionName = DarkFunctionName,
            annotation = DarkAnnotation,
            plain = DarkPlain,
        )
    } else {
        CuSyntaxColors(
            keyword = LightKeyword,
            string = LightString,
            number = LightNumber,
            comment = LightComment,
            typeName = LightTypeName,
            functionName = LightFunctionName,
            annotation = LightAnnotation,
            plain = LightPlain,
        )
    }
}

/**
 * [CuSyntaxColors] 的全部成员（供单测遍历，避免手写 8 个名字漏一个）。
 *
 * **为什么需要它**：单测要断言"八类 token 全部达标"，
 * 如果测试里手写 8 个 `assertTrue(...)`，**漏写一类就静默通过**。
 * 用这个函数遍历，**少一类就少一次断言**。
 */
fun CuSyntaxColors.asPairs(): List<Pair<String, Color>> = listOf(
    "keyword" to keyword,
    "string" to string,
    "number" to number,
    "comment" to comment,
    "typeName" to typeName,
    "functionName" to functionName,
    "annotation" to annotation,
    "plain" to plain,
)

/**
 * 该 token 类的**对比度达标线**（纯函数，供单测与调用点共用）。
 *
 * **⚠️ 这一条必须抽出来**：如果单测自己写 `if (name == "comment") 3.0 else 4.5`，
 * 而调用点（未来若有别的校验）写另一套，**两条判据会漂移**。
 * 抽成一个函数 ⇒ **只有一个真值源**。
 *
 * @param tokenName [asPairs] 给的名字。
 */
fun cuSyntaxContrastRequirement(tokenName: String): Double =
    // 注释**故意**低对比（可读但退后）；其余是正文档，WCAG AA 4.5:1。
    if (tokenName == "comment") 3.0 else 4.5
