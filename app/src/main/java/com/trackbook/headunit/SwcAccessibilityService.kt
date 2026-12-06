package com.trackbook.headunit

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

class SwcAccessibilityService : AccessibilityService() {

    companion object {
        const val ACTION_SWC_KEY_CAPTURED = "com.trackbook.headunit.ACTION_SWC_KEY_CAPTURED"
        const val EXTRA_KEY_CODE = "extra_key_code"
        const val EXTRA_KEY_SOURCE = "extra_key_source"

        @Volatile
        var isRallyTimerForeground: Boolean = false

        @Volatile
        var isSwcInterceptionEnabled: Boolean = true

        @Volatile
        var isLearningModeActive: Boolean = false
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Key events are delivered via onKeyEvent
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (!isRallyTimerForeground || !isSwcInterceptionEnabled) {
            return super.onKeyEvent(event)
        }
        val code = event.keyCode
        val isSwcCandidate = code == KeyEvent.KEYCODE_VOLUME_UP ||
            code == KeyEvent.KEYCODE_VOLUME_DOWN ||
            code == KeyEvent.KEYCODE_MEDIA_NEXT ||
            code == KeyEvent.KEYCODE_MEDIA_PREVIOUS ||
            code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
            code == KeyEvent.KEYCODE_HEADSETHOOK ||
            code == KeyEvent.KEYCODE_MUTE ||
            isLearningModeActive

        if (isSwcCandidate) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val broadcast = Intent(ACTION_SWC_KEY_CAPTURED).apply {
                    setPackage(packageName)
                    putExtra(EXTRA_KEY_CODE, code)
                    putExtra(EXTRA_KEY_SOURCE, "AccessibilityService")
                }
                sendBroadcast(broadcast)
            }
            return true
        }
        return super.onKeyEvent(event)
    }
}
