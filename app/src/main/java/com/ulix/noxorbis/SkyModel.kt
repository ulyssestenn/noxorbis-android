package com.ulix.noxorbis

import io.github.cosinekitty.astronomy.*
import java.time.*
import kotlin.math.*

const val STEP_SECONDS = 300L
const val NATURAL_SKY = 22.0

data class Place(val name: String, val latitude: Double, val longitude: Double, val zone: String) {
    init { require(latitude.isFinite() && longitude.isFinite() && latitude in -90.0..90.0 && longitude in -180.0..180.0); ZoneId.of(zone) }
    val zoneId get() = ZoneId.of(zone)
}
enum class Equipment(val key: String, val label: String, val aperture: Double) {
    EYE("eye", "Naked eye", 7.0), BINOCULARS("binoculars", "10×50 binoculars", 50.0), TELESCOPE("telescope", "150 mm telescope", 150.0)
}
data class Horizontal(val altitude: Double, val azimuth: Double)
data class SkyContext(val sun: Double, val moon: Horizontal, val illumination: Double)
data class Sample(val at: Instant, val context: SkyContext, val positions: List<Horizontal>)
data class Sighting(val target: Target, val score: Int, val margin: Double, val best: Int, val first: Int, val last: Int) {
    val rating get() = VisibilityModel.rating(margin)
}
data class Window(val first: Int, val last: Int, val best: Int, val targets: List<String>)
data class Night(val place: Place, val date: LocalDate, val targets: List<Target>, val samples: List<Sample>,
                 val phase: Double, val illumination: Double, val sunset: Instant?, val sunrise: Instant?,
                 val darkStart: Instant?, val darkEnd: Instant?, val darkness: String) {
    val phaseName get() = listOf("New Moon", "Waxing Crescent", "First Quarter", "Waxing Gibbous", "Full Moon", "Waning Gibbous", "Last Quarter", "Waning Crescent")[((phase + 22.5) / 45).toInt() % 8]
}
data class Forecast(val times: List<Instant>, val covers: List<Double>) {
    init { require(times.size == covers.size && times.isNotEmpty()); require(times.zipWithNext().all { (a,b) -> b > a }); require(covers.all { it.isFinite() && it in 0.0..1.0 }) }
    fun at(at: Instant): Double? {
        if (at < times.first() || at > times.last()) return null
        val exact = times.binarySearch(at)
        if (exact >= 0) return covers[exact]
        val end = -exact - 1; val start = end - 1
        val fraction = Duration.between(times[start], at).toMillis().toDouble() / Duration.between(times[start], times[end]).toMillis()
        return covers[start] + fraction * (covers[end] - covers[start])
    }
    fun covers(night: Night) = at(night.samples.first().at) != null && at(night.samples.last().at) != null
}
data class Plan(val night: Night, val ratio: Double, val brightnessSource: String, val forecast: Forecast?,
                val sightings: List<Sighting>, val window: Window?, val notices: List<String> = emptyList())
data class MapObject(val target: Target, val position: Horizontal, val margin: Double)
data class Frame(val at: Instant, val context: SkyContext, val objects: List<MapObject>, val stars: List<MapObject?>,
                 val cloud: Double?, val overcast: Boolean)

/** Scalar port of noxorbis/ranking.py. Shared by rankings, sessions and chart. */
object VisibilityModel {
    fun magnitude(ratio: Double) = NATURAL_SKY - 2.5 * log10(1.0 + ratio)
    fun ratio(magnitude: Double) = max(0.0, 10.0.pow(0.4 * (NATURAL_SKY - magnitude)) - 1.0)
    fun rating(margin: Double) = if (margin >= 2) "Easy" else if (margin >= 0.5) "Visible" else "Challenging"
    fun ratingRank(margin: Double) = if (margin >= 2) 2 else if (margin >= 0.5) 1 else 0
    fun nakedEyeLimit(magnitude: Double) = 7.93 - 5 * log10(10.0.pow(4.316 - magnitude / 5) + 1)
    fun interpolate(x: Double, xs: List<Double>, ys: List<Double>): Double {
        if (x <= xs.first()) return ys.first()
        if (x >= xs.last()) return ys.last()
        val i = (1 until xs.size).first { x <= xs[it] }
        return ys[i-1] + (ys[i]-ys[i-1]) * (x-xs[i-1])/(xs[i]-xs[i-1])
    }
    fun spread(size: Double): Double {
        val x = log10(max(size, 0.6))
        return if (size > 360) 4.26 + 5 * (x-log10(360.0)) else interpolate(x,
            listOf(0.6,3.6,9.7,18.0,55.0,121.0,360.0).map(::log10), listOf(0.0,0.25,0.54,0.86,1.56,2.4,4.26))
    }
    fun separation(a: Horizontal, b: Horizontal): Double = Math.toDegrees(acos((sin(rad(a.altitude))*sin(rad(b.altitude)) +
        cos(rad(a.altitude))*cos(rad(b.altitude))*cos(rad(a.azimuth-b.azimuth))).coerceIn(-1.0,1.0)))
    private fun air(alt: Double) = (1 - 0.96 * sin(rad(90-alt.coerceIn(0.0,90.0))).pow(2)).pow(-0.5)
    fun moonlight(context: SkyContext, target: Horizontal): Double {
        if (context.moon.altitude <= 0) return 0.0
        val phase = Math.toDegrees(acos((2*context.illumination-1).coerceIn(-1.0,1.0)))
        val brightness = 10.0.pow(-0.4*(3.84+0.026*phase+4e-9*phase.pow(4)))
        val sep = separation(target,context.moon)
        val scattering = 10.0.pow(5.36)*(1.06+cos(rad(sep)).pow(2)) + 10.0.pow(6.15-sep/40)
        return scattering * brightness * 10.0.pow(-0.1*air(context.moon.altitude)) *
            (1-10.0.pow(-0.1*air(target.altitude))) / (34.08*exp(20.7233-0.92104*NATURAL_SKY))
    }
    fun margin(target: Target, position: Horizontal, context: SkyContext, equipment: Equipment, skyRatio: Double): Double {
        val mag = target.observingMagnitude ?: return Double.NEGATIVE_INFINITY
        val twilight = interpolate(context.sun, listOf(-18.0,-12.0,-6.0,0.0), listOf(22.0,19.2,12.6,7.4))
        val background = 1 + skyRatio + 10.0.pow(0.4*(22-twilight))-1 + if (target.kind=="Moon") 0.0 else moonlight(context,position)
        val sky = 22 - 2.5*log10(background)
        val magnification = equipment.aperture/7
        var penalty = 0.0
        if (target.major != null && target.minor != null) {
            var size = sqrt(target.major*target.minor)
            val core = target.kind in setOf("Galaxy","Galaxy pair","Galaxy triplet","Galaxy group","Globular cluster")
            if (core) size *= 0.35
            penalty = spread(size*magnification)
            if (target.kind in setOf("Open cluster","Star group","Cluster with nebula","Double star")) penalty = min(penalty,2.5)
            if (core) penalty += 0.75
        }
        val extinction = 0.25*(1/sin(rad(position.altitude.coerceIn(3.0,90.0)))-1)
        return nakedEyeLimit(sky) + 5*log10(magnification) - mag - extinction - penalty
    }
    fun score(margin: Double, cloud: Double?) = 100/(1+exp(-margin)) * min(1.0,(1-(cloud ?: 0.0))/0.9)
}
fun rad(degrees: Double) = Math.toRadians(degrees)
fun compass(azimuth: Double): String = listOf("N","NNE","NE","ENE","E","ESE","SE","SSE","S","SSW","SW","WSW","W","WNW","NW","NNW")[((azimuth+11.25)/22.5).toInt().mod(16)]

class SkyEngine(val catalog: Catalog) {
    private val bodies = listOf(Body.Moon,Body.Mercury,Body.Venus,Body.Mars,Body.Jupiter,Body.Saturn,Body.Uranus,Body.Neptune)
    private fun time(at: Instant) = Time.fromMillisecondsSince1970(at.toEpochMilli())
    private fun observer(p: Place) = Observer(p.latitude,p.longitude,0.0)
    private fun body(body: Body, t: Time, o: Observer): Horizontal {
        val e = equator(body,t,o,EquatorEpoch.OfDate,Aberration.Corrected)
        return horizon(t,o,e.ra,e.dec,Refraction.None).let { Horizontal(it.altitude,it.azimuth) }
    }
    private fun fixed(target: Target, t: Time, o: Observer, rotation: RotationMatrix): Horizontal {
        val dec = rad(target.dec); val ra = rad(target.ra*15)
        val e = rotation.rotate(Vector(cos(dec)*cos(ra),cos(dec)*sin(ra),sin(dec),t)).toEquatorial()
        return horizon(t,o,e.ra,e.dec,Refraction.None).let { Horizontal(it.altitude,it.azimuth) }
    }
    private fun context(t: Time, o: Observer, fraction: Double? = null) = SkyContext(body(Body.Sun,t,o).altitude,
        body(Body.Moon,t,o), fraction ?: illumination(Body.Moon,t).phaseFraction)
    fun night(place: Place, date: LocalDate): Night {
        require(date.year in 1900..2050) { "Choose a date between 1900 and 2050." }
        val start = date.atTime(12,0).atZone(place.zoneId).toInstant()
        val midnight = date.plusDays(1).atStartOfDay(place.zoneId).toInstant()
        val mid = time(midnight); val o = observer(place)
        val fraction = illumination(Body.Moon,mid).phaseFraction
        val planets = bodies.map { b -> Target(b.name, kind=if (b==Body.Moon) "Moon" else "Planet", magnitude=illumination(b,mid).mag) }
        val targets = planets + catalog.targets
        val samples = (0..288).map { i ->
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val at = start.plusSeconds(i*STEP_SECONDS); val t = time(at); val r = rotationEqjEqd(t)
            Sample(at,context(t,o,fraction),bodies.map { body(it,t,o) } + catalog.targets.map { fixed(it,t,o,r) })
        }
        val darkness = listOf(-18.0 to "Astronomical darkness",-12.0 to "Nautical twilight",-6.0 to "Civil twilight").firstOrNull { (limit,_) -> samples.any { it.context.sun < limit } }
        fun crossing(limit: Double, down: Boolean): Instant? {
            val i = (0 until samples.lastIndex).firstOrNull { i ->
                val a=samples[i].context.sun; val b=samples[i+1].context.sun
                if (down) a >= limit && b < limit else a < limit && b >= limit
            } ?: return null
            val fraction = (samples[i].context.sun-limit)/(samples[i].context.sun-samples[i+1].context.sun)
            return samples[i].at.plusMillis((fraction*STEP_SECONDS*1000).roundToLong())
        }
        return Night(place,date,targets,samples,moonPhase(mid),fraction,crossing(-0.833,true),crossing(-0.833,false),
            darkness?.let { crossing(it.first,true) },darkness?.let { crossing(it.first,false) },darkness?.second ?: "No night-sky darkness")
    }
    fun plan(night: Night, equipment: Equipment, ratio: Double, source: String, forecast: Forecast?, notices: List<String> = emptyList()): Plan {
        val usable = forecast?.takeIf { it.covers(night) }
        val margins = night.targets.mapIndexed { j,t -> night.samples.map { VisibilityModel.margin(t,it.positions[j],it.context,equipment,ratio) } }
        val scores = night.targets.mapIndexed { j,t -> night.samples.mapIndexed { i,s ->
            if (s.context.sun < -6 && s.positions[j].altitude >= t.minimumAltitude && margins[j][i]>=-0.5 && (usable?.at(s.at) ?: 0.0)<0.9)
                VisibilityModel.score(margins[j][i],usable?.at(s.at)) else 0.0
        } }
        val sightings = night.targets.mapIndexedNotNull { j,t ->
            val peak = scores[j].indices.maxByOrNull { scores[j][it] } ?: return@mapIndexedNotNull null
            if (scores[j][peak] <= 0) return@mapIndexedNotNull null
            val best = scores[j].indices.filter { scores[j][it]>=scores[j][peak]*0.98 }.maxBy { night.samples[it].positions[j].altitude }
            var first=best; var last=best
            while (first>0 && scores[j][first-1]>0) first--
            while (last<scores[j].lastIndex && scores[j][last+1]>0) last++
            Sighting(t,scores[j][peak].roundToInt(),margins[j][peak],best,first,last)
        }.sortedWith(compareByDescending<Sighting> { it.score }.thenByDescending { it.margin })
        val quality = night.samples.indices.map { i ->
            val nonMoon = night.targets.indices.filter { night.targets[it].kind!="Moon" }.map { scores[it][i] }.sortedDescending().take(5).sum()
            if (nonMoon>0) nonMoon else scores[0][i]
        }
        val window = chooseWindow(quality)?.let { (first,last) ->
            val best=(first..last).maxBy { quality[it] }
            val targetNames=night.targets.indices.filter { scores[it][best]>0 && (quality[best]==scores[0][best] || night.targets[it].kind!="Moon") }
                .sortedByDescending { scores[it][best] }.take(3).map { night.targets[it].title }
            Window(first,last,best,targetNames)
        }
        return Plan(night,ratio,source,usable,sightings,window,notices)
    }
    fun frame(plan: Plan, equipment: Equipment, at: Instant): Frame {
        val night=plan.night; val o=observer(night.place); val t=time(at); val r=rotationEqjEqd(t); val c=context(t,o)
        val cloud=plan.forecast?.at(at); val overcast=(cloud ?: 0.0)>=0.9
        val positions = bodies.map { body(it,t,o) } + catalog.targets.map { fixed(it,t,o,r) }
        val targets=if (c.sun >= -6 || overcast) emptyList() else night.targets.mapIndexedNotNull { j,target ->
            val position=positions[j]; val margin=VisibilityModel.margin(target,position,c,equipment,plan.ratio)
            if (position.altitude>=target.minimumAltitude && margin>=-0.5) MapObject(target,position,margin) else null
        }
        val stars=catalog.stars.map { star ->
            val position=fixed(star,t,o,r); val margin=VisibilityModel.margin(star,position,c,Equipment.EYE,plan.ratio)
            if (!overcast && c.sun < -6 && position.altitude>0 && margin>=-0.5) MapObject(star,position,margin) else null
        }
        return Frame(at,c,targets,stars,cloud,overcast)
    }
    companion object {
        /** Longest continuous opportunity up to 60 minutes, then best mean quality. */
        fun chooseWindow(quality: List<Double>): Pair<Int,Int>? {
            var best: Pair<Int,Int>?=null; var bestWidth=0; var bestQuality=-1.0
            for (start in 0 until quality.lastIndex) {
                if (quality[start]<=0) continue
                var end=start
                while (end<quality.lastIndex && end-start<12 && quality[end+1]>0) end++
                val width=end-start
                if (width==0) continue
                val mean=(start until end).sumOf { (quality[it]+quality[it+1])/2 }/width
                if (width>bestWidth || width==bestWidth && mean>bestQuality) { best=start to end; bestWidth=width; bestQuality=mean }
            }
            return best
        }
    }
}
