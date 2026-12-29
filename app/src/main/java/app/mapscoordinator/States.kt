package app.mapscoordinator

/** Which state a map file holds, read from its name ("arizona-latest.osm.pbf"). Pure Kotlin. */
object States {
    /** Shown first, as approved; the rest follow. */
    private val FIRST = listOf("Arizona", "California", "Nevada", "New Mexico", "Utah")
    val ALL: List<String> = FIRST + ("Alabama,Alaska,Arkansas,Colorado,Connecticut,Delaware,District of Columbia,Florida,Georgia," +
        "Hawaii,Idaho,Illinois,Indiana,Iowa,Kansas,Kentucky,Louisiana,Maine,Maryland,Massachusetts,Michigan,Minnesota," +
        "Mississippi,Missouri,Montana,Nebraska,New Hampshire,New Jersey,New York,North Carolina,North Dakota,Ohio,Oklahoma," +
        "Oregon,Pennsylvania,Rhode Island,South Carolina,South Dakota,Tennessee,Texas,Vermont,Virginia,Washington," +
        "West Virginia,Wisconsin,Wyoming").split(',')

    private fun plain(s: String) = s.lowercase().filter { it.isLetter() }

    /** The longest state name inside the file name wins, so West Virginia is not read as Virginia. */
    fun of(fileName: String): String? {
        val n = plain(fileName)
        return ALL.filter { n.contains(plain(it)) }.maxByOrNull { it.length }
    }
}
