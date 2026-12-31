package com.cufiles.ui.editor

import com.cufiles.ui.editor.SyntaxLanguage.*
import com.cufiles.ui.editor.TokenKind.*
import com.cufiles.ui.editor.TokenKind.Number
import com.cufiles.ui.editor.TokenKind.Annotation

private fun words(text: String) = text.split(' ').toSet()

private val cKeywords = words("auto break case const continue default do else enum extern for goto if inline register return sizeof static struct switch typedef union volatile while restrict true false NULL")
private val cTypes = words("int float double char short long void bool unsigned signed size_t uint8_t uint16_t uint32_t uint64_t string byte object dynamic wchar_t")
private val common = words("as async await break case catch class const continue default do else enum extends false final finally for if import in interface new null private protected public return static super switch this throw true try void while yield")
private val vocab = mapOf(
    C to cKeywords,
    Cpp to cKeywords + common + words("constexpr consteval constinit namespace template typename using virtual friend explicit noexcept operator override mutable nullptr decltype delete public concept requires auto"),
    CSharp to common + words("abstract base checked delegate event explicit get implicit internal is lock namespace operator out override params readonly record ref required sealed set struct typeof unsafe using var virtual where"),
    Python to words("and as assert async await break case class continue def del elif else except False finally for from global if import in is lambda match None nonlocal not or pass raise return True try while with yield self"),
    Go to words("break case chan const continue default defer else fallthrough for func go goto if import interface map package range return select struct switch type var true false nil iota"),
    Rust to words("as async await break const continue crate dyn else enum extern false fn for if impl in let loop match mod move mut pub ref return self Self static struct super trait true type unsafe use where while"),
    Swift to common + words("actor associatedtype deinit extension fileprivate func guard init internal is let nil open override protocol repeat struct throws typealias var weak self"),
    Dart to common + words("abstract assert covariant dynamic factory get implements is late library mixin on operator part required set show sync typedef var with"),
    Groovy to kotlinJavaKeywords + words("def trait in as plugins repositories dependencies implementation android buildTypes buildscript api apply id version testImplementation classpath"),
    Php to common + words("php echo function global include include_once require require_once foreach endif endfor endforeach use namespace elseif array print isset empty implements match"),
    Ruby to words("alias and begin break case class def defined do else elsif end ensure false for if in module next nil not or raise redo require rescue retry return self super then true undef unless until when while yield"),
    Lua to words("and break do else elseif end false for function goto if in local nil not or repeat return then true until while"),
    Sql to words("select distinct all from where and or not like as asc desc between by case cast create alter drop delete end exists group having in index inner insert into is join left limit null on order outer primary key references right set table then union unique update values when else with offset begin commit rollback true false default if database constraint view replace over partition returning explain foreign cascade count sum avg min max"),
    Css to words("important inherit initial unset none auto flex grid block inline absolute relative fixed sticky solid transparent bold normal"),
    Proto to words("syntax package import public weak option message enum service rpc returns repeated optional required reserved oneof map extensions extend stream true false"),
    GraphQL to words("query mutation subscription schema type interface input union enum fragment on extend implements directive scalar true false null"),
    PowerShell to words("begin break catch class continue data do dynamicparam else elseif end enum exit filter finally for foreach from function if in param process return switch throw trap try until using while workflow write-host write-output get-childitem get-content set-content"),
)

private val primitives = words("int32 int64 sint32 sint64 uint uint32 uint64 fixed32 fixed64 bytes boolean int8 int16 rune float32 float64 error str list dict tuple set i8 u8 i16 u16 i32 u32 i64 u64 f32 f64 isize usize char varchar text integer real numeric timestamp decimal date bigint blob") + cTypes
private val hashLanguages = setOf(Python, Ruby, Php, GraphQL, PowerShell)
private val directives = setOf(C, Cpp, CSharp, Swift)
private val triples = setOf(Python, Groovy, Dart, Swift, GraphQL)
private val dollarLanguages = setOf(PowerShell, GraphQL, Php, Css)

private fun quotedEnd(s: String, start: Int, limit: Int, multiline: Boolean = false, triple: Boolean = false): Int {
    val quote = s[start]
    var k = start + if (triple) 3 else 1
    while (k < limit) {
        when {
            s[k] == '\\' -> k += 2
            triple && s[k] == quote && k + 2 < limit && s[k + 1] == quote && s[k + 2] == quote -> return k + 3
            !triple && s[k] == quote -> return k + 1
            !multiline && !triple && s[k] == '\n' -> return k
            else -> k++
        }
    }
    return limit
}

private fun String.untilMarker(marker: String, from: Int): Int {
    val at = indexOf(marker, from)
    return if (at < 0) length else at + marker.length
}

/** 各语言共享字符串、数字和标识符扫描，注释、指令和关键字由语言决定。 */
internal class SourceSyntax(private val language: SyntaxLanguage) : TokenScanner {
    private val keywords = vocab.getValue(language)
    private val hash = language in hashLanguages
    private val dash = language == Sql || language == Lua
    private val slash = (!hash && !dash && language != Css) || language == Php
    private val foldCase = language == Sql || language == PowerShell || language == Php

    override fun scan(text: String): List<Token> {
        val result = ArrayList<Token>()
        val n = text.length
        var i = 0
        var definition = false
        var braces = 0
        while (i < n) {
            val start = i
            val c = text[i]
            val next = text.getOrNull(i + 1)
            val kind = when {
                language == Lua && text.startsWith("--[[", i) -> { i = text.untilMarker("]]", i + 4); Comment }
                language == Lua && text.startsWith("[[", i) -> { i = text.untilMarker("]]", i + 2); Str }
                language == PowerShell && c == '<' && next == '#' -> { i = text.untilMarker("#>", i + 2); Comment }
                c == '/' && next == '*' && (slash || language == Sql || language == Css) -> {
                    i = text.untilMarker("*/", i + 2); Comment
                }
                hash && c == '#' || dash && c == '-' && next == '-' || slash && c == '/' && next == '/' -> {
                    i = text.indexOf('\n', i).let { if (it < 0) n else it }; Comment
                }
                language == Rust && text.startsWith("#[", i) -> { i = text.untilMarker("]", i + 2); Annotation }
                language == Rust && c == '\'' && next?.isLetter() == true && text.getOrNull(i + 2) != '\'' -> {
                    i++; while (i < n && text[i].isWordChar()) i++; Annotation
                }
                c == '"' || c == '\'' || c == '`' -> {
                    val triple = language in triples && c == next && text.getOrNull(i + 2) == c
                    i = quotedEnd(text, i, n, c == '`' || language == Sql, triple); Str
                }
                c == '#' && language in directives || c == '@' || c == '$' && language in dollarLanguages -> {
                    i++
                    while (i < n && (text[i].isWordChar() || text[i] == '-')) i++
                    Annotation
                }
                language == Css && (c == '#' || c == '.') && next?.isWordChar() == true -> {
                    i++
                    while (i < n && (text[i].isWordChar() || text[i] == '-')) i++
                    if (braces > 0 && c == '#') Number else TypeName
                }
                c.isDigit() -> {
                    i++
                    while (i < n && (text[i].isWordChar() || text[i] == '.' && text.getOrNull(i + 1)?.isDigit() == true)) i++
                    if (language == Css && text.getOrNull(i) == '%') i++
                    Number
                }
                c.isWordChar() || language == Css && c == '-' -> {
                    i++
                    while (i < n && (text[i].isWordChar() || (language == Css || language == PowerShell) && text[i] == '-')) i++
                    val word = text.substring(start, i).let { if (foldCase) it.lowercase() else it }
                    var after = i
                    while (after < n && (text[after] == ' ' || text[after] == '\t')) after++
                    val category = when {
                        language == Css && braces > 0 && text.getOrNull(after) == ':' -> Annotation
                        word in keywords -> Keyword
                        definition -> FunctionName
                        text.getOrNull(after) == '(' || language == Rust && text.getOrNull(after) == '!' -> FunctionName
                        c.isUpperCase() && language != Sql || word in primitives -> TypeName
                        language == Css && braces == 0 -> TypeName
                        else -> null
                    }
                    definition = word == "def" || word == "fn" || word == "func" || word == "function"
                    category
                }
                else -> {
                    if (c == '{') braces++ else if (c == '}') braces = (braces - 1).coerceAtLeast(0)
                    i++
                    null
                }
            }
            if (kind != null) result += Token(kind, start, i)
        }
        return result
    }
}

private fun Char.isWordChar() = this == '_' || isLetterOrDigit()

/** 行格式使用原文的 UTF-16 偏移，永远不重写文本或插入空格。 */
internal class LineSyntax(private val language: SyntaxLanguage) : TokenScanner {
    override fun scan(text: String): List<Token> {
        val result = ArrayList<Token>()
        if (language == Csv || language == Tsv) return table(text, if (language == Csv) ',' else '\t')
        var line = 0
        while (line < text.length) {
            val end = text.indexOf('\n', line).let { if (it < 0) text.length else it }
            var start = line
            while (start < end && text[start].isWhitespace()) start++
            if (start < end) when (language) {
                Diff -> {
                    val kind = when {
                        text.startsWith("diff ", line) || text.startsWith("index ", line) || text.startsWith("@@", line) -> Keyword
                        text.startsWith("+++ ", line) || text.startsWith("--- ", line) -> TypeName
                        text[line] == '+' -> Str
                        text[line] == '-' -> Annotation
                        else -> null
                    }
                    if (kind != null) result += Token(kind, line, end)
                }
                Log -> logTokens(text, start, end, result)
                else -> fields(text, start, end, result)
            }
            line = end + 1
        }
        return result
    }

    private fun fields(s: String, start: Int, end: Int, result: MutableList<Token>) {
        var i = start
        val config = language == Config || language == Toml
        if (s[i] == '#' || config && (s[i] == ';' || s[i] == '!')) {
            result += Token(Comment, i, end)
            return
        }
        if (config && s[i] == '[') {
            while (i < end && s[i] != ']') i++
            while (i < end && s[i] == ']') i++
            result += Token(TypeName, start, i)
        } else {
            while (i < end && !s[i].isWhitespace() && (!config || s[i] != '=' && s[i] != ':')) i++
            if (i > start) result += Token(if (config) Annotation else Keyword, start, i)
        }
        while (i < end) {
            val at = i
            val c = s[i]
            val kind = when {
                (c == '#' || c == ';' && language == Config) && (i == start || s[i-1].isWhitespace()) -> { i = end; Comment }
                c == '"' || c == '\'' -> { i = quotedEnd(s, i, end); Str }
                c.isWhitespace() || c in "=,{}[]" || config && c == ':' -> { i++; null }
                else -> {
                    while (i < end && !s[i].isWhitespace() && s[i] !in ",={}[]\"'") i++
                    val field = s.substring(at, i)
                    when {
                        field.lowercase() in constants -> Keyword
                        c.isDigit() || c in "+-" && field.getOrNull(1)?.isDigit() == true -> Number
                        language == Smali && (c == 'v' || c == 'p') && field.getOrNull(1)?.isDigit() == true -> Annotation
                        language == Smali && c == 'L' -> TypeName
                        language == Smali && '(' in field -> FunctionName
                        language == Smali -> TypeName
                        c == '$' -> FunctionName
                        else -> Str
                    }
                }
            }
            if (kind != null) result += Token(kind, at, i)
        }
    }

    private fun logTokens(s: String, start: Int, end: Int, result: MutableList<Token>) {
        var i = start
        while (i < end) {
            val at = i
            if (!s[i].isWordChar()) { i++; continue }
            while (i < end && s[i].isWordChar()) i++
            val word = s.substring(at, i)
            val kind = when {
                word in errors -> Keyword
                word in warnings -> Annotation
                word in info -> Str
                word in debug -> FunctionName
                word.endsWith("Exception") || word.endsWith("Error") -> TypeName
                word.first().isDigit() -> Number
                else -> null
            }
            if (kind != null) result += Token(kind, at, i)
        }
    }

    private fun table(text: String, separator: Char): List<Token> {
        val out = ArrayList<Token>()
        var header = true
        var start = 0
        var column = 0
        var quoted = false
        var i = 0
        while (i <= text.length) {
            val c = text.getOrNull(i)
            if (c == '"') {
                if (quoted && text.getOrNull(i + 1) == '"') i++ else if (quoted || i == start) quoted = !quoted
            } else if (c == null || !quoted && (c == '\n' || c == separator)) {
                if (i > start) {
                    val kind = when {
                        header -> Keyword
                        text[start] == '"' -> Str
                        text[start].isDigit() -> Number
                        else -> columnStyles[column % columnStyles.size]
                    }
                    out += Token(kind, start, i)
                }
                if (c == '\n') { column = 0; header = false } else column++
                start = i + 1
            }
            i++
        }
        return out
    }

    private companion object {
        val constants = words("true false null yes no on off none")
        val errors = words("E ERROR F FATAL CRITICAL")
        val warnings = words("W WARN WARNING")
        val info = words("I INFO SUCCESS")
        val debug = words("D DEBUG V VERBOSE TRACE")
        val columnStyles = listOf(TypeName, FunctionName, Annotation, Str)
    }
}
