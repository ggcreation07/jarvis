package com.jarvis.app.domain.brain

import java.util.Locale

/**
 * Emotion categories recognized by Jarvis voice & textual emotion engine.
 */
enum class EmotionCategory {
    NEUTRAL,
    SADNESS,            // Udas, dukh, lonely, low energy, depressed, heartbreak
    STRESS_ANXIETY,     // Tension, dar, panic, anxiety, pressure, fear
    ANGER_FRUSTRATION,  // Gussa, chidd, irritation, annoyed, fed up
    TIRED_EXHAUSTED,    // Thakan, fatigue, burnout, headache, sleepy
    JOY_EXCITEMENT      // Khushi, celebration, enthusiasm, winning, happy
}

/**
 * Acoustic metrics captured during microphone speech session.
 */
data class VoiceAcousticMetrics(
    val avgRms: Float = 0f,
    val peakRms: Float = 0f,
    val rmsVariance: Float = 0f,
    val speechDurationMs: Long = 0L,
    val sampleCount: Int = 0
)

/**
 * Detected emotional state with confidence and friendly real-world guidance.
 */
data class DetectedEmotion(
    val category: EmotionCategory,
    val confidence: Float, // 0.0f to 1.0f
    val triggerSource: String, // "voice_acoustic", "linguistic", "multimodal_combined"
    val detectedLabel: String,
    val friendlyPromptHint: String,
    val warmGreetingSuggestion: String = ""
)

object VoiceEmotionAnalyzer {

    // Linguistic patterns for Sadness & Low Energy
    private val sadnessPatterns = listOf(
        // Hindi / Hinglish
        "kya hua sab kuch", "sab kuch bekar hai", "kuch accha nahi lag raha", "kuch accha nahi",
        "bohot udas hu", "udas hu", "udas lag raha", "mood kharab hai", "mood off hai",
        "dil dukha hai", "dil toot gaya", "rona aa raha hai", "ro raha hu", "pareshan hu",
        "bohot pareshan hu", "sad hu", "depressed hu", "depression ho raha", "koi sath nahi hai",
        "akela hu", "akela lag raha", "lonely hu", "breakup ho gaya", "bura lag raha hai",
        "zindagi se pareshan", "kisi ko meri parwah nahi", "bura din tha", "bad day tha",
        "cry aa raha", "dard ho raha hai", "dil baith raha hai", "sab chhod diya",
        // Marathi
        "खूप वाईट वाटतंय", "एकटं वाटतंय", "मूड खराब आहे", "त्रास होतोय", "रडू येतंय", "उदासीन आहे", "फार दुःखी आहे",
        // Hindi script
        "बहुत उदास हूँ", "मूड खराब है", "रोना आ रहा है", "परेशान हूँ", "दिल टूट गया", "अकेला लग रहा है", "कुछ अच्छा नहीं लग रहा",
        // English
        "feeling sad", "i am sad", "i feel sad", "i am depressed", "feeling depressed",
        "feeling down", "feeling lonely", "i am crying", "miserable", "heartbroken",
        "unhappy", "rough day", "bad day", "hate my life", "i feel empty", "no one cares"
    )

    // Linguistic patterns for Stress & Anxiety
    private val stressPatterns = listOf(
        // Hindi / Hinglish
        "bohot tension hai", "tension me hu", "stress ho raha hai", "stress me hu",
        "dar lag raha hai", "panic ho raha hai", "panic attack", "anxiety ho rahi hai",
        "kya karu samajh nahi aa raha", "kya hoga mera", "fail ho jaunga", "darr lag raha",
        "exam ka tension", "interview ka tension", "family tension", "dimaag fat raha hai",
        "phat rahi hai", "bohot pressure hai", "overwhelmed hu",
        // Marathi
        "फार भीती वाटतेय", "काळजी वाटतेय", "ताण आलाय", "दडपण आलंय",
        // Hindi script
        "बहुत टेंशन है", "डर लग रहा है", "तनाव में हूँ", "घबराहट हो रही है",
        // English
        "so stressed", "i am anxious", "feeling anxious", "panicking", "panic attack",
        "scared", "terrified", "worried sick", "so much pressure", "overwhelmed"
    )

    // Linguistic patterns for Anger & Frustration
    private val angerPatterns = listOf(
        // Hindi / Hinglish
        "bohot gussa aa raha", "gussa aa raha hai", "chidd mach rahi hai", "chidd ho rahi",
        "dimag kharab hai", "dimag ki dahi ho gayi", "pagal ho jaunga", "irritate ho raha hu",
        "fed up hu", "hate this", "bakwas chal raha hai", "sab bekar log hain",
        // Marathi
        "राग येतोय", "संताप झालाय", "चिडचिड होतेय",
        // Hindi script
        "बहुत गुस्सा आ रहा है", "चिड़चिड़ हो रही है", "दिमाग खराब है",
        // English
        "so angry", "furious", "pissed off", "frustrated", "fed up", "irritated", "hate everyone"
    )

    // Linguistic patterns for Tiredness & Exhaustion
    private val tiredPatterns = listOf(
        // Hindi / Hinglish
        "bohot thak gaya hu", "thakan ho rahi hai", "energy nahi bachi", "exhausted hu",
        "sir dard kar raha hai", "headache ho raha hai", "bura haal hai", "rest chahiye",
        "neend aa rahi hai", "so nahi pa raha", "drained lag raha",
        // Marathi
        "खूप थकलोय", "डोकेदुखी होतेय", "दमलोय",
        // Hindi script
        "बहुत थक गया हूँ", "थकान हो रही है", "सिर दर्द कर रहा है",
        // English
        "so tired", "exhausted", "burnout", "drained", "can't stay awake", "terrible headache"
    )

    // Linguistic patterns for Joy & Excitement
    private val joyPatterns = listOf(
        // Hindi / Hinglish
        "bohot khush hu", "maza aa gaya", "jeet gaye", "jeet gaya", "party shuru",
        "good news hai", "selected ho gaya", "pass ho gaya", "awesome day", "kya baat hai",
        "mast lag raha hai", "badhiya din hai", "khushi ka thikana nahi", "dil khush ho gaya",
        // Marathi
        "खूप आनंद झाला", "मज्जा आली", "जिंकलो",
        // Hindi script
        "बहुत खुश हूँ", "मज़ा आ गया", "जीत गया", "दिल खुश हो गया",
        // English
        "so happy", "great news", "excited", "celebrating", "i won", "fantastic", "best day ever"
    )

    /**
     * Analyzes user text and optional acoustic voice telemetry to detect emotional state.
     */
    fun analyze(
        text: String,
        acoustic: VoiceAcousticMetrics? = null
    ): DetectedEmotion {
        val cleaned = text.trim()
        val lower = cleaned.lowercase(Locale.ROOT)

        var matchedCategory = EmotionCategory.NEUTRAL
        var textConfidence = 0f
        var detectedLabel = "Neutral"

        when {
            containsAny(lower, sadnessPatterns) -> {
                matchedCategory = EmotionCategory.SADNESS
                textConfidence = 0.88f
                detectedLabel = "Sadness / Low Energy"
            }
            containsAny(lower, stressPatterns) -> {
                matchedCategory = EmotionCategory.STRESS_ANXIETY
                textConfidence = 0.85f
                detectedLabel = "Stress / Anxiety"
            }
            containsAny(lower, angerPatterns) -> {
                matchedCategory = EmotionCategory.ANGER_FRUSTRATION
                textConfidence = 0.84f
                detectedLabel = "Frustration / Anger"
            }
            containsAny(lower, tiredPatterns) -> {
                matchedCategory = EmotionCategory.TIRED_EXHAUSTED
                textConfidence = 0.82f
                detectedLabel = "Fatigue / Exhaustion"
            }
            containsAny(lower, joyPatterns) -> {
                matchedCategory = EmotionCategory.JOY_EXCITEMENT
                textConfidence = 0.90f
                detectedLabel = "Joy / Excitement"
            }
        }

        // Acoustic adjustments if microphone voice metrics are present
        var finalCategory = matchedCategory
        var finalConfidence = textConfidence
        var triggerSource = "linguistic"

        if (acoustic != null && acoustic.sampleCount >= 6) {
            val isAcousticLowEnergy = acoustic.avgRms < 0.20f && acoustic.rmsVariance < 0.04f && acoustic.speechDurationMs > 1500L
            val isAcousticHighAgitation = acoustic.peakRms > 0.88f && acoustic.rmsVariance > 0.12f

            if (matchedCategory != EmotionCategory.NEUTRAL) {
                triggerSource = "multimodal_combined"
                finalConfidence = (textConfidence + 0.10f).coerceAtMost(0.98f)
            } else if (isAcousticLowEnergy) {
                finalCategory = EmotionCategory.SADNESS
                finalConfidence = 0.65f
                triggerSource = "voice_acoustic"
                detectedLabel = "Low Energy / Melancholy Tone"
            } else if (isAcousticHighAgitation) {
                finalCategory = EmotionCategory.STRESS_ANXIETY
                finalConfidence = 0.62f
                triggerSource = "voice_acoustic"
                detectedLabel = "Elevated Voice Tension"
            }
        }

        val (hint, greeting) = buildFriendlyGuidance(finalCategory)

        return DetectedEmotion(
            category = finalCategory,
            confidence = finalConfidence,
            triggerSource = triggerSource,
            detectedLabel = detectedLabel,
            friendlyPromptHint = hint,
            warmGreetingSuggestion = greeting
        )
    }

    /**
     * Builds supportive, real-world friendly prompt hints and warm greetings based on emotion.
     */
    private fun buildFriendlyGuidance(category: EmotionCategory): Pair<String, String> = when (category) {
        EmotionCategory.SADNESS -> Pair(
            "User's voice and words show sadness, loneliness, or low energy. Speak like a real-world caring best friend: warmly ask 'Kya hua? Sab theek hai na? Pareshan mat hoiye, main hamesha aapke sath hu', offer genuine comfort, active listening, and a soothing presence.",
            "Kya hua dost? Sab theek to hai na? Pareshan mat hoiye, main hamesha aapke sath hu. Mujhe bataiye kya baat hai, main sun raha hu."
        )
        EmotionCategory.STRESS_ANXIETY -> Pair(
            "User sounds stressed, worried, or anxious. Respond with calming reassurance like a close friend: 'Tension mat lo, sab theek ho jayega. Ek gehri saans lo, batao kya pareshani hai, hum milkar solve karenge.'",
            "Tension mat lo dost, sab theek ho jayega. Ek gehri saans lo aur batao kya pareshan kar raha hai, hum milkar hal nikalenge."
        )
        EmotionCategory.ANGER_FRUSTRATION -> Pair(
            "User sounds frustrated or angry. Acknowledge their frustration calmly without arguing or being defensive: 'Main samajh sakta hu ki bohot gussa aa raha hai. Thoda shaant ho jao dost, batao kya gadbad hui.'",
            "Main samajh sakta hu ki aapko bohot gussa aa raha hai. Thoda shaant ho jao dost, batao kya dikkat hui hai."
        )
        EmotionCategory.TIRED_EXHAUSTED -> Pair(
            "User is exhausted, tired, or burned out. Respond with caring warmth: 'Aap bohot thake huye lag rahe ho. Thoda aaram karo, paani piyo, baki sab main sambhal lunga.'",
            "Aap bohot thake huye lag rahe ho dost. Thoda aaram karo aur paani piyo, baki sab main sambhal lunga."
        )
        EmotionCategory.JOY_EXCITEMENT -> Pair(
            "User is happy, excited, or celebrating. Match their joy with genuine enthusiasm like a cheering friend: 'Arre waah! Kya baat hai! Yeh sunkar maza aa gaya! Mujhe bhi batao poori baat!'",
            "Arre waah! Kya baat hai! Yeh sunkar to mera bhi dil khush ho gaya! Mujhe bhi batao poori baat!"
        )
        EmotionCategory.NEUTRAL -> Pair(
            "User is in a balanced, neutral mood. Be helpful, intelligent, polite, and warmly companionable.",
            "Haan ji, bataiye main aapki kya madad kar sakta hu?"
        )
    }

    /**
     * Returns an empathetic response personalized for the developer/Boss if identified,
     * or a warm friend response for general users.
     */
    fun getEmpatheticFriendResponse(
        emotion: DetectedEmotion,
        isBoss: Boolean = false
    ): String {
        return if (isBoss) {
            when (emotion.category) {
                EmotionCategory.SADNESS ->
                    "Boss, kya hua? Aap pareshan lag rahe ho, sab theek hai na? Koi bhi baat ho to bejhijhak mujhe bataiye, main hamesha aapke sath hu."
                EmotionCategory.STRESS_ANXIETY ->
                    "Boss, tension mat lijiye. Aap Love Hacker ho, har problem ka solution nikal lete ho. Ek gehri saans lijiye, bataiye main kya help kar sakta hu."
                EmotionCategory.ANGER_FRUSTRATION ->
                    "Boss, shant ho jaiye. Main samajh sakta hu gussa aana swabhavik hai, lekin dimaag thanda rakhiye. Bataiye kya gadbad hui hai."
                EmotionCategory.TIRED_EXHAUSTED ->
                    "Boss, aap bohot thake huye lag rahe ho. Aaj kaafi mehnat ho gayi, thoda rest lijiye aur paani pijiye, tab tak main tasks handle karta hu."
                EmotionCategory.JOY_EXCITEMENT ->
                    "Arre waah Boss! Kya baat hai! Aapki khushi dekh kar maza aa gaya, bataiye kya zabardast achievement hui hai!"
                EmotionCategory.NEUTRAL ->
                    "Haan Boss, boliye main kya karu aapke liye?"
            }
        } else {
            emotion.warmGreetingSuggestion
        }
    }

    private fun containsAny(text: String, patterns: List<String>): Boolean {
        return patterns.any { p ->
            text.contains(p, ignoreCase = true)
        }
    }
}
