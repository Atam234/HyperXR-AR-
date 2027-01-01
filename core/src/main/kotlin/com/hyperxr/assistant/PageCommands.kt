package com.hyperxr.assistant

import com.hyperxr.browser.UrlInput
import com.hyperxr.voice.VoiceCommand
import com.hyperxr.voice.VoiceCommands

/** One thing to do for a request understood on the phone, without any AI service. */
sealed class LocalStep {
    data class Launcher(val cmd: VoiceCommand) : LocalStep()
    data class Window(val action: WindowAction) : LocalStep()
    /** Opens a page; [what] is shown to the user. */
    data class Page(val url: String, val what: String) : LocalStep()
    /** Taps the button, link or field with this name. [orSearch]: searches the web when the page has none. */
    data class Press(val label: String, val orSearch: Boolean = false) : LocalStep()
    /** Taps the [n]th (-1 = last) "video", "result", "link", "button" or "any". */
    data class PressNth(val kind: String, val n: Int) : LocalStep()
    /** Types into the focused text field, or the page's first one. */
    data class TypeText(val text: String) : LocalStep()
    data class Media(val play: Boolean) : LocalStep()
}

/**
 * Understands Tagalog, Taglish and English requests with plain rules, so voice control works with no
 * key, account or download: "buksan mo ang YouTube tapos hanapin mo si SpongeBob", "pindutin ang
 * unang video", "i-type mo ang kumusta", "scroll down". Null = not understood.
 */
object PageCommands {
    private const val FILL = "(?:\\s+(?:mo|nga|po|naman|muna|na|ka|kayo|ninyo|niyo|lang|please|ako|for me))*"
    private const val DET = "(?:\\s+(?:ang mga|ang|yung|yong|iyong|si|sina|ng|the|a|an|for|about|mga))*"
    private fun verb(v: String, tail: String = "\\s+(.+)") = Regex("^(?:$v)$FILL$DET$tail$", RegexOption.IGNORE_CASE)

    private const val V_OPEN = "buksan|bukasan|bukas|magbukas|i-?\\s?open|mag-?\\s?open|open up|open|launch|puntahan|pumunta|punta|dalhin|go to|visit"
    private const val V_SEARCH = "hanapin|hanapan|hanap|maghanap|saliksikin|i-?\\s?search|mag-?\\s?search|search|i-?\\s?google|google|look up|look for|find"
    private const val V_PRESS = "pindutin|pindot|pumindot|i-?\\s?click|mag-?\\s?click|click on|click|i-?\\s?press|press|i-?\\s?tap|tap on|tap|piliin|pumili|pili|i-?\\s?select|select|choose"
    private const val V_TYPE = "i-?\\s?type|mag-?\\s?type|type in|type|isulat|magsulat|write"
    private const val V_PLAY = "i-?\\s?play|mag-?\\s?play|play|patugtugin|tugtugin|magpatugtog|panoorin|manood|watch"
    private const val V_OTHER = "mag-?\\s?scroll|i-?\\s?scroll|scroll|bumalik|balik|go back|back|i-?\\s?enter|enter|burahin|isara|i-?\\s?close|close|itago|ipakita|i-?\\s?pause|pause|kunan|mag-?\\s?screenshot"
    private const val PAKI = "(?:paki-?\\s?)?"

    private val OPEN = verb(V_OPEN); private val SEARCH = verb(V_SEARCH); private val PRESS = verb(V_PRESS); private val PLAY = verb(V_PLAY)
    /** Typed text is kept as said: only "ang"/"the word" before it goes. */
    private val TYPE = Regex("^(?:$V_TYPE)$FILL(?:\\s+(?:ang salitang|ang|yung|the words?))?\\s+(.+)$", RegexOption.IGNORE_CASE)

    private val SPLIT = Regex("(?:\\s*,)?\\s+(?:at pagkatapos|at saka|at tapos|and then|pagkatapos|tapos|saka|then)\\s+(?:ay\\s+)?|(?:\\s*,\\s*|\\s+(?:at|and)\\s+|\\s*,\\s*(?:at|and)\\s+)(?=$PAKI(?:$V_OPEN|$V_SEARCH|$V_PRESS|$V_TYPE|$V_PLAY|$V_OTHER)(?:\\s|$))", RegexOption.IGNORE_CASE)
    private val POLITE = Regex("^(?:(?:hey|hi|ok|okay|sige|please|can you|could you|pwede bang?|puwede bang?|pwede mo bang?|puwede mo bang?|gusto ko(?:ng)?|i want to|gemini|hypermagic|hyper magic|now|ngayon)[\\s,]+)+", RegexOption.IGNORE_CASE)
    private val TAIL = Regex("(?:\\s+(?:nga|po|naman|please|na|for me|para sa akin|ngayon|now))+$", RegexOption.IGNORE_CASE)
    private val NOT = Regex("^(?:huwag|wag|don'?t|do not|ano|anong|bakit|paano|sino|saan|kailan|what|why|how|who|when|where)\\b", RegexOption.IGNORE_CASE)

    private class Site(val names: String, val url: String, val search: String?)
    private val SITES = listOf(
        Site("youtube|you tube|yt", "https://m.youtube.com", "https://m.youtube.com/results?search_query="),
        Site("google", "https://www.google.com", UrlInput.DEFAULT_SEARCH),
        Site("facebook|fb", "https://m.facebook.com", "https://m.facebook.com/search/top/?q="),
        Site("tiktok|tik tok", "https://www.tiktok.com", "https://www.tiktok.com/search?q="),
        Site("wikipedia", "https://www.wikipedia.org", "https://en.wikipedia.org/w/index.php?search="),
        Site("shopee", "https://shopee.ph", "https://shopee.ph/search?keyword="),
        Site("lazada", "https://www.lazada.com.ph", "https://www.lazada.com.ph/catalog/?q="),
        Site("spotify", "https://open.spotify.com", "https://open.spotify.com/search/"),
        Site("reddit", "https://www.reddit.com", "https://www.reddit.com/search/?q="),
        Site("messenger", "https://www.messenger.com", null),
        Site("gmail", "https://mail.google.com", null),
        Site("google maps|maps", "https://www.google.com/maps", "https://www.google.com/maps/search/"),
        Site("netflix", "https://www.netflix.com", null),
        Site("twitter|x", "https://x.com", null),
    )
    private val SITE_NAMES = SITES.joinToString("|") { it.names }
    private val ON_SITE_END = Regex("^(.+?)\\s+(?:sa|on|in|using|gamit ang)\\s+(?:the\\s+)?($SITE_NAMES)$", RegexOption.IGNORE_CASE)
    private val ON_SITE_START = Regex("^(?:sa\\s+|on\\s+)?($SITE_NAMES)\\s+(?:ang|si|for|ng|yung)\\s+(.+)$", RegexOption.IGNORE_CASE)
    private fun site(name: String) = SITES.firstOrNull { name.lowercase().trim() in it.names.split('|') }
    private fun siteOf(url: String): Site? { val h = UrlInput.display(url); return SITES.firstOrNull { s -> val d = UrlInput.display(s.url).removePrefix("m.").removePrefix("open."); h == d || h.endsWith(".$d") } }

    private val ORDINAL = listOf(
        "una|unang|first|1st|1|isa|pinakauna|pinakaunang|number one|number 1|top" to 1,
        "pangalawa|pangalawang|ikalawa|ikalawang|second|2nd|2|dalawa|number two|number 2" to 2,
        "pangatlo|pangatlong|ikatlo|ikatlong|third|3rd|3|tatlo|number three|number 3" to 3,
        "pang apat|pang apat na|pangapat|ikaapat|ikaapat na|ika apat na|fourth|4th|4|apat|number four|number 4" to 4,
        "panglima|panglimang|ikalima|ikalimang|fifth|5th|5|lima|number five|number 5" to 5,
        "huli|huling|pinakahuli|last" to -1,
    ).flatMap { (k, n) -> k.split('|').map { it to n } }.sortedByDescending { it.first.length }
    private const val KIND = "video|videos|bidyo|kanta|song|result|resulta|link|button|buton|picture|larawan|item|post"

    private fun nth(target: String): LocalStep.PressNth? {
        val t = VoiceCommands.normalize(target).removePrefix("ang ").removePrefix("the ").removePrefix("sa ")
        val n = ORDINAL.joinToString("|") { it.first }
        val m = Regex("^($n)(?: na)?(?: ($KIND))?(?: (?:sa|on|in|of) .*)?$").matchEntire(t)
        val back = if (m == null) Regex("^($KIND)(?: na)? ($n)$").matchEntire(t) else null
        val word = m?.groupValues?.get(1) ?: back?.groupValues?.get(2) ?: return null
        val kind = when (m?.groupValues?.get(2) ?: back?.groupValues?.get(1)) {
            "video", "videos", "bidyo", "kanta", "song" -> "video"
            "result", "resulta" -> "result"; "link" -> "link"; "button", "buton" -> "button"; else -> "any"
        }
        return LocalStep.PressNth(kind, ORDINAL.first { it.first == word }.second)
    }

    private val FIXED = listOf(
        "(?:mag |i ?)?scroll(?: ka| mo)?(?: (?:down|pababa|sa baba|pa))?|pababa|baba|bumaba|bumaba ka|ibaba|ibaba mo|page down|down" to LocalStep.Window(WindowAction.Scroll(true)),
        "(?:mag |i ?)?scroll(?: ka| mo)? (?:up|pataas|paitaas|sa taas)|pataas|taas|umakyat|umakyat ka|itaas|itaas mo|page up|up" to LocalStep.Window(WindowAction.Scroll(false)),
        "bumalik|bumalik ka|balik|balik ka|ibalik|ibalik mo|(?:go )?back|(?:pindutin (?:mo )?(?:ang )?|press )back" to LocalStep.Window(WindowAction.Back),
        "(?:(?:i ?|mag )?enter|press enter|submit|pindutin (?:mo )?(?:ang )?enter)(?: mo)?" to LocalStep.Window(WindowAction.Enter),
        "burahin(?: mo)? (?:ang |yung )?(?:text|sinulat|na type|tinype)|clear(?: the)?(?: text| field)" to LocalStep.Window(WindowAction.Clear),
        "(?:i ?)?pause(?: mo)?(?: (?:ang |the )?(?:video|kanta|song))?|ihinto(?: mo)? (?:ang )?(?:video|kanta)|stop (?:the )?video" to LocalStep.Media(false),
        "(?:i ?)?(?:play|resume)(?: mo)?(?: (?:ang |the )?video)?|ituloy(?: mo)? (?:ang )?video" to LocalStep.Media(true),
        "(?:isara|i ?close|close)(?: mo)?(?: na)? (?:lahat|(?:lahat ng |all )?(?:ang |the |my )?(?:mga )?(?:window|windows|bintana)|everything|ito|this)" to LocalStep.Launcher(VoiceCommand.CloseWindows),
        "itago(?: mo)? (?:ang )?(?:mga )?(?:window|windows|bintana)" to LocalStep.Launcher(VoiceCommand.HideWindows),
        "ipakita(?: mo)? (?:ang )?(?:mga )?(?:window|windows|bintana)" to LocalStep.Launcher(VoiceCommand.ShowWindows),
        "(?:mag |i ?)?screenshot(?: ka| mo)?(?: ito)?|kunan(?: mo)? (?:ng|nang) (?:screenshot|picture|litrato)" to LocalStep.Launcher(VoiceCommand.Capture),
        "i ?center(?: mo)?(?: (?:ang )?(?:view|screen))?|igitna(?: mo)?" to LocalStep.Launcher(VoiceCommand.Recenter),
        "ipakita(?: mo)? (?:ang )?(?:camera|kwarto|paligid)" to LocalStep.Launcher(VoiceCommand.Background("camera")),
    ).map { (p, s) -> Regex("^(?:$p)$") to s }

    /** [url]: the page in front, so "hanapin mo si X" on YouTube searches YouTube. */
    fun parse(request: String, s: RuntimeSnapshot, url: String = ""): List<LocalStep>? {
        val whole = request.trim().trimEnd('.', '!', ' ')
        var here = siteOf(url)
        val out = ArrayList<LocalStep>()
        for (part in SPLIT.split(whole).filter { it.isNotBlank() }) {
            val steps = one(part.trim(), s, here) ?: return null
            steps.forEach { st ->
                if (st is LocalStep.Page) here = siteOf(st.url) ?: here
                if (st is LocalStep.Launcher && st.cmd is VoiceCommand.OpenApp) here = site((st.cmd as VoiceCommand.OpenApp).title) ?: here
            }
            // "buksan ang YouTube tapos hanapin si X": the search page replaces the first one
            val prev = out.lastOrNull()
            val next = steps.first()
            if (next is LocalStep.Page && (prev is LocalStep.Page || prev is LocalStep.Launcher && (prev.cmd as? VoiceCommand.OpenApp)?.let { a -> site(a.title) != null && site(a.title) === siteOf(next.url) } == true)) out.removeAt(out.lastIndex)
            out += steps
        }
        return out.takeIf { it.isNotEmpty() && it.size <= 8 }
    }

    private fun one(part: String, s: RuntimeSnapshot, here: Site?): List<LocalStep>? {
        var t = part.replace(POLITE, "").replace(Regex("^(?:paki|pakiusap)[-\\s]*", RegexOption.IGNORE_CASE), "").trim()
        if (t.isEmpty() || NOT.containsMatchIn(t) || t.endsWith("?")) return null
        TYPE.find(t)?.let { m ->
            // "type hello at i-enter" was split already; "type hello and enter" ends here too
            return listOf(LocalStep.TypeText(m.groupValues[1].trim().removeSurrounding("\"")))
        }
        t = t.replace(TAIL, "")
        val n = VoiceCommands.normalize(t)
        FIXED.firstOrNull { it.first.matches(n) }?.let { return listOf(it.second) }
        PRESS.find(t)?.let { m ->
            nth(m.groupValues[1])?.let { return listOf(it) }
            val label = m.groupValues[1].replace(Regex("^(?:button|link|icon)\\s+(?:na|ng|for)\\s+", RegexOption.IGNORE_CASE), "")
                .replace(Regex("(?:\\s+na)?\\s+(?:button|buton|link|icon|tab)$", RegexOption.IGNORE_CASE), "").trim()
            return listOf(LocalStep.Press(label))
        }
        PLAY.find(t)?.let { m ->
            val what = m.groupValues[1].trim()
            nth(what)?.let { return listOf(if (it.kind == "any") it.copy(kind = "video") else it) }
            val on = ON_SITE_END.matchEntire(what)
            if (on == null) exactApp(what, s)?.let { return listOf(LocalStep.Launcher(it)) }
            val st = on?.let { site(it.groupValues[2]) }?.takeIf { it.search != null } ?: SITES[0]
            val q = on?.groupValues?.get(1) ?: what
            return listOf(search(q, st), LocalStep.PressNth("video", 1))
        }
        SEARCH.find(t)?.let { m ->
            val what = m.groupValues[1].trim()
            ON_SITE_START.matchEntire(what)?.let { return listOf(search(it.groupValues[2], site(it.groupValues[1])!!)) }
            ON_SITE_END.matchEntire(what)?.let { return listOf(search(it.groupValues[1], site(it.groupValues[2])!!)) }
            return listOf(search(what, here ?: SITES[1]))
        }
        OPEN.find(t)?.let { m ->
            val what = m.groupValues[1].replace(Regex("^(?:sa|to)\\s+", RegexOption.IGNORE_CASE), "").replace(Regex("\\s+(?:app|website|site)$", RegexOption.IGNORE_CASE), "").trim()
            nth(what)?.let { return listOf(it) }
            exactApp(what, s)?.let { return listOf(LocalStep.Launcher(it)) }
            site(what)?.let { return listOf(LocalStep.Page(it.url, what)) }
            val dotted = what.replace(Regex("\\s+(?:dot|tuldok)\\s+", RegexOption.IGNORE_CASE), ".")
            UrlInput.resolve(dotted).takeIf { !it.startsWith(UrlInput.DEFAULT_SEARCH) && it.startsWith("http") }?.let { return listOf(LocalStep.Page(it, dotted)) }
            // spaces, environments, the library and names heard almost right
            VoiceCommands.parse("open $what", s.apps, s.environments, s.workspaces).takeIf { it !is VoiceCommand.Unknown }?.let { return listOf(LocalStep.Launcher(it)) }
            return listOf(LocalStep.Press(what, orSearch = true))
        }
        AssistantBrain.fastPath(t, s)?.let { return listOf(LocalStep.Launcher(it)) }
        return null
    }

    private fun exactApp(name: String, s: RuntimeSnapshot): VoiceCommand.OpenApp? {
        val q = VoiceCommands.normalize(name).let { if (it == "you tube") "youtube" else it }
        return s.apps.firstOrNull { VoiceCommands.normalize(it.name) == q }?.let { VoiceCommand.OpenApp(it.id, it.name) }
    }

    private fun search(query: String, on: Site): LocalStep.Page {
        val q = query.trim().removeSurrounding("\"")
        val base = on.search ?: UrlInput.DEFAULT_SEARCH
        val e = java.net.URLEncoder.encode(if (on.search == null) "$q ${on.names.substringBefore('|')}" else q, "UTF-8")
        return LocalStep.Page(base + if (base.endsWith("/")) e.replace("+", "%20") else e, q)
    }
}
