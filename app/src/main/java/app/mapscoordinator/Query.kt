package app.mapscoordinator

/** Turns typed search text into word lists to try, in order. Pure Kotlin, no Android. */
object Query {
    private val LONG = mapOf(
        "rd" to "road", "blvd" to "boulevard", "ln" to "lane", "ct" to "court", "cir" to "circle",
        "pkwy" to "parkway", "hwy" to "highway", "ter" to "terrace", "trl" to "trail",
        "nw" to "northwest", "ne" to "northeast", "sw" to "southwest", "se" to "southeast"
    )
    private val STATES = ("al ak az ar ca co ct de dc fl ga hi id il in ia ks ky la me md ma mi mn ms mo mt ne nv nh nj nm ny " +
        "nc nd oh ok or pa ri sc sd tn tx ut vt va wa wv wi wy").split(' ').toSet()
    private val ZIP = Regex("\\d{5}(-\\d{4})?")

    private fun words(s: String) = s.split(Regex("\\s+")).filter { it.isNotEmpty() }

    fun tries(query: String): List<List<String>> {
        val parts = query.trim().lowercase().split(',').map { words(it) }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return emptyList()
        var all = parts.flatten()
        // "... AZ 85001": the ZIP code and state are not in the search index
        var hadZip = false
        if (all.size > 1 && ZIP.matches(all.last())) { all = all.dropLast(1); hadZip = true }
        if (all.size > 2 && all.last() in STATES && (hadZip || parts.size > 1 || all[0][0].isDigit())) {
            // "77 oak ct" ends in a street word, not a state
            if (!(all.last() == "ct" && !hadZip && parts.size == 1)) all = all.dropLast(1)
        }
        val base = arrayListOf(all)
        if (parts.size > 1) base.add(parts[0])
        // a house number was typed without commas: the city may be missing from the map data
        if (parts.size == 1 && all[0][0].isDigit()) {
            if (all.size > 3) base.add(all.dropLast(1))
            if (all.size > 4) base.add(all.dropLast(2))
        }
        // then the same with short street and direction words written out
        return (base + base.map { l -> l.map { LONG[it] ?: it } }).distinct()
    }
}
