package com.codepotro.borno.feature.ime.action

import android.os.SystemClock
import android.text.InputType
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.codepotro.borno.feature.ime.ui.emoji.EmojiSearchCatalog

/**
 * Shared direct-commit deletion helper for PIN, password, number-pad, and non-composing fields.
 */
object DirectDeleteHelper {

    fun sendVirtualKeyEvent(
        ic: InputConnection,
        keyCode: Int,
        metaState: Int = 0,
        eventTimeMs: Long = SystemClock.uptimeMillis()
    ): Boolean {
        val flags = KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
        val down = ic.sendKeyEvent(
            KeyEvent(
                eventTimeMs,
                eventTimeMs,
                KeyEvent.ACTION_DOWN,
                keyCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                flags
            )
        )
        val up = ic.sendKeyEvent(
            KeyEvent(
                eventTimeMs,
                eventTimeMs,
                KeyEvent.ACTION_UP,
                keyCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                flags
            )
        )
        return down || up
    }

    fun deleteBeforeCursor(
        ic: InputConnection,
        editorInfo: EditorInfo?,
        isPasswordField: Boolean,
        isNumberLayout: Boolean,
        isDirectCommit: Boolean,
        deleteLengthProvider: (CharSequence) -> Int = { EmojiSearchCatalog.getDeleteLengthBeforeCursor(it) },
        sendKeyCodeDel: (InputConnection) -> Boolean = { conn -> sendVirtualKeyEvent(conn, KeyEvent.KEYCODE_DEL) }
    ): Int {
        if (editorInfo?.inputType == InputType.TYPE_NULL) {
            sendKeyCodeDel(ic)
            return 1
        }

        val textBefore = try {
            ic.getTextBeforeCursor(16, 0)
        } catch (_: Exception) {
            null
        }
        val deleteLen = if (!textBefore.isNullOrEmpty()) deleteLengthProvider(textBefore) else 1

        if (isPasswordField || isNumberLayout || textBefore.isNullOrEmpty()) {
            val sent = sendKeyCodeDel(ic)
            if (!sent) {
                return if (ic.deleteSurroundingText(deleteLen, 0)) deleteLen else 0
            }
            return 1
        }

        ic.beginBatchEdit()
        val deleted = try {
            ic.deleteSurroundingText(deleteLen, 0)
        } finally {
            ic.endBatchEdit()
        }
        if (deleted) {
            return deleteLen
        }
        if (isDirectCommit) {
            sendKeyCodeDel(ic)
            return 1
        }
        return 0
    }
}
