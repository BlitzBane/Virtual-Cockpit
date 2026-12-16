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

    /** The two aircraft the 3D view draws (Aditya 16 Dec: only the A320 and the 737). */
    val CHOICES = listOf("A20N" to "A320", "B738" to "737")

    /** The chip a type code belongs to: B73x is the 737, everything else the A320. */
    fun family(type: String?): String? = type?.let { if (com.adityaapte.virtualcockpit.navmath.GearRig.is737(it)) "B738" else "A20N" }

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
    fun label(ctx: Context): String = get(ctx)?.let { t -> CHOICES.first { it.first == family(t) }.second } ?: "GENERIC"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
}
