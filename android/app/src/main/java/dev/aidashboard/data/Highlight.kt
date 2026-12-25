package dev.aidashboard.data

enum class TokenKind { Keyword, Text, Comment, Number }

data class Token(val start: Int, val end: Int, val kind: TokenKind)

private const val STRINGS = """"(?:[^"\\]++|\\.)*+"|'(?:[^'\\]++|\\.)*+'"""
private const val NUMBER = """\b\d[\w.]*"""
private const val WORD = """[A-Za-z_$][\w$]*"""
private const val HASH = """(?<![\w$&])#.*"""

/** Подсветка построчная: в diff нет начала файла, поэтому многострочные конструкции неизвестны. */
class Language internal constructor(comment: String?, private val keywords: Set<String>, strings: String = STRINGS) {
    private val pattern = Regex(
        listOfNotNull(comment?.let { "(?<comment>$it)" } ?: "(?<comment>(?!))", "(?<text>$strings)", "(?<number>$NUMBER)", "(?<word>$WORD)")
            .joinToString("|"),
    )

    fun tokens(line: String): List<Token> {
        if (line.length > MAX_LENGTH) return emptyList()
        return pattern.findAll(line).mapNotNull { match ->
            // Номера групп соответствуют порядку в выражении: внутри них нет других захватов.
            val kind = when {
                match.groups[1] != null -> TokenKind.Comment
                match.groups[2] != null -> TokenKind.Text
                match.groups[3] != null -> TokenKind.Number
                match.value in keywords -> TokenKind.Keyword
                else -> return@mapNotNull null
            }
            Token(match.range.first, match.range.last + 1, kind)
        }.toList()
    }

    private companion object {
        const val MAX_LENGTH = 500
    }
}

private fun words(text: String) = text.split(' ').toSet()

private const val C_COMMENT = """//.*|/\*.*?(?:\*/|$)|^\s*\*(?:[\s/].*|$)"""

private val CODE = Language(
    C_COMMENT,
    words(
        "abstract any as async await boolean break case catch char class const constructor continue data def default " +
            "defer delete do double else enum export extends false final finally float fn for from func function go if " +
            "impl implements import in inline instanceof int interface internal is let long map match mut namespace new " +
            "nil null object open operator override package private protected pub public range return sealed select self " +
            "short static string struct super suspend switch this throw throws trait true try type typealias typeof " +
            "undefined use val var void when where while yield",
    ),
    "$STRINGS|`[^`]*`",
)
private val PYTHON = Language(
    HASH,
    words(
        "False None True and as assert async await break class continue def del elif else except finally for from " +
            "global if import in is lambda nonlocal not or pass raise return self try while with yield",
    ),
)
private val SCRIPT = Language(
    HASH,
    words(
        "case do done elif else esac exit export fi for function if in local return set then while begin end def " +
            "class module require true false null yes no on off FROM RUN COPY ADD CMD ENTRYPOINT ENV ARG WORKDIR EXPOSE USER",
    ),
)
private val SQL_WORDS = words(
    "add all alter and as asc begin between by cascade case check column commit constraint create cross default delete " +
        "desc distinct drop else end exists false foreign from full function group having if in index inner insert into " +
        "is join key left like limit not null offset on or order outer primary references returning right rollback " +
        "select set table then true union unique update using values view when where with",
)
private val SQL = Language("--.*", SQL_WORDS + SQL_WORDS.map(String::uppercase))
private val JSON = Language(null, words("true false null"))
private val MARKUP = Language("""<!--.*?(?:-->|$)""", emptySet(), "\"[^\"]*\"")
private val STYLES = Language(C_COMMENT, words("import media important"))

fun languageOf(path: String): Language? {
    val name = path.substringAfterLast('/')
    if (name == "Dockerfile" || name == "Makefile" || name == "Gemfile" || name.startsWith("Dockerfile.")) return SCRIPT
    return when (name.substringAfterLast('.', "").lowercase()) {
        "kt", "kts", "java", "js", "jsx", "mjs", "cjs", "ts", "tsx", "go", "rs", "c", "h", "cc", "cpp", "hpp", "cs",
        "swift", "dart", "scala", "groovy", "gradle", "php", "vue", "svelte", "proto",
        -> CODE
        "py", "pyi" -> PYTHON
        "sh", "bash", "zsh", "yml", "yaml", "toml", "rb", "properties", "env", "conf", "tf", "mk" -> SCRIPT
        "sql" -> SQL
        "json" -> JSON
        "xml", "html", "htm", "svg" -> MARKUP
        "css", "scss", "less" -> STYLES
        else -> null
    }
}
