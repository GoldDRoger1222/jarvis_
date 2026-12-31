package com.example.jarvis

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import org.json.JSONArray
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.SpeakerModel
import kotlin.math.sqrt

/** Low-latency continuous local wake-word listener. Keep one instance alive while idle. */
class WakeEngine(
    private val model: Model,
    private val spk: SpeakerModel?,
    private val level: Int,
    private val onSegment: (String, Int) -> Unit,
    private val onInfo: (String) -> Unit
) {
    @Volatile private var run = false
    @Volatile private var recorder: AudioRecord? = null
    private var worker: Thread? = null

    @Synchronized fun start() {
        if (run) return
        run = true
        worker = Thread({ loop() }, "Jarvis-WakeEngine").apply { isDaemon = true; start() }
    }

    @Synchronized fun stop() {
        run = false
        // Interrupt a blocking AudioRecord.read so the worker can release native resources.
        try { recorder?.stop() } catch (_: Exception) {}
    }

    private fun grammar(): String = JSONArray(listOf(
        "jarvis", "[unk]", "jarvice", "jervis", "javis", "service", "travis", "harvest",
        "hello", "okay", "yes", "no", "hey", "the", "and", "you", "what", "why", "this",
        "that", "there", "have", "was", "are", "for", "with", "not", "but", "can", "just",
        "like", "now", "come", "go", "ask", "charge", "garage", "marvel", "mavis", "chess"
    )).toString()

    private fun loop() {
        val rate = 16000
        val chunk = 800 // 50 ms: quicker wake response than the old 100 ms frames.
        var ar: AudioRecord? = null
        var rec: Recognizer? = null
        var agc: AutomaticGainControl? = null
        var ns: NoiseSuppressor? = null
        try {
            val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) throw IllegalStateException("Unsupported microphone format")
            val a = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf * 2, chunk * 12))
            ar = a
            recorder = a
            if (a.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Microphone did not initialize")
            try {
                if (AutomaticGainControl.isAvailable()) {
                    agc = AutomaticGainControl.create(a.audioSessionId)?.also { it.enabled = true }
                }
            } catch (_: Exception) {}
            try {
                if (NoiseSuppressor.isAvailable()) {
                    ns = NoiseSuppressor.create(a.audioSessionId)?.also { it.enabled = true }
                }
            } catch (_: Exception) {}

            val r = Recognizer(model, rate.toFloat(), grammar())
            rec = r
            r.setWords(true)
            if (spk != null) r.setSpeakerModel(spk)
            a.startRecording()

            val buf = ShortArray(chunk)
            val pre = ArrayDeque<ShortArray>()
            var noise = 75f
            var warm = 0
            var inSpeech = false
            var quietFrames = 0
            var speechFrames = 0
            var gain = 1f
            var badReads = 0
            val sensitivity = when (level) { 0 -> 1.65f; 2 -> 2.25f; else -> 1.85f }
            val minimum = when (level) { 0 -> 65f; 2 -> 105f; else -> 80f }
            val maxGain = when (level) { 0 -> 7f; 2 -> 4f; else -> 5.5f }

            fun feed(src: ShortArray, len: Int, g: Float): Boolean {
                val out = ShortArray(len)
                for (i in 0 until len) {
                    val v = src[i].toFloat() * g
                    out[i] = v.coerceIn(-32768f, 32767f).toInt().toShort()
                }
                return r.acceptWaveForm(out, len)
            }

            while (run) {
                val n = a.read(buf, 0, chunk, AudioRecord.READ_BLOCKING)
                if (!run) break
                if (n <= 0) {
                    badReads++
                    if (badReads >= 30) throw IllegalStateException("Microphone read repeatedly failed ($n)")
                    continue
                }
                badReads = 0
                var sum = 0.0
                for (i in 0 until n) { val x = buf[i].toDouble(); sum += x * x }
                val rms = sqrt(sum / n).toFloat()
                if (warm < 12) {
                    noise = (noise * warm + rms) / (warm + 1)
                    warm++
                    pre.addLast(buf.copyOf(n))
                    if (pre.size > 6) pre.removeFirst()
                    continue
                }

                val threshold = maxOf(minimum, noise * sensitivity)
                val voiced = rms > threshold
                if (!inSpeech) {
                    if (voiced) {
                        inSpeech = true
                        quietFrames = 0
                        speechFrames = 1
                        gain = (3500f / maxOf(rms, 1f)).coerceIn(1f, maxGain)
                        while (pre.isNotEmpty()) {
                            val p = pre.removeFirst()
                            feed(p, p.size, gain)
                        }
                        if (feed(buf, n, gain)) {
                            onSegment(r.result, speechFrames * 50)
                            inSpeech = false
                        }
                    } else {
                        // Slow noise-floor tracking prevents a brief voice from raising the threshold.
                        noise = (noise * 0.985f + rms * 0.015f).coerceIn(35f, 1800f)
                        pre.addLast(buf.copyOf(n))
                        if (pre.size > 6) pre.removeFirst()
                    }
                } else {
                    val targetGain = (3500f / maxOf(rms, 1f)).coerceIn(1f, maxGain)
                    gain = gain * 0.8f + targetGain * 0.2f
                    val endpoint = feed(buf, n, gain)
                    speechFrames++
                    if (voiced) quietFrames = 0 else quietFrames++
                    if (endpoint || quietFrames >= 8 || speechFrames >= 50) {
                        val result = if (endpoint) r.result else r.finalResult
                        if (speechFrames >= 3) onSegment(result, speechFrames * 50)
                        inSpeech = false
                        quietFrames = 0
                        speechFrames = 0
                        pre.clear()
                    }
                }
            }
        } catch (e: Exception) {
            if (run) onInfo("Wake mic error: ${e.message ?: "unknown"}")
        } finally {
            run = false
            recorder = null
            try { ar?.stop() } catch (_: Exception) {}
            try { ar?.release() } catch (_: Exception) {}
            try { agc?.release() } catch (_: Exception) {}
            try { ns?.release() } catch (_: Exception) {}
            try { rec?.close() } catch (_: Exception) {}
        }
    }
}
