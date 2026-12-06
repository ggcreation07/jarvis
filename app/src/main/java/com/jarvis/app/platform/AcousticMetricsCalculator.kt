package com.jarvis.app.platform

import com.jarvis.app.domain.brain.VoiceAcousticMetrics

fun computeAcousticMetrics(samples: List<Float>, durationMs: Long): VoiceAcousticMetrics {
    if (samples.isEmpty()) {
        return VoiceAcousticMetrics(0f, 0f, 0f, durationMs, 0)
    }
    val avg = samples.average().toFloat()
    val peak = samples.maxOrNull() ?: 0f
    val variance = if (samples.size > 1) {
        val mean = avg
        samples.map { (it - mean) * (it - mean) }.average().toFloat()
    } else {
        0f
    }
    return VoiceAcousticMetrics(
        avgRms = avg,
        peakRms = peak,
        rmsVariance = variance,
        speechDurationMs = durationMs,
        sampleCount = samples.size
    )
}
