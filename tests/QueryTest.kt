import app.mapscoordinator.Query

// Same rule as Search.run: every word must be inside the index line. The first try with a hit wins.
fun find(q: String, index: List<String>): List<String> {
    for (words in Query.tries(q)) {
        val hits = index.filter { line -> words.isNotEmpty() && words.all { line.lowercase().contains(it) } }
        if (hits.isNotEmpty()) return hits
    }
    return emptyList()
}

fun main() {
    val index = listOf("100 North Main Street, Phoenix", "250 West Camelback Road", "77 Oak Court, Mesa", "Desert Coffee", "Main Street", "1600 Pennsylvania Avenue Northwest, Washington")
    val cases = listOf(
        "100 Main Street, Phoenix, AZ 85001" to "100 North Main Street, Phoenix",
        "100 N Main St, Phoenix AZ" to "100 North Main Street, Phoenix",
        "250 W Camelback Rd, Phoenix, AZ 85013" to "250 West Camelback Road",
        "250 west camelback road phoenix az 85013" to "250 West Camelback Road",
        "1600 Pennsylvania Ave NW, Washington, DC 20500" to "1600 Pennsylvania Avenue Northwest, Washington",
        "77 Oak Ct" to "77 Oak Court, Mesa",
        "Desert Coffee" to "Desert Coffee",
        "coffee, phoenix" to "Desert Coffee",
        "main street" to "100 North Main Street, Phoenix",
    )
    var bad = 0
    for ((q, want) in cases) {
        val got = find(q, index)
        val ok = want in got
        if (!ok) bad++
        println((if (ok) "PASS " else "FAIL ") + q + " -> " + got)
    }
    val none = find("999 Nowhere Blvd, Tempe", index)
    if (none.isNotEmpty()) bad++
    println((if (none.isEmpty()) "PASS " else "FAIL ") + "no false match -> " + none)
    println("failures: $bad")
    if (bad > 0) kotlin.system.exitProcess(1)
}
