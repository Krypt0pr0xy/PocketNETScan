package app.pocketnetscan

/**
 * UI text of the PC version: German key, English from i18n_en.txt (the same file as the Android app).
 * Language: system language (LANG / user.language), changeable in the settings.
 */
object I18n {
    var lang: String = if (System.getProperty("user.language", "de") == "de") "de" else "en"
    private val en: Map<String, String> by lazy {
        val m = HashMap<String, String>()
        I18n::class.java.getResourceAsStream("/i18n_en.txt")?.bufferedReader(Charsets.UTF_8)?.useLines { ls ->
            for (l in ls) { if (l.startsWith("#")) continue; val i = l.indexOf('\t'); if (i > 0) m[l.substring(0, i)] = l.substring(i + 1) }
        }
        m
    }
    fun lookup(s: String): String = if (lang == "de") s else en[s] ?: s
}

fun tr(text: String, vararg args: Any?): String {
    var s = I18n.lookup(text)
    args.forEachIndexed { i, a -> s = s.replace("{$i}", a.toString()) }
    return s
}
