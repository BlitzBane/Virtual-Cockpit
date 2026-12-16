package com.adityaapte.virtualcockpit.navmath

import java.time.LocalDate

/**
 * IATA Bar Coded Boarding Pass (BCBP, Resolution 792), the text inside the PDF417 / Aztec / QR code
 * on a boarding pass. Only the mandatory fields are read; everything stays on the phone.
 */
data class BoardingPassLeg(
    val pnr: String,
    val fromIata: String,
    val toIata: String,
    val carrier: String,
    val flightNumber: String,     // without leading zeros, e.g. "6E 2051" uses carrier + number
    val dayOfYear: Int?,
    val date: LocalDate?,
    val cabin: String,
    val seat: String?,            // e.g. "12A", null for "INF" / blank
    val sequence: String,
) {
    val flight: String get() = "${carrier.trim()} ${flightNumber}"
    /** A or the highest letter of a narrow-body row are windows; we only know A and F/K for sure. */
    val seatLetter: Char? get() = seat?.lastOrNull()?.takeIf { it.isLetter() }
}

data class BoardingPass(val passenger: String, val legs: List<BoardingPassLeg>)

object BoardingPassParser {
    /**
     * Parses BCBP text. [today] resolves the year (the code carries only the day of year): the
     * date chosen is the first one on or after 30 days before today. Returns null if it is not BCBP.
     */
    fun parse(raw: String, today: LocalDate = LocalDate.now()): BoardingPass? {
        val s = raw.trimEnd('\n', '\r')
        if (s.length < 58 || s[0] != 'M') return null
        val legCount = s[1].digitToIntOrNull()?.takeIf { it in 1..4 } ?: return null
        val name = s.substring(2, 22).trim().replace('/', ' ').replace(Regex("\\s+"), " ")
        val legs = ArrayList<BoardingPassLeg>()
        var pos = 23 // after the e-ticket indicator
        for (i in 0 until legCount) {
            if (pos + 35 > s.length) break
            val leg = s.substring(pos, pos + 35)
            val pnr = leg.substring(0, 7).trim()
            val from = leg.substring(7, 10).trim()
            val to = leg.substring(10, 13).trim()
            val carrier = leg.substring(13, 16).trim()
            val flightNo = leg.substring(16, 21).trim().trimStart('0').ifEmpty { "0" }
            val doy = leg.substring(21, 24).trim().toIntOrNull()?.takeIf { it in 1..366 }
            val cabin = leg.substring(24, 25)
            val seatRaw = leg.substring(25, 29).trim().trimStart('0')
            val seat = seatRaw.takeIf { it.isNotEmpty() && it.any(Char::isDigit) && it.last().isLetter() }
            val seq = leg.substring(29, 34).trim().trimStart('0')
            if (!from.matches(Regex("[A-Z]{3}")) || !to.matches(Regex("[A-Z]{3}"))) return if (legs.isEmpty()) null else BoardingPass(name, legs)
            legs += BoardingPassLeg(pnr, from, to, carrier, flightNo, doy, doy?.let { resolveDate(it, today) }, cabin, seat, seq)
            // Variable-size conditional section follows: two hex digits give its length.
            val varLen = s.substring(pos + 35, (pos + 37).coerceAtMost(s.length)).toIntOrNull(16) ?: 0
            pos += 37 + varLen
        }
        return if (legs.isEmpty()) null else BoardingPass(name, legs)
    }

    fun resolveDate(dayOfYear: Int, today: LocalDate): LocalDate? {
        val earliest = today.minusDays(30)
        for (y in earliest.year..earliest.year + 1) {
            val d = runCatching { LocalDate.ofYearDay(y, dayOfYear) }.getOrNull() ?: continue
            if (!d.isBefore(earliest)) return d
        }
        return null
    }
}
