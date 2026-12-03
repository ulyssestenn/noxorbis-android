package com.ulix.noxorbis

import org.json.JSONObject
import java.net.URLEncoder

/** Catalog values remain distinct from sourced visual estimates. */
data class Target(
    val id: String, val name: String = "", val kind: String,
    val constellation: String = "", val ra: Double = 0.0, val dec: Double = 0.0,
    val magnitude: Double? = null, val estimate: Double? = null,
    val major: Double? = null, val minor: Double? = null,
    val note: String = "", val source: String = ""
) {
    val title get() = if (name.isBlank()) id else "$id · $name"
    val observingMagnitude get() = estimate ?: magnitude
    val solar get() = kind == "Planet" || kind == "Moon"
    val minimumAltitude get() = if (solar) 5.0 else if (kind == "Star") 0.0 else 10.0
}

data class Catalog(val targets: List<Target>, val stars: List<Target>, val lines: List<Pair<Int, Int>>,
                   val wiki: Map<String, String>, val descriptions: JSONObject) {
    fun link(target: Target): String {
        val title = wiki[target.id]
        return if (title != null) "https://en.wikipedia.org/wiki/" + encode(title.replace(' ', '_'))
        else "https://simbad.cfa.harvard.edu/simbad/sim-id?Ident=" + encode(target.id)
    }
    fun appearance(target: Target, equipment: Equipment): String = descriptions
        .optJSONObject(if (target.kind == "Star") "Star" else target.id)?.optString(equipment.key)
        ?: "A faint, pale glow. Dark adaptation and a darker sky help reveal its outline."
    companion object {
        fun read(read: (String) -> String): Catalog {
            val names = JSONObject(read("constellations.json"))
            val objects = JSONObject(read("deepsky.json")).getJSONArray("objects")
            val targets = (0 until objects.length()).map { i ->
                val o = objects.getJSONObject(i); val size = o.optJSONArray("size_arcmin")
                val major = size?.let { if (it.isNull(0)) null else it.getDouble(0) }
                Target(o.getString("id"), o.optString("name").takeUnless { it == "null" } ?: "",
                    o.getString("type"), names.optString(o.getString("constellation"), o.getString("constellation")),
                    o.getDouble("ra_hours"), o.getDouble("dec_degrees"), o.number("magnitude"),
                    o.number("magnitude_estimate"), major,
                    size?.let { if (it.isNull(1)) major else it.getDouble(1) },
                    o.optString("observing_note"), o.optString("observing_source"))
            }
            val sky = JSONObject(read("stars.json")); val a = sky.getJSONArray("stars")
            val stars = (0 until a.length()).map { i ->
                val s = a.getJSONArray(i)
                Target("HIP${s.getInt(0)}", s.getString(4), "Star", ra = s.getDouble(1),
                    dec = s.getDouble(2), magnitude = s.getDouble(3))
            }
            val l = sky.getJSONArray("lines")
            val links = JSONObject(read("object_links.json")).getJSONObject("wiki_titles")
            return Catalog(targets, stars, (0 until l.length()).map { l.getJSONArray(it).let { a -> a.getInt(0) to a.getInt(1) } },
                links.keys().asSequence().associateWith { links.getString(it) }, JSONObject(read("appearance.json")))
        }
    }
}
fun JSONObject.number(key: String): Double? = if (isNull(key) || !has(key)) null else getDouble(key)
fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
