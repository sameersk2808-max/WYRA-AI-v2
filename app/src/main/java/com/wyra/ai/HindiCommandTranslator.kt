package com.wyra.ai

import java.util.Locale

/**
 * Converts common Hindi device-control phrases into the command vocabulary
 * already understood by WYRA. App names and user-provided search text are preserved.
 */
object HindiCommandTranslator {
    fun normalize(command: String): String {
        var value = command.trim().lowercase(Locale.ROOT)
        val phrases = listOf(
            "नया टैब खोलो" to "open new tab",
            "नया टैब खोलें" to "open new tab",
            "न्यू टैब खोलो" to "open new tab",
            "टैब खोलो" to "open new tab",
            "मौजूदा टैब बंद करो" to "close current tab",
            "यह टैब बंद करो" to "close current tab",
            "सभी टैब बंद करो" to "close all tabs",
            "सारे टैब बंद करो" to "close all tabs",
            "सब टैब बंद करो" to "close all tabs",
            "सभी क्रोम टैब बंद करो" to "close all chrome tabs",
            "सारे क्रोम टैब बंद करो" to "close all chrome tabs",
            "क्रोम के सभी टैब बंद करो" to "close all chrome tabs",
            "मौजूदा क्रोम टैब बंद करो" to "close current tab",
            "रीसेंट ऐप्स साफ करो" to "clear recent apps",
            "रीसेंट ऐप्स क्लियर करो" to "clear recent apps",
            "हाल के ऐप्स साफ करो" to "clear recent apps",
            "हाल के ऐप्स हटाओ" to "clear recent apps",
            "सभी रीसेंट ऐप्स बंद करो" to "clear all recent apps",
            "सभी हाल के ऐप्स हटाओ" to "clear all recent apps",
            "वापस जाओ" to "go back",
            "पीछे जाओ" to "go back",
            "बैक जाओ" to "go back",
            "होम पर जाओ" to "go home",
            "होम खोलो" to "go home",
            "हाल के ऐप्स खोलो" to "recent apps",
            "रीसेंट ऐप्स खोलो" to "recent apps",
            "नीचे स्क्रॉल करो" to "scroll down",
            "नीचे जाओ" to "scroll down",
            "ऊपर स्क्रॉल करो" to "scroll up",
            "ऊपर जाओ" to "scroll up",
            "अगली रील" to "next reel",
            "अगली रील चलाओ" to "next reel",
            "पिछली रील" to "previous reel",
            "पहला वीडियो खोलो" to "open first video",
            "दूसरा वीडियो खोलो" to "open second video",
            "तीसरा वीडियो खोलो" to "open third video",
            "पहला रिजल्ट खोलो" to "open first result",
            "दूसरा रिजल्ट खोलो" to "open second result",
            "तीसरा रिजल्ट खोलो" to "open third result",
            "समय बताओ" to "what is the time",
            "अभी कितना बजा है" to "what is the time",
            "आज की तारीख बताओ" to "what is the date",
            "आज तारीख क्या है" to "what is the date",
            "मैं कहाँ हूँ" to "where am i",
            "मेरी लोकेशन बताओ" to "my location",
            "मौसम बताओ" to "weather",
            "बैटरी कितनी है" to "battery",
            "फ्लैशलाइट चालू करो" to "torch on",
            "टॉर्च चालू करो" to "torch on",
            "फ्लैशलाइट बंद करो" to "torch off",
            "टॉर्च बंद करो" to "torch off",
            "स्क्रीन पढ़ो" to "read my screen",
            "स्क्रीन पर क्या है" to "what is on my screen",
            "मेरे मैसेज पढ़ो" to "read my messages",
            "मैसेज पढ़ो" to "read messages",
            "रुको" to "stop",
            "बंद करो" to "stop",
            "वायरा बंद करो" to "stop",
            "यूट्यूब खोलो" to "open youtube",
            "इंस्टाग्राम खोलो" to "open instagram",
            "व्हाट्सएप खोलो" to "open whatsapp",
            "क्रोम खोलो" to "open chrome",
            "कैमरा खोलो" to "open camera",
            "मैप्स खोलो" to "open maps",
            "स्पॉटिफाई खोलो" to "open spotify",
            "सेटिंग्स खोलो" to "open settings"
        )
        for ((hindi, english) in phrases) {
            value = value.replace(hindi, english)
        }
        val openPrefix = Regex("^(.*?)( खोलो| खोलें)$")
        val openMatch = openPrefix.find(value)
        if (openMatch != null && !value.startsWith("open ")) {
            value = "open " + openMatch.groupValues[1].trim()
        }
        val searchPrefix = Regex("^(.*?)( खोजो| सर्च करो| ढूँढो)$")
        val searchMatch = searchPrefix.find(value)
        if (searchMatch != null && !value.startsWith("search ")) {
            value = "search " + searchMatch.groupValues[1].trim()
        }
        value = value.replace(Regex("\\s+"), " ").trim()
        return value
    }
}
