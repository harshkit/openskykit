package com.mobilerun.portal.agent

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Talk and listen without any popup. Blocking helpers are for the agent's worker thread. */
object Voice {
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    @Volatile var speakEnabled = true
    @Volatile private var speechDone: CountDownLatch? = null

    fun init(ctx: Context) {
        if (tts != null) return
        tts = TextToSpeech(ctx.applicationContext) {}.apply {
            setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { speechDone?.countDown() }
                @Deprecated("Deprecated in Java") override fun onError(id: String?) { speechDone?.countDown() }
            })
        }
    }

    @Volatile private var lastSaid = ""
    @Volatile private var lastSaidAt = 0L

    fun say(text: String) {
        if (!speakEnabled) return
        lastSaid = text; lastSaidAt = System.currentTimeMillis()
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "s")
    }

    fun stopSpeaking() { tts?.stop() }

    /** The mic picking up our own voice: most heard words were in what we just said. */
    private fun isEcho(heard: String): Boolean {
        if (System.currentTimeMillis() - lastSaidAt > 8000) return false
        val said = lastSaid.lowercase().split(Regex("\\W+")).filter { it.isNotEmpty() }.toSet()
        val words = heard.lowercase().split(Regex("\\W+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        return words.count { it in said } >= (words.size * 0.7)
    }

    // ---- Always-on listening for a whole session (barge-in) ----
    @Volatile private var continuous = false
    private var contRec: SpeechRecognizer? = null

    /** Keep the mic open until [stopContinuous]; every utterance (minus our own echo) goes to [onHeard]. */
    private var focus: android.media.AudioFocusRequest? = null

    /** Ask other apps (videos, music) to pause so the mic hears the user, not the video. */
    private fun grabAudio(app: Context) {
        val am = app.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        val req = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener { change ->
                // A video/Reel took the audio back — take it again so the mic hears the user.
                if (change < 0 && continuous) main.postDelayed({ if (continuous) grabAudio(app) }, 400)
            }
            .build()
        am.requestAudioFocus(req)
        focus = req
    }

    private fun releaseAudio(app: Context) {
        val am = app.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        focus?.let { am.abandonAudioFocusRequest(it) }
        focus = null
    }

    private var appCtx: Context? = null

    fun startContinuous(ctx: Context, onHeard: (String) -> Unit) {
        continuous = true
        val app = ctx.applicationContext
        appCtx = app
        grabAudio(app)
        main.post { listenOnce(app, onHeard) }
    }

    fun stopContinuous() {
        continuous = false
        appCtx?.let { releaseAudio(it) }
        main.post { contRec?.destroy(); contRec = null }
    }

    private fun listenOnce(app: Context, onHeard: (String) -> Unit) {
        if (!continuous) return
        contRec?.destroy()
        val r = if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(app))
            SpeechRecognizer.createOnDeviceSpeechRecognizer(app)
        else SpeechRecognizer.createSpeechRecognizer(app)
        contRec = r
        fun again(delay: Long) = main.postDelayed({ listenOnce(app, onHeard) }, delay)
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(b: Bundle?) {
                val s = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                if (!s.isNullOrEmpty() && !isEcho(s)) Thread { onHeard(s) }.start()
                again(100)
            }
            override fun onError(e: Int) {
                // Busy/permission errors back off; silence just restarts.
                again(if (e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) 1500 else 150)
            }
            override fun onPartialResults(b: Bundle?) {
                val s = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                // Barge-in: as soon as the user (not our echo) starts talking, stop speaking.
                if (!s.isNullOrBlank() && s.split(" ").size >= 2 && !isEcho(s)) stopSpeaking()
            }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(t: Int, b: Bundle?) {}
        })
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L))
    }

    /** Speak and block until finished (so the mic doesn't hear us). */
    fun sayAndWait(text: String) {
        if (!speakEnabled || tts == null) return
        val l = CountDownLatch(1); speechDone = l
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "w")
        l.await(4000L + text.length * 90L, TimeUnit.MILLISECONDS)
    }

    @Volatile private var active: SpeechRecognizer? = null

    fun cancelListening() = main.post { active?.destroy(); active = null }

    /** Listen once; returns what was said, or null on silence/error. Blocks up to [timeoutMs]. */
    fun listen(ctx: Context, timeoutMs: Long = 9000, onPartial: (String) -> Unit = {}): String? {
        val done = CountDownLatch(1)
        var heard: String? = null
        main.post {
            val app = ctx.applicationContext
            val r = if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(app))
                SpeechRecognizer.createOnDeviceSpeechRecognizer(app)
            else SpeechRecognizer.createSpeechRecognizer(app)
            active?.destroy(); active = r
            r.setRecognitionListener(object : RecognitionListener {
                override fun onResults(b: Bundle?) {
                    heard = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    done.countDown()
                }
                override fun onPartialResults(b: Bundle?) {
                    b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onPartial)
                }
                override fun onError(e: Int) { done.countDown() }
                override fun onReadyForSpeech(p: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(t: Int, b: Bundle?) {}
            })
            r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true))
        }
        done.await(timeoutMs, TimeUnit.MILLISECONDS)
        main.post { active?.destroy(); active = null }
        return heard?.trim()?.takeIf { it.isNotEmpty() }
    }

    // Yes must be the whole utterance ("yes", "send it"), so a "yes" inside a sentence from a video does not count.
    private val YES = Regex("""(?i)^\s*(yes|yeah|yes please|do it|send it|yes send it|go ahead|confirm|haan|haan ji)\s*[.!]?\s*$""")
    private val NO = Regex("""(?i)\b(no|nope|cancel|don'?t|stop|nahi|mat)\b""")

    /** true = yes, false = no, null = unclear */
    fun yesNo(s: String?): Boolean? = when {
        s == null -> null
        NO.containsMatchIn(s) -> false
        YES.matches(s) -> true
        else -> null
    }

    val STOP_WORDS = Regex("""(?i)^\s*(stop|exit|quit|that'?s all|that'?s it|thank you|thanks|bye|goodbye|nothing|no thanks|band karo|bas)\b""")
}
