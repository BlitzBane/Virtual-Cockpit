package com.adityaapte.virtualcockpit.navmath

/**
 * Flight number -> route lookup over the Virtual Radar Server standing data
 * (CC0, crowd-sourced, no dates or schedules). Records are "CALLSIGN,AAAA-BBBB[-CCCC]".
 * Results are suggestions: the user confirms them against the ticket.
 */
object FlightNumbers {
    data class Parsed(val code: String, val number: String)

    private val split = Regex("^([A-Z]{2,3}|[A-Z][0-9]|[0-9][A-Z])(\\d[A-Z0-9]*)$")
    private val validNumber = Regex("^(\\d{1,4}|\\d{1,3}[A-Z]|\\d{1,2}[A-Z]{2})$")

    /** "6E 2098", "6e2098", "IGO02098" -> code + normalised number (VRS rules), or null. */
    fun parse(input: String): Parsed? {
        val s = input.uppercase().filter { it.isLetterOrDigit() }
        val m = split.find(s) ?: return null
        val code = m.groupValues[1]
        var num = m.groupValues[2].trimStart('0')
        if (num.isEmpty() || num.first().isLetter()) num = "0$num"
        if (!validNumber.matches(num)) return null
        return Parsed(code, num)
    }

    /** Callsigns to look up: a 3-letter ICAO code as is; an IATA code via the airline table. */
    fun callsigns(p: Parsed, icaoForIata: (String) -> List<String>): List<String> {
        val codes = if (p.code.length == 3 && p.code.all { it.isLetter() }) listOf(p.code)
                    else icaoForIata(p.code).ifEmpty { listOf(p.code) }
        return codes.map { it + p.number }.distinct()
    }

    /** Scan sorted "CALLSIGN,ROUTE" lines; stops once every wanted callsign is passed. */
    fun lookup(lines: Sequence<String>, wanted: Collection<String>): Map<String, List<String>> {
        if (wanted.isEmpty()) return emptyMap()
        val left = wanted.toSortedSet()
        val out = LinkedHashMap<String, List<String>>()
        for (line in lines) {
            val comma = line.indexOf(',')
            if (comma <= 0) continue
            val cs = line.substring(0, comma)
            while (left.isNotEmpty() && left.first() < cs) left.remove(left.first())
            if (left.isEmpty()) break
            if (cs == left.first()) {
                out[cs] = line.substring(comma + 1).split('-').map { it.trim() }.filter { it.isNotEmpty() }
                left.remove(cs)
                if (left.isEmpty()) break
            }
        }
        return out
    }

    /** Legs of a multi-stop route, in flown order: A-B-C -> (A,B), (B,C). */
    fun legs(airports: List<String>): List<Pair<String, String>> = airports.zipWithNext()
}
