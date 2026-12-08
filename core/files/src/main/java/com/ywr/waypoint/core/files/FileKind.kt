package com.ywr.waypoint.core.files

import com.ywr.waypoint.core.base.tx

/** 决定用哪个预览器、画哪个图标。 */
enum class FileKind(private val labelRes: Int, private val fixedLabel: String? = null) {
    Folder(R.string.files_kind_folder),
    Text(R.string.files_kind_text),
    Code(R.string.files_kind_code),
    Markdown(0, "Markdown"),
    Html(0, "HTML"),
    Image(R.string.files_kind_image),
    Video(R.string.files_kind_video),
    Audio(R.string.files_kind_audio),
    Pdf(0, "PDF"),
    Apk(R.string.files_kind_apk),
    Archive(R.string.files_kind_archive),
    Unknown(R.string.files_kind_unknown);

    /** 按当前语言现取（枚举只初始化一次，不能把文字存成字段）。 */
    val label: String get() = fixedLabel ?: tx(labelRes)
}

/** M2 做语法高亮的五种语言；其余代码文件按纯文本显示。 */
enum class CodeLanguage(val label: String) { Kotlin("Kotlin"), Json("JSON"), Markdown("Markdown"), Shell("Shell"), Xml("XML") }

object FileKinds {
    private val TEXT = setOf(
        "txt", "log", "conf", "cfg", "ini", "properties", "prop", "env", "csv", "tsv", "list", "lst", "out", "err",
        "nfo", "srt", "ass", "vtt", "lrc", "diff", "patch", "rc", "desktop", "service", "rules", "pem", "pub", "crt", "asc",
    )
    private val CODE = setOf(
        "kt", "kts", "java", "gradle", "groovy", "scala", "py", "rb", "pl", "php", "lua", "js", "mjs", "cjs", "ts", "tsx",
        "jsx", "vue", "c", "h", "cc", "cpp", "cxx", "hpp", "m", "mm", "cs", "go", "rs", "swift", "dart", "sql", "r",
        "json", "json5", "jsonl", "ndjson", "yaml", "yml", "toml", "xml", "xsd", "xsl", "plist", "svg", "css", "scss",
        "less", "sh", "bash", "zsh", "fish", "ksh", "bat", "cmd", "ps1", "cmake", "mk", "make", "proto", "tex", "vim",
        "el", "ex", "exs", "erl", "hs", "clj", "ipynb", "smali", "pro", "editorconfig", "gitignore", "gitattributes",
        "dockerignore", "lock",
    )
    private val MARKDOWN = setOf("md", "markdown", "mdown", "mkd")
    private val HTML = setOf("html", "htm", "xhtml")
    private val IMAGE = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "wbmp", "ico")
    private val VIDEO = setOf("mp4", "m4v", "mkv", "webm", "mov", "3gp", "3g2", "ts", "avi", "flv", "wmv", "mpg", "mpeg")
    private val AUDIO = setOf("mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav", "mid", "midi", "amr", "wma", "mka")
    private val ARCHIVE = setOf("zip", "jar", "aar", "war")

    /** 没有扩展名但一看名字就知道是文本的文件。 */
    private val TEXT_NAMES = setOf(
        "makefile", "dockerfile", "readme", "license", "licence", "notice", "authors", "changelog", "copying", "todo",
        "version", "gemfile", "rakefile", "vagrantfile", "procfile", "authorized_keys", "known_hosts", "config",
        "hosts", "fstab", "passwd", "group", "crontab",
    )
    private val SHELL_DOTFILES = setOf(
        ".bashrc", ".bash_profile", ".bash_aliases", ".bash_logout", ".bash_history", ".profile", ".zshrc", ".zprofile",
        ".zshenv", ".zsh_history", ".kshrc", ".inputrc", ".xinitrc",
    )

    fun of(entry: FileEntry): FileKind = if (entry.isDirectory) FileKind.Folder else ofName(entry.name)

    fun ofName(name: String): FileKind {
        val lower = name.lowercase()
        if (lower in SHELL_DOTFILES) return FileKind.Code
        val ext = PosixPath.extension(name)
        if (ext.isEmpty()) {
            return when {
                lower in TEXT_NAMES -> FileKind.Text
                // `.gitignore`、`.env` 这类点文件：名字去掉点当扩展名再查一次
                lower.startsWith(".") && lower.length > 1 -> when (lower.substring(1)) {
                    in CODE -> FileKind.Code
                    in TEXT -> FileKind.Text
                    else -> FileKind.Unknown
                }
                else -> FileKind.Unknown
            }
        }
        return when (ext) {
            in MARKDOWN -> FileKind.Markdown
            in HTML -> FileKind.Html
            in CODE -> FileKind.Code
            in TEXT -> FileKind.Text
            in IMAGE -> FileKind.Image
            in VIDEO -> FileKind.Video
            in AUDIO -> FileKind.Audio
            "pdf" -> FileKind.Pdf
            "apk" -> FileKind.Apk
            in ARCHIVE -> FileKind.Archive
            else -> FileKind.Unknown
        }
    }

    fun language(name: String): CodeLanguage? {
        val lower = name.lowercase()
        if (lower in SHELL_DOTFILES) return CodeLanguage.Shell
        return when (PosixPath.extension(name)) {
            "kt", "kts" -> CodeLanguage.Kotlin
            "json", "json5", "jsonl", "ndjson", "ipynb" -> CodeLanguage.Json
            in MARKDOWN -> CodeLanguage.Markdown
            "sh", "bash", "zsh", "ksh", "fish" -> CodeLanguage.Shell
            "xml", "xsd", "xsl", "plist", "svg", "html", "htm", "xhtml" -> CodeLanguage.Xml
            else -> null
        }
    }

    /** 图标上那两三个字母的标签。 */
    fun badge(entry: FileEntry): String {
        val ext = entry.extension
        return when {
            entry.isDirectory -> ""
            ext.isEmpty() -> ""
            ext.length <= 4 -> ext.uppercase()
            else -> ext.substring(0, 4).uppercase()
        }
    }

    /** 给预览器/安装器用的 MIME（只覆盖我们会用到的）。 */
    fun mime(name: String): String = when (val ext = PosixPath.extension(name)) {
        "jpg", "jpeg" -> "image/jpeg"
        "png", "gif", "webp", "bmp", "heic", "heif" -> "image/$ext"
        "svg" -> "image/svg+xml"
        "ico" -> "image/x-icon"
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/mp4"
        "flac" -> "audio/flac"
        "ogg", "oga", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        "pdf" -> "application/pdf"
        "apk" -> "application/vnd.android.package-archive"
        "zip", "jar", "aar", "war" -> "application/zip"
        "html", "htm", "xhtml" -> "text/html"
        "css" -> "text/css"
        "js", "mjs" -> "text/javascript"
        "json" -> "application/json"
        "xml" -> "text/xml"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        else -> if (ofName(name).let { it == FileKind.Text || it == FileKind.Code || it == FileKind.Markdown }) "text/plain" else "application/octet-stream"
    }

    /**
     * 看文件开头的字节判断「是不是文本」：没有 NUL、控制字符占比很低。
     * 扩展名不认识的文件靠它决定走文本预览还是「不支持预览」。UTF-16 文本（带 BOM）也算。
     */
    fun looksLikeText(sample: ByteArray, length: Int = sample.size): Boolean {
        if (length == 0) return true
        if (length >= 2) {
            val b0 = sample[0].toInt() and 0xff
            val b1 = sample[1].toInt() and 0xff
            if ((b0 == 0xFF && b1 == 0xFE) || (b0 == 0xFE && b1 == 0xFF)) return true
        }
        var control = 0
        for (i in 0 until length) {
            val b = sample[i].toInt() and 0xff
            if (b == 0) return false
            if (b < 0x20 && b != 0x09 && b != 0x0A && b != 0x0D && b != 0x0C && b != 0x1B) control++
        }
        return control * 50 <= length
    }

    /** 是不是 zip 容器（`PK\u0003\u0004` 或空 zip 的 `PK\u0005\u0006`）。 */
    fun looksLikeZip(sample: ByteArray, length: Int = sample.size): Boolean =
        length >= 4 && sample[0] == 'P'.code.toByte() && sample[1] == 'K'.code.toByte() &&
            ((sample[2].toInt() == 3 && sample[3].toInt() == 4) || (sample[2].toInt() == 5 && sample[3].toInt() == 6))
}
