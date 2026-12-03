package com.ulix.noxorbis

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.*
import java.util.zip.GZIPInputStream
import kotlin.math.*

interface SkyHttp { fun bytes(url: String): ByteArray }
class HttpsSkyHttp : SkyHttp {
    override fun bytes(url: String): ByteArray {
        require(url.startsWith("https://"))
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout=12000; connection.readTimeout=15000
        connection.setRequestProperty("User-Agent","NoxOrbis-Android/0.1 (ulix.app)")
        try {
            check(connection.responseCode in 200..299) { "Service unavailable (${connection.responseCode})" }
            return connection.inputStream.use { stream ->
                val data=stream.readNBytesLimited(4*1024*1024)
                data
            }
        } finally { connection.disconnect() }
    }
}
private fun java.io.InputStream.readNBytesLimited(limit: Int): ByteArray {
    val output=java.io.ByteArrayOutputStream(); val buffer=ByteArray(8192)
    while (true) { if (Thread.currentThread().isInterrupted) throw InterruptedException(); val count=read(buffer); if (count<0) break; check(output.size()+count<=limit) { "Response too large" }; output.write(buffer,0,count) }
    return output.toByteArray()
}

data class DarkSite(val place: Place, val ratio: Double, val distanceKm: Double, val bearing: Double)
class SkyServices(private val cache: File, private val http: SkyHttp = HttpsSkyHttp()) {
    private val tiles = object : LinkedHashMap<Pair<Int,Int>,DoubleArray>(8,0.75f,true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<Int,Int>,DoubleArray>?) = size>8
    }
    private fun json(url: String) = JSONObject(http.bytes(url).toString(Charsets.UTF_8))
    fun search(query: String): List<Place> {
        val results=json("https://geocoding-api.open-meteo.com/v1/search?name=${encode(query)}&count=10&language=en&format=json").optJSONArray("results") ?: return emptyList()
        return (0 until results.length()).mapNotNull { i ->
            val o=results.getJSONObject(i)
            runCatching { Place(listOf(o.getString("name"),o.optString("admin1"),o.optString("country")).filter { it.isNotBlank() }.distinct().joinToString(", "),
                o.getDouble("latitude"),o.getDouble("longitude"),o.getString("timezone")) }.getOrNull()
        }
    }
    /** Only obtains the timezone when the user explicitly selects a coordinate location. */
    fun coordinatePlace(lat: Double, lon: Double): Place {
        val zone=json("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&timezone=auto&forecast_days=1").getString("timezone")
        return Place("Selected coordinates",lat,lon,zone)
    }
    fun forecast(night: Night): Forecast? {
        val today=LocalDate.now(night.place.zoneId)
        if (night.date<today || night.date>today.plusDays(7)) return null
        val start=night.samples.first().at.atZone(ZoneOffset.UTC).toLocalDate()
        val end=night.samples.last().at.plusSeconds(3600).atZone(ZoneOffset.UTC).toLocalDate()
        val file=File(cache,"weather_${night.place.latitude}_${night.place.longitude}_${night.date}.json")
        val url="https://api.open-meteo.com/v1/forecast?latitude=${night.place.latitude}&longitude=${night.place.longitude}&hourly=cloud_cover&start_date=$start&end_date=$end&timeformat=unixtime&timezone=GMT"
        val data=if (file.isFile && System.currentTimeMillis()-file.lastModified()<3600000) file.readText() else {
            http.bytes(url).toString(Charsets.UTF_8).also { cache.mkdirs(); file.writeText(it) }
        }
        val o=JSONObject(data).getJSONObject("hourly"); val ts=o.getJSONArray("time"); val cs=o.getJSONArray("cloud_cover")
        val all=(0 until ts.length())
        // Reject unknown hours inside the requested interval instead of interpolating across them.
        if (all.any { i -> val at=Instant.ofEpochSecond(ts.getLong(i)); at>=night.samples.first().at.minusSeconds(3600) && at<=night.samples.last().at.plusSeconds(3600) && cs.isNull(i) }) return null
        val known=all.filter { !cs.isNull(it) }
        if (known.isEmpty()) return null
        return Forecast(known.map { Instant.ofEpochSecond(ts.getLong(it)) },known.map { cs.getDouble(it)/100 }).takeIf { it.covers(night) }
    }
    fun brightness(lat: Double, lon: Double): Double {
        val pos=Atlas.position(lat,lon) ?: error("The atlas covers 65°S to 75°N.")
        return tile(pos.x,pos.y)[pos.row*600+pos.column]
    }
    private fun tile(x: Int,y: Int): DoubleArray {
        return tiles.getOrPut(x to y) {
            cache.mkdirs(); val file=File(cache,"atlas_2025_${x}_$y.gz")
            val bytes=if (file.isFile) file.readBytes() else http.bytes("https://djlorenz.github.io/astronomy/binary_tiles/2025/binary_tile_${x}_$y.dat.gz").also { file.writeBytes(it) }
            try { GZIPInputStream(bytes.inputStream()).use { Atlas.decode(it.readNBytesLimited(360002)) } }
            catch (e: Exception) { file.delete(); throw e }
        }
    }
    fun darker(home: Place, radiusKm: Double, homeRatio: Double): DarkSite? {
        require(radiusKm>0 && radiusKm<=161)
        val reachLat=radiusKm/111.2; val reachLon=min(180.0,reachLat/max(0.05,cos(rad(home.latitude))))
        val south=max(0,floor((home.latitude-reachLat+65)*120).toInt())
        val north=min(3359,ceil((home.latitude+reachLat+65)*120).toInt())
        val west=floor((home.longitude-reachLon+180)*120).toInt(); val east=ceil((home.longitude+reachLon+180)*120).toInt()
        val candidates=mutableMapOf<Int,DarkSite>()
        for (row in south..north) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val lat=-65+(row+0.5)/120
            for (column in west..east) {
                val lon=-180+(column.mod(43200)+0.5)/120
                val (distance,bearing)=Atlas.distanceBearing(home.latitude,home.longitude,lat,lon)
                if (distance>radiusKm || distance<0.1) continue
                val ratio=brightness(lat,lon)
                if (VisibilityModel.magnitude(ratio)-VisibilityModel.magnitude(homeRatio)<0.3) continue
                val sector=(bearing/22.5).toInt()*2+min(1,(distance/radiusKm*2).toInt())
                if (ratio<(candidates[sector]?.ratio ?: Double.POSITIVE_INFINITY))
                    candidates[sector]=DarkSite(Place("Darker area · ${compass(bearing)}",lat,lon,home.zone),ratio,distance,bearing)
            }
        }
        if (candidates.isEmpty()) return null
        val choices=candidates.values.toList(); val lats=mutableListOf<Double>(); val lons=mutableListOf<Double>()
        choices.forEach { c ->
            val lat=c.place.latitude; val lon=c.place.longitude
            lats+=listOf(lat,lat+3/111.2,lat); lons+=listOf(lon,lon,lon+3/111.2/max(0.05,cos(rad(lat))))
        }
        val heights=json("https://api.open-meteo.com/v1/elevation?latitude=${lats.joinToString(",")}&longitude=${lons.joinToString(",")}").getJSONArray("elevation")
        check(heights.length()==lats.size && (0 until heights.length()).none { heights.isNull(it) }) { "Elevation data unavailable" }
        val land=choices.filterIndexed { i,_ -> !(heights.getDouble(i*3)==heights.getDouble(i*3+1) && heights.getDouble(i*3)==heights.getDouble(i*3+2)) }
        val darkest=land.maxOfOrNull { VisibilityModel.magnitude(it.ratio) } ?: return null
        val best=land.filter { darkest-VisibilityModel.magnitude(it.ratio)<=0.15 }.minBy { it.distanceKm }
        // A comparison can cross a timezone boundary. Never silently reuse home's zone.
        val place=coordinatePlace(best.place.latitude,best.place.longitude).copy(name=best.place.name)
        return best.copy(place=place)
    }
}
object Atlas {
    data class Position(val x: Int,val y: Int,val row: Int,val column: Int)
    fun position(lat: Double,lon: Double): Position? {
        require(lat.isFinite() && lon.isFinite())
        if (lat < -65 || lat>=75) return null
        val east=((lon+180)%360+360)%360; val north=lat+65
        val x=floor(east/5).toInt()+1; val y=floor(north/5).toInt()+1
        return Position(x,y,((north-5*(y-1))*120).toInt().coerceIn(0,599),((east-5*(x-1))*120).toInt().coerceIn(0,599))
    }
    fun decode(raw: ByteArray): DoubleArray {
        require(raw.size==360001) { "Invalid atlas tile size" }
        val values=DoubleArray(360000); var firstColumn=0
        for (row in 0 until 600) {
            firstColumn += if (row==0) 128*raw[0].toInt()+raw[1].toInt() else raw[1+row*600].toInt()
            var current=firstColumn
            for (column in 0 until 600) {
                if (column>0) current+=raw[1+row*600+column].toInt()
                values[row*600+column]=(5.0/195)*(exp(0.0195*current)-1)
                require(values[row*600+column].isFinite() && values[row*600+column]>=0) { "Invalid atlas value" }
            }
        }
        return values
    }
    fun distanceBearing(lat1: Double,lon1: Double,lat2: Double,lon2: Double): Pair<Double,Double> {
        val a=rad(lat1); val b=rad(lat2); val d=rad(lon2-lon1)
        val h=sin((b-a)/2).pow(2)+cos(a)*cos(b)*sin(d/2).pow(2)
        val distance=2*6371*asin(sqrt(h.coerceIn(0.0,1.0)))
        val bearing=(Math.toDegrees(atan2(sin(d)*cos(b),cos(a)*sin(b)-sin(a)*cos(b)*cos(d)))+360)%360
        return distance to bearing
    }
}
