package com.hyperxr

import com.hyperxr.assistant.*
import com.hyperxr.voice.VoiceCommand
import com.hyperxr.voice.VoiceCommands.Named
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress

class GeminiAgentTest {
    private val snap = RuntimeSnapshot(apps = listOf(Named("web:youtube", "YouTube"), Named("hx:files", "Arquivos")), settings = mapOf("fps" to "60"))
    private class Hit(val path: String, val key: String?, val body: String)
    private val hits = ArrayList<Hit>()
    private var reply: (Hit) -> Pair<Int, String> = { 200 to ok("{}") }
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val h = Hit(ex.requestURI.path, ex.requestHeaders.getFirst("x-goog-api-key"), ex.requestBody.readBytes().decodeToString())
            hits += h
            val (code, text) = reply(h)
            val b = text.toByteArray(); ex.sendResponseHeaders(code, b.size.toLong()); ex.responseBody.use { it.write(b) }
        }
        start()
    }
    private var now = 0L
    private val client = GeminiClient({ "k" }, "http://127.0.0.1:${server.address.port}/v1beta") { now }

    @After fun stop() = server.stop(0)

    private fun ok(answer: String) = """{"candidates":[{"content":{"parts":[{"text":"hmm","thought":true},{"text":${JsonPrimitive(answer)}}]},"finishReason":"STOP"}]}"""
    private fun turn(say: String = "ok", done: Boolean = true, confirm: String = "", launcher: String = "", window: String = "") =
        """{"say":"$say","lang":"fil-PH","done":$done,"confirm":"$confirm","launcher":[$launcher],"window":[$window]}"""

    private inner class Host : AgentHost {
        val did = ArrayList<Any>(); var stop = false
        override fun snapshot() = snap
        var blind = false
        override fun look() = if (blind) null else AgentView("Navegador", "https://x.test", byteArrayOf(1, 2, 3))
        override fun launcher(cmd: VoiceCommand) { did += cmd }
        override fun act(a: WindowAction): Boolean { did += a; return true }
        override fun sleep(ms: Long) {}
        val settled = ArrayList<Boolean>()
        override fun settle(expectWindow: Boolean) { settled += expectWindow }
        override fun cancelled() = stop
        override fun progress(text: String) {}
    }

    @Test fun looksActsAndLooksAgain() {
        val answers = ArrayDeque(listOf(
            turn("Hinahanap ko", done = false, window = """{"action":"open_url","text":"https://www.youtube.com/results?search_query=spongebob"}"""),
            turn("Tapos na", window = """{"action":"tap","x":500,"y":250}"""),
        ))
        reply = { 200 to ok(answers.removeFirst()) }
        val h = Host()
        val r = GeminiAgent(client, h).run("", "hanapin mo si spongebob sa youtube", emptyList())
        assertEquals("Tapos na", r.say); assertNull(r.error)
        assertEquals(listOf(true), h.settled)
        assertEquals(listOf(WindowAction.OpenUrl("https://www.youtube.com/results?search_query=spongebob"), WindowAction.Tap(0.5f, 0.25f)), h.did)
        assertEquals("/v1beta/models/gemini-4-hydrogen:generateContent", hits[0].path)
        assertEquals("k", hits[0].key)
        assertTrue(hits[0].body.contains("\"data\":\"AQID\""))
        assertTrue(hits[1].body.contains("opened https://www.youtube.com"))
    }

    @Test fun nothingRunsBeforeTheUserConfirms() {
        reply = { 200 to ok(turn(confirm = "Ipadala ang mensahe?", launcher = "\"fechar_janelas\"", window = """{"action":"tap","x":1,"y":1}""")) }
        val h = Host()
        assertEquals("Ipadala ang mensahe?", GeminiAgent(client, h).run("", "send mo", emptyList()).confirm)
        assertTrue(h.did.isEmpty())
        reply = { 200 to ok(turn()) }
        GeminiAgent(client, h).run("", "send mo", emptyList(), confirmed = "Ipadala ang mensahe?")
        assertTrue(hits.last().body.contains("the user confirmed it"))
    }

    @Test fun modelWithoutQuotaFallsBackAndRests() {
        reply = { h -> if (h.path.contains("hydrogen")) 429 to """{"error":{"status":"RESOURCE_EXHAUSTED","details":[{"quotaId":"GenerateRequestsPerDayPerProject"}]}}""" else 200 to ok("{}") }
        client.generate("", "s", "p", null, GeminiAgent.SCHEMA)
        assertEquals("gemini-flash-latest", client.lastModel)
        client.generate("", "s", "p", null, GeminiAgent.SCHEMA)
        assertEquals(1, hits.count { it.path.contains("hydrogen") })
        now += 61 * 60_000L
        client.generate("", "s", "p", null, GeminiAgent.SCHEMA)
        assertEquals(2, hits.count { it.path.contains("hydrogen") })
    }

    @Test fun rejectedOptionIsRetriedWithoutIt() {
        reply = { h -> if (h.body.contains("thinkingLevel")) 400 to """{"error":{"status":"INVALID_ARGUMENT"}}""" else 200 to ok("{}") }
        client.generate("", "s", "p", null, GeminiAgent.SCHEMA)
        assertEquals("gemini-4-hydrogen", client.lastModel)
    }

    @Test fun badKeyStopsAtOnce() {
        reply = { 400 to """{"error":{"status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}}""" }
        assertEquals(GeminiException.Kind.KEY, GeminiAgent(client, Host()).run("", "x", emptyList()).error)
        assertEquals(1, hits.size)
    }

    @Test fun listsOnlyChatModels() {
        reply = { 200 to """{"models":[{"name":"models/gemini-4-hydrogen","supportedGenerationMethods":["generateContent"]},{"name":"models/gemini-x-tts","supportedGenerationMethods":["generateContent"]},{"name":"models/gemini-embedding","supportedGenerationMethods":["embedContent"]}]}""" }
        assertEquals(listOf("gemini-4-hydrogen"), client.models())
    }

    @Test fun badActionsAreDropped() {
        val t = GeminiAgent.parse(turn(launcher = "\"abrir_app:YouTube\",\"apagar_tudo\"", window =
            """{"action":"open_url","text":"intent://x"},{"action":"open_url","text":"javascript:alert(1)"},{"action":"tap","x":2000,"y":5},{"action":"tap"},{"action":"enter"}"""), snap)!!
        assertEquals(listOf(WindowAction.Enter), t.window)
        assertEquals(listOf(VoiceCommand.OpenApp("web:youtube", "YouTube")), t.launcher)
        assertNull(GeminiAgent.parse("not json", snap))
    }

    @Test fun stopsWhenToldAndAfterTheStepLimit() {
        reply = { 200 to ok(turn(done = false, window = """{"action":"scroll_down"}""")) }
        val h = Host()
        assertTrue(GeminiAgent(client, h).run("", "x", emptyList()).outOfSteps)
        assertEquals(GeminiAgent.MAX_STEPS, hits.size)
        h.stop = true; hits.clear()
        GeminiAgent(client, h).run("", "x", emptyList())
        assertTrue(hits.isEmpty())
    }

    @Test fun pressesNothingItHasNotSeen() {
        reply = { 200 to ok(turn(window = """{"action":"tap","x":5,"y":5},{"action":"open_url","text":"https://a.test/"}""")) }
        val h = Host().apply { blind = true }
        GeminiAgent(client, h).run("", "x", emptyList())
        assertEquals(listOf(WindowAction.OpenUrl("https://a.test/")), h.did)
    }

    @Test fun shortWords() {
        assertEquals("web:youtube", GeminiAgent.quickOpen("Buksan mo ang YouTube", snap)?.appId)
        assertNull(GeminiAgent.quickOpen("buksan ang youtube at hanapin si spongebob", snap))
        assertTrue(GeminiAgent.isYes("Oo, sige")); assertTrue(GeminiAgent.isNo("Hindi")); assertTrue(GeminiAgent.isStop("Tigil!"))
        assertTrue(GeminiAgent.isYes("Да")); assertTrue(GeminiAgent.isNo("Não")); assertFalse(GeminiAgent.isYes("hanapin mo"))
    }

    @Test fun pastedKeysAreCleaned() {
        val key = "AIza" + "x".repeat(35)
        assertEquals(key, GeminiClient.cleanKey(" API key: ${key.take(20)}\n${key.drop(20)} "))
        assertTrue(GeminiClient.looksLikeKey(key))
        assertTrue(!GeminiClient.looksLikeKey("gen-lang-client-0123456789"))
    }

    @Test fun refusedKeysSayWhy() {
        reply = { 403 to """{"error":{"status":"PERMISSION_DENIED","message":"API disabled"}}""" }
        val e = org.junit.Assert.assertThrows(GeminiException::class.java) { client.models() }
        assertEquals(GeminiException.Kind.KEY, e.kind)
        assertEquals("API disabled", e.fromGoogle)
    }
}
