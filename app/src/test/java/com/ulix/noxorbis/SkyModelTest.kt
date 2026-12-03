package com.ulix.noxorbis

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.*
import kotlin.math.abs

class SkyModelTest {
    private val catalog by lazy { Catalog.read { File("src/main/assets/catalog/$it").readText() } }
    private val engine by lazy { SkyEngine(catalog) }
    private val home=Place("Fayetteville",36.0626,-94.1574,"America/Chicago")
    private val date=LocalDate.of(2026,12,3)
    @Test fun `catalog preserves every Messier object and distinct magnitude estimates`() {
        assertEquals(238,catalog.targets.size); assertEquals(5044,catalog.stars.size)
        for (i in 1..110) assertTrue("Missing M$i",catalog.targets.any { it.id=="M$i" })
        val target=catalog.targets.first { it.id=="IC 2602" }
        assertNull(target.magnitude); assertEquals(1.9,target.observingMagnitude!!,0.0); assertTrue(target.source.startsWith("https://"))
        assertTrue(catalog.link(catalog.targets.first { it.id=="M31" }).contains("wikipedia.org"))
        assertTrue(catalog.link(Target("Unknown",kind="Star")).contains("simbad.cfa.harvard.edu"))
        assertTrue(catalog.lines.all { it.first in catalog.stars.indices && it.second in catalog.stars.indices })
    }
    @Test fun `geometry agrees with original Skyfield DE421 in both hemispheres`() {
        val fixtures=JSONArray(javaClass.getResource("/web-reference.json")!!.readText())
        for (i in 0 until fixtures.length()) {
            val fixture=fixtures.getJSONObject(i)
            val p=Place("Reference",fixture.getDouble("lat"),fixture.getDouble("lon"),fixture.getString("zone"))
            val n=engine.night(p,LocalDate.parse(fixture.getString("date")))
            assertTrue(abs(Duration.between(Instant.parse(fixture.getString("sunset")),n.sunset).seconds)<60)
            assertTrue(abs(Duration.between(Instant.parse(fixture.getString("sunrise")),n.sunrise).seconds)<60)
            assertEquals(fixture.getDouble("illumination"),n.illumination,0.003)
            val objects=fixture.getJSONArray("objects")
            for (j in 0 until objects.length()) {
                val o=objects.getJSONObject(j); val index=n.targets.indexOfFirst { it.id==o.getString("id") }
                val pos=n.samples[108].positions[index]
                assertEquals("${p.name} ${o.getString("id")} altitude",o.getDouble("alt"),pos.altitude,0.12)
                assertEquals(o.getDouble("az"),pos.azimuth,0.2)
                val margin=VisibilityModel.margin(n.targets[index],pos,n.samples[108].context,Equipment.BINOCULARS,3.0)
                assertEquals("Visibility ${o.getString("id")}",o.getDouble("margin"),margin,0.12)
            }
        }
    }
    @Test fun `fully overcast night has no observable targets or session`() {
        val n=engine.night(home,date)
        val f=Forecast(listOf(n.samples.first().at,n.samples.last().at),listOf(1.0,1.0))
        val plan=engine.plan(n,Equipment.TELESCOPE,0.1,"test",f)
        assertTrue(plan.sightings.isEmpty()); assertNull(plan.window)
        assertTrue(engine.frame(plan,Equipment.TELESCOPE,n.samples[108].at).overcast)
    }
    @Test fun `list and map share visibility model at recommended times`() {
        val n=engine.night(home,date); val p=engine.plan(n,Equipment.BINOCULARS,3.0,"test",null)
        assertTrue(p.sightings.isNotEmpty()); assertNotNull(p.window)
        for (s in p.sightings.take(8)) {
            val frame=engine.frame(p,Equipment.BINOCULARS,n.samples[s.best].at)
            assertTrue("Missing ${s.target.id}",frame.objects.any { it.target.id==s.target.id })
        }
    }
    @Test fun `window is continuous and uses the best full hour before shorter gaps`() {
        val q=listOf(200.0,0.0)+List(14){50.0}+listOf(0.0)+List(4){300.0}
        val w=SkyEngine.chooseWindow(q)!!; assertEquals(12,w.second-w.first)
        assertTrue((w.first..w.second).all { q[it]>0 })
        assertNull(SkyEngine.chooseWindow(listOf(0.0,20.0,0.0)))
        assertEquals(0 to 2,SkyEngine.chooseWindow(listOf(10.0,20.0,10.0,0.0)))
    }
    @Test fun `DST samples remain evenly spaced in elapsed UTC time`() {
        for (day in listOf(LocalDate.of(2026,3,7),LocalDate.of(2026,10,31))) {
            val n=engine.night(home,day)
            assertTrue(n.samples.zipWithNext().all { (a,b) -> Duration.between(a.at,b.at).seconds==300L })
            assertEquals(86400L,Duration.between(n.samples.first().at,n.samples.last().at).seconds)
        }
    }
    @Test fun `polar summer offers no fabricated observing session`() {
        val n=engine.night(Place("Tromsø",69.65,18.96,"Europe/Oslo"),LocalDate.of(2026,6,21))
        val p=engine.plan(n,Equipment.EYE,0.1,"test",null)
        assertNull(n.sunset); assertTrue(p.sightings.isEmpty()); assertNull(p.window)
    }
    @Test fun `forecast interpolation never extends beyond its coverage`() {
        val a=Instant.parse("2026-12-03T00:00:00Z"); val f=Forecast(listOf(a,a.plusSeconds(3600)),listOf(0.2,0.8))
        assertEquals(0.5,f.at(a.plusSeconds(1800))!!,1e-10)
        assertNull(f.at(a.minusSeconds(1))); assertNull(f.at(a.plusSeconds(3601)))
    }
    @Test fun `equipment light gain and sky brightness remain monotonic`() {
        val target=Target("Test",kind="Star",magnitude=6.0)
        val pos=Horizontal(60.0,180.0); val ctx=SkyContext(-30.0,Horizontal(-20.0,0.0),0.9)
        val eye=VisibilityModel.margin(target,pos,ctx,Equipment.EYE,0.1)
        assertTrue(VisibilityModel.margin(target,pos,ctx,Equipment.TELESCOPE,0.1)>eye)
        assertTrue(VisibilityModel.margin(target,pos,ctx,Equipment.EYE,30.0)<eye)
        assertEquals(19.5,VisibilityModel.magnitude(VisibilityModel.ratio(19.5)),1e-9)
    }
    @Test fun `atlas wraps date line and rejects out of coverage coordinates`() {
        assertEquals(Atlas.position(0.0,-180.0),Atlas.position(0.0,180.0))
        assertNull(Atlas.position(75.0,0.0)); assertNull(Atlas.position(-65.01,0.0))
        assertEquals(1,Atlas.position(-65.0,-180.0)!!.x)
        val raw=ByteArray(360001); assertTrue(Atlas.decode(raw).all { it==0.0 })
        raw[1]=50; val tile=Atlas.decode(raw); assertTrue(tile.all { abs(it-tile[0])<1e-12 }); assertTrue(tile[0]>0)
        assertEquals(0.0,Atlas.distanceBearing(0.0,0.0,0.0,0.0).first,1e-9)
        assertTrue(Atlas.distanceBearing(0.0,179.9,0.0,-179.9).first<23)
    }
    @Test fun `forecast service rejects missing interior hours and preserves complete coverage`() {
        val n=engine.night(home,LocalDate.now(home.zoneId))
        val first=n.samples.first().at.minusSeconds(3600)
        val times=(0..26).map { first.plusSeconds(it*3600L).epochSecond }
        val directory=java.nio.file.Files.createTempDirectory("nox-forecast").toFile()
        try {
            fun service(missing: Boolean)=SkyServices(directory,object: SkyHttp {
                override fun bytes(url: String): ByteArray {
                    val covers=(0..26).map { if (missing && it==10) org.json.JSONObject.NULL else 40 }
                    val hourly=org.json.JSONObject().put("time",org.json.JSONArray(times)).put("cloud_cover",org.json.JSONArray(covers))
                    return org.json.JSONObject().put("hourly",hourly).toString().toByteArray()
                }
            })
            assertNull(service(true).forecast(n))
            directory.listFiles()?.forEach { it.delete() }
            val forecast=service(false).forecast(n)
            assertNotNull(forecast); assertEquals(0.4,forecast!!.at(n.samples[108].at)!!,1e-9)
        } finally { directory.deleteRecursively() }
    }
    @Test(expected=IllegalArgumentException::class) fun `unknown coordinates fail validation`() { Place("Invalid",Double.NaN,0.0,"UTC") }
}
