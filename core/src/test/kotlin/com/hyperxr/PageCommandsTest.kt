package com.hyperxr

import com.hyperxr.assistant.LocalStep
import com.hyperxr.assistant.PageCommands
import com.hyperxr.assistant.RuntimeSnapshot
import com.hyperxr.assistant.WindowAction
import com.hyperxr.voice.VoiceCommand
import com.hyperxr.voice.VoiceCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PageCommandsTest {
    private val snap = RuntimeSnapshot(apps = listOf("web:youtube" to "YouTube", "web:facebook" to "Facebook", "hx:gallery" to "Gallery", "hx:settings" to "Settings").map { VoiceCommands.Named(it.first, it.second) })
    private fun p(t: String, url: String = "") = PageCommands.parse(t, snap, url)
    private fun one(t: String, url: String = "") = p(t, url)?.single()
    private val youtube = LocalStep.Launcher(VoiceCommand.OpenApp("web:youtube", "YouTube"))
    private fun yt(q: String, what: String = q.replace('+', ' ')) = LocalStep.Page("https://m.youtube.com/results?search_query=$q", what)
    private fun google(q: String) = LocalStep.Page("https://www.google.com/search?q=$q", q.replace('+', ' '))

    @Test fun opens() {
        for (t in listOf("Buksan mo ang YouTube", "buksan mo nga yung youtube", "pakibuksan ang YouTube", "paki-open ang YouTube", "open YouTube.", "I-open mo ang YouTube please", "pumunta ka sa YouTube", "dalhin mo ako sa YouTube", "Gusto kong buksan ang YouTube"))
            assertEquals(t, youtube, one(t))
        assertEquals(LocalStep.Page("https://shopee.ph", "Shopee"), one("buksan mo ang Shopee"))
        assertEquals(LocalStep.Page("https://abs-cbn.com", "abs-cbn.com"), one("puntahan mo ang abs-cbn.com"))
        assertEquals(LocalStep.Press("comments", orSearch = true), one("buksan mo ang comments"))
    }

    @Test fun searches() {
        for (t in listOf("Hanapin mo si SpongeBob sa YouTube", "hanapin mo sa YouTube si SpongeBob", "maghanap ka ng SpongeBob sa YouTube", "search SpongeBob on YouTube", "search YouTube for SpongeBob", "i-search mo ang SpongeBob sa YouTube"))
            assertEquals(t, yt("SpongeBob"), one(t))
        assertEquals(yt("SpongeBob"), one("hanapin mo si SpongeBob", "https://m.youtube.com/"))
        assertEquals(google("murang+cellphone"), one("maghanap ka ng murang cellphone"))
        assertEquals(yt("SpongeBob"), one("buksan mo ang YouTube tapos hanapin mo si SpongeBob"))
        assertEquals(yt("SpongeBob"), one("Buksan mo ang YouTube at hanapin si SpongeBob"))
        assertEquals(listOf(yt("Bohemian+Rhapsody"), LocalStep.PressNth("video", 1)), p("i-play mo ang Bohemian Rhapsody"))
        assertEquals(listOf(yt("SpongeBob"), LocalStep.PressNth("video", 1)), p("hanapin mo si SpongeBob sa YouTube at pindutin mo ang unang video"))
    }

    @Test fun presses() {
        assertEquals(LocalStep.PressNth("video", 1), one("Pindutin mo ang unang video"))
        assertEquals(LocalStep.PressNth("video", 2), one("i-click mo yung pangalawang video"))
        assertEquals(LocalStep.PressNth("any", 3), one("click the third one".replace(" one", "")))
        assertEquals(LocalStep.PressNth("result", 1), one("buksan mo ang unang result"))
        assertEquals(LocalStep.PressNth("video", 2), one("click video number 2"))
        for (t in listOf("Pindutin mo ang Subscribe", "pindutin mo ang subscribe button".replace("subscribe", "Subscribe"), "click the Subscribe button", "pakipindot ang Subscribe", "i-tap mo ang button na Subscribe", "pindutin mo nga po ang Subscribe please"))
            assertEquals(t, LocalStep.Press("Subscribe"), one(t))
    }

    @Test fun typesAndMoves() {
        assertEquals(LocalStep.TypeText("Kumusta ka na"), one("I-type mo ang Kumusta ka na"))
        assertEquals(listOf(LocalStep.TypeText("hello po"), LocalStep.Window(WindowAction.Enter)), p("i-type mo ang hello po tapos i-enter mo"))
        for (t in listOf("mag-scroll ka pababa", "scroll down", "i-scroll mo pababa", "pababa")) assertEquals(t, LocalStep.Window(WindowAction.Scroll(true)), one(t))
        for (t in listOf("mag-scroll ka pataas", "scroll up", "pataas")) assertEquals(t, LocalStep.Window(WindowAction.Scroll(false)), one(t))
        for (t in listOf("bumalik ka", "go back", "back")) assertEquals(t, LocalStep.Window(WindowAction.Back), one(t))
        assertEquals(LocalStep.Media(false), one("i-pause mo ang video"))
        assertEquals(LocalStep.Launcher(VoiceCommand.CloseWindows), one("isara mo lahat ng window"))
        assertEquals(LocalStep.Launcher(VoiceCommand.Capture), one("take a screenshot"))
    }

    @Test fun leavesTheRest() {
        for (t in listOf("huwag mong pindutin ang Subscribe", "ano ang YouTube", "bakit mabagal?", "kumusta ka", "")) assertNull(t, p(t))
    }
}
