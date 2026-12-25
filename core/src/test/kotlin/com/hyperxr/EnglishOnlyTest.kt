package com.hyperxr

import com.hyperxr.i18n.I18n
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * HyperMagic is shown in English only. The texts are written in Portuguese in :app and :core and
 * translated by en.json; this reads every literal of the sources and fails when one of them would
 * still come out in Portuguese. The missing keys are written to core/build/i18n-missing.txt.
 */
class EnglishOnlyTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val table = Json.parseToJsonElement(File(root, "app/src/main/assets/i18n/en.json").readText()).jsonObject.mapValues { it.value.jsonPrimitive.content }

    @After fun back() = I18n.use("pt", emptyMap())

    private class Lit(val key: String, val line: Int, val joined: Boolean)

    /** The string literals of Kotlin/Java source; "a" + "b" is one text, ${…} becomes a numbered hole. */
    private fun literals(src: String): List<Lit> {
        val out = ArrayList<Lit>()
        fun lineAt(i: Int) = src.substring(0, i).count { it == '\n' } + 1
        fun code(from: Int, nested: Boolean): Int {
            var i = from; var depth = 0
            var text: StringBuilder? = null; var holes = 0; var start = 0; var plus = false; var joined = false
            fun flush() { text?.let { out += Lit(it.toString(), lineAt(start), joined || plus) }; text = null; holes = 0; plus = false; joined = false }
            while (i < src.length) {
                val c = src[i]
                when {
                    src.startsWith("//", i) -> { i = src.indexOf('\n', i).let { if (it < 0) src.length else it } }
                    src.startsWith("/*", i) -> i = src.indexOf("*/", i) + 2
                    src.startsWith("\"\"\"", i) -> { flush(); i = src.indexOf("\"\"\"", i + 3) + 3; while (i < src.length && src[i] == '"') i++ }
                    c == '\'' -> { flush(); i++; while (src[i] != '\'') i += if (src[i] == '\\') 2 else 1; i++ }
                    c == '"' -> {
                        if (text == null || !plus) { val before = src.substring(0, i).trimEnd().endsWith("+"); flush(); text = StringBuilder(); start = i; joined = before }
                        plus = false
                        val sb = text!!
                        i++
                        while (src[i] != '"') when {
                            src[i] == '\\' -> { if (src[i + 1] == 'u') { sb.append(src.substring(i + 2, i + 6).toInt(16).toChar()); i += 6 } else { sb.append(when (src[i + 1]) { 'n' -> '\n'; 't' -> '\t'; else -> src[i + 1] }); i += 2 } }
                            src.startsWith("\${", i) -> { sb.append("{${holes++}}"); i = code(i + 2, true) }
                            src[i] == '$' && (src[i + 1].isLetter() || src[i + 1] == '_') -> { sb.append("{${holes++}}"); i++; while (src[i].isLetterOrDigit() || src[i] == '_') i++ }
                            else -> sb.append(src[i++])
                        }
                        i++
                    }
                    c.isWhitespace() -> i++
                    c == '+' && text != null && !plus -> { plus = true; i++ }
                    else -> {
                        flush()
                        if (c == '{') depth++
                        if (c == '}') { if (depth == 0 && nested) return i + 1; depth-- }
                        i++
                    }
                }
            }
            flush()
            return i
        }
        code(0, false)
        return out
    }

    private val skipFiles = setOf("VoiceCommands.kt", "AssistantBrain.kt", "GeminiAgent.kt", "PageCommands.kt")
    /** Not shown: logs, patterns and texts compared with what was heard or read. */
    private val skipLine = Regex("""Diagnostics\.log|Log\.[dewiv]\(|Regex\(|\.contains\(|startsWith\(|require\(|check\(|error\("""")
    private val word = Regex("[A-Za-zÀ-ÿ]{2,}")
    private fun words(s: String) = word.findAll(s.lowercase()).map { it.value }

    @Test fun noTextIsLeftInPortuguese() {
        I18n.use("en", table)
        // single lower-case words look like ids to the scan below; these are shown as values
        for (w in listOf("desconhecido", "conectado", "concedida", "ausente", "nenhum", "falhou", "parado")) assertTrue(w, I18n.t(w) != w)
        val english = table.values.flatMap { words(it) }.toSet()
        val portuguese = table.keys.flatMap { words(it) }.toSet() - english - setOf("mm", "km", "gl")
        val accents = Regex("[ãõçáéíóúâêôà]", RegexOption.IGNORE_CASE)
        val missing = LinkedHashMap<String, String>()
        for (dir in listOf("app/src/main/java", "core/src/main/kotlin")) File(root, dir).walkTopDown().filter { it.extension == "kt" && it.name !in skipFiles }.forEach { f ->
            val src = f.readText(); val lines = src.lines()
            for (l in literals(src)) {
                val shown = l.key.replace(Regex("""\{\d+\}"""), "7").replace("%%", "%").replace(Regex("""%[-.\d]*[dfs]"""), "7")
                if (skipLine.containsMatchIn(lines[l.line - 1])) continue
                val bare = shown.trim()
                if (!accents.containsMatchIn(bare) && (' ' !in bare && (bare.isEmpty() || !bare[0].isUpperCase() || bare.contains(Regex("[_./]"))))) continue
                val got = I18n.t(shown)
                if (got in ALLOWED || bare in ALLOWED) continue
                if (accents.containsMatchIn(got.replace(Regex("Português|Español|Ateliê"), "")) || words(got).any { it in portuguese }) missing.putIfAbsent(l.key, "${f.name}:${l.line}${if (l.joined) " +" else ""}\t$got")
            }
        }
        val report = missing.entries.joinToString("\n") { (k, v) -> v.substringBefore('\t') + "\t" + k.replace("\n", "\\n") + "\t=> " + v.substringAfter('\t').replace("\n", "\\n") }
        File(root, "core/build").mkdirs()
        File(root, "core/build/i18n-missing.txt").writeText(report)
        assertTrue("${missing.size} texts without English:\n${report.take(4000)}", missing.isEmpty())
    }

    private companion object {
        /** Names of works, people and wire texts that are not Portuguese sentences. */
        val ALLOWED = setOf("mão", "Tatá", "Google Play Services for AR installed", "Device supports ARCore; install/update Google Play Services for AR",
            "áàâãéêíóôõ", "úüçñ€£¿¡ºª", "áç", "Lateral01", "Mini Motor Racing X")
    }
}
