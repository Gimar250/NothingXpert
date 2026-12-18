package com.nothingxpert.ui

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import java.util.Random
import java.util.WeakHashMap

/**
 * Applies a "glitch" effect to a TextView by randomly replacing characters
 * with symbols from a glitch alphabet, then restoring them.
 */
object GlitchEffect {
    private val GLITCH_CHARS = "!@#$%^&*()_+-=[]{}|;':,.<>/?`~"
    private val random = Random()
    private val handler = Handler(Looper.getMainLooper())

    // Pending glitch per view, with the text to restore: a second apply() must not
    // capture the glitched text as "original".
    private val running = WeakHashMap<TextView, Pair<Runnable, String>>()

    fun apply(textView: TextView, duration: Long = 600) {
        running.remove(textView)?.let { (pending, original) ->
            handler.removeCallbacks(pending)
            textView.text = original
        }

        val originalText = textView.text.toString()
        val length = originalText.length
        if (length == 0) return

        val steps = 15
        val stepDuration = duration / steps

        val runnable = object : Runnable {
            var step = 0

            override fun run() {
                if (!textView.isAttachedToWindow) {
                    running.remove(textView)
                    return
                }
                if (step >= steps) {
                    textView.text = originalText
                    textView.setTextColor(textView.textColors) // Restore original colors if changed
                    running.remove(textView)
                    return
                }

                val sb = StringBuilder()
                for (i in 0 until length) {
                    if (random.nextBoolean()) {
                        // 50% chance to glitch a character
                        sb.append(GLITCH_CHARS[random.nextInt(GLITCH_CHARS.length)])
                    } else {
                        sb.append(originalText[i])
                    }
                }
                textView.text = sb.toString()

                step++
                handler.postDelayed(this, stepDuration)
            }
        }
        running[textView] = runnable to originalText
        handler.post(runnable)
    }
}
