package com.adityaapte.virtualcockpit

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The aircraft the user is flying in (ICAO type designator such as A20N, B77W, AT76, C172). Picks the
 * 3D model in the spot view and the Brief. Set per saved flight on PLAN; the selected flight's type is
 * mirrored here (ui_prefs "ac_type"). Unknown = generic narrowbody. Replaces the type the removed
 * flight tracker used to supply.
 */
object AircraftType {
    private const val KEY = "ac_type"
    private val _code = MutableStateFlow<String?>(null)
    val code: StateFlow<String?> = _code
    private var loaded = false

    /** Representative type per 3D model class, offered as chips on PLAN. */
    val CHOICES = listOf(
        "A20N" to "A320 / 737", "A359" to "A350 / 787 / 777", "B748" to "747 / A380", "E190" to "E-Jet / CRJ",
        "AT76" to "ATR / Q400", "C25B" to "Bizjet", "C172" to "Cessna 172",
    )

    fun get(ctx: Context): String? {
        if (!loaded) { loaded = true; _code.value = prefs(ctx).getString(KEY, null) }
        return _code.value
    }

    fun set(ctx: Context, type: String?) {
        loaded = true
        val t = type?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
        _code.value = t
        prefs(ctx).edit().putString(KEY, t).apply()
    }

    /** Short label for HUDs: the class name, or GENERIC when no type is set. */
    fun label(ctx: Context): String = get(ctx)?.let { SpotView.shapeFor(it).label.uppercase() } ?: "GENERIC"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
}
