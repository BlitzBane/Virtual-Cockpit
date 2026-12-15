package com.adityaapte.virtualcockpit

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Which app shell runs: the flight-proven 205 layout (default) or GLASS DECK (Settings › Interface).
 * Both share the same data, panes and route; switching takes effect at once.
 */
object UiShell {
    private const val KEY = "glass_deck"
    private val _glassDeck = MutableStateFlow(false)
    val glassDeck: StateFlow<Boolean> = _glassDeck

    fun load(ctx: Context) { _glassDeck.value = prefs(ctx).getBoolean(KEY, false) }

    fun setGlassDeck(ctx: Context, on: Boolean) {
        _glassDeck.value = on
        prefs(ctx).edit().putBoolean(KEY, on).apply()
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
}
