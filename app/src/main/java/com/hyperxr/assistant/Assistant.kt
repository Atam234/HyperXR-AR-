package com.hyperxr.assistant

import android.content.Context
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import com.hyperxr.diagnostics.Diagnostics
import com.hyperxr.voice.VoiceCommand
import com.hyperxr.windows.SpatialWindow
import com.hyperxr.windows.WindowShot
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

/** What the assistant needs from the launcher. Called on the GL thread. */
interface AssistantHost {
    fun snapshot(): RuntimeSnapshot
    fun run(cmd: VoiceCommand)
    /** Runs [task] on the GL thread. */
    fun onGl(task: () -> Unit)
    /** The window in front the assistant can operate (null = none). */
    fun frontWindow(): SpatialWindow?
    fun isOpen(w: SpatialWindow): Boolean
    /** Opens a web page in [w] when it is a browser, else in a browser window. */
    fun openPage(url: String, w: SpatialWindow?)
}

/**
 * The HyperXR assistant: a small language model running on the phone (MediaPipe LLM Inference,
 * offline once downloaded) that sees the runtime state, answers questions and runs launcher
 * actions. Speech comes from the Android/Google recognizer as text, typed text works the same.
 * Without a model it still runs the plain commands the keyword parser understands.
 *
 * With a Gemini key saved ([GeminiSettings]) Gemini answers instead, online: it also sees the
 * window in front and can open pages, tap, type and scroll in it ([GeminiAgent]).
 */
class Assistant(private val context: Context, private val host: AssistantHost) {
    /** Longest wait for a page to load before looking at it anyway. */
    private val LOAD_MS = 45_000L
    /** Longest wait for a tapped text field to take the focus. */
    private val FIELD_MS = 12_000L
    class Message(val fromUser: Boolean, val text: String)

    private val prefs = context.getSharedPreferences("assistant", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "models").apply { mkdirs() }
    private val worker = Executors.newSingleThreadExecutor()
    private val downloader = Executors.newSingleThreadExecutor()
    private var llm: LlmInference? = null
    private var loadedId: String? = null
    private var tts: android.speech.tts.TextToSpeech? = null

    val messages = ArrayList<Message>()
    @Volatile var status = ""; private set
    @Volatile var busy = false; private set
    @Volatile var downloading: AssistantModel? = null; private set
    @Volatile var progress = 0f; private set
    /** Bumped on every change so panels know when to redraw. */
    @Volatile var version = 0; private set
    private val history = ArrayList<Pair<String, String>>()

    val gemini = GeminiSettings(context)
    private val client = GeminiClient({ gemini.key })
    @Volatile private var stopped = false
    private class Pending(val request: String, val question: String)
    @Volatile private var pending: Pending? = null
    /** Gemini waits for a yes or no before going on. */
    val waitingYes: Boolean get() = pending != null
    val geminiModel: String get() = client.lastModel

    var modelId: String
        get() = prefs.getString("model", "") ?: ""
        set(v) { prefs.edit().putString("model", v).apply(); unload(); changed() }
    var useGpu: Boolean
        get() = prefs.getBoolean("gpu", false)
        set(v) { prefs.edit().putBoolean("gpu", v).apply(); unload(); changed() }
    var speak: Boolean
        get() = prefs.getBoolean("speak", false)
        set(v) { prefs.edit().putBoolean("speak", v).apply(); changed() }

    fun file(m: AssistantModel) = File(dir, m.file)
    fun installed(m: AssistantModel) = file(m).length() == m.bytes
    /** The chosen model if downloaded, else any downloaded one. */
    fun activeModel(): AssistantModel? = AssistantBrain.MODELS.firstOrNull { it.id == modelId && installed(it) } ?: AssistantBrain.MODELS.firstOrNull { installed(it) }

    /** Phones with less than ~6 GB of RAM get the light model suggested. */
    fun suggested(): AssistantModel {
        val mi = android.app.ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(mi)
        return if (mi.totalMem >= 5_500_000_000L) AssistantBrain.MODELS[0] else AssistantBrain.MODELS[1]
    }

    private fun changed() { version++ }

    private fun add(fromUser: Boolean, text: String) {
        synchronized(messages) { messages += Message(fromUser, text); while (messages.size > 30) messages.removeAt(0) }
        changed()
    }

    /** Handles a request (spoken or typed). Call on the GL thread: the snapshot reads the windows. */
    fun ask(text: String) {
        val request = text.trim()
        if (request.isEmpty()) return
        add(true, request)
        if (busy && GeminiAgent.isStop(request)) { stop(); return }
        val snap = host.snapshot()
        if (gemini.active) { askGemini(request, snap); return }
        if (busy) { reply("Ainda estou trabalhando no pedido anterior. Diga \"stop\" para parar."); return }
        askLocal(request, snap)
    }

    /** Works with no key, account or download: plain rules, then the on-phone model when there is one. */
    private fun askLocal(request: String, snap: RuntimeSnapshot) {
        PageCommands.parse(request, snap, frontUrl())?.let { runLocal(it, snap); return }
        AssistantBrain.fastPath(request, snap)?.let { cmd -> host.run(cmd); reply(AssistantBrain.describe(cmd, snap)); return }
        val model = activeModel()
        if (model == null) {
            val rule = AssistantBrain.rules(request, snap)
            if (rule != null) { host.run(rule); reply(AssistantBrain.describe(rule, snap)) }
            else reply(NOT_UNDERSTOOD)
            return
        }
        if (busy) { reply("Ainda estou pensando na pergunta anterior."); return }
        busy = true; status = "Pensando…"; changed()
        worker.execute {
            val out = try {
                val engine = engine(model)
                var prompt = AssistantBrain.prompt(snap, request, history, model.contextTokens)
                // keep room for the answer inside the model's context window
                if (engine.sizeInTokens(prompt) > model.contextTokens - 220) prompt = AssistantBrain.prompt(snap, request, emptyList(), 1000)
                val session = LlmInferenceSession.createFromOptions(engine,
                    LlmInferenceSession.LlmInferenceSessionOptions.builder().setTemperature(0.2f).setTopK(20).setTopP(0.9f).build())
                try { session.addQueryChunk(prompt); session.generateResponse() } finally { session.close() }
            } catch (t: Throwable) {
                Diagnostics.log("Assistant model failed: $t")
                null
            }
            busy = false; status = ""
            if (out == null) { reply("O modelo não rodou neste celular (falta memória?). Tente o modelo leve ou desligue a GPU."); return@execute }
            val r = AssistantBrain.parse(out, request, snap)
            synchronized(history) { history += request to r.say; while (history.size > 4) history.removeAt(0) }
            r.actions.forEach { host.run(it) }
            reply(r.say)
        }
    }

    // ---------------------------------------------------------------- commands without AI
    /** Address of the page in front. GL thread. */
    private fun frontUrl(): String = (host.frontWindow() as? com.hyperxr.browser.BrowserWindow)?.active?.url.orEmpty()

    private fun runLocal(steps: List<LocalStep>, snap: RuntimeSnapshot) {
        // the plain ones need no waiting
        (steps.singleOrNull() as? LocalStep.Launcher)?.let { host.run(it.cmd); reply(AssistantBrain.describe(it.cmd, snap)); return }
        busy = true; stopped = false; status = "Fazendo…"; changed()
        worker.execute {
            val text = try { LocalHands().run(steps, snap) } catch (t: Throwable) { Diagnostics.log("Voice command failed: $t"); "Algo deu errado. Tente de novo." }
            val said = if (stopped) "Parei." else text
            busy = false; status = ""
            reply(said)
        }
    }

    private inner class LocalHands {
        private val hands = GeminiHands()
        /** Something was opened just before, so its page may still be building itself. */
        private var fresh = false

        fun run(steps: List<LocalStep>, snap: RuntimeSnapshot): String {
            var said = "Feito."
            for ((i, s) in steps.withIndex()) {
                if (stopped) return said
                val more = i < steps.lastIndex
                hands.aim()
                when (s) {
                    is LocalStep.Launcher -> { host.run(s.cmd); said = AssistantBrain.describe(s.cmd, snap); if (more) pageReady() }
                    is LocalStep.Page -> { hands.act(WindowAction.OpenUrl(s.url)); said = "Abrindo ${s.what}."; if (more) pageReady() }
                    is LocalStep.Window -> {
                        if (!hands.act(s.action)) return NO_PAGE
                        if (s.action is WindowAction.Back) fresh = true
                        said = "Feito."
                        if (more) hands.sleep(600)
                    }
                    is LocalStep.TypeText -> {
                        val at = find(org.json.JSONObject().put("op", "field")) ?: return if (hands.hasPage()) "Não achei um campo de texto nesta página." else NO_PAGE
                        if (!at.optBoolean("focused")) { tap(at); hands.sleep(700) }
                        if (!hands.act(WindowAction.Type(s.text))) return NO_PAGE
                        said = "Digitei \"${s.text}\"."
                        if (more) hands.sleep(700)
                    }
                    is LocalStep.Media -> {
                        find(org.json.JSONObject().put("op", if (s.play) "resume" else "pause")) ?: return if (hands.hasPage()) "Não achei um vídeo nesta página." else NO_PAGE
                        said = if (s.play) "Reproduzindo." else "Pausado."
                    }
                    is LocalStep.PressNth -> {
                        val at = find(org.json.JSONObject().put("op", "nth").put("kind", s.kind).put("n", s.n)) ?: return if (hands.hasPage()) "Não achei isso nesta página." else NO_PAGE
                        tap(at); said = "Toquei em \"${at.optString("name")}\"."
                        if (more) pageReady()
                    }
                    is LocalStep.Press -> {
                        val at = find(org.json.JSONObject().put("op", "press").put("label", s.label), if (s.orSearch) 1500 else 5000)
                        if (at != null) { tap(at); said = "Toquei em \"${at.optString("name")}\"."; if (more) pageReady() }
                        else if (s.orSearch) { hands.act(WindowAction.OpenUrl(com.hyperxr.browser.UrlInput.resolve(s.label))); said = "Pesquisando \"${s.label}\"."; if (more) pageReady() }
                        else return if (hands.hasPage()) "Não achei \"${s.label}\" nesta página." else NO_PAGE
                    }
                }
            }
            return said
        }

        private fun pageReady() { hands.settle(true); fresh = true; status = "Fazendo…"; changed() }
        private fun tap(at: org.json.JSONObject) { hands.act(WindowAction.Tap(at.optDouble("x").toFloat().coerceIn(0f, 1f), at.optDouble("y").toFloat().coerceIn(0f, 1f))) }

        /** Asks the page until it has what was named: pages go on building after they have loaded. */
        private fun find(q: org.json.JSONObject, patienceMs: Long = 5000): org.json.JSONObject? {
            var end = System.currentTimeMillis() + if (fresh) 20_000 else patienceMs
            // a page still loading gets its time from when it is there
            val last = System.currentTimeMillis() + if (fresh) LOAD_MS + 20_000 else patienceMs
            while (!stopped) {
                hands.aim()
                if (!hands.hasPage()) { if (!fresh || System.currentTimeMillis() > end) return null }
                else {
                    val r = hands.page(q)
                    if (r != null && (r.has("x") || r.optBoolean("focused") || r.optBoolean("ok"))) { fresh = false; return r }
                    if (fresh && r?.optBoolean("ready") != true) end = minOf(last, System.currentTimeMillis() + 20_000)
                }
                if (System.currentTimeMillis() > end) return null
                hands.sleep(500)
            }
            return null
        }
    }

    // ---------------------------------------------------------------- Gemini
    /** Ends what Gemini is doing after the current action. */
    fun stop() {
        stopped = true; pending = null
        status = "Parando…"; changed()
    }

    private fun askGemini(request: String, snap: RuntimeSnapshot) {
        if (busy) { reply("Ainda estou trabalhando no pedido anterior. Diga \"stop\" para parar."); return }
        val p = pending; pending = null
        var confirmed = ""
        var task = request
        if (p != null) {
            if (GeminiAgent.isNo(request)) { reply("Certo, cancelado."); return }
            // anything but a yes is a new request
            if (GeminiAgent.isYes(request)) { confirmed = p.question; task = p.request }
        }
        if (confirmed.isEmpty()) {
            GeminiAgent.quickOpen(request, snap)?.let { host.run(it); reply(AssistantBrain.describe(it, snap)); return }
        }
        busy = true; stopped = false; status = "Pensando…"; changed()
        worker.execute {
            val hands = GeminiHands()
            val r = try {
                val past = synchronized(history) { history.toList() }
                GeminiAgent(client, hands).run(gemini.model, task, past, confirmed)
            } catch (t: Throwable) {
                Diagnostics.log("Gemini agent failed: $t")
                AgentResult("", error = GeminiException.Kind.SERVER)
            }
            val wasStopped = stopped
            busy = false; status = ""
            if (r.error != null) Diagnostics.log("Gemini: ${r.error}")
            if (r.error == GeminiException.Kind.KEY) gemini.refused = true
            // Gemini cannot answer: the phone's own commands do what they can
            if (r.error != null && !wasStopped && !hands.acted && confirmed.isEmpty()) {
                host.onGl {
                    val now = host.snapshot()
                    val steps = PageCommands.parse(task, now, frontUrl())
                    if (steps != null) runLocal(steps, now) else reply(errorText(r.error!!))
                }
                return@execute
            }
            val text = when {
                wasStopped -> "Parei."
                r.error != null -> errorText(r.error!!)
                r.confirm.isNotEmpty() -> { pending = Pending(task, r.confirm); r.confirm }
                r.outOfSteps -> "Parei depois de ${GeminiAgent.MAX_STEPS} passos para poupar os pedidos grátis. Peça de novo para continuar."
                else -> r.say.ifEmpty { "Feito." }
            }
            if (r.error == null) synchronized(history) { history += task to r.say.ifEmpty { text }; while (history.size > 4) history.removeAt(0) }
            reply(text, r.lang.takeIf { r.error == null && !wasStopped && !r.outOfSteps && r.say.isNotEmpty() || r.confirm.isNotEmpty() })
        }
    }

    private val NO_PAGE = "Abra uma página primeiro, por exemplo: \"Open YouTube\"."
    private val NOT_UNDERSTOOD = "Tente assim: \"Open YouTube\", \"Search for SpongeBob\", \"Click the first video\", \"Scroll down\"."

    fun errorText(k: GeminiException.Kind): String = when (k) {
        GeminiException.Kind.KEY -> "O Gemini não aceitou a chave de API. Confira a chave em Configurações 2D > Rede > Assistente Gemini."
        GeminiException.Kind.QUOTA -> "Os pedidos grátis do Gemini acabaram por agora. Tente de novo em um minuto; se continuar, o limite diário acabou."
        GeminiException.Kind.NETWORK -> "Sem resposta do Gemini. Confira a internet e tente de novo."
        GeminiException.Kind.MODEL -> "Nenhum modelo do Gemini aceitou o pedido. Escolha outro modelo nas configurações."
        GeminiException.Kind.BLOCKED -> "O Gemini não respondeu a este pedido. Tente dizer de outro jeito."
        GeminiException.Kind.SERVER -> "O Gemini está com problemas agora. Tente de novo daqui a pouco."
    }

    /** Gemini's eyes and hands in the launcher. Lives on [worker]; windows are touched on the GL thread. */
    private inner class GeminiHands : AgentHost {
        private var target: SpatialWindow? = null
        private var tappedAt = 0L
        /** Something was already done for this request. */
        var acted = false; private set

        /** Later calls go to the window in front now. */
        fun aim() = gl { target = host.frontWindow() }
        fun hasPage() = target?.hasPage == true
        fun page(q: org.json.JSONObject): org.json.JSONObject? {
            val w = target ?: return null
            val f = java.util.concurrent.CompletableFuture<org.json.JSONObject?>()
            w.findOnPage(q) { f.complete(it) }
            return try { f.get(4, java.util.concurrent.TimeUnit.SECONDS) } catch (_: java.util.concurrent.TimeoutException) { null }
        }

        private fun <T> gl(task: () -> T): T {
            val f = java.util.concurrent.FutureTask(task)
            host.onGl { f.run() }
            // opening the browser the first time can hold the frames for long on a slow phone
            return f.get(40, java.util.concurrent.TimeUnit.SECONDS)
        }

        override fun snapshot() = gl { host.snapshot() }
        override fun look(): AgentView? {
            status = "Olhando a janela…"; changed()
            var url = ""; var title = ""
            var shot = shoot { t, u -> title = t; url = u }
            // loaded but not painted yet: a few more tries before spending a request on it
            var tries = 0
            while (shot != null && WindowShot.blank(shot) && tries++ < 6 && !stopped) { sleep(1000); shot = shoot { t, u -> title = t; url = u } ?: shot }
            status = "Pensando…"; changed()
            return shot?.let { AgentView(title, url, WindowShot.jpeg(it)) }
        }
        private fun shoot(about: (title: String, url: String) -> Unit): android.graphics.Bitmap? = gl {
            target = host.frontWindow()
            target?.let { w ->
                val tab = (w as? com.hyperxr.browser.BrowserWindow)?.active
                about(tab?.title.orEmpty().ifEmpty { w.title }, tab?.url.orEmpty())
                runCatching { WindowShot.take(w.screen) }.onFailure { Diagnostics.log("Window shot failed: $it") }.getOrNull()
            }
        }
        override fun launcher(cmd: VoiceCommand) { acted = true; host.run(cmd) }
        override fun act(a: WindowAction): Boolean {
            acted = true; status = "Fazendo…"; changed()
            if ((a is WindowAction.Type || a is WindowAction.Clear) && tappedAt > 0) {
                val end = System.currentTimeMillis() + FIELD_MS
                while (!stopped && System.currentTimeMillis() < end && target?.fieldReady(tappedAt) == false) Thread.sleep(50)
                tappedAt = 0
            }
            return gl {
                val w = target?.takeIf { host.isOpen(it) }
                if (a is WindowAction.OpenUrl) { host.openPage(a.url, w); return@gl true }
                if (a is WindowAction.Wait) return@gl true
                if (w == null) return@gl false
                when (a) {
                    is WindowAction.Tap -> {
                        val x = a.x * (w.screen.widthPx - 1); val y = a.y * (w.screen.heightPx - 1)
                        val t = android.os.SystemClock.uptimeMillis()
                        tappedAt = t
                        w.injectTouch(android.view.MotionEvent.ACTION_DOWN, x, y, t, t)
                        w.injectTouch(android.view.MotionEvent.ACTION_UP, x, y, t, t + 60)
                    }
                    is WindowAction.Type -> w.typeText(a.text)
                    is WindowAction.Scroll -> w.scroll(w.screen.heightPx * if (a.down) 0.7f else -0.7f)
                    WindowAction.Clear -> repeat(80) { w.sendKey(android.view.KeyEvent.KEYCODE_DEL) }
                    WindowAction.Enter -> w.sendKey(android.view.KeyEvent.KEYCODE_ENTER)
                    WindowAction.Back -> w.back()
                    is WindowAction.OpenUrl, WindowAction.Wait -> Unit
                }
                true
            }
        }
        override fun sleep(ms: Long) {
            val end = System.currentTimeMillis() + ms
            while (!stopped && System.currentTimeMillis() < end) Thread.sleep(50)
        }
        override fun settle(expectWindow: Boolean) {
            status = "Esperando a janela…"; changed()
            sleep(GeminiAgent.SETTLE_MS)
            val end = System.currentTimeMillis() + LOAD_MS
            while (!stopped && System.currentTimeMillis() < end) {
                val ready = gl {
                    val w = host.frontWindow()
                    val tab = (w as? com.hyperxr.browser.BrowserWindow)?.active
                    if (w == null) !expectWindow else w.screen.hasFrame && (tab == null || (tab.progress >= 100 && tab.url != "about:blank" && w.status?.startsWith("Carregando") != true))
                }
                if (ready) { sleep(700); return }
                sleep(400)
            }
        }
        override fun cancelled() = stopped
        override fun progress(text: String) = add(false, text)
    }

    /** First message of an empty chat, so the panel does not reopen on the model list. */
    fun hello() = add(false, if (gemini.active || activeModel() != null) "Oi! Pergunte ou peça algo." else NOT_UNDERSTOOD)

    /** [lang]: the language Gemini answered in; null for HyperMagic's own texts. */
    private fun reply(text: String, lang: String? = null) {
        add(false, text)
        if (speak) say(com.hyperxr.i18n.I18n.t(text), lang?.ifEmpty { null }?.let { Locale.forLanguageTag(it) } ?: Locale.ENGLISH)
    }

    private fun engine(m: AssistantModel): LlmInference {
        llm?.let { if (loadedId == m.id) return it }
        unload()
        status = "Carregando o modelo…"; changed()
        val opts = LlmInference.LlmInferenceOptions.builder()
            .setModelPath(file(m).absolutePath)
            .setMaxTokens(m.contextTokens)
            .setPreferredBackend(if (useGpu) LlmInference.Backend.GPU else LlmInference.Backend.CPU)
            .build()
        return LlmInference.createFromOptions(context, opts).also { llm = it; loadedId = m.id; status = "Pensando…"; changed() }
    }

    private fun unload() {
        val l = llm ?: return
        llm = null; loadedId = null
        worker.execute { runCatching { l.close() } }
    }

    // ---------------------------------------------------------------- model download
    /** Downloads [m] from Hugging Face (litert-community, Apache-2.0), resuming a partial file. */
    fun download(m: AssistantModel) {
        if (downloading != null) return
        val free = dir.usableSpace
        val part = File(dir, m.file + ".part")
        if (free < m.bytes - part.length() + 200_000_000L) { add(false, "Falta espaço: o modelo precisa de ${m.bytes / 1_000_000} MB livres."); return }
        downloading = m; progress = part.length().toFloat() / m.bytes; changed()
        downloader.execute {
            try {
                var url = URL(m.url)
                var conn: HttpURLConnection
                var redirects = 0
                while (true) {
                    conn = url.openConnection() as HttpURLConnection
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 20_000; conn.readTimeout = 30_000
                    if (part.length() > 0) conn.setRequestProperty("Range", "bytes=${part.length()}-")
                    val code = conn.responseCode
                    if (code in 300..399 && redirects++ < 5) { url = URL(url, conn.getHeaderField("Location")); conn.disconnect(); continue }
                    if (code != 200 && code != 206) throw IllegalStateException("HTTP $code")
                    if (code == 200) part.delete()  // server ignored the range: start over
                    break
                }
                conn.inputStream.use { input ->
                    java.io.FileOutputStream(part, true).use { out ->
                        val buf = ByteArray(256 * 1024)
                        var done = part.length()
                        var last = 0L
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n); done += n
                            if (done - last > 4_000_000) { last = done; progress = done.toFloat() / m.bytes; changed() }
                        }
                    }
                }
                if (part.length() != m.bytes) throw IllegalStateException("arquivo incompleto (${part.length()} de ${m.bytes} bytes)")
                part.renameTo(file(m))
                prefs.edit().putString("model", m.id).apply()
                add(false, "Modelo ${m.label} pronto. Pode perguntar ou pedir.")
            } catch (t: Throwable) {
                Diagnostics.log("Model download failed: $t")
                add(false, "O download parou (${t.message}). Toque em baixar de novo para continuar de onde parou.")
            } finally {
                downloading = null; changed()
            }
        }
    }

    fun delete(m: AssistantModel) {
        if (loadedId == m.id) unload()
        file(m).delete(); File(dir, m.file + ".part").delete(); changed()
    }

    // ---------------------------------------------------------------- spoken replies
    private fun say(text: String, locale: Locale) {
        fun speakIt(t: android.speech.tts.TextToSpeech) {
            // a phone without this voice keeps the one it has
            if (t.isLanguageAvailable(locale) >= android.speech.tts.TextToSpeech.LANG_AVAILABLE) t.language = locale
            t.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "hx")
        }
        val t = tts
        if (t == null) tts = android.speech.tts.TextToSpeech(context) { ok -> if (ok == android.speech.tts.TextToSpeech.SUCCESS) tts?.let { speakIt(it) } }
        else speakIt(t)
    }

    fun release() {
        stopped = true
        unload()
        tts?.shutdown(); tts = null
        worker.shutdown()
    }
}
