package com.hyperxr.browser

import com.hyperxr.diagnostics.Diagnostics
import org.json.JSONObject
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import java.util.WeakHashMap

/**
 * Asks the page in a GeckoView tab where a button, link or field is, through the built-in extension
 * in assets/pageext. The page cannot talk to it: only the extension's own script holds the port.
 * Everything here runs on the UI thread.
 */
object PageBridge {
    private var extension: WebExtension? = null
    private var asked = false
    private val waiting = ArrayList<GeckoSession>()
    private val ports = WeakHashMap<GeckoSession, WebExtension.Port>()
    private val answers = HashMap<Int, (JSONObject?) -> Unit>()
    private var nextId = 1

    @android.annotation.SuppressLint("WrongThread")
    @androidx.annotation.UiThread
    fun attach(runtime: GeckoRuntime, session: GeckoSession) {
        extension?.let { listen(it, session); return }
        waiting += session
        if (asked) return
        asked = true
        runtime.webExtensionController.ensureBuiltIn("resource://android/assets/pageext/", "page@hypermagic").accept({ ext ->
            if (ext != null) { extension = ext; waiting.forEach { listen(ext, it) } }
            waiting.clear()
        }, { e -> asked = false; Diagnostics.log("Page commands unavailable: $e") })
    }

    @androidx.annotation.UiThread
    private fun listen(ext: WebExtension, session: GeckoSession) {
        session.webExtensionController.setMessageDelegate(ext, object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                if (!port.sender.isTopLevel) return
                ports[session] = port
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        val m = message as? JSONObject ?: return
                        answers.remove(m.optInt("id"))?.invoke(m)
                    }
                    override fun onDisconnect(port: WebExtension.Port) { if (ports[session] === port) ports.remove(session) }
                })
            }
        }, "hxpage")
    }

    @androidx.annotation.UiThread
    fun ask(session: GeckoSession, query: JSONObject, done: (JSONObject?) -> Unit) {
        val port = ports[session] ?: return done(null)
        val id = nextId++
        // a page that never answers (closed, crashed) must not pile up
        if (answers.size > 20) answers.clear()
        answers[id] = done
        port.postMessage(JSONObject(query.toString()).put("id", id))
    }
}
