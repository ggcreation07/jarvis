package com.jarvis.app.domain.brain

sealed interface DirectActionMatch {
    data class ToolCall(val toolName: String, val args: Map<String, String>) : DirectActionMatch
    data class LocalAnswer(val text: String, val toolName: String) : DirectActionMatch
}

object DirectCommandMatcher {

    private val commonDevanagariAppAliases = mapOf(
        "यूट्यूब" to "YouTube",
        "स्पॉटिफाई" to "Spotify",
        "स्पॉटिफाय" to "Spotify",
        "व्हाट्सएप" to "WhatsApp",
        "व्हाट्सऐप" to "WhatsApp",
        "व्हॉट्सअ‍ॅप" to "WhatsApp",
        "व्हॉट्सअॅप" to "WhatsApp",
        "क्रोम" to "Chrome",
        "कैमरा" to "Camera",
        "कॅमेरा" to "Camera",
        "कैलेंडर" to "Calendar",
        "कॅलेंडर" to "Calendar",
        "मैप्स" to "Maps",
        "मॅप्स" to "Maps",
        "गैलरी" to "Gallery",
        "गॅलरी" to "Gallery",
        "जीमेल" to "Gmail",
        "क्लॉक" to "Clock",
        "घड़ी" to "Clock",
        "कैलकुलेटर" to "Calculator",
        "कॅल्क्युलेटर" to "Calculator",
        "फोन" to "Phone",
        "फ़ोन" to "Phone",
        "मैसेजेस" to "Messages",
        "मेसेजेस" to "Messages",
        "नोट्स" to "Notes"
    )

    private val reservedPanelWords = setOf(
        "chat", "settings", "memory", "skills", "capabilities",
        "customize", "power", "remote", "conversation", "recents",
        "notifications", "quick settings"
    )

    internal fun normalizeAppTarget(raw: String): String {
        val cleaned = raw.trim().trim('"', '\'').trim()
        return commonDevanagariAppAliases[cleaned] ?: cleaned
    }

    internal fun looksMultiClause(text: String): Boolean {
        val outsideQuotes = text.replace(Regex("\"[^\"]*\"|'[^']*'"), " ")
        return Regex(
            "(?:;|\\band\\b|\\bthen\\b|\\baur\\b|\\bphir\\b|\\bऔर\\b|\\bफिर\\b|\\bआणि\\b|\\bनंतर\\b|,|\\b(?:screen|स्क्रीन)\\b[^,;]*(?:karke|kar\\s+ke|padh\\s*ke|dekh\\s*ke|करके|पढ़\\s*के|वाचून))",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(outsideQuotes)
    }

    internal fun stripInvocationPrefix(raw: String): String {
        var cur = raw.trim()
        val assistantPrefix = Regex(
            "^(?:(?:hey|hi|hello|ok|okay|yo|arey|are|suno|please|pls|bro|bhai|अरे|सुनो)\\s+)*(?:jarvis|जार्विस)(?:[,:\\s]+|$)",
            RegexOption.IGNORE_CASE
        )
        val politeLead = Regex("^(?:please|pls|bro|bhai)\\s+", RegexOption.IGNORE_CASE)
        val trimmedAfterWake = assistantPrefix.replace(cur, "").trim()
        if (trimmedAfterWake.isNotBlank()) {
            cur = trimmedAfterWake
        }
        val trimmedAfterPolite = politeLead.replace(cur, "").trim()
        if (trimmedAfterPolite.isNotBlank()) {
            cur = trimmedAfterPolite
        }
        return cur
    }

    fun match(rawInput: String): DirectActionMatch? {
        val text = stripInvocationPrefix(rawInput.trim().replace(Regex("\\s+"), " "))
        if (text.isEmpty() || text.length > 90) return null
        val cleaned = text.trimEnd('?', '.', '!', '।').trim()
        if (cleaned.isEmpty()) return null
        val lower = cleaned.lowercase()

        // Time & date
        if (Regex("^(what('s| is) the )?(current )?time( right now)?$").matches(lower) ||
            Regex("^(?:kitne baje hain|time kya hua hai|samay kya hai|अभी क्या समय है|कितने बजे हैं|वेळ काय झाली आहे|किती वाजले)$").matches(lower)
        ) {
            return DirectActionMatch.ToolCall("get_time", emptyMap())
        }
        if (Regex("^(what )?(day|date)( is it)?( today)?$").matches(lower) ||
            Regex("^(?:aaj kaun sa din hai|aaj kya date hai|आज कौन सा दिन है|आज की तारीख क्या है|आज कोणता वार आहे|आजची तारीख काय)$").matches(lower)
        ) {
            return DirectActionMatch.ToolCall("get_day", emptyMap())
        }

        // Flashlight / Torch (English, Hinglish, Hindi, Marathi - works offline without API key)
        if (Regex("^(?:turn |switch )?(?:on|enable|jalao|chalu) (?:the )?(?:mobile |camera |phone )?(?:flashlight|torch ?light|tourch ?light|torch|tourch)$").matches(lower) ||
            Regex("^(?:mobile |camera |phone )?(?:flashlight|torch ?light|tourch ?light|torch|tourch)(?: (?:on|chalu|start|jalao|enable))?(?: (?:karo|kar|do))?$").matches(lower) ||
            Regex("^(?:chalu|on|jalao) (?:karo )?(?:the )?(?:mobile |camera |phone )?(?:flashlight|torch ?light|tourch ?light|torch|tourch)$").matches(lower) ||
            Regex("^(?:फ्लैशलाइट|फ्लॅशलाइट|टॉर्च) (?:ऑन|चालू|शुरू|सुरू) (?:करो|कर|करें|करा|दीजिए|दो)$").matches(cleaned) ||
            Regex("^(?:फ्लैशलाइट|फ्लॅशलाइट|टॉर्च) (?:जलाओ|जला दो|चालू)$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "flashlight_on"))
        }
        if (Regex("^(?:turn |switch )?(?:off|disable|bujhao|band) (?:the )?(?:mobile |camera |phone )?(?:flashlight|torch ?light|tourch ?light|torch|tourch)$").matches(lower) ||
            Regex("^(?:mobile |camera |phone )?(?:flashlight|torch ?light|tourch ?light|torch|tourch) (?:off|band|bujhao|disable|stop)(?: (?:karo|kar|do))?$").matches(lower) ||
            Regex("^(?:band|off|bujhao|disable) (?:karo )?(?:the )?(?:mobile |camera |phone )?(?:flashlight|torch ?light|tourch ?light|torch|tourch)$").matches(lower) ||
            Regex("^(?:फ्लैशलाइट|फ्लॅशलाइट|टॉर्च) (?:ऑफ|बंद) (?:करो|कर|करें|करा|दीजिए|दो)$").matches(cleaned) ||
            Regex("^(?:फ्लैशलाइट|फ्लॅशलाइट|टॉर्च) (?:बुझाओ|बुझा दो|बंद)$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "flashlight_off"))
        }

        // Volume / mute (English, Hinglish, Hindi, Marathi)
        if (Regex("^(turn |volume )?(up|louder|increase volume)$").matches(lower) ||
            Regex("^turn volume up$").matches(lower) ||
            Regex("^(?:awaaz|awaz|volume|sound) (?:badhao|badha do|zyada karo|tez karo|up karo|up|badha)$").matches(lower) ||
            Regex("^(?:आवाज़|आवाज|वॉल्यूम|व्हॉल्यूम|साउंड) (?:बढ़ाओ|बढ़ा दो|ज्यादा करो|तेज़ करो|तेज करो|बढ़ाएं|वाढव|वाढवा|जास्त कर|जास्त करा)$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "volume_up"))
        }
        if (Regex("^(turn |volume )?(down|quieter|lower volume|decrease volume)$").matches(lower) ||
            Regex("^turn volume down$").matches(lower) ||
            Regex("^(?:awaaz|awaz|volume|sound) (?:kam karo|kam kar|ghatao|dheemi karo|dhimi karo|down karo|down|kam)$").matches(lower) ||
            Regex("^(?:आवाज़|आवाज|वॉल्यूम|व्हॉल्यूम|साउंड) (?:कम करो|कम कर|कम करें|धीमी करो|घटाओ|कमी कर|कमी करा)$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "volume_down"))
        }
        if (Regex("^mute( media| volume)?$").matches(lower) ||
            Regex("^(?:(?:phone|media|volume|awaaz|awaz) )?(?:mute karo|mute kar|awaaz band karo|awaz band karo)$").matches(lower) ||
            Regex("^(?:(?:आवाज़|आवाज|वॉल्यूम|व्हॉल्यूम|फ़ोन|फोन) )?(?:म्यूट करो|म्यूट करें|म्यूट कर|म्यूट करा|(?:आवाज़|आवाज) बंद (?:करो|कर|करा))$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "mute"))
        }
        if (Regex("^unmute( media| volume)?$").matches(lower) ||
            Regex("^(?:(?:phone|media|volume|awaaz|awaz) )?(?:unmute karo|unmute kar|awaaz chalu karo|awaz chalu karo)$").matches(lower) ||
            Regex("^(?:(?:आवाज़|आवाज|वॉल्यूम|व्हॉल्यूम|फ़ोन|फोन) )?(?:अनम्यूट करो|अनम्यूट करें|अनम्यूट कर|अनम्यूट करा|(?:आवाज़|आवाज) (?:चालू|सुरू) (?:करो|कर|करा))$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "unmute"))
        }
        if (Regex("^(?:turn |switch )?(?:on|enable|chalu) (?:do not disturb|dnd)$").matches(lower) ||
            Regex("^(?:do not disturb|dnd) (?:on|enable|chalu)(?: (?:karo|kar|do))?$").matches(lower) ||
            Regex("^(?:डीएनडी|डू नॉट डिस्टर्ब) (?:ऑन|चालू) (?:करो|कर|करें|करा)$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "dnd_on"))
        }
        if (Regex("^(?:turn |switch )?(?:off|disable|band) (?:do not disturb|dnd)$").matches(lower) ||
            Regex("^(?:do not disturb|dnd) (?:off|disable|band)(?: (?:karo|kar|do))?$").matches(lower) ||
            Regex("^(?:डीएनडी|डू नॉट डिस्टर्ब) (?:ऑफ|बंद) (?:करो|कर|करें|करा)$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "dnd_off"))
        }

        // Bluetooth control (English, Hinglish, Hindi, Marathi - works offline without API key)
        if (Regex("^(?:turn |switch )?(?:on|enable|chalu) (?:the )?bluetooth$").matches(lower) ||
            Regex("^(?:enable )?bluetooth on$").matches(lower) ||
            Regex("^bluetooth(?: (?:on|chalu|start|enable|on karo|on kar|chalu karo|chalu kar|on do|chalu do))?$").matches(lower) ||
            Regex("^(?:on|chalu) (?:karo )?bluetooth$").matches(lower) ||
            Regex("^ब्लूटूथ (?:ऑन|चालू|शुरू|सुरू) (?:करो|कर|करें|करा|दीजिए|दो)$").matches(cleaned) ||
            Regex("^ब्लूटूथ चालू$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "bluetooth_on"))
        }
        if (Regex("^(?:turn |switch )?(?:off|disable|band) (?:the )?bluetooth$").matches(lower) ||
            Regex("^(?:disable )?bluetooth off$").matches(lower) ||
            Regex("^bluetooth (?:off|band|stop|disable|band karo|off karo|band kar|off kar|band do|off do)$").matches(lower) ||
            Regex("^(?:band|off) (?:karo )?bluetooth$").matches(lower) ||
            Regex("^ब्लूटूथ (?:ऑफ|बंद) (?:करो|कर|करें|करा|दीजिए|दो)$").matches(cleaned) ||
            Regex("^ब्लूटूथ बंद$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "bluetooth_off"))
        }

        // Wi-Fi control (English, Hinglish, Hindi, Marathi - works offline without API key)
        if (Regex("^(?:turn |switch )?(?:on|enable|chalu) (?:the )?wi-?fi$").matches(lower) ||
            Regex("^(?:enable )?wi-?fi on$").matches(lower) ||
            Regex("^wi-?fi(?: (?:on|chalu|start|enable|on karo|on kar|chalu karo|chalu kar|on do|chalu do))?$").matches(lower) ||
            Regex("^(?:on|chalu) (?:karo )?wi-?fi$").matches(lower) ||
            Regex("^(?:वाईफाई|वायफाय|वाई-फाई) (?:ऑन|चालू|शुरू|सुरू) (?:करो|कर|करें|करा|दीजिए|दो)$").matches(cleaned) ||
            Regex("^(?:वाईफाई|वायफाय|वाई-फाई) चालू$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "wifi_on"))
        }
        if (Regex("^(?:turn |switch )?(?:off|disable|band) (?:the )?wi-?fi$").matches(lower) ||
            Regex("^(?:disable )?wi-?fi off$").matches(lower) ||
            Regex("^wi-?fi (?:off|band|stop|disable|band karo|off karo|band kar|off kar|band do|off do)$").matches(lower) ||
            Regex("^(?:band|off) (?:karo )?wi-?fi$").matches(lower) ||
            Regex("^(?:वाईफाई|वायफाय|वाई-फाई) (?:ऑफ|बंद) (?:करो|कर|करें|करा|दीजिए|दो)$").matches(cleaned) ||
            Regex("^(?:वाईफाई|वायफाय|वाई-फाई) बंद$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "wifi_off"))
        }

        // Mobile Hotspot control (English, Hinglish, Hindi, Marathi - works offline without API key)
        if (Regex("^(?:turn |switch )?(?:on|enable|chalu) (?:the )?(?:mobile |personal |portable )?hotspot$").matches(lower) ||
            Regex("^(?:mobile |personal |portable )?hotspot (?:on|chalu|start|enable|jalao)(?: (?:karo|kar|do))?$").matches(lower) ||
            Regex("^(?:on|chalu|start|enable) (?:karo )?(?:the )?(?:mobile |personal |portable )?hotspot$").matches(lower) ||
            Regex("^(?:mobile |personal |portable )?hotspot$").matches(lower) ||
            Regex("^(?:मोबाइल |पर्सनल |पोर्टेबल )?हॉटस्पॉट (?:ऑन|चालू|शुरू|सुरू) (?:करो|कर|करें|करा|दीजिए|दो)$").matches(cleaned) ||
            Regex("^(?:मोबाइल |पर्सनल |पोर्टेबल )?हॉटस्पॉट चालू$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "hotspot_on"))
        }
        if (Regex("^(?:turn |switch )?(?:off|disable|band) (?:the )?(?:mobile |personal |portable )?hotspot$").matches(lower) ||
            Regex("^(?:mobile |personal |portable )?hotspot (?:off|band|stop|disable|bujhao)(?: (?:karo|kar|do))?$").matches(lower) ||
            Regex("^(?:band|off|stop|disable) (?:karo )?(?:the )?(?:mobile |personal |portable )?hotspot$").matches(lower) ||
            Regex("^(?:मोबाइल |पर्सनल |पोर्टेबल )?हॉटस्पॉट (?:ऑफ|बंद) (?:करो|कर|करें|करा|दीजिए|दो)$").matches(cleaned) ||
            Regex("^(?:मोबाइल |पर्सनल |पोर्टेबल )?हॉटस्पॉट बंद$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "hotspot_off"))
        }
        if (Regex("^(?:open |show |go to |navigate to )?(?:the )?(?:mobile |personal |portable )?hotspot(?: settings)?$").matches(lower) ||
            Regex("^(?:mobile |personal |portable )?hotspot(?: settings)? (?:kholo|open karo|open|dikhao)$").matches(lower) ||
            Regex("^(?:मोबाइल |पर्सनल |पोर्टेबल )?हॉटस्पॉट(?: (?:सेटिंग्स|सेटिंग्ज))? (?:खोलो|उघडा|उघड|दिखाओ)$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "hotspot_settings"))
        }

        // Media transport
        if (Regex("^(pause|resume|play)( the)?( music| media)?$").matches(lower)) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "media_play_pause"))
        }
        if (Regex("^(next|skip)( song| track)?$").matches(lower)) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "media_next"))
        }
        if (Regex("^(previous|prev)( song| track)?$").matches(lower)) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "media_prev"))
        }

        // Android Settings screens (English, Hinglish, Hindi, Marathi)
        matchAndroidSettings(cleaned, lower)?.let { return it }

        // HUD / Interface direct commands
        if (Regex("^(switch to |enable |use )?iron ?man( mode| look| theme)?$").matches(lower)) {
            return DirectActionMatch.ToolCall("customize_screen", mapOf("action" to "set_look", "value" to "ironman"))
        }
        if (Regex("^(switch to |enable |use )?modern( mode| look| theme)?$").matches(lower)) {
            return DirectActionMatch.ToolCall("customize_screen", mapOf("action" to "set_look", "value" to "modern"))
        }
        if (Regex("^open (settings|memory|skills|capabilities|customize|power|remote)$").matches(lower)) {
            val target = lower.removePrefix("open ").trim()
            return DirectActionMatch.ToolCall("control_interface", mapOf("action" to "open_$target"))
        }
        if (Regex("^(clear|reset) (the )?chat$").matches(lower)) {
            return DirectActionMatch.ToolCall("control_interface", mapOf("action" to "clear_chat"))
        }
        if (Regex("^(reset) (the )?(hud|theme|screen|customization)$").matches(lower)) {
            return DirectActionMatch.ToolCall("customize_screen", mapOf("action" to "reset"))
        }

        // Direct device action commands (protected)
        val uninstallApp = Regex("^uninstall (?:app )?([a-z0-9 ._-]{2,35})$", RegexOption.IGNORE_CASE).find(cleaned)
        if (uninstallApp != null) {
            val appName = uninstallApp.groupValues[1].trim()
            return DirectActionMatch.ToolCall("uninstall_app", mapOf("package" to appName))
        }
        val deleteFile = Regex("^delete file ([a-z0-9 ._/-]{2,50})$", RegexOption.IGNORE_CASE).find(cleaned)
        if (deleteFile != null) {
            val fileName = deleteFile.groupValues[1].trim()
            return DirectActionMatch.ToolCall("delete_file", mapOf("path" to fileName))
        }
        val sendMsg = Regex("^send message to ([a-z0-9 +_-]{2,30}) saying (.+)$", RegexOption.IGNORE_CASE).find(cleaned)
        if (sendMsg != null) {
            val to = sendMsg.groupValues[1].trim()
            val body = sendMsg.groupValues[2].trim()
            return DirectActionMatch.ToolCall("send_message", mapOf("to" to to, "body" to body))
        }
        matchMessageCommand(cleaned)?.let { return it }
        matchCallCommand(cleaned, lower)?.let { return it }
        matchCurrentLocationQuery(cleaned, lower)?.let { return it }

        // Quick Timer & Clock views (no API key needed)
        val timerMin = Regex("^(?:set )?(?:a )?(\\d+)\\s*(?:min|mins|minute|minutes)(?: ka)?\\s*timer(?: (?:lagao|set karo|karo|start))?$").find(lower)
        if (timerMin != null) {
            val secs = (timerMin.groupValues[1].toIntOrNull() ?: 1) * 60
            return DirectActionMatch.ToolCall("set_timer", mapOf("seconds" to secs.toString()))
        }
        val timerSec = Regex("^(?:set )?(?:a )?(\\d+)\\s*(?:sec|secs|second|seconds)(?: ka)?\\s*timer(?: (?:lagao|set karo|karo|start))?$").find(lower)
        if (timerSec != null) {
            val secs = timerSec.groupValues[1].toIntOrNull() ?: 10
            return DirectActionMatch.ToolCall("set_timer", mapOf("seconds" to secs.toString()))
        }
        if (Regex("^(?:open |show )?(?:my )?alarms?$").matches(lower) ||
            Regex("^(?:अलार्म|अलार्म्स) (?:दिखाओ|खोलो)$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "show_alarms"))
        }
        if (Regex("^(?:open |show )?(?:my )?timers?$").matches(lower) ||
            Regex("^(?:टाइमर|टाइमर्स) (?:दिखाओ|खोलो)$").matches(cleaned)
        ) {
            return DirectActionMatch.ToolCall("device_control", mapOf("action" to "show_timers"))
        }

        // Notification reading (English, Hinglish, Hindi, Marathi)
        matchNotificationQuery(cleaned, lower)?.let { return it }

        // Global Android navigation (Accessibility Service) - must precede generic openApp rule
        matchAccessibilityNavigation(cleaned, lower)?.let { return it }

        // Skip multi-clause prompts so UiTaskPlanner handles sequential UI steps cleanly
        if (looksMultiClause(cleaned)) return null

        // Developer / Love Hacker social media follow/open links
        matchDeveloperSocialLink(lower)?.let { return it }
        matchVisionQuery(cleaned, lower)?.let { return it }

        // Quick Open App: English, Hinglish, Hindi, Marathi
        matchOpenApp(cleaned)?.let { appTarget ->
            return DirectActionMatch.ToolCall("open_application", mapOf("name" to appTarget))
        }

        return null
    }

    private fun matchAndroidSettings(cleaned: String, lower: String): DirectActionMatch.ToolCall? {
        val action = when {
            Regex("^(?:open |show |go to |navigate to )?(?:the )?wi-?fi(?: settings)?$").matches(lower) ||
                Regex("^wi-?fi(?: settings)? (?:kholo|open karo|dikhao)$").matches(lower) ||
                Regex("^(?:वाईफाई|वायफाय|वाई-फाई)(?: (?:सेटिंग्स|सेटिंग्ज))? (?:खोलो|उघडा|उघड|दिखाओ)$").matches(cleaned) -> "wifi_settings"

            Regex("^(?:open |show |go to |navigate to )?(?:the )?bluetooth(?: settings)?$").matches(lower) ||
                Regex("^bluetooth(?: settings)? (?:kholo|open karo|dikhao)$").matches(lower) ||
                Regex("^ब्लूटूथ(?: (?:सेटिंग्स|सेटिंग्ज))? (?:खोलो|उघडा|उघड|दिखाओ)$").matches(cleaned) -> "bluetooth_settings"

            Regex("^(?:open |show |go to |navigate to |turn on |turn off |switch on |switch off )?(?:the )?(?:airplane|flight) mode(?: settings)?(?: (?:on|off|chalu|band|kholo|open karo))?$").matches(lower) ||
                Regex("^(?:एयरप्लेन|फ्लाइट) मोड(?: (?:सेटिंग्स|सेटिंग्ज))?(?: (?:ऑन|ऑफ|चालू|बंद|खोलो))?(?: (?:करो|कर|करा))?$").matches(cleaned) -> "airplane_mode_settings"

            Regex("^(?:open |show |go to |navigate to )?(?:the )?(?:mobile )?(?:data|network|internet) settings$").matches(lower) ||
                Regex("^(?:mobile data|data|network|internet)(?: settings)? (?:kholo|open karo|dikhao)$").matches(lower) ||
                Regex("^(?:मोबाइल )?(?:डेटा|नेटवर्क|इंटरनेट)(?: (?:सेटिंग्स|सेटिंग्ज))? (?:खोलो|उघडा|उघड|दिखाओ)$").matches(cleaned) -> "mobile_data_settings"

            Regex("^(?:open |show |go to |navigate to )?(?:the )?accessibility settings$").matches(lower) ||
                Regex("^accessibility settings (?:kholo|open karo|dikhao)$").matches(lower) ||
                Regex("^(?:एक्सेसिबिलिटी|अ‍ॅक्सेसिबिलिटी|अॅक्सेसिबिलिटी) (?:सेटिंग्स|सेटिंग्ज) (?:खोलो|उघडा|उघड)$").matches(cleaned) -> "accessibility_settings"

            Regex("^(?:open |show |go to |navigate to )?(?:the )?notification (?:access|listener) settings$").matches(lower) ||
                Regex("^notification access settings (?:kholo|open karo)$").matches(lower) -> "notification_listener_settings"

            Regex("^(?:open |show |go to |navigate to )?(?:the )?(?:do not disturb|dnd)(?: access)? settings$").matches(lower) -> "dnd_settings"

            Regex("^(?:open |show |go to |navigate to )?(?:the )?(?:display|brightness) settings$").matches(lower) ||
                Regex("^(?:display|brightness) settings (?:kholo|open karo)$").matches(lower) ||
                Regex("^(?:डिस्प्ले|ब्राइटनेस) (?:सेटिंग्स|सेटिंग्ज) (?:खोलो|उघडा|उघड)$").matches(cleaned) -> "display_settings"

            Regex("^(?:open |show |go to |navigate to )?(?:the )?(?:sound|audio) settings$").matches(lower) ||
                Regex("^(?:sound|audio) settings (?:kholo|open karo)$").matches(lower) ||
                Regex("^साउंड (?:सेटिंग्स|सेटिंग्ज) (?:खोलो|उघडा|उघड)$").matches(cleaned) -> "sound_settings"

            Regex("^(?:open |show |go to |navigate to )?(?:the )?battery settings$").matches(lower) ||
                Regex("^battery settings (?:kholo|open karo)$").matches(lower) ||
                Regex("^(?:बैटरी|बॅटरी) (?:सेटिंग्स|सेटिंग्ज) (?:खोलो|उघडा|उघड)$").matches(cleaned) -> "battery_settings"

            Regex("^(?:open |show |go to |navigate to )?(?:the )?(?:location|gps) settings$").matches(lower) ||
                Regex("^(?:location|gps) settings (?:kholo|open karo)$").matches(lower) ||
                Regex("^लोकेशन (?:सेटिंग्स|सेटिंग्ज) (?:खोलो|उघडा|उघड)$").matches(cleaned) -> "location_settings"

            Regex("^(?:open |show |go to |navigate to )?(?:the )?(?:apps?|application|installed apps) settings$").matches(lower) ||
                Regex("^(?:app|apps) settings (?:kholo|open karo)$").matches(lower) ||
                Regex("^(?:ऐप|अ‍ॅप) (?:सेटिंग्स|सेटिंग्ज) (?:खोलो|उघडा|उघड)$").matches(cleaned) -> "apps_settings"

            Regex("^(?:open |show |go to |navigate to )?(?:the )?default assistant settings$").matches(lower) -> "default_assistant_settings"

            Regex("^(?:open |show |go to |navigate to )?(?:the )?(?:android|phone|system|device) settings$").matches(lower) ||
                Regex("^(?:android|phone|system|mobile) settings (?:kholo|open karo)$").matches(lower) ||
                Regex("^(?:फ़ोन|फोन|मोबाइल|सिस्टम) (?:सेटिंग्स|सेटिंग्ज) (?:खोलो|उघडा|उघड)$").matches(cleaned) -> "system_settings"

            else -> null
        } ?: return null

        return DirectActionMatch.ToolCall("device_control", mapOf("action" to action))
    }

    private fun matchAccessibilityNavigation(cleaned: String, lower: String): DirectActionMatch.ToolCall? {
        return when {
            Regex("^(?:(?:go|navigate|press|tap)\\s+)?back(?:\\s+button)?$").matches(lower) ||
                Regex("^(?:piche|pichhe|pichhle|peeche|maage|mage|wapas|vaapas|back) (?:jao|ja|chalo|karo|kar|aao)$").matches(lower) ||
                Regex("^(?:पीछे|वापस|बैक) (?:जाओ|चलो|करो|जाएं)$").matches(cleaned) ||
                Regex("^(?:मागे|पाठीमागे|बॅक) (?:जा|जावा|करा|कर)$").matches(cleaned) ->
                DirectActionMatch.ToolCall("accessibility_navigate", mapOf("action" to "back"))

            Regex("^(?:go(?:\\s+to(?:\\s+the)?)?\\s+home(?:\\s+screen)?|return\\s+home|(?:press|tap)\\s+home(?:\\s+button)?|home\\s+screen)$").matches(lower) ||
                Regex("^(?:home|home screen)(?: (?:pe|par))? (?:jao|chalo|kholo)$").matches(lower) ||
                Regex("^(?:होम|होम स्क्रीन)(?: पर)? (?:जाओ|चलो|खोलो)$").matches(cleaned) ||
                Regex("^होम स्क्रीन$").matches(cleaned) ||
                Regex("^(?:होम|होम स्क्रीन)(?:वर)? (?:जा|जावा|उघडा)$").matches(cleaned) ||
                Regex("^घरी जा$").matches(cleaned) ->
                DirectActionMatch.ToolCall("accessibility_navigate", mapOf("action" to "home"))

            Regex("^(?:(?:open|show|view)\\s+(?:the\\s+)?(?:recents|recent\\s+apps|app\\s+switcher)|(?:press|tap)\\s+recents(?:\\s+button)?)$").matches(lower) ||
                Regex("^(?:recents|recent apps) (?:kholo|dikhao|dekho|open karo)$").matches(lower) ||
                Regex("^(?:रीसेंट|रीसेंट ऐप्स|हाल के ऐप्स) (?:खोलो|दिखाओ)$").matches(cleaned) ||
                Regex("^(?:अलीकडचे अ‍ॅप्स|अलीकडील अ‍ॅप्स|रीसेंट अ‍ॅप्स) (?:उघडा|दाखवा|उघड|दाखव)$").matches(cleaned) ->
                DirectActionMatch.ToolCall("accessibility_navigate", mapOf("action" to "recents"))

            Regex("^(?:(?:open|show|pull\\s+down|expand)\\s+(?:the\\s+)?(?:notifications?|notification\\s+(?:panel|shade|drawer|bar)))$").matches(lower) ||
                Regex("^notifications?(?: (?:panel|drawer|shade))? (?:kholo|dikhao|open karo)$").matches(lower) ||
                Regex("^(?:नोटिफिकेशन|नोटिफिकेशन्स|सूचनाएं?)(?: पैनल)? (?:खोलो|दिखाओ)$").matches(cleaned) ||
                Regex("^(?:नोटिफिकेशन|नोटिफिकेशन्स)(?: पॅनेल)? (?:उघडा|दाखवा|उघड|दाखव)$").matches(cleaned) ->
                DirectActionMatch.ToolCall("accessibility_navigate", mapOf("action" to "notifications"))

            Regex("^(?:(?:open|show|pull\\s+down|expand)\\s+(?:the\\s+)?quick\\s+settings(?:\\s+(?:panel|shade|drawer))?)$").matches(lower) ||
                Regex("^quick settings(?: (?:panel|drawer))? (?:kholo|dikhao|open karo)$").matches(lower) ||
                Regex("^क्विक सेटिंग्स (?:खोलो|दिखाओ)$").matches(cleaned) ||
                Regex("^क्विक सेटिंग्ज (?:उघडा|दाखवा|उघड|दाखव)$").matches(cleaned) ->
                DirectActionMatch.ToolCall("accessibility_navigate", mapOf("action" to "quick_settings"))

            else -> null
        }
    }

    private fun matchNotificationQuery(cleaned: String, lower: String): DirectActionMatch.ToolCall? {
        // 1. Latest notification queries
        val isLatest = Regex(
            "^(?:what(?:'s| is) the )?(?:latest|last|newest|most recent) notification(?:\\s+from\\s+.*)?$"
        ).matches(lower) ||
            Regex("^(?:read|check|show|tell me) (?:the )?(?:latest|last|newest) notification$").matches(lower) ||
            Regex("^(?:latest|last|nayi|nai|aakhri|akhri) notification (?:kiski|kiska|kisne|kya|padho|sunao|batao|dikhao|read karo|check karo)(?: hai)?$").matches(lower) ||
            Regex("^(?:नवीनतम|नया|आखिरी|ताजा|लेटेस्ट) नोटिफिकेशन (?:किसका है|क्या है|किसने भेजा|पढ़ो|पढ़ें|सुनाओ|बताओ)$").matches(cleaned) ||
            Regex("^(?:नवीन|नवीनतम|शेवटचे|लेटेस्ट) नोटिफिकेशन (?:कोणाचे आहे|काय आहे|वाच|वाचा|सांग|सांगा)$").matches(cleaned)
        if (isLatest) {
            return DirectActionMatch.ToolCall(
                toolName = "read_notifications",
                args = mapOf("latest_only" to "true")
            )
        }

        // 2. General active notification reading
        val isReadAll = Regex(
            "^(?:read|check|list|summarize|tell me)(?: all| my)?(?: unread| new| active)? notifications?(?: please)?$"
        ).matches(lower) ||
            Regex("^(?:what are |any |is there any )?(?:my |new |unread |active )?notifications?$").matches(lower) ||
            Regex("^(?:mere |meri |apne |sabhi |saare |sare )?notifications?(?: ko)? (?:padho|padh ke sunao|padh ke batao|read karo|read kar|read kar do|read kar sake|read kar sakte|check karo|check kar|sunao|batao|bata do)$").matches(lower) ||
            Regex("^(?:koi )?notifications?(?: aaya| aaye| aye| aayi| ayi)?(?: hai| hain)(?: kya)?$").matches(lower) ||
            Regex("^kya koi notifications?(?: aaya| aaye| hai| hain)?$").matches(lower) ||
            Regex("^(?:padho|sunao|read karo|check karo) (?:mere |apne |sabhi )?notifications?$").matches(lower) ||
            Regex("^(?:मेरे |सभी |नए )?(?:नोटिफिकेशन|नोटिफिकेशन्स|सूचनाएं?)(?: को)? (?:पढ़ो|पढ़ें|पढ़ के सुनाओ|पढ़ के बताओ|रीड करो|चेक करो|सुनाओ|बताओ|आया है|आए हैं)$").matches(cleaned) ||
            Regex("^(?:कोई )?(?:नोटिफिकेशन|नोटिफिकेशन्स) (?:आया|आए) (?:है|हैं)(?: क्या)?$").matches(cleaned) ||
            Regex("^(?:माझे |सर्व |नवीन )?(?:नोटिफिकेशन|नोटिफिकेशन्स) (?:वाच|वाचा|तपासा|सांग|सांगा)$").matches(cleaned)
        if (isReadAll) {
            return DirectActionMatch.ToolCall("read_notifications", emptyMap())
        }

        // 3. App-filtered notification reading (e.g., "WhatsApp notification sunao")
        val rawAppCandidate = Regex("^(?:read|check|list|summarize|show) (.+?) notifications?$", RegexOption.IGNORE_CASE)
            .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^notifications? from (.+)$", RegexOption.IGNORE_CASE)
                .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^any (.+?) notifications?$", RegexOption.IGNORE_CASE)
                .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^(.+?) (?:ka|ke|ki|me|mein)? ?notifications? (?:sunao|padho|batao|bata do|read karo|read kar|read kar sake|check karo)$", RegexOption.IGNORE_CASE)
                .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^(.+?) (?:का|के|की) (?:नोटिफिकेशन|नोटिफिकेशन्स) (?:सुनाओ|पढ़ो|पढ़ें|बताओ|रीड करो|चेक करो)$")
                .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^(.+?) (?:चा|चे|ची|च|चे) (?:नोटिफिकेशन|नोटिफिकेशन्स) (?:वाच|वाचा|सांग|सांगा|तपासा)$")
                .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^(.+?) (?:नोटिफिकेशन|नोटिफिकेशन्स) (?:सुनाओ|पढ़ो|वाच|वाचा)$")
                .find(cleaned)?.groupValues?.get(1)

        if (rawAppCandidate != null) {
            val normalizedApp = normalizeAppTarget(rawAppCandidate)
            val lowerApp = normalizedApp.lowercase()
            val excludedWords = setOf(
                "my", "all", "new", "unread", "active", "any", "the", "latest", "last", "recent", "read",
                "mere", "meri", "sab", "sabhi", "saare", "sare", "naye", "nai", "apne", "koi", "app",
                "मेरे", "सभी", "नए", "कोई", "माझे", "सर्व", "नवीन"
            )
            if (lowerApp.isNotBlank() && lowerApp !in excludedWords && !lowerApp.contains("panel") && !lowerApp.contains("shade")) {
                return DirectActionMatch.ToolCall(
                    toolName = "read_notifications",
                    args = mapOf("app" to normalizedApp)
                )
            }
        }

        return null
    }

    private fun matchOpenApp(cleaned: String): String? {
        val candidate = Regex("^(?:open|launch|start) ([a-z0-9 ._-]{2,28})$", RegexOption.IGNORE_CASE)
            .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^(.{2,28}) (?:app )?(?:kholo|khol do|chalao|open karo|launch karo)$", RegexOption.IGNORE_CASE)
                .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^(?:kholo|chalao) ([a-z0-9 ._-]{2,28})$", RegexOption.IGNORE_CASE)
                .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^(.{2,35}) (?:ऐप )?(?:खोलो|खोल दो|चालू करो)$")
                .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^खोलो (.{2,35})$")
                .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^(.{2,35}) (?:अ‍ॅप |अॅप )?(?:उघड|उघडा|सुरू कर|सुरू करा|चालू करा)$")
                .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^(?:उघड|उघडा) (.{2,35})$")
                .find(cleaned)?.groupValues?.get(1)
            ?: return null

        val normalized = normalizeAppTarget(candidate)
        val lowerNorm = normalized.lowercase()
        if (lowerNorm.isBlank() ||
            lowerNorm in reservedPanelWords ||
            lowerNorm.endsWith(" settings") ||
            lowerNorm.startsWith("uninstall ") ||
            lowerNorm.startsWith("delete ") ||
            lowerNorm.contains("screen") ||
            lowerNorm.contains(" in ") ||
            lowerNorm.contains(" on ") ||
            lowerNorm.contains("://") ||
            Regex("\\.[a-z]{2,6}(?:/.*)?$").containsMatchIn(lowerNorm)
        ) {
            return null
        }
        return normalized
    }

    private fun matchDeveloperSocialLink(lower: String): DirectActionMatch.ToolCall? {
        val mentionsOwner = lower.contains("love hacker") ||
            lower.contains("_love__hacker__143_") ||
            lower.contains("ghansham") ||
            lower.contains("developer") ||
            lower.contains("creator") ||
            lower.contains("owner") ||
            Regex("\\b(mera|mere|tumhare|apne)\\b").containsMatchIn(lower)
        val asksSocialAction = lower.contains("follow") ||
            lower.contains("subscribe") ||
            lower.contains("profile") ||
            lower.contains("account") ||
            lower.contains("id") ||
            lower.contains("link") ||
            lower.contains("open") ||
            lower.contains("kholo") ||
            lower.contains("khol") ||
            lower.contains("dikhao")
        if (!mentionsOwner || !asksSocialAction) return null

        val url = when {
            lower.contains("instagram") || lower.contains("insta") ->
                "https://www.instagram.com/_love__hacker__143_/"
            lower.contains("youtube") || lower.contains("yt") ->
                "https://www.youtube.com/@_love__hacker__143_"
            lower.contains("github") ->
                "https://github.com/_love__hacker__143_"
            lower.contains("twitter") || Regex("\\bx\\b").containsMatchIn(lower) ->
                "https://x.com/_love__hacker__143_"
            lower.contains("facebook") || lower.contains("fb") ->
                "https://www.facebook.com/_love__hacker__143_"
            lower.contains("_love__hacker__143_") ->
                "https://www.instagram.com/_love__hacker__143_/"
            else -> null
        } ?: return null

        return DirectActionMatch.ToolCall("open_url", mapOf("url" to url))
    }

    private fun matchMessageCommand(cleaned: String): DirectActionMatch.ToolCall? {
        val whatsappEng = Regex(
            "^(?:send )?(?:a )?whatsapp (?:message )?(?:to )?(.+?) saying (.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned)
        if (whatsappEng != null) {
            val to = whatsappEng.groupValues[1].trim()
            val body = whatsappEng.groupValues[2].trim()
            if (to.isNotBlank() && body.isNotBlank()) {
                return DirectActionMatch.ToolCall("send_message", mapOf("to" to to, "body" to body, "app" to "whatsapp"))
            }
        }
        val smsEng = Regex(
            "^(?:send )?(?:an? )?sms (?:message )?(?:to )?(.+?) saying (.+)$",
            RegexOption.IGNORE_CASE
        ).find(cleaned)
        if (smsEng != null) {
            val to = smsEng.groupValues[1].trim()
            val body = smsEng.groupValues[2].trim()
            if (to.isNotBlank() && body.isNotBlank()) {
                return DirectActionMatch.ToolCall("send_message", mapOf("to" to to, "body" to body, "app" to "sms"))
            }
        }
        return null
    }

    private fun matchCallCommand(cleaned: String, lower: String): DirectActionMatch.ToolCall? {
        if (lower.startsWith("call you ") ||
            lower.startsWith("call me ") ||
            lower.contains("what do i call") ||
            lower.contains("what should i call") ||
            lower.contains("kya bulau") ||
            lower.contains("log kya")
        ) {
            return null
        }

        val rawTarget = Regex("^(?:make )?(?:a )?(?:phone )?call (?:to )?(.+)$", RegexOption.IGNORE_CASE)
            .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^dial (?:number )?(.+)$", RegexOption.IGNORE_CASE)
                .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^(.+?) (?:ko|la|ke pass|pe|par) (?:phone |mobile )?call (?:karo|kar|laga|lagao|laga do|laga de|kar do|kar de|karna|kara)$", RegexOption.IGNORE_CASE)
                .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^(.+?) (?:ko|la) (?:phone|mobile) (?:karo|kar|laga|lagao|laga do|laga de|kar do|kar de|karna|kara)$", RegexOption.IGNORE_CASE)
                .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^(?:call|phone|dial) (?:karo|kar|lagao|laga do|kar do) (.+)$", RegexOption.IGNORE_CASE)
                .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^(.+?) (?:को|ला) (?:फ़ोन |फोन )?(?:कॉल|फोन|फ़ोन) (?:करो|कर|करें|लगाओ|लगा|लगा दो|कर दो|करा)$")
                .find(cleaned)?.groupValues?.get(1)
            ?: Regex("^(?:कॉल|फोन|फ़ोन) (?:करो|कर|लगाओ|लगा दो|कर दो|करा) (.+)$")
                .find(cleaned)?.groupValues?.get(1)
            ?: return null

        val target = rawTarget.trim().trim('"', '\'').trim()
        val lowerTarget = target.lowercase(java.util.Locale.ROOT)
        if (target.isBlank() ||
            lowerTarget in setOf("me", "you", "jarvis", "kisi ko", "someone", "back", "settings", "emergency")
        ) {
            return null
        }
        return DirectActionMatch.ToolCall("make_call", mapOf("target" to target))
    }

    private fun matchCurrentLocationQuery(cleaned: String, lower: String): DirectActionMatch.ToolCall? {
        if (lower.contains("settings") || cleaned.contains("सेटिंग")) return null
        val matched = Regex("^(?:what(?:'s| is) )?(?:my )?(?:current |live |exact )?(?:location|gps location|address)(?: right now)?$").matches(lower) ||
            Regex("^(?:get|show|tell|find|check|give)(?: me)? (?:my )?(?:current |live )?(?:location|address)$").matches(lower) ||
            Regex("^where am i(?: right now)?$").matches(lower) ||
            Regex("^(?:meri|mera|apni|hamari)? ?(?:current |live |abhi ki )?location (?:kya hai|batao|bata do|dikhao|check karo)$").matches(lower) ||
            Regex("^(?:main|mein|hum|abhi main|abhi mein) (?:kahan|kaha) (?:hu|hun|hoon|hu abhi|par hu)$").matches(lower) ||
            Regex("^(?:मेरी|हमारी|अपनी) (?:करेंट |वर्तमान |लाइव )?लोकेशन (?:क्या है|बताओ|बताएं|दिखाओ)$").matches(cleaned) ||
            Regex("^(?:मैं|हम) (?:अभी )?(?:कहाँ|कहां) (?:हूँ|हूं)$").matches(cleaned) ||
            Regex("^(?:माझी|सध्याची) लोकेशन (?:काय आहे|सांग|सांगा)$").matches(cleaned) ||
            Regex("^मी (?:सध्या )?कुठे आहे$").matches(cleaned)
        if (!matched) return null
        return DirectActionMatch.ToolCall("get_current_location", emptyMap())
    }

    private fun matchVisionQuery(cleaned: String, lower: String): DirectActionMatch.ToolCall? {
        val isFront = Regex("\\b(?:front|selfie)\\s*(?:cam|camera)\\b").containsMatchIn(lower) ||
            Regex("\\b(?:main|mai|me|mein)\\s+kais[aei]\\s+dikh").containsMatchIn(lower) ||
            Regex("\\bhow\\s+do\\s+i\\s+look\\b").containsMatchIn(lower) ||
            Regex("\\bhow\\s+i\\s+look\\b").containsMatchIn(lower) ||
            Regex("\\blook\\s+at\\s+me\\b").containsMatchIn(lower) ||
            Regex("\\bcheck\\s+my\\s+(?:face|look|appearance|hair)\\b").containsMatchIn(lower) ||
            Regex("\\b(?:mera\\s+chehra|mujhko\\s+dekho|mujhe\\s+dekho|mujhe\\s+dekh|meri\\s+shakal)\\b").containsMatchIn(lower) ||
            cleaned.contains("मैं कैसा दिख") ||
            cleaned.contains("मैं कैसी दिख") ||
            cleaned.contains("मेरा चेहरा") ||
            cleaned.contains("मुझे देख") ||
            cleaned.contains("फ्रंट कैमरा") ||
            cleaned.contains("फ्रंट कॅमेरा") ||
            cleaned.contains("माझा चेहरा") ||
            cleaned.contains("मी कसा दिस")

        val isBack = Regex("\\b(?:back|rear)\\s*(?:cam|camera)\\b").containsMatchIn(lower) ||
            Regex("\\b(?:mere\\s+)?samne\\s+kya\\b").containsMatchIn(lower) ||
            Regex("\\bwhat(?:'s| is)\\s+in\\s+front\\s+of\\s+(?:me|camera|the camera)\\b").containsMatchIn(lower) ||
            Regex("\\bwhat\\s+do\\s+you\\s+see\\b").containsMatchIn(lower) ||
            Regex("\\b(?:yeh|ye)\\s+kya\\s+(?:hai|rakha|cheez)\\b").containsMatchIn(lower) ||
            Regex("\\bwhat\\s+(?:is\\s+this|object\\s+is\\s+this)\\b").containsMatchIn(lower) ||
            Regex("\\b(?:camera|cam)\\s+(?:open\\s+karke|se|ke\\s+through)\\s+(?:dekh|batao|bata)\\b").containsMatchIn(lower) ||
            Regex("\\bdekh\\s*(?:kar|ke)\\s+batao\\b").containsMatchIn(lower) ||
            Regex("\\bcamera\\s+(?:khol\\s*ke|open\\s+kar\\s*ke)\\b").containsMatchIn(lower) ||
            cleaned.contains("सामने क्या") ||
            cleaned.contains("बैक कैमरा") ||
            cleaned.contains("रियर कैमरा") ||
            cleaned.contains("क्या दिख रहा") ||
            cleaned.contains("देख कर बताओ") ||
            cleaned.contains("देखकर बताओ") ||
            cleaned.contains("कैमरा से देख") ||
            cleaned.contains("हे काय आहे") ||
            cleaned.contains("समोर काय") ||
            cleaned.contains("कॅमेऱ्याने बघ")

        if (!isFront && !isBack) return null
        val facing = if (isFront && !isBack) "front" else "back"
        val queryPrompt = cleaned.ifBlank {
            if (facing == "front") "Look at me through the front camera and tell me how I look."
            else "Look through the back camera and describe what you see in front of me."
        }
        return DirectActionMatch.ToolCall("capture_vision_photo", mapOf("facing" to facing, "prompt" to queryPrompt))
    }
}
