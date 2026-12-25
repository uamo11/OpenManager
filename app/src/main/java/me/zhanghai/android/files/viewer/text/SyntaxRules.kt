/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

/**
 * The words of a language, found from the characters of the document without making a String of
 * each identifier: open addressing over a power of two at most half full.
 */
internal class WordTable(entries: Map<String, Int>, private val ignoreCase: Boolean) {
    private val mask: Int
    private val words: Array<String?>
    private val kinds: IntArray

    init {
        var size = 16
        while (size < entries.size * 2) size *= 2
        mask = size - 1
        words = arrayOfNulls(size)
        kinds = IntArray(size)
        for ((word, kind) in entries) {
            var hash = 0
            for (c in word) hash = hash * 31 + fold(c).code
            var slot = spread(hash) and mask
            while (words[slot] != null && !same(words[slot]!!, word, 0, word.length)) slot = (slot + 1) and mask
            words[slot] = word
            kinds[slot] = kind
        }
    }

    fun fold(c: Char): Char = if (ignoreCase && c in 'A'..'Z') c + 32 else c

    /** The kind of the word at [start]..[end], whose [hash] is over its folded characters; 0 if none. */
    fun find(text: CharSequence, start: Int, end: Int, hash: Int): Int {
        var slot = spread(hash) and mask
        while (true) {
            val word = words[slot] ?: return 0
            if (same(word, text, start, end)) return kinds[slot]
            slot = (slot + 1) and mask
        }
    }

    fun find(text: CharSequence, start: Int, end: Int): Int {
        var hash = 0
        for (i in start until end) hash = hash * 31 + fold(text[i]).code
        return find(text, start, end, hash)
    }

    private fun same(word: String, text: CharSequence, start: Int, end: Int): Boolean {
        if (word.length != end - start) return false
        for (j in word.indices) if (fold(word[j]) != fold(text[start + j])) return false
        return true
    }

    private fun spread(hash: Int): Int = hash xor (hash ushr 15)

    companion object {
        const val KEYWORD = 1
        const val TYPE = 2
        /** `true`, `null`… */
        const val CONSTANT = 3
        /** `self`, `$this`… */
        const val VARIABLE = 4
        const val FUNCTION = 5
        const val KIND = 7
        /** The name after it is a type (`class`, `new`) or a function (`fun`, `def`). */
        const val NAMES_TYPE = 8
        const val NAMES_FUNCTION = 16
        /** An expression follows: a `/` after it starts a regular expression. */
        const val EXPRESSION = 32
    }
}

/** What `$`, `@`, `#`, quotes… mean in a language of the C, script or SQL kind (see [SyntaxLexer]). */
internal class SyntaxRules(
    language: SyntaxLanguage,
    val lineComments: List<String> = listOfNotNull(language.commentLine),
    val blockStart: String? = language.commentBlockStart,
    val blockEnd: String? = language.commentBlockEnd,
    val nestedComments: Boolean = false,
    val ignoreCase: Boolean = false,
    /** Strings in `"`: over several lines, `""` as a quote inside, and what they evaluate. */
    val multiline: Boolean = false,
    val doubled: Boolean = false,
    val backslash: Boolean = true,
    val holes: Int = NO_HOLES,
    val single: Int = SINGLE_STRING,
    val triple: Boolean = false,
    val backtick: Int = BACKTICK_NONE,
    val at: Int = AT_NONE,
    val hash: Int = HASH_NONE,
    val dollarVariables: Boolean = false,
    val prefixes: Int = PREFIX_NONE,
    val regex: Boolean = false,
    val jsx: Boolean = false,
    /** `1'000`. */
    val quoteInNumbers: Boolean = false,
    /** `a->b` reaches a member. */
    val arrowMember: Boolean = false,
    val typesByCase: Boolean = false,
    /** `Name(…)` makes an object instead of calling a function. */
    val callsMakeTypes: Boolean = false,
    val constantsByCase: Boolean = false,
    /** `name<T>(…)` is a call, `name { … }` too. */
    val genericCalls: Boolean = false,
    val lambdaCalls: Boolean = false,
    /** `implementation "…"` at the start of a line is a call. */
    val commandCalls: Boolean = false,
    val cFamily: Boolean = false,
    /** Characters of a name besides letters, digits and `_`. */
    nameChars: String = "",
    operators: String = "+-*/%=<>!&|^~?:;,",
    specials: String = "",
    keywords: String = "",
    types: String = "",
    variables: String = "",
    functions: String = "",
    namesType: String = "class interface enum struct union trait impl extends implements new instanceof typename namespace record object protocol extension actor",
    namesFunction: String = "fun def fn func function sub"
) {
    val words: WordTable
    private val kinds = ByteArray(128)

    init {
        val table = HashMap<String, Int>()
        fun fold(word: String) = if (ignoreCase) word.lowercase(java.util.Locale.ROOT) else word
        fun add(list: Iterable<String>, kind: Int) {
            for (word in list) if (word.isNotEmpty()) table[fold(word)] = kind
        }
        fun mark(list: String, flag: Int) {
            for (word in list.split(' ')) table[word]?.let { table[word] = it or flag }
        }
        add(language.types, WordTable.TYPE)
        add(types.split(' '), WordTable.TYPE)
        add(language.keywords, WordTable.KEYWORD)
        add(keywords.split(' '), WordTable.KEYWORD)
        add(functions.split(' '), WordTable.FUNCTION)
        for (word in CONSTANTS) if (table[fold(word)] == WordTable.KEYWORD) table[fold(word)] = WordTable.CONSTANT
        add(variables.split(' '), WordTable.VARIABLE)
        mark(namesType, WordTable.NAMES_TYPE)
        mark(namesFunction, WordTable.NAMES_FUNCTION)
        mark(EXPRESSION_WORDS, WordTable.EXPRESSION)
        words = WordTable(table, ignoreCase)

        for (c in operators) kinds[c.code] = OPERATOR
        for (c in '0'..'9') kinds[c.code] = DIGIT
        for (c in 'a'..'z') kinds[c.code] = NAME
        for (c in 'A'..'Z') kinds[c.code] = NAME
        for (c in "_$nameChars") kinds[c.code] = NAME
        kinds['"'.code] = SPECIAL
        kinds['\''.code] = SPECIAL
        for (c in specials) kinds[c.code] = SPECIAL
        if (backtick != BACKTICK_NONE) kinds['`'.code] = SPECIAL
        if (at != AT_NONE) kinds['@'.code] = SPECIAL
        if (hash != HASH_NONE) kinds['#'.code] = SPECIAL
        if (dollarVariables) kinds['$'.code] = SPECIAL
        if (regex) kinds['/'.code] = SPECIAL
        if (jsx) kinds['<'.code] = SPECIAL
        // Read before anything else.
        for (comment in lineComments) kinds[comment[0].code] = (kinds[comment[0].code].toInt() or COMMENT).toByte()
        blockStart?.let { kinds[it[0].code] = (kinds[it[0].code].toInt() or COMMENT).toByte() }
    }

    fun kindOf(c: Char): Int =
        if (c.code < 128) kinds[c.code].toInt() else if (c.isLetter() || c.isSurrogate()) NAME.toInt() else 0

    fun isNamePart(c: Char): Boolean {
        if (c.code < 128) {
            val kind = kinds[c.code].toInt() and KIND_MASK
            return kind == NAME.toInt() || kind == DIGIT.toInt()
        }
        return c.isLetterOrDigit() || c.isSurrogate()
    }

    companion object {
        const val NAME: Byte = 1
        const val DIGIT: Byte = 2
        const val OPERATOR: Byte = 3
        const val SPECIAL: Byte = 4
        const val COMMENT = 8
        const val KIND_MASK = 7

        const val NO_HOLES = 0
        /** `$name` and `${…}`. */
        const val HOLES_DOLLAR = 1
        /** `${…}` only. */
        const val HOLES_DOLLAR_BRACE = 2
        /** `#{…}`. */
        const val HOLES_HASH = 3
        /** `\(…)`. */
        const val HOLES_BACKSLASH = 4
        /** `{…}`, with `{{` as a brace. */
        const val HOLES_BRACE = 5
        /** `$name` and `{$…}`. */
        const val HOLES_PHP = 6
        /** `$name` and `$(…)`. */
        const val HOLES_POWERSHELL = 7
        /** `${NAME}`, a name and not code. */
        const val HOLES_NAME = 8

        const val SINGLE_NONE = 0
        const val SINGLE_STRING = 1
        /** One character: a lone `'` is not the start of anything. */
        const val SINGLE_CHAR = 2
        /** Rust: a character, or the name of a lifetime. */
        const val SINGLE_LIFETIME = 3
        /** As it is, over several lines. */
        const val SINGLE_RAW = 4
        /** Nix: `''…''`. */
        const val SINGLE_NIX = 5
        /** SQL: `''` is a quote. */
        const val SINGLE_SQL = 6
        const val SINGLE_MULTILINE = 7

        const val BACKTICK_NONE = 0
        const val BACKTICK_TEMPLATE = 1
        const val BACKTICK_RAW = 2
        const val BACKTICK_NAME = 3
        const val BACKTICK_ESCAPE = 4

        const val AT_NONE = 0
        const val AT_ANNOTATION = 1
        const val AT_VARIABLE = 2
        const val AT_FUNCTION = 3
        const val AT_CSHARP = 4
        const val AT_POWERSHELL = 5

        const val HASH_NONE = 0
        const val HASH_PREPROCESSOR = 1
        /** `#[…]`. */
        const val HASH_ATTRIBUTE = 2
        const val HASH_WORD = 3

        const val PREFIX_NONE = 0
        const val PREFIX_C = 1
        const val PREFIX_PYTHON = 2
        const val PREFIX_RUST = 3
        const val PREFIX_DART = 4

        private val CONSTANTS = setOf(
            "true", "false", "null", "nil", "None", "True", "False", "undefined", "NaN", "Infinity",
            "nullptr", "NULL", "TRUE", "FALSE", "iota", "Nothing"
        )
        private const val EXPRESSION_WORDS =
            "return typeof case in of delete void throw new do else yield await instanceof if unless while until when and or not then"

        private val cache = arrayOfNulls<SyntaxRules>(SyntaxLanguage.entries.size)

        fun of(language: SyntaxLanguage): SyntaxRules =
            cache[language.ordinal] ?: create(language).also { cache[language.ordinal] = it }

        private fun create(language: SyntaxLanguage): SyntaxRules = when (language) {
            SyntaxLanguage.JAVA -> SyntaxRules(
                language, single = SINGLE_CHAR, triple = true, at = AT_ANNOTATION, typesByCase = true,
                callsMakeTypes = true, constantsByCase = true, nameChars = "$",
                keywords = "var sealed permits yield"
            )
            SyntaxLanguage.KOTLIN -> SyntaxRules(
                language, nestedComments = true, single = SINGLE_CHAR, triple = true, holes = HOLES_DOLLAR,
                backtick = BACKTICK_NAME, at = AT_ANNOTATION, typesByCase = true, callsMakeTypes = true,
                constantsByCase = true, genericCalls = true, lambdaCalls = true
            )
            SyntaxLanguage.GRADLE -> SyntaxRules(
                language, triple = true, holes = HOLES_DOLLAR, at = AT_ANNOTATION, typesByCase = true,
                callsMakeTypes = true, constantsByCase = true, lambdaCalls = true, commandCalls = true
            )
            SyntaxLanguage.DART -> SyntaxRules(
                language, nestedComments = true, triple = true, holes = HOLES_DOLLAR, at = AT_ANNOTATION,
                prefixes = PREFIX_DART, typesByCase = true, callsMakeTypes = true, genericCalls = true
            )
            SyntaxLanguage.CSHARP -> SyntaxRules(
                language, single = SINGLE_CHAR, triple = true, at = AT_CSHARP, hash = HASH_WORD,
                specials = "$", typesByCase = true, constantsByCase = true, genericCalls = true
            )
            SyntaxLanguage.SWIFT -> SyntaxRules(
                language, nestedComments = true, single = SINGLE_NONE, triple = true, holes = HOLES_BACKSLASH,
                backtick = BACKTICK_NAME, at = AT_ANNOTATION, hash = HASH_WORD, typesByCase = true,
                callsMakeTypes = true, genericCalls = true, lambdaCalls = true
            )
            SyntaxLanguage.C, SyntaxLanguage.CPP -> SyntaxRules(
                language, single = SINGLE_CHAR, hash = HASH_PREPROCESSOR, prefixes = PREFIX_C,
                quoteInNumbers = true, arrowMember = true, typesByCase = true, constantsByCase = true,
                genericCalls = language == SyntaxLanguage.CPP, cFamily = true,
                specials = if (language == SyntaxLanguage.CPP) "[" else "",
                types = "off_t time_t pid_t FILE DIR jint jlong jobject jstring jclass jboolean jbyte jchar jshort jfloat jdouble jmethodID jfieldID jbyteArray"
            )
            SyntaxLanguage.RUST -> SyntaxRules(
                language, nestedComments = true, multiline = true, single = SINGLE_LIFETIME,
                hash = HASH_ATTRIBUTE, prefixes = PREFIX_RUST, typesByCase = true, constantsByCase = true,
                genericCalls = true
            )
            SyntaxLanguage.GO -> SyntaxRules(
                language, single = SINGLE_CHAR, backtick = BACKTICK_RAW, typesByCase = true, namesType = "struct"
            )
            SyntaxLanguage.ZIG -> SyntaxRules(
                language, single = SINGLE_CHAR, at = AT_FUNCTION, specials = "\\", typesByCase = true,
                constantsByCase = true
            )
            SyntaxLanguage.JAVASCRIPT, SyntaxLanguage.TYPESCRIPT -> SyntaxRules(
                language, backtick = BACKTICK_TEMPLATE, at = AT_ANNOTATION, regex = true, jsx = true,
                typesByCase = true, callsMakeTypes = true, constantsByCase = true,
                genericCalls = language == SyntaxLanguage.TYPESCRIPT, nameChars = "$#",
                keywords = "of static async await yield let", variables = "arguments"
            )
            SyntaxLanguage.PHP -> SyntaxRules(
                language, lineComments = listOf("//", "#"), multiline = true, holes = HOLES_PHP,
                single = SINGLE_MULTILINE, dollarVariables = true, specials = "<", arrowMember = true,
                typesByCase = true, callsMakeTypes = true, constantsByCase = true, ignoreCase = true
            )
            SyntaxLanguage.PYTHON -> SyntaxRules(
                language, triple = true, at = AT_ANNOTATION, prefixes = PREFIX_PYTHON, typesByCase = true,
                callsMakeTypes = true, constantsByCase = true, variables = "self cls",
                functions = "len print range enumerate zip isinstance open input sorted map filter min max sum abs any all"
            )
            SyntaxLanguage.RUBY -> SyntaxRules(
                language, blockStart = "=begin", blockEnd = "=end", multiline = true, holes = HOLES_HASH,
                single = SINGLE_MULTILINE, at = AT_VARIABLE, regex = true, specials = "<:$?", dollarVariables = true,
                typesByCase = true, callsMakeTypes = true, constantsByCase = true,
                namesType = "class module"
            )
            SyntaxLanguage.LUA -> SyntaxRules(
                language, blockStart = null, blockEnd = null, specials = "[", variables = "self",
                constantsByCase = true
            )
            SyntaxLanguage.SQL -> SyntaxRules(
                language, ignoreCase = true, single = SINGLE_SQL, multiline = true, doubled = true,
                backslash = false, backtick = BACKTICK_NAME, at = AT_VARIABLE, dollarVariables = true,
                namesType = "table", namesFunction = ""
            )
            SyntaxLanguage.CMAKE -> SyntaxRules(
                language, blockStart = "#[[", blockEnd = "]]", ignoreCase = true, multiline = true,
                holes = HOLES_NAME, single = SINGLE_NONE, specials = "$", operators = "=<>",
                nameChars = "-", namesType = "", namesFunction = ""
            )
            SyntaxLanguage.POWERSHELL -> SyntaxRules(
                language, ignoreCase = true, multiline = true, doubled = true, backslash = false,
                holes = HOLES_POWERSHELL, single = SINGLE_RAW, backtick = BACKTICK_ESCAPE, at = AT_POWERSHELL,
                dollarVariables = true, specials = "-[", namesType = "class enum"
            )
            SyntaxLanguage.VISUAL_BASIC -> SyntaxRules(
                language, ignoreCase = true, doubled = true, backslash = false, single = SINGLE_NONE,
                hash = HASH_WORD, typesByCase = false, operators = "+-*/%=<>&^:,"
            )
            SyntaxLanguage.NIX -> SyntaxRules(
                language, blockStart = "/*", blockEnd = "*/", multiline = true, holes = HOLES_DOLLAR_BRACE,
                single = SINGLE_NIX, nameChars = "-", namesType = "", namesFunction = ""
            )
            else -> SyntaxRules(language)
        }
    }
}
