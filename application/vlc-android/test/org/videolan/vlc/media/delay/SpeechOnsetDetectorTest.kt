package org.videolan.vlc.media.delay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/**
 * The clips are 16 kHz mono WAV files. The voice starts [VOICE_AT_US] into both speech clips.
 */
class SpeechOnsetDetectorTest {

    @Test
    fun speechAfterSilence_isFoundWithin200Milliseconds() {
        for (clip in listOf("speech_a", "speech_b")) assertOnset(2_000_000L + VOICE_AT_US, listen(silence(2.0) + clip(clip)))
    }

    @Test
    fun speechOverQuietMusic_isFoundWithin200Milliseconds() {
        val music = clip("music")
        val speech = silence(2.0) + clip("speech_a")
        val mix = ShortArray(speech.size) { (speech[it] + music[it] / 10).toShort() }
        assertOnset(2_000_000L + VOICE_AT_US, listen(mix))
    }

    @Test
    fun speechAfterMusic_isFoundWithin200Milliseconds() {
        assertOnset(6_000_000L + VOICE_AT_US, listen(clip("music") + clip("speech_b")))
    }

    @Test
    fun onset_isInTheTimeBaseOfTheFrames() {
        val startUs = 3_600_000_000L
        assertOnset(startUs + VOICE_AT_US, listen(clip("speech_a") + silence(1.0), startUs = startUs))
    }

    @Test
    fun speechAtOutputRates_isFoundWithin200Milliseconds() {
        for (rate in listOf(44_100, 48_000)) {
            val speech = clip("speech_a") + silence(1.0)
            val resampled = ShortArray((speech.size.toLong() * rate / RATE).toInt()) { speech[(it.toLong() * RATE / rate).toInt()] }
            assertOnset(VOICE_AT_US, listen(resampled, sampleRate = rate))
        }
    }

    @Test
    fun speechInSnapshotsWithHoles_isFoundWithin200Milliseconds() {
        val speech = clip("speech_a") + silence(1.0)
        val detector = SpeechOnsetDetector(RATE)
        val results = (0..speech.size - 342 step RATE / 20).mapNotNull { detector.process(timeUs(it), speech.copyOfRange(it, it + 342)) }
        assertOnset(VOICE_AT_US, results.firstOrNull())
    }

    @Test
    fun speechSoonAfterTheStart_isFoundWithin200Milliseconds() {
        val voice = voice("speech_a")
        for (startsAt in listOf(0.2, 0.3)) assertOnset((startsAt * 1_000_000).toLong(), listen(silence(startsAt) + voice + silence(1.0)))
    }

    @Test
    fun smallTimestampErrors_doNotDiscardTheAudioBeforeThem() {
        val audio = silence(2.0) + clip("speech_a") + silence(1.0)
        val detector = SpeechOnsetDetector(RATE)
        // Frames of 10 ms: none of them could be analysed without the one before it
        val results = (0..audio.size - 160 step 160).mapIndexedNotNull { i, from ->
            detector.process(timeUs(from) + i % 2 * 1_000L, audio.copyOfRange(from, from + 160))
        }
        assertOnset(2_000_000L + VOICE_AT_US, results.firstOrNull())
    }

    @Test
    fun speechRightAfterAShortHole_isJudgedAgainstTheAudioBeforeTheHole() {
        val detector = SpeechOnsetDetector(RATE)
        assertNull(detector.process(0L, silence(1.0)))
        assertOnset(1_100_000L, detector.process(1_100_000L, voice("speech_a") + silence(1.0)))
    }

    @Test
    fun framesTooShortToAnalyse_leaveTheDetectorWorking() {
        for (count in 4..9) {
            val detector = SpeechOnsetDetector(RATE)
            assertNull(detector.process(0L, silence(1.0)))
            for (i in 0 until count) assertNull(detector.process(1_000_000L + i * 70_000L, silence(0.01)))
            val resumedUs = 1_000_000L + count * 70_000L
            assertOnset(resumedUs + VOICE_AT_US, detector.process(resumedUs, clip("speech_a") + silence(1.0)))
        }
    }

    @Test
    fun speechAlreadyUnderWay_isSkippedForTheNextOnset() {
        // The second cut is in a short gap between two sounds of the same sentence
        for (cut in listOf(RATE, 18_200)) {
            val underWay = clip("speech_b").copyOfRange(cut, 2 * RATE)
            assertOnset(timeUs(underWay.size) + VOICE_AT_US, listen(underWay + clip("speech_a") + silence(1.0)))
        }
    }

    @Test
    fun speechAfterASlam_isNotPlacedAtTheSlam() {
        assertOnset(3_000_000L + VOICE_AT_US, listen(silence(1.0) + slam() + clip("speech_a") + silence(1.0)))
    }

    @Test
    fun silence_isNoSpeech() {
        assertEquals(SpeechOnsetResult.NoSpeech, listen(ShortArray(31 * RATE)))
        assertEquals(SpeechOnsetResult.NoSpeech, listen(silence(31.0)))
    }

    @Test
    fun musicAndEffects_areNoSpeech() {
        for (sound in listOf(clip("music"), slam(), tone())) {
            assertEquals(SpeechOnsetResult.NoSpeech, listen(silence(1.0) + sound + silence(2.0), timeLimitUs = 3_000_000L))
        }
    }

    @Test
    fun heldNoteWithAMovingLevel_isNoSpeech() = assertNoSpeechIn(hum({ 200.0 }, { if (it % 0.25 < 0.125) 1.0 else 0.2 }))

    @Test
    fun glideWithASteadyLevel_isNoSpeech() = assertNoSpeechIn(hum(::glide, { 1.0 }))

    @Test
    fun chirp_isNoSpeech() = assertNoSpeechIn(hum(::glide, { if (it < 0.06) 1.0 else 0.0 }))

    @Test
    fun faintVoice_isNoSpeech() {
        val faint = clip("speech_a").let { voice -> ShortArray(voice.size) { (voice[it] / 100).toShort() } }
        assertNoSpeechIn(faint, quiet = ShortArray(RATE))
    }

    @Test
    fun humBarelyAboveTheNoise_isNoSpeech() {
        val hum = hum(::glide, { if (it % 0.25 < 0.125) 1.0 else 0.2 })
        assertNoSpeechIn(mix(hum, noise(2.0, 2_100)), quiet = noise(1.0, 2_100))
    }

    @Test
    fun rattleWithAFewPitchedSounds_isNoSpeech() {
        // Bursts of 100 ms, one in four of them pitched
        fun burst(time: Double) = if (time % 0.2 < 0.1) (time / 0.2).toInt() % 4 else -1
        val noise = noise(2.0, 3_000)
        val rattle = ShortArray(noise.size) { if (burst(it / RATE.toDouble()) > 0) noise[it] else 0 }
        assertNoSpeechIn(mix(rattle, hum(::glide, { if (burst(it) == 0) 1.0 else 0.0 })))
    }

    @Test
    fun slamJustBeforeAVoice_isNotTakenForItsOnset() {
        assertNoSpeechIn(mix(slam(), silence(0.3) + voice("speech_a")))
    }

    @Test
    fun noSpeech_isReportedWhenTheTimeLimitIsReached() {
        val detector = SpeechOnsetDetector(RATE, timeLimitUs = 2_000_000L)
        val second = ShortArray(RATE)
        assertNull(detector.process(5_000_000L, second))
        assertEquals(SpeechOnsetResult.NoSpeech, detector.process(6_000_000L, second))
    }

    @Test
    fun speechAfterTheTimeLimit_isNotReported() {
        val audio = silence(2.0) + clip("speech_a") + silence(1.0)
        assertEquals(SpeechOnsetResult.NoSpeech, listen(audio, timeLimitUs = 2_500_000L))
        // The same, when one frame carries the audio across the limit
        assertEquals(SpeechOnsetResult.NoSpeech, SpeechOnsetDetector(RATE, 2_500_000L).process(0L, audio))
    }

    @Test
    fun onsetNotConfirmedWithinTheTimeLimit_isNotReportedWhateverTheFrameSize() {
        val audio = clip("speech_a") + silence(1.0)
        for (frameSize in listOf(1024, audio.size)) assertEquals(SpeechOnsetResult.NoSpeech, listen(audio, timeLimitUs = 1_900_000L, frameSize = frameSize))
    }

    @Test
    fun timeLimit_includesShortHoles() {
        val detector = SpeechOnsetDetector(RATE, timeLimitUs = 3_000_000L)
        assertNull(detector.process(0L, silence(1.0)))
        assertNull(detector.process(1_100_000L, silence(1.0)))
        assertEquals(SpeechOnsetResult.NoSpeech, detector.process(2_200_000L, silence(0.8)))
    }

    @Test
    fun timeLimit_leavesOutJumpsInTime() {
        for (jumpToUs in listOf(0L, 600_000_000L)) {
            val detector = SpeechOnsetDetector(RATE, timeLimitUs = 3_000_000L)
            val second = ShortArray(RATE)
            assertNull(detector.process(60_000_000L, second))
            assertNull(detector.process(jumpToUs, second))
            assertEquals(SpeechOnsetResult.NoSpeech, detector.process(jumpToUs + 1_000_000L, second))
        }
    }

    @Test
    fun result_staysTheSameOnceReported() {
        val detector = SpeechOnsetDetector(RATE)
        val first = detector.process(0L, clip("speech_a") + silence(1.0))
        assertOnset(VOICE_AT_US, first)
        assertEquals(first, detector.process(60_000_000L, clip("speech_b") + silence(1.0)))
    }

    @Test
    fun jumpInTime_forgetsTheAudioBeforeIt() {
        val detector = SpeechOnsetDetector(RATE)
        assertNull(detector.process(60_000_000L, silence(2.0)))
        // Jumps back into the middle of a sentence: the silence before the jump is not the pause before it
        val underWay = clip("speech_b").copyOfRange(RATE, 2 * RATE)
        assertOnset(11_000_000L + VOICE_AT_US, detector.process(10_000_000L, underWay + clip("speech_a") + silence(1.0)))
    }

    @Test
    fun longHole_forgetsTheAudioBeforeIt() {
        val detector = SpeechOnsetDetector(RATE)
        assertNull(detector.process(0L, silence(2.0)))
        val underWay = clip("speech_b").copyOfRange(RATE, 2 * RATE)
        assertOnset(3_200_000L + VOICE_AT_US, detector.process(2_200_000L, underWay + clip("speech_a") + silence(1.0)))
    }

    private fun assertNoSpeechIn(sound: ShortArray, quiet: ShortArray = silence(1.0)) {
        assertEquals(SpeechOnsetResult.NoSpeech, listen(quiet + sound + quiet + quiet, timeLimitUs = 3_000_000L))
    }

    private fun assertOnset(expectedUs: Long, result: SpeechOnsetResult?) {
        assertTrue("Expected an onset near $expectedUs, got $result", result is SpeechOnsetResult.Onset && abs(result.timeUs - expectedUs) <= 200_000L)
    }

    /** Feeds [audio] in frames of [frameSize] samples until there is a result. */
    private fun listen(audio: ShortArray, sampleRate: Int = RATE, startUs: Long = 0L, timeLimitUs: Long = SPEECH_TIME_LIMIT_US, frameSize: Int = 1024): SpeechOnsetResult? {
        val detector = SpeechOnsetDetector(sampleRate, timeLimitUs)
        for (from in audio.indices step frameSize) {
            val frame = audio.copyOfRange(from, minOf(from + frameSize, audio.size))
            detector.process(startUs + timeUs(from, sampleRate), frame)?.let { return it }
        }
        return null
    }

    private fun timeUs(sample: Int, sampleRate: Int = RATE) = sample * 1_000_000L / sampleRate

    private fun clip(name: String): ShortArray {
        val bytes = javaClass.getResourceAsStream("/audio/$name.wav")!!.use { it.readBytes() }
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val format = listOf(header.getShort(22).toInt(), header.getInt(24), header.getShort(34).toInt(), String(bytes, 36, 4))
        assertEquals("Channels, rate, bits and first chunk after the format of $name", listOf(1, RATE, 16, "data"), format)
        val samples = ByteBuffer.wrap(bytes, WAV_HEADER_SIZE, bytes.size - WAV_HEADER_SIZE).slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(samples.remaining()).also { samples.get(it) }
    }

    /** Room tone, near -66 dBFS. */
    private fun silence(seconds: Double) = noise(seconds, 16)

    private fun noise(seconds: Double, level: Int): ShortArray {
        val random = Random(1)
        return ShortArray((seconds * RATE).toInt()) { (random.nextGaussian() * level).toInt().toShort() }
    }

    private fun slam(): ShortArray {
        val random = Random(2)
        return ShortArray(2 * RATE) { (random.nextGaussian() * 8_000 * exp(-it / (0.1 * RATE))).toInt().coerceIn(-32_768, 32_767).toShort() }
    }

    /** [name] from the moment the voice starts. */
    private fun voice(name: String) = clip(name).let { it.copyOfRange((VOICE_AT_US * RATE / 1_000_000).toInt(), it.size) }

    private fun mix(a: ShortArray, b: ShortArray) = ShortArray(maxOf(a.size, b.size)) {
        (a.getOrElse(it) { 0 } + b.getOrElse(it) { 0 }).coerceIn(-32_768, 32_767).toShort()
    }

    /** Frequency in Hz of a pitch that keeps gliding, for [hum]. */
    private fun glide(time: Double) = 200.0 + 40 * sin(4 * PI * time)

    /** Two seconds of a pitched sound, with the frequency in Hz and the loudness (0 to 1) given by the time in seconds. */
    private fun hum(frequency: (Double) -> Double, loudness: (Double) -> Double): ShortArray {
        var phase = 0.0
        return ShortArray(2 * RATE) {
            val time = it / RATE.toDouble()
            phase += 2 * PI * frequency(time) / RATE
            (8_000 * loudness(time) * (sin(phase) + 0.5 * sin(2 * phase))).toInt().toShort()
        }
    }

    private fun tone() = ShortArray(2 * RATE) { (8_000 * sin(2 * PI * 440 * it / RATE)).toInt().toShort() }

    private companion object {
        const val RATE = 16_000
        const val VOICE_AT_US = 900_000L
        const val WAV_HEADER_SIZE = 44
    }
}
