package com.hyperxr.assistant

import com.hyperxr.i18n.I18n
import com.hyperxr.voice.VoiceCommand
import com.hyperxr.voice.VoiceCommands
import com.hyperxr.voice.VoiceCommands.Named
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** The live state of the runtime the assistant sees with every question. */
data class RuntimeSnapshot(
    val xrMode: String = "",
    val tracking: String = "",
    val hands: String = "",
    val background: String = "",
    val launcherMode: String = "",
    val battery: String = "",
    val windows: List<String> = emptyList(),
    val windowsHidden: Boolean = false,
    val apps: List<Named> = emptyList(),
    val environments: List<Named> = emptyList(),
    val workspaces: List<String> = emptyList(),
    val joyCons: List<String> = emptyList(),
    /** Current values of the keys in [AssistantBrain.SETTINGS]. */
    val settings: Map<String, String> = emptyMap(),
    val time: String = "",
)

/** A model the assistant can run on the phone (MediaPipe LLM Inference .task bundle). */
data class AssistantModel(val id: String, val label: String, val file: String, val url: String, val bytes: Long, val contextTokens: Int, val note: String)

/** What the assistant answered: text for the user and the actions to run. */
data class AssistantReply(val say: String, val actions: List<VoiceCommand>)

/**
 * Builds the prompt from the runtime state and the question, and turns the model's answer into
 * launcher commands. Small models invent actions, so actions are checked against the request:
 * questions run nothing, and closing or overwriting things needs the user to have asked for it.
 */
object AssistantBrain {
    val MODELS = listOf(
        AssistantModel("qwen1.5b", "Qwen 2.5 1.5B (recomendado)", "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.task",
            "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.task",
            1_598_556_720L, 4096, "Entende melhor; precisa de ~6 GB de RAM no celular"),
        AssistantModel("qwen0.5b", "Qwen 2.5 0.5B (leve)", "Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
            "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
            546_660_344L, 1280, "3x mais rápido; erra mais"),
    )

    /** Settings the assistant may change, with their allowed range (spoken names). */
    val SETTINGS = linkedMapOf(
        "hand_tracking" to "sim|nao", "toque_direto" to "sim|nao", "fps" to "30-90", "escala_render" to "0.5-1.0",
        "ipd" to "50-80 mm", "fov" to "70-120 graus", "volume" to "0-100",
    )

    private val EN_SPEED = arrayOf("smooth", "slow", "stutter", "hot", "heat", "batter", "performance", "fast")

    /** The settings' names as the model sees them; [alias] reads them back. */
    private fun englishKey(key: String) = when (key) { "toque_direto" -> "direct_touch"; "escala_render" -> "render_scale"; else -> key }

    /** Words that must appear in a request before the assistant may change each setting. */
    private val SETTING_WORDS = mapOf(
        "hand_tracking" to arrayOf("mao", "maos", "hand", "tracking", "rastre", "track"),
        "toque_direto" to arrayOf("toque", "touch", "dedo", "encost", "finger"),
        "fps" to arrayOf("fps", "fluid", "trav", "lent", "lag", "quent", "esquent", "bateria", "desempenho", "rapid", "suave", *EN_SPEED),
        "escala_render" to arrayOf("render", "escala", "fluid", "trav", "lent", "lag", "quent", "esquent", "bateria", "desempenho", "qualidade", "nitid", "resolu", "borrad", "rapid", "suave", "quality", "sharp", "blur", *EN_SPEED),
        "ipd" to arrayOf("ipd", "olho", "dupl", "lente", "embac", "eye", "lens", "double", "blur"),
        "fov" to arrayOf("fov", "campo", "visao", "zoom", "field", "view"),
        "volume" to arrayOf("volume", "som", "alto", "baixo", "audio", "sound", "loud", "quiet", "mute"),
    )

    private val QUESTION_START = setOf("como", "qual", "quais", "quanto", "quanta", "quantos", "quantas", "quando", "onde", "quem", "porque", "oque", "explica", "explique", "explicar",
        "how", "what", "whats", "which", "why", "who", "where", "when", "is", "are", "does", "explain", "tell")

    /** "como faço…", "o que é…", "qual a bateria?": answered with words, never with actions. */
    fun isQuestion(text: String): Boolean {
        if (text.trim().endsWith("?")) return true
        val w = VoiceCommands.normalize(text).split(' ')
        val first = w.firstOrNull() ?: return false
        val second = w.getOrNull(1)
        return first in QUESTION_START || (first in setOf("o", "por", "pra", "para") && second == "que") || (first == "que" && second != null)
    }

    fun prompt(s: RuntimeSnapshot, question: String, history: List<Pair<String, String>>, contextTokens: Int): String {
        val compact = contextTokens < 2000
        val topics = AssistantKnowledge.relevant(question, if (compact) 2 else 4)
        val apps = pickApps(s.apps, question, if (compact) 12 else 30)
        return buildString {
            appendLine("You are the assistant of HyperMagic, a virtual and mixed reality system for a phone in a VR Box viewer. Answer in English, short and direct.")
            appendLine("Reply ONLY with JSON: {\"response\":\"text for the user\",\"actions\":[...]}")
            appendLine("Questions and problems: explain the steps from ABOUT HYPERMAGIC and STATE NOW, invent nothing, and use \"actions\":[].")
            appendLine("Actions (only when the request asks to do something):")
            appendLine("open_app:name · search:text · background:camera|dim|environment · mode:hyper|meta · recenter · capture · close_windows · hide_windows · show_windows · library · real_world · record_screen · stop_recording · save_space:name · open_space:name · setting:name=value")
            appendLine("Settings: " + SETTINGS.entries.joinToString(" ") { "${englishKey(it.key)}(${if (it.value == "sim|nao") "yes|no" else it.value.replace("graus", "degrees")})" })
            appendLine()
            appendLine("STATE NOW")
            appendLine("Mode: ${I18n.t(s.xrMode)} · Tracking: ${I18n.t(s.tracking)} · Hands: ${I18n.t(s.hands).ifEmpty { "-" }}")
            appendLine("Background: ${s.background} · Launcher: ${s.launcherMode} · Battery: ${I18n.t(s.battery).ifEmpty { "?" }} · Time: ${s.time}")
            appendLine("Windows: " + (if (s.windows.isEmpty()) "none" else s.windows.joinToString(", ")) + if (s.windowsHidden) " (hidden)" else "")
            appendLine("Apps: " + apps.joinToString(", ") { it.name })
            appendLine("Environments: " + s.environments.take(8).joinToString(", ") { it.name })
            appendLine("Saved spaces: " + s.workspaces.take(8).joinToString(", ").ifEmpty { "none" })
            appendLine("Joy-Cons: " + s.joyCons.joinToString(", ").ifEmpty { "none" })
            appendLine("Settings: " + s.settings.entries.joinToString(" ") { "${englishKey(it.key)}=${when (it.value) { "sim" -> "yes"; "nao" -> "no"; else -> it.value }}" })
            if (topics.isNotEmpty()) {
                appendLine()
                appendLine("ABOUT HYPERMAGIC")
                topics.forEach { appendLine("- " + I18n.t(it.text)) }
            }
            appendLine()
            appendLine("Example: \"open youtube and dim the background\" → {\"response\":\"Opening YouTube and dimming.\",\"actions\":[\"open_app:YouTube\",\"background:dim\"]}")
            appendLine("Example: \"what is the hyper interface?\" → {\"response\":\"The windows sit side by side above the dock.\",\"actions\":[]}")
            appendLine("Example: \"I see double\" → {\"response\":\"Adjust the IPD in 2D settings > Graphics until you see a single image.\",\"actions\":[]}")
            if (!compact) for ((q, a) in history.takeLast(2)) appendLine("Before: \"$q\" → \"$a\"")
            appendLine()
            append("Request: ").append(question)
        }
    }

    /** Apps named in the question first, then the rest up to [max] (the full list can be long). */
    private fun pickApps(apps: List<Named>, question: String, max: Int): List<Named> {
        val q = VoiceCommands.normalize(question)
        val named = apps.filter { a -> VoiceCommands.normalize(a.name).split(' ').any { it.length > 2 && q.contains(it) } }
        return (named + apps).distinct().take(max)
    }

    fun parse(output: String, request: String, s: RuntimeSnapshot): AssistantReply {
        val obj = extractJson(output)
        if (obj == null) {
            val text = output.replace(Regex("```\\w*"), "").trim()
            return AssistantReply(text.ifEmpty { "Não consegui responder." }, emptyList())
        }
        val say = (obj["resposta"] ?: obj["response"] ?: obj["say"])?.let { (it as? JsonPrimitive)?.contentOrNull } ?: ""
        val raw = (obj["acoes"] ?: obj["ações"] ?: obj["actions"]) as? JsonArray ?: JsonArray(emptyList())
        val actions = filter(raw.mapNotNull { e -> actionText(e)?.let { toCommand(it, s) } }, request)
        // the model sometimes forgets the action a plain command asks for: the rule parser fills in
        if (actions.isEmpty() && !isQuestion(request)) {
            val rule = rules(request, s)
            if (rule != null) return AssistantReply(describe(rule, s), listOf(rule))
        }
        // "siga estas etapas:" and nothing else: give the knowledge the answer should have used
        if (isQuestion(request) && (say.trimEnd().endsWith(":") || say.length < 12)) {
            AssistantKnowledge.relevant(request, 1).firstOrNull()?.let { return AssistantReply(it.text, emptyList()) }
        }
        return AssistantReply(say.ifEmpty { if (actions.isEmpty()) "Não entendi." else "Feito." }, actions)
    }

    /** The keyword parser's reading of [request], or null when it found no command. */
    fun rules(request: String, s: RuntimeSnapshot): VoiceCommand? =
        VoiceCommands.parse(request, s.apps, s.environments, s.workspaces).takeIf { it !is VoiceCommand.Unknown }

    /**
     * Short, plain commands ("abre o youtube", "recentralizar") the keyword parser understands run
     * without the model: instant, and the same with or without a model downloaded.
     */
    fun fastPath(request: String, s: RuntimeSnapshot): VoiceCommand? {
        if (isQuestion(request)) return null
        val w = VoiceCommands.normalize(request).split(' ')
        if (w.size > 6 || w.drop(1).any { it == "e" || it == "and" || it == "then" }) return null
        return rules(request, s)
    }

    /** What the assistant says when it runs [c] itself. */
    fun describe(c: VoiceCommand, s: RuntimeSnapshot): String = when (c) {
        is VoiceCommand.OpenApp -> "Abrindo ${c.title}."
        is VoiceCommand.Search -> "Pesquisando \"${c.query}\"."
        is VoiceCommand.Background -> when (c.choice) {
            "camera" -> "Mostrando a câmera."
            "dim" -> "Escurecendo a câmera."
            else -> "Ambiente: ${s.environments.firstOrNull { it.id == c.choice }?.name ?: c.choice}."
        }
        is VoiceCommand.SaveWorkspace -> "Salvando o espaço \"${c.name}\"."
        is VoiceCommand.OpenWorkspace -> "Abrindo o espaço \"${c.name}\"."
        is VoiceCommand.SetMode -> if (c.dock) "Interface Hyper." else "Interface Meta."
        is VoiceCommand.Setting -> "Ajuste ${c.key} = ${c.value}."
        VoiceCommand.Recenter -> "Visão recentralizada."
        VoiceCommand.Capture -> "Captura feita."
        VoiceCommand.CloseWindows -> "Fechando as janelas."
        VoiceCommand.HideWindows -> "Janelas ocultas."
        VoiceCommand.ShowWindows -> "Mostrando as janelas."
        VoiceCommand.Library -> "Biblioteca."
        VoiceCommand.RealityWindow -> "Abrindo a janela do mundo real."
        is VoiceCommand.Record -> if (c.start) "Gravando em 16:9." else "Gravação salva em Filmes/HyperMagic."
        is VoiceCommand.Unknown -> "Não entendi: ${c.heard}"
    }

    /** Accepts "abrir_app:YouTube" and the object forms models also write. */
    private fun actionText(e: kotlinx.serialization.json.JsonElement): String? = when (e) {
        is JsonPrimitive -> e.contentOrNull
        is JsonObject -> {
            val a = (e["acao"] ?: e["ação"] ?: e["action"])?.jsonPrimitive?.contentOrNull
            val t = (e["alvo"] ?: e["target"])?.jsonPrimitive?.contentOrNull
            val v = (e["valor"] ?: e["value"])?.jsonPrimitive?.contentOrNull
            a?.let { if (t == null) it else if (v == null) "$it:$t" else "$it:$t=$v" }
        }
        else -> null
    }

    private fun extractJson(text: String): JsonObject? {
        val start = text.indexOf('{')
        if (start < 0) return null
        // the first balanced object (models sometimes add text or a second object after it)
        var depth = 0; var inStr = false; var esc = false
        for (i in start until text.length) {
            val c = text[i]
            if (inStr) { if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false; continue }
            when (c) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> if (--depth == 0) return runCatching { Json.parseToJsonElement(text.substring(start, i + 1)) as? JsonObject }.getOrNull()
            }
        }
        return null
    }

    fun toCommand(action: String, s: RuntimeSnapshot): VoiceCommand? {
        val name = VoiceCommands.normalize(action.substringBefore(':')).replace(' ', '_')
        val arg = action.substringAfter(':', "").trim()
        // "hand_tracking:nao" (a setting written as the action) and other spellings models use
        alias(name)?.let { return setting("$it=$arg") }
        return when (name) {
            "open_app", "open", "abrir_app", "abrir", "app" -> VoiceCommands.closest(arg, s.apps)?.let { VoiceCommand.OpenApp(it.id, it.name) }
            "search", "pesquisar", "buscar" -> arg.takeIf { it.isNotEmpty() }?.let { VoiceCommand.Search(it) }
            "background", "environment", "fundo", "ambiente" -> when (VoiceCommands.normalize(arg)) {
                "camera", "passthrough", "realidade mista", "mixed reality" -> VoiceCommand.Background("camera")
                "escurecer", "escuro", "dim" -> VoiceCommand.Background("dim")
                else -> VoiceCommands.closest(arg, s.environments)?.let { VoiceCommand.Background(it.id) }
            }
            "mode", "modo" -> when (VoiceCommands.normalize(arg)) { "hyper", "dock" -> VoiceCommand.SetMode(true); "meta", "new", "novo" -> VoiceCommand.SetMode(false); else -> null }
            "recenter", "recentralizar" -> VoiceCommand.Recenter
            "capture", "capturar" -> VoiceCommand.Capture
            "close_windows", "fechar_janelas" -> VoiceCommand.CloseWindows
            "hide_windows", "esconder_janelas" -> VoiceCommand.HideWindows
            "show_windows", "mostrar_janelas" -> VoiceCommand.ShowWindows
            "library", "biblioteca" -> VoiceCommand.Library
            "real_world", "mundo_real" -> VoiceCommand.RealityWindow
            "record_screen", "record", "gravar_tela", "gravar" -> VoiceCommand.Record(true)
            "stop_recording", "parar_gravacao" -> VoiceCommand.Record(false)
            "save_space", "salvar_espaco" -> VoiceCommand.SaveWorkspace(arg.ifEmpty { "space" })
            "open_space", "abrir_espaco" -> VoiceCommands.closest(arg, s.workspaces.map { Named(it, it) })?.let { VoiceCommand.OpenWorkspace(it.id) }
            "ajuste", "ajustes", "configurar", "setting" -> setting(arg)
            else -> null
        }
    }

    private fun alias(key: String): String? = when (key) {
        in SETTINGS -> key
        "scale_render", "render_scale", "escala", "resolucao" -> "escala_render"
        "handtracking", "maos", "rastreamento_de_maos" -> "hand_tracking"
        "direct_touch", "toque" -> "toque_direto"
        else -> null
    }

    /** "fps=60", "hand_tracking=nao": key from [SETTINGS], value checked and normalised. */
    fun setting(arg: String): VoiceCommand.Setting? {
        val key = alias(VoiceCommands.normalize(arg.substringBefore('=')).replace(' ', '_')) ?: return null
        val raw = arg.substringAfter('=', "").trim().lowercase().replace(',', '.')
        val value = when (key) {
            "hand_tracking", "toque_direto" -> when (VoiceCommands.normalize(raw)) {
                "yes", "sim", "ligar", "ligado", "on", "true", "1" -> "sim"
                "no", "nao", "desligar", "desligado", "off", "false", "0" -> "nao"
                else -> return null
            }
            else -> {
                val n = raw.split(' ').firstOrNull()?.toFloatOrNull() ?: return null
                val (lo, hi) = when (key) { "fps" -> 30f to 90f; "escala_render" -> 0.5f to 1f; "ipd" -> 50f to 80f; "fov" -> 70f to 120f; else -> 0f to 100f }
                val v = n.coerceIn(lo, hi)
                if (key == "escala_render") "%.2f".format(java.util.Locale.ROOT, v) else v.toInt().toString()
            }
        }
        return VoiceCommand.Setting(key, value)
    }

    /** Keeps only actions the request supports (see the class comment). */
    fun filter(actions: List<VoiceCommand>, request: String): List<VoiceCommand> {
        if (isQuestion(request)) return emptyList()
        val w = VoiceCommands.normalize(request).split(' ').toSet()
        fun said(vararg stems: String) = w.any { word -> stems.any { word.startsWith(it) } }
        return actions.filter { a ->
            when (a) {
                VoiceCommand.CloseWindows -> said("fech", "limp", "clos", "clear")
                VoiceCommand.HideWindows -> said("escond", "minimi", "ocult", "hid")
                is VoiceCommand.OpenWorkspace -> said("espac", "workspace", "space")
                is VoiceCommand.SaveWorkspace -> said("salv", "guard", "sav") && said("espac", "workspace", "space")
                is VoiceCommand.SetMode -> said("modo", "mode", "interface", "hyper", "meta")
                VoiceCommand.Capture -> said("captur", "print", "foto", "photo", "picture", "screen")
                is VoiceCommand.Record -> said("grav", "record")
                is VoiceCommand.Setting -> said(*SETTING_WORDS.getValue(a.key))
                else -> true
            }
        }.distinct().take(4)
    }
}
