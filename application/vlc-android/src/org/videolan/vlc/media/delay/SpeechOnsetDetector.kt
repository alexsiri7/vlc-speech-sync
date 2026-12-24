/*
 * ************************************************************************
 *  SpeechOnsetDetector.kt
 * *************************************************************************
 * Copyright © 2026 VLC authors and VideoLAN
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 * **************************************************************************
 *
 *
 */

package org.videolan.vlc.media.delay

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.sqrt

/**
 * How much media time a sync listens for before giving up, in microseconds (30 s).
 */
const val SPEECH_TIME_LIMIT_US = 30_000_000L

sealed class SpeechOnsetResult {
    /** Speech started at [timeUs], in the media time base of the frames. */
    data class Onset(val timeUs: Long) : SpeechOnsetResult()

    /** No onset of speech was confirmed within the time limit. One heard shortly before the limit is not reported. */
    data object NoSpeech : SpeechOnsetResult()
}

private const val WINDOW_US = 20_000L
private const val HOP_US = 10_000L
private const val ANALYSIS_RATE_HZ = 8_000
private const val MIN_PITCH_HZ = 80
private const val MAX_PITCH_HZ = 400

/** Timestamp error tolerated between frames that follow each other. */
private const val JITTER_US = 5_000L
/** Longest hole in the audio that does not discard what was heard before it. */
private const val MAX_HOLE_US = 100_000L

/** Stretch before an onset that has to be mostly quieter, longer than the pauses inside a word. */
private const val PAUSE_US = 400_000L
/** Shortest stretch to judge an onset against, when listening only just started. */
private const val MIN_PAUSE_US = 150_000L
/** Audio heard after an onset before it is judged. */
private const val CONFIRM_US = 1_000_000L
/** The voice has to start this soon after the level rises, or the rise was another sound. */
private const val VOICE_START_US = 250_000L
private const val MIN_VOICED_RUN_US = 20_000L
private const val MIN_VOICED_US = 100_000L

private const val RISE_DB = 8.0
private const val PEAK_DB = 15.0
private const val MIN_LEVEL_DB = -55.0
/** Sounds this far below the loudest one are background to it. */
private const val VOICE_RANGE_DB = 20.0

/** Autocorrelation above which a window has a pitch. */
private const val VOICED_CORRELATION = 0.7
private const val MIN_VOICED_SHARE = 0.4
/** Syllables move the level faster than sustained notes do. */
private const val LEVEL_CHANGE_SPAN_US = 40_000L
private const val MIN_LEVEL_CHANGE_DB = 3.0
/** Pitch steps in octaves: below the first the note is held, above the second it jumped. */
private const val MIN_GLIDE_OCTAVES = 0.004
private const val MAX_GLIDE_OCTAVES = 0.15
private const val MIN_GLIDE_SHARE = 0.3

/**
 * Finds the next onset of speech in the audio being played.
 *
 * Feed it mono PCM frames in playback order until it returns a result. An onset is a rise in level after a pause,
 * followed by a second of sound that behaves like a voice: pitched, with a gliding pitch and a level that moves with
 * the syllables. It is therefore reported about a second after it was heard, with the media time at which it happened.
 * Speech already under way when the first frame arrives is not an onset, nor is speech that starts within the first
 * 150 ms: at least that much has to be heard before an onset. The same applies after a jump in time.
 *
 * Not thread safe.
 *
 * @param sampleRate of the frames, at least 8000 Hz
 * @param timeLimitUs media time to listen for, counted from the first frame and leaving out jumps in time and holes of
 * more than 100 ms. An onset has to be confirmed within it, by the second of sound that follows
 */
class SpeechOnsetDetector(private val sampleRate: Int, private val timeLimitUs: Long = SPEECH_TIME_LIMIT_US) {

    private class Window(val timeUs: Long, val levelDb: Double, val correlation: Double, val pitchOctave: Double)

    init {
        require(sampleRate >= ANALYSIS_RATE_HZ) { "Unsupported sample rate: $sampleRate" }
    }

    private val decimation = sampleRate / ANALYSIS_RATE_HZ
    private val analysisRate = sampleRate.toDouble() / decimation
    private val hopSize = (analysisRate * HOP_US / 1_000_000).toInt()
    private val minLag = (analysisRate / MAX_PITCH_HZ).toInt()
    private val maxLag = (analysisRate / MIN_PITCH_HZ).toInt()

    private val buffer = DoubleArray((analysisRate * WINDOW_US / 1_000_000).toInt())
    private var buffered = 0
    private var sampleSum = 0
    private var summed = 0

    private var startUs = 0L
    private var expectedUs: Long? = null
    private val windows = ArrayList<Window>()
    private var nextToJudge = 0
    private var result: SpeechOnsetResult? = null

    /**
     * Listen to one frame of signed 16-bit mono [samples], the first of which plays at media time [timeUs].
     *
     * Holes of up to 100 ms between frames are allowed, but a frame next to a hole has to hold at least 20 ms of audio:
     * what is left over is not analysed. After a hole of more than 110 ms or a jump back, the detector starts listening
     * for a pause again.
     *
     * @return the result once there is one, null while more audio is needed
     */
    fun process(timeUs: Long, samples: ShortArray): SpeechOnsetResult? {
        result?.let { return it }
        followTime(timeUs)
        for (i in samples.indices) {
            sampleSum += samples[i]
            if (++summed < decimation) continue
            buffer[buffered++] = sampleSum / (decimation * 32768.0)
            sampleSum = 0
            summed = 0
            if (buffered < buffer.size) continue
            val heardUs = timeUs + durationUs(i + 1)
            remember(analyse(heardUs - WINDOW_US / 2))
            buffer.copyInto(buffer, 0, hopSize)
            buffered -= hopSize
            findOnset()?.let { onsetUs ->
                return (if (isTimeUp(heardUs)) SpeechOnsetResult.NoSpeech else SpeechOnsetResult.Onset(onsetUs)).also { result = it }
            }
        }
        val endUs = timeUs + durationUs(samples.size)
        expectedUs = endUs
        if (isTimeUp(endUs)) result = SpeechOnsetResult.NoSpeech
        return result
    }

    private fun isTimeUp(heardUs: Long) = heardUs - startUs >= timeLimitUs

    private fun durationUs(sampleCount: Int) = sampleCount * 1_000_000L / sampleRate

    private fun followTime(timeUs: Long) {
        val expected = expectedUs
        if (expected == null) {
            startUs = timeUs
            return
        }
        val hole = timeUs - expected
        if (abs(hole) <= JITTER_US) return
        buffered = 0
        sampleSum = 0
        summed = 0
        if (abs(hole) > MAX_HOLE_US) startUs += hole
    }

    /** Keep [window], and forget the ones before it if it does not follow them. */
    private fun remember(window: Window) {
        val stepUs = window.timeUs - (windows.lastOrNull() ?: window).timeUs
        if (stepUs < 0 || stepUs > MAX_HOLE_US + WINDOW_US + HOP_US) {
            windows.clear()
            nextToJudge = 0
        }
        windows.add(window)
    }

    private fun analyse(timeUs: Long): Window {
        val mean = buffer.average()
        for (i in buffer.indices) buffer[i] -= mean
        val correlations = DoubleArray(maxLag + 1)
        var best = minLag
        for (lag in minLag..maxLag) {
            correlations[lag] = correlation(lag)
            if (correlations[lag] > correlations[best]) best = lag
        }
        // A multiple of the period correlates as well as the period: take the first peak close to the best one
        var lag = minLag
        while (lag < best && correlations[lag] < 0.9 * correlations[best]) lag++
        while (lag < maxLag && correlations[lag + 1] > correlations[lag]) lag++
        val level = 10 * log10(buffer.sumOf { it * it } / buffer.size + 1e-10)
        for (i in buffer.indices) buffer[i] += mean
        return Window(timeUs, level, correlations[best], log2(analysisRate / lag))
    }

    private fun correlation(lag: Int): Double {
        var product = 0.0
        var energy = 0.0
        var laggedEnergy = 0.0
        for (i in 0 until buffer.size - lag) {
            product += buffer[i] * buffer[i + lag]
            energy += buffer[i] * buffer[i]
            laggedEnergy += buffer[i + lag] * buffer[i + lag]
        }
        return product / sqrt(energy * laggedEnergy + 1e-9)
    }

    /** Judge each window once a full [CONFIRM_US] was heard after it, and forget the windows no longer needed. */
    private fun findOnset(): Long? {
        while (windows.last().timeUs - windows[nextToJudge].timeUs >= CONFIRM_US) {
            val timeUs = windows[nextToJudge].timeUs
            if (timeUs - windows.first().timeUs >= MIN_PAUSE_US && isSpeechOnset(nextToJudge)) return timeUs
            nextToJudge++
        }
        val expired = windows.indexOfFirst { it.timeUs >= windows[nextToJudge].timeUs - PAUSE_US }
        windows.subList(0, expired).clear()
        nextToJudge -= expired
        return null
    }

    private fun isSpeechOnset(index: Int): Boolean {
        val onsetUs = windows[index].timeUs
        val pause = windows.subList(0, index).filter { onsetUs - it.timeUs <= PAUSE_US }.map { it.levelDb }.sorted()
        val backgroundDb = pause[pause.size * 4 / 5]
        val heard = windows.subList(index, windows.size)
        val peakDb = heard.maxOf { it.levelDb }
        val thresholdDb = maxOf(backgroundDb + RISE_DB, peakDb - VOICE_RANGE_DB, MIN_LEVEL_DB)
        val rises = windows[index].levelDb >= thresholdDb && windows[index - 1].levelDb < thresholdDb
        return rises && peakDb >= backgroundDb + PEAK_DB && isVoice(heard, thresholdDb) && isSyllabic(heard, thresholdDb)
    }

    /** Enough of the sound has a pitch, from early on, and the pitch glides instead of holding notes. */
    private fun isVoice(heard: List<Window>, thresholdDb: Double): Boolean {
        val active = heard.count { it.levelDb >= thresholdDb }
        var voiced = 0
        var runStartUs: Long? = null
        var startsEarly = false
        var steps = 0
        var glides = 0
        heard.forEachIndexed { i, window ->
            if (window.levelDb < thresholdDb || window.correlation <= VOICED_CORRELATION) {
                runStartUs = null
                return@forEachIndexed
            }
            voiced++
            val run = runStartUs
            if (run == null) {
                runStartUs = window.timeUs
                return@forEachIndexed
            }
            if (window.timeUs - run >= MIN_VOICED_RUN_US && run - heard.first().timeUs <= VOICE_START_US) startsEarly = true
            val step = abs(window.pitchOctave - heard[i - 1].pitchOctave)
            if (step < MAX_GLIDE_OCTAVES) steps++
            if (step > MIN_GLIDE_OCTAVES && step < MAX_GLIDE_OCTAVES) glides++
        }
        val voicedUs = voiced * (heard.last().timeUs - heard.first().timeUs) / (heard.size - 1)
        return startsEarly && voicedUs >= MIN_VOICED_US && voiced >= MIN_VOICED_SHARE * active && steps > 0 && glides >= MIN_GLIDE_SHARE * steps
    }

    /** The level keeps moving, as it does from syllable to syllable. */
    private fun isSyllabic(heard: List<Window>, thresholdDb: Double): Boolean {
        val changes = ArrayList<Double>()
        var earlier = 0
        for (window in heard) {
            while (window.timeUs - heard[earlier + 1].timeUs >= LEVEL_CHANGE_SPAN_US) earlier++
            val from = heard[earlier]
            if (window.timeUs - from.timeUs >= LEVEL_CHANGE_SPAN_US && max(window.levelDb, from.levelDb) >= thresholdDb) changes.add(abs(window.levelDb - from.levelDb))
        }
        return changes.isNotEmpty() && changes.average() >= MIN_LEVEL_CHANGE_DB
    }
}

/**
 * Listen to [frames] until speech starts, and stop collecting them then.
 *
 * @throws AudioUnreadableException when the frames cannot be read, or have too low a sample rate
 */
suspend fun findSpeechOnset(frames: Flow<AudioFrame>): SpeechOnsetResult = withContext(Dispatchers.Default) {
    var sampleRate = 0
    lateinit var detector: SpeechOnsetDetector
    frames.mapNotNull { frame ->
        if (frame.sampleRate != sampleRate) {
            if (frame.sampleRate < ANALYSIS_RATE_HZ) throw AudioUnreadableException("Unsupported sample rate: ${frame.sampleRate}")
            sampleRate = frame.sampleRate
            detector = SpeechOnsetDetector(sampleRate)
        }
        detector.process(frame.timeUs, frame.samples)
    }.firstOrNull() ?: SpeechOnsetResult.NoSpeech
}
