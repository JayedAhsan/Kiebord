package com.codepotro.borno.feature.ime.action

import com.codepotro.borno.common.model.KeyboardLayoutDef
import com.codepotro.borno.data.layout.PredefinedLayouts

/**
 * Resolves the active alpha layout list and swipe target for spacebar layout switching,
 * ensuring symbol and number layouts never pollute the enabled layout list.
 */
object SpacebarLayoutSwipeHelper {

    fun resolveActiveAlphaLayoutId(
        layout: KeyboardLayoutDef,
        primaryAlphaLayout: KeyboardLayoutDef
    ): String {
        return if (layout.isSymbolsLayout() || PredefinedLayouts.isNumberLayout(layout.id)) {
            primaryAlphaLayout.id
        } else {
            layout.id
        }
    }

    fun resolveEffectiveLayoutList(
        enabledLayoutIds: List<String>,
        activeAlphaLayoutId: String
    ): List<String> {
        val list = enabledLayoutIds.ifEmpty { listOf(activeAlphaLayoutId) }
        return if (list.contains(activeAlphaLayoutId)) list else list + activeAlphaLayoutId
    }

    fun resolveCurrentIndex(
        effectiveLayoutList: List<String>,
        activeAlphaLayoutId: String
    ): Int {
        return effectiveLayoutList.indexOf(activeAlphaLayoutId).coerceAtLeast(0)
    }

    fun resolveTargetIndex(
        layoutCount: Int,
        currentIndex: Int,
        deltaX: Float,
        commitThresholdPx: Float
    ): Int {
        if (layoutCount <= 1) return currentIndex.coerceAtLeast(0)
        return when {
            deltaX >= commitThresholdPx -> (currentIndex + 1) % layoutCount
            deltaX <= -commitThresholdPx -> (currentIndex - 1 + layoutCount) % layoutCount
            else -> currentIndex
        }
    }

    fun resolveSwipeTargetLayoutId(
        effectiveLayoutList: List<String>,
        activeAlphaLayoutId: String,
        deltaX: Float,
        commitThresholdPx: Float
    ): String? {
        val n = effectiveLayoutList.size
        if (n <= 1) return null
        val currentIndex = resolveCurrentIndex(effectiveLayoutList, activeAlphaLayoutId)
        val targetIndex = resolveTargetIndex(n, currentIndex, deltaX, commitThresholdPx)
        val targetId = effectiveLayoutList.getOrNull(targetIndex) ?: return null
        return if (targetId != activeAlphaLayoutId) targetId else null
    }
}

/**
 * Tracks whether the user has typed at least one non-whitespace number or symbol during
 * the current symbol-page session so pressing Space returns to the normal alpha layout.
 */
class SymbolModeAutoReturnState {

    var typedCount: Int = 0
        private set

    fun onEnterSymbolsMode() {
        typedCount = 0
    }

    fun onExitSymbolsMode() {
        typedCount = 0
    }

    fun reset() {
        typedCount = 0
    }

    fun onCharacterTyped(isInSymbolsPage: Boolean, committedText: String) {
        if (!isInSymbolsPage) return
        if (committedText.isNotEmpty() && !committedText.all { it.isWhitespace() }) {
            typedCount++
        }
    }

    fun onDelete(isInSymbolsPage: Boolean) {
        if (!isInSymbolsPage) return
        if (typedCount > 0) {
            typedCount--
        }
    }

    fun onBulkDelete() {
        typedCount = 0
    }

    fun shouldReturnToAlphaOnSpace(isInSymbolsPage: Boolean): Boolean {
        return isInSymbolsPage && typedCount > 0
    }
}
