package com.cufiles.ui.font

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.settings.CuSmallTitle
import com.cufiles.ui.settings.SettingsCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import kotlin.math.roundToInt

internal data class FontType(val family: FontFamily?, val axes: List<Float>)

@Composable
internal fun rememberFontType(face: FontFace, axes: List<Float>): FontType? {
    var type by remember(face) { mutableStateOf<FontType?>(null) }
    // Conflate drag events. Creating a new Typeface on the main thread stalls large CJK fonts.
    LaunchedEffect(face, axes) {
        withFrameNanos { }
        type = withContext(Dispatchers.Default) { FontType(face.typeface(axes)?.let { FontFamily(it) }, axes) }
    }
    return type
}

internal fun codePoints(text: String): IntArray {
    val points = IntArray(text.codePointCount(0, text.length))
    var offset = 0
    for (i in points.indices) {
        val code = text.codePointAt(offset)
        points[i] = code
        offset += Character.charCount(code)
    }
    return points
}

private val specimens = listOf(
    "简体中文" to "永和九年，岁在癸丑，暮春之初。\n春风又绿江南岸，明月何时照我还？\n天地玄黄，宇宙洪荒。日月盈昃，辰宿列张。",
    "繁體中文" to "山高水長，雲淡風輕。\n風聲雨聲讀書聲，聲聲入耳。",
    "英文大写" to "ABCDEFGHIJKLMNOPQRSTUVWXYZ",
    "英文小写" to "abcdefghijklmnopqrstuvwxyz",
    "英文段落" to "The quick brown fox jumps over the lazy dog. Pack my box with five dozen liquor jugs.",
    "数字与运算" to "0123456789\n0O 1Il · 0123 456 789\n+ − × ÷ = ≠ ± ≈ ≤ ≥ ∞ √ ∑ π % ‰",
    "标点与符号" to "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~\n，。！？、；：“”‘’（）【】《》……——\n¥ $ € £ © ® ™ → ← ↑ ↓ ★ ☆ ♥",
    "拉丁扩展" to "ÀÁÂÃÄÅÆÇÈÉÊËÌÍÎÏÑÒÓÔÕÖØŒÙÚÛÜÝß\nàáâãäåæçèéêëìíîïñòóôõöøœùúûüýÿ",
    "日文" to "あいうえお かきくけこ さしすせそ\nアイウエオ カキクケコ サシスセソ\n春の海、ひねもすのたりのたりかな。",
    "韩文" to "가나다라마바사 아자차카타파하\n한글 글꼴을 미리 봅니다.",
    "希腊文" to "ΑΒΓΔΕΖΗΘΙΚΛΜΝΞΟΠΡΣΤΥΦΧΨΩ\nαβγδεζηθικλμνξοπρστυφχψω",
    "西里尔文" to "АБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ\nабвгдеёжзийклмнопрстуфхцчшщъыьэюя",
    "阿拉伯文" to "أبجد هوز حطي كلمن سعفص قرشت ثخذ ضظغ",
    "希伯来文" to "אבגדהוזחטיכלמנסעפצקרשת",
    "天城文" to "अ आ इ ई उ ऊ ए ऐ ओ औ क ख ग घ ङ च छ ज झ ञ",
    "泰文" to "ก ข ค ง จ ฉ ช ซ ญ ฎ ฏ ฐ ณ ด ต ถ ท ธ น บ ป ผ ฝ พ ฟ ภ ม ย ร ล ว ศ ษ ส ห อ ฮ",
    "表情" to "😀 😁 😂 😋 🥰 😎 🤔 🎉 🌟 🍀 🐈 🐼 🦊 🚲 🌍",
)

internal fun FontFace.supports(cp: Int) = points.binarySearch(cp) >= 0

private fun FontFace.covered(text: String) = buildString {
    for (cp in codePoints(text)) if (cp == 10 || cp == 32 || supports(cp)) appendCodePoint(cp)
}.trim()

@Composable
internal fun FontSample(face: FontFace, type: FontType?, value: String, size: Float, modifier: Modifier = Modifier,
                        center: Boolean = false, lines: Int = Int.MAX_VALUE) {
    val ink = MiuixTheme.colorScheme.onSurface
    if (type == null) {
        Spacer(modifier.height((size * 1.4f).dp))
    } else if (type.family != null) {
        BasicText(value, modifier = modifier, maxLines = lines, style = TextStyle(fontFamily = type.family,
            fontSynthesis = FontSynthesis.None, fontSize = size.sp, lineHeight = (size * 1.38f).sp,
            color = ink, textAlign = if (center) TextAlign.Center else TextAlign.Start))
    } else {
        BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
            val px = with(LocalDensity.current) { size.sp.roundToPx().coerceIn(1, 512) }
            val width = constraints.maxWidth.coerceIn(1, 2048)
            val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, face, value, type, width, px) {
                this.value = withContext(Dispatchers.Default) {
                    val mask = FontEngine.mask(face.source.path, face.member, codePoints(value), px, width, type.axes.toFloatArray(), center)
                    mask?.let { Bitmap.createBitmap(it, width, it.size / width, Bitmap.Config.ARGB_8888).asImageBitmap() }
                }
            }
            image?.let { Image(it, value, modifier = Modifier.fillMaxWidth(), colorFilter = ColorFilter.tint(ink)) }
        }
    }
}

@Composable
internal fun PreviewPage(face: FontFace, type: FontType?, input: TextFieldState,
                         size: Float, resize: (Float) -> Unit, values: List<Float>, change: (List<Float>) -> Unit,
                         scroll: androidx.compose.foundation.lazy.LazyListState, top: androidx.compose.ui.unit.Dp) {
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    val custom = input.text.toString()
    val axes = face.variation.axes
    val style = face.variation.presets.firstOrNull { it.values == values }?.name
        ?: if (axes.indices.all { axes[it].initial == values[it] }) face.style else "自定义"
    val samples = remember(face) { specimens.mapNotNull { (label, text) ->
        val covered = face.covered(text)
        if (covered.isBlank() || covered.count { !it.isWhitespace() } < 3) null else label to covered
    } }
    val hero = remember(face) {
        val text = face.covered("永  Aa  09")
        if (text.length >= 2) text else face.points.asSequence().filter { it > 32 }.take(6).joinToString(" ") { String(Character.toChars(it)) }
    }
    val missing = remember(face, custom) { codePoints(custom).count { !Character.isWhitespace(it) && !face.supports(it) } }
    LazyColumn(Modifier.fillMaxSize().overScrollVertical(), state = scroll, overscrollEffect = null,
        contentPadding = PaddingValues(top = top + 8.dp, bottom = 20.dp)) {
        item("sample") {
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(face.family, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = styles.title3, fontWeight = FontWeight.SemiBold)
                        Text(face.container + if (axes.isNotEmpty()) " · VF" else "", style = styles.footnote1, color = colors.primary)
                    }
                    Text("$style  ·  ${face.glyphs} 个字形", style = styles.footnote1, color = colors.onSurfaceVariantSummary,
                        modifier = Modifier.padding(top = 3.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Box(Modifier.fillMaxWidth().heightIn(min = 104.dp).padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                        FontSample(face, type, custom.ifEmpty { hero }, size, Modifier.fillMaxWidth(), center = true)
                    }
                    if (missing > 0) Text("有 $missing 个字符未收录，可能显示为系统字体或空框", style = styles.footnote1,
                        color = colors.onSurfaceVariantSummary, modifier = Modifier.padding(bottom = 8.dp))
                    TextField(state = input, inputTransformation = InputTransformation.maxLengthReject(4096), label = "输入自定义预览文字",
                        useLabelAsPlaceholder = true, lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
                        trailingIcon = if (custom.isEmpty()) null else ({
                            IconButton(onClick = { input.edit { replace(0, length, "") } }) { CuIcon(CuSymbols.cancel, "清空预览文字", size = 18.dp) }
                        }), insideMargin = DpSize(14.dp, 10.dp), modifier = Modifier.fillMaxWidth())
                    RangeControl("字号", size, 10f, 96f, " sp") { resize(it.roundToInt().toFloat()) }
                }
            }
        }
        if (axes.isNotEmpty()) item("axes") {
            SettingsCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("可变字体", style = styles.body1, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Text("重置", style = styles.body2, color = colors.primary, modifier = Modifier.clickable {
                            change(axes.map { it.initial })
                        }.padding(horizontal = 6.dp, vertical = 8.dp))
                    }
                    if (face.variation.presets.isNotEmpty()) LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(face.variation.presets) { preset ->
                            Choice(preset.name, values == preset.values) { change(preset.values) }
                        }
                    }
                    axes.forEachIndexed { i, axis ->
                        RangeControl("${axis.name} · ${axis.tag}", values[i], axis.min, axis.max, "") { next ->
                            change(values.toMutableList().also { it[i] = next })
                        }
                    }
                }
            }
        }
        item { CuSmallTitle("示例字符 · 仅展示已收录字符") }
        if (samples.isEmpty()) item {
            SettingsCard { BasicComponent(title = "此字体使用特殊字符集", summary = "可在字符表中浏览此字体的编码字符") }
        }
        items(samples, key = { it.first }) { (title, text) ->
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, color = colors.onSurfaceVariantSummary, style = styles.footnote1)
                    FontSample(face, type, text, size, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
internal fun Choice(label: String, selected: Boolean, select: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Button(onClick = select, minHeight = 34.dp, minWidth = 0.dp, cornerRadius = 17.dp,
        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        colors = if (selected) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(
            color = colors.onSurface.copy(alpha = .065f), contentColor = colors.onSurface)) {
        Text(label, style = MiuixTheme.textStyles.footnote1, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun RangeControl(label: String, value: Float, min: Float, max: Float, suffix: String, change: (Float) -> Unit) {
    val colors = MiuixTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 5.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MiuixTheme.textStyles.body2, modifier = Modifier.weight(1f))
        Text(numeric(value) + suffix, style = MiuixTheme.textStyles.body2, color = colors.primary)
    }
    if (max > min) Slider(value = ((value - min) / (max - min)).coerceIn(0f, 1f), height = 18.dp,
        onValueChange = { change((min + it * (max - min)).coerceIn(min, max)) },
        hapticEffect = SliderDefaults.SliderHapticEffect.None,
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics { contentDescription = label })
    if (suffix.isEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        for (end in listOf(min, max)) Text(numeric(end), style = MiuixTheme.textStyles.footnote1, color = colors.onSurfaceVariantSummary)
    }
}
