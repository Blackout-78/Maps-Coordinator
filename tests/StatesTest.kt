import app.mapscoordinator.States

fun main() {
    val cases = mapOf(
        "arizona-latest.osm.pbf" to "Arizona", "new-mexico-latest.osm.pbf" to "New Mexico",
        "west-virginia-latest.osm.pbf" to "West Virginia", "virginia-latest.osm.pbf" to "Virginia",
        "Utah.osm (1).pbf" to "Utah", "my-area.osm.pbf" to null)
    var bad = 0
    for ((f, want) in cases) if (States.of(f) != want) { bad++; println("FAIL $f -> ${States.of(f)}") }
    if (States.ALL.size != 51 || States.ALL.toSet().size != 51) { bad++; println("FAIL count ${States.ALL.size}") }
    println("failures: $bad")
    if (bad > 0) kotlin.system.exitProcess(1)
}
