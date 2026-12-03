package com.ulix.noxorbis

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.*
import android.net.Uri
import android.os.*
import android.view.*
import android.widget.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Native Android UI. No server, account, WebView, analytics, or background tracking. */
class MainActivity : Activity() {
    private val worker=Executors.newSingleThreadExecutor()
    private val main=Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("observatory",MODE_PRIVATE) }
    private lateinit var catalog: Catalog
    private lateinit var engine: SkyEngine
    private lateinit var services: SkyServices
    private lateinit var root: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var scroll: ScrollView
    private var place: Place?=null
    private var date=LocalDate.now()
    private var equipment=Equipment.EYE
    private var overrideMagnitude: Double?=null
    private var travel=50
    private var red=false
    private var tab=0
    private var darkerTab=false
    private var darkerMap=false
    private var filter="All"
    private var plan: Plan?=null
    private var darkPlan: Plan?=null
    private var darkSite: DarkSite?=null
    private var busy=false
    private var status="Choose a location to plan your night."
    @Volatile private var generation=0
    @Volatile private var frameGeneration=0
    private var locationGeneration=0
    private var minute=108
    private var selectedId: String?=null
    private var skyView: SkyMapView?=null
    private var stars=true; private var planets=true; private var deep=true; private var other=true; private var lines=true; private var labels=false
    private var mapZoom=1f; private var mapRotation=0f
    private var locationListener: LocationListener?=null
    private var locationTimeout: Runnable?=null
    private val bg get()=if (red) Color.BLACK else Color.rgb(9,10,12)
    private val panel get()=if (red) Color.rgb(16,2,3) else Color.rgb(19,22,28)
    private val ink get()=if (red) Color.rgb(203,62,68) else Color.rgb(232,234,237)
    private val muted get()=if (red) Color.rgb(169,48,55) else Color.rgb(157,166,181)
    private val gold get()=if (red) Color.rgb(215,62,72) else Color.rgb(219,184,115)
    private fun dp(n: Int)=(n*resources.displayMetrics.density).roundToInt()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        red=prefs.getBoolean("red",false); tab=prefs.getInt("tab",0).coerceIn(0,2)
        equipment=Equipment.entries.firstOrNull { it.key==prefs.getString("equipment","eye") } ?: Equipment.EYE
        overrideMagnitude=prefs.getString("sky",null)?.toDoubleOrNull(); travel=prefs.getInt("travel",50)
        date=runCatching { LocalDate.parse(prefs.getString("date", "")) }.getOrDefault(LocalDate.now())
        place=runCatching { Place(prefs.getString("name","")!!,prefs.getString("lat","")!!.toDouble(),prefs.getString("lon","")!!.toDouble(),prefs.getString("zone","UTC")!!) }.getOrNull()
        catalog=Catalog.read { assets.open("catalog/$it").bufferedReader().use { it.readText() } }
        engine=SkyEngine(catalog); services=SkyServices(java.io.File(cacheDir,"sky"))
        savedInstanceState?.let { state ->
            stars=state.getBoolean("stars",true); planets=state.getBoolean("planets",true); deep=state.getBoolean("deep",true); other=state.getBoolean("other",true); lines=state.getBoolean("lines",true); labels=state.getBoolean("labels",false)
            mapZoom=state.getFloat("zoom",1f); mapRotation=state.getFloat("rotation",0f); selectedId=state.getString("selected")
        }
        render(); if (place!=null) calculate()
    }
    private fun save() {
        prefs.edit().putBoolean("red",red).putString("equipment",equipment.key).putInt("tab",tab).putString("date",date.toString())
            .putString("sky",overrideMagnitude?.toString()).putInt("travel",travel).apply()
        place?.let { prefs.edit().putString("name",it.name).putString("lat",it.latitude.toString()).putString("lon",it.longitude.toString()).putString("zone",it.zone).apply() }
    }
    private fun text(value: String,size: Float=15f,color: Int=ink,bold: Boolean=false) = TextView(this).apply {
        text=value; textSize=size; setTextColor(color); setPadding(0,dp(5),0,dp(5)); if (bold) setTypeface(null,Typeface.BOLD)
    }
    private fun column()=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    private fun row()=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
    private fun card(parent: LinearLayout=body): LinearLayout = column().apply {
        setPadding(dp(16),dp(12),dp(16),dp(14)); background=GradientDrawable().apply { setColor(panel); cornerRadius=dp(16).toFloat(); setStroke(dp(1),if (red) Color.rgb(54,13,17) else Color.rgb(43,48,58)) }
        parent.addView(this,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(12) })
    }
    private fun button(label: String,action: ()->Unit)=Button(this).apply {
        text=label; isAllCaps=false; textSize=14f; setTextColor(gold); minHeight=dp(48)
        background=android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Color.argb(40,Color.red(gold),Color.green(gold),Color.blue(gold))),GradientDrawable().apply { setColor(panel); cornerRadius=dp(9).toFloat(); setStroke(dp(1),Color.argb(70,Color.red(gold),Color.green(gold),Color.blue(gold))) },null)
        setPadding(dp(8),dp(6),dp(8),dp(6))
        setOnClickListener { action() }
    }
    private fun action(parent: LinearLayout,label: String,block: ()->Unit) { parent.addView(button(label,block),LinearLayout.LayoutParams(-1,-2)) }
    private fun inline(parent: LinearLayout,vararg choices: Pair<String,()->Unit>) { val r=row(); parent.addView(r); choices.forEach { (label,fn) -> r.addView(button(label,fn),LinearLayout.LayoutParams(0,-2,1f)) } }
    private fun render() {
        skyView?.let { mapZoom=it.zoom; mapRotation=it.chartRotation }; skyView=null
        root=column().apply { setBackgroundColor(bg) }; root.fitsSystemWindows=true
        if (Build.VERSION.SDK_INT>=30) root.setOnApplyWindowInsetsListener { v,insets -> val bars=insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime()); v.setPadding(bars.left,bars.top,bars.right,bars.bottom); insets }
        // API 26–29 do not expose WindowInsets.Type; use the legacy insets below.
        if (Build.VERSION.SDK_INT<30) root.setOnApplyWindowInsetsListener { v,i -> v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom); i }
        setContentView(root); root.requestApplyInsets()
        window.statusBarColor=bg; window.navigationBarColor=bg
        val header=row().apply { setPadding(dp(18),dp(6),dp(10),dp(2)) }
        header.addView(text("Nox Orbis",26f,ink,true),LinearLayout.LayoutParams(0,-2,1f))
        header.addView(ImageView(this).apply { setImageResource(com.ulix.noxorbis.R.drawable.owl); contentDescription="Nox Orbis owl logo"; if (red) setColorFilter(gold) },LinearLayout.LayoutParams(dp(44),dp(44)))
        header.addView(button(if (red) "Red • on" else "Red light") { red=!red; save(); render() })
        root.addView(header)
        scroll=ScrollView(this).apply { isFillViewport=true }
        body=column().apply { setPadding(dp(16),dp(8),dp(16),dp(16)) }; scroll.addView(body)
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        if (busy) body.addView(ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate=true })
        body.addView(text(status,13f,muted))
        when (tab) { 0 -> renderPlan(); 1 -> renderSky(); else -> renderTargets() }
        val nav=row(); listOf("Plan","Sky map","Targets").forEachIndexed { index,label ->
            nav.addView(button(if (tab==index) "● $label" else label) { tab=index; save(); render() },LinearLayout.LayoutParams(0,-2,1f))
        }; root.addView(nav)
    }
    private fun renderPlan() {
        val config=card(); config.addView(text("YOUR OBSERVATORY",12f,gold,true))
        action(config,place?.name ?: "Choose location") { locationDialog() }
        place?.let { config.addView(text(String.format(Locale.US,"%.3f°, %.3f° · %s",it.latitude,it.longitude,it.zone),12f,muted)) }
        inline(config,"‹ Night" to { date=date.minusDays(1); calculate() },date.format(DateTimeFormatter.ofPattern("MMM d, yyyy")) to { dateDialog() },"Night ›" to { date=date.plusDays(1); calculate() })
        action(config,equipment.label) { AlertDialog.Builder(this).setTitle("Observing with").setSingleChoiceItems(Equipment.entries.map { it.label }.toTypedArray(),equipment.ordinal) { dialog,index -> equipment=Equipment.entries[index]; dialog.dismiss(); calculate() }.show() }
        action(config,overrideMagnitude?.let { "Sky override: $it mag/arcsec²" } ?: "Sky brightness: automatic") { brightnessDialog() }
        action(config,"Refresh conditions") { calculate() }
        if (place==null) { card().addView(text("What’s worth looking at tonight?",24f,gold,true)); body.addView(text("Choose a city, enter coordinates, or use your approximate location. The sky calculations and catalogs run on your device.")); return }
        val p=plan ?: return; val n=p.night
        val conditions=card(); conditions.addView(text("THE NIGHT AT A GLANCE",12f,gold,true))
        conditions.addView(text("Sunset ${clock(n.sunset,n.place)}   ·   Sunrise ${clock(n.sunrise,n.place)}",17f))
        conditions.addView(text("${n.darkness}\n${darkRange(n)}",14f,muted))
        conditions.addView(text(String.format(Locale.US,"%.1f mag/arcsec²",VisibilityModel.magnitude(p.ratio)),22f,gold,true))
        conditions.addView(text(p.brightnessSource,13f,muted))
        action(conditions,"View light-pollution zones") { open(lightMap(n.place)) }
        val moon=row(); moon.addView(MoonView(this,n.phase,n.place.latitude<0,red),LinearLayout.LayoutParams(dp(66),dp(66)))
        moon.addView(text("${n.phaseName}\n${(n.illumination*100).roundToInt()}% illuminated · at local midnight",15f),LinearLayout.LayoutParams(0,-2,1f)); conditions.addView(moon)
        conditions.addView(text("A fuller Moon hides fainter objects while above the horizon. Moonlight is included in visibility estimates.",13f,muted))
        if (p.forecast==null) conditions.addView(text("No forecast · assuming clear skies. Forecasts reach up to 7 nights ahead.",14f,gold))
        else {
            conditions.addView(text("CLOUD COVER · select an hour",12f,gold,true))
            val hours=row(); val hs=HorizontalScrollView(this); hs.addView(hours); conditions.addView(hs)
            n.samples.filter { it.at.atZone(n.place.zoneId).minute==0 && it.context.sun < 0 }.forEach { s ->
                val cloud=p.forecast.at(s.at) ?: return@forEach
                hours.addView(button("${clock(s.at,n.place)}\n${(cloud*100).roundToInt()}%") { minute=n.samples.indexOf(s); tab=1; render() })
            }
        }
        p.notices.forEach { conditions.addView(text(it,13f,gold)) }
        val session=card(); session.addView(text("BEST OBSERVING WINDOW",12f,gold,true))
        val w=p.window
        if (w==null) session.addView(text("No continuous observing window is expected under these conditions."))
        else {
            session.addView(text("${clock(n.samples[w.first].at,n.place)} – ${clock(n.samples[w.last].at,n.place)}",22f,gold,true))
            session.addView(text("${(w.last-w.first)*5} minutes · ${n.place.zone}\n${w.targets.joinToString("\n")}",14f))
            action(session,"Show session on map") { minute=w.best; darkerMap=false; tab=1; render() }
        }
        val dark=card(); dark.addView(text("FIND A DARKER SKY",12f,gold,true))
        action(dark,"Search within $travel miles") { AlertDialog.Builder(this).setTitle("Straight-line travel distance").setItems(arrayOf("25 miles","50 miles","100 miles")) { _,i -> travel=listOf(25,50,100)[i]; save(); findDarker() }.show() }
        darkSite?.let { site ->
            dark.addView(text(String.format(Locale.US,"%.0f miles %s · %.1f mag/arcsec²",site.distanceKm/1.609344,compass(site.bearing),VisibilityModel.magnitude(site.ratio)),18f,gold))
            action(dark,"Open area in Google Maps") { open(maps(site.place)) }
            action(dark,"Compare darker-sky targets") { darkerTab=true; tab=2; render() }
            dark.addView(text("An area to explore, not a verified observing site. Check access and local conditions. Elevation screening may miss water or exclude flat land. Distances are straight-line, not driving distances.",12f,muted))
        }
        val about=card(); action(about,"About Nox Orbis & data credits") { about() }
    }
    private fun activePlan() = if (darkerMap) darkPlan ?: plan else plan
    private fun renderSky() {
        val p=activePlan() ?: run { body.addView(text("Choose your location on the Plan tab first.")); return }
        if (darkPlan!=null) inline(body,"Home" to { switchSite(false) },"Darker sky" to { switchSite(true) })
        body.addView(text(p.night.place.name,18f,gold,true))
        p.window?.let { w ->
            action(body,"Best session: ${clock(p.night.samples[w.first].at,p.night.place)} – ${clock(p.night.samples[w.last].at,p.night.place)}") { minute=w.best; render() }
        }
        val at=p.night.samples[minute.coerceIn(0,288)].at
        val label=text(clock(at,p.night.place),21f,ink,true); body.addView(label)
        val seek=SeekBar(this).apply { max=288; progress=minute; progressTintList=android.content.res.ColorStateList.valueOf(gold); thumbTintList=android.content.res.ColorStateList.valueOf(gold); contentDescription="Sky time, in five-minute steps" }; body.addView(seek)
        val chart=SkyMapView(this).apply { catalog=this@MainActivity.catalog; red=this@MainActivity.red; stars=this@MainActivity.stars; planets=this@MainActivity.planets; deepSky=deep; nonMessier=other; constellations=lines; labels=this@MainActivity.labels; zoom=mapZoom; chartRotation=mapRotation; selected=selectedId; newIds=if (darkerMap) newIds() else emptySet(); onSelect={ selectedId=it.id; details(it) } }
        skyView=chart; body.addView(chart)
        val note=text("Calculating sky…",13f,muted); body.addView(note)
        fun update() {
            val token=++frameGeneration; val whenAt=p.night.samples[minute].at
            label.text=clock(whenAt,p.night.place)
            worker.execute {
                if (token!=frameGeneration) return@execute
                runCatching {
                    val frame=engine.frame(p,equipment,whenAt)
                    val homeFrame=if (darkerMap && plan!=null) engine.frame(plan!!,equipment,whenAt) else null
                    val homeIds=homeFrame?.let { f -> (f.objects+f.stars.filterNotNull()).map { it.target.id }.toSet() }
                    val newAtInstant=if (homeIds==null) emptySet() else (frame.objects+frame.stars.filterNotNull()).filterNot { it.target.id in homeIds }.map { it.target.id }.toSet()
                    frame to newAtInstant
                }.onSuccess { (frame,newAtInstant) -> main.post {
                    if (!isDestroyed && token==frameGeneration && skyView===chart) { chart.newIds=newAtInstant; chart.frame=frame; note.text=when { frame.overcast -> "No observing expected · 90% or more cloud cover"; frame.cloud==null -> "Clear-sky assumption · no forecast available"; else -> "${(frame.cloud*100).roundToInt()}% cloud · objects may be visible through gaps" } }
                } }
            }
        }
        var pending: Runnable?=null
        seek.setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) { pending?.let(main::removeCallbacks); update() }
            override fun onProgressChanged(s: SeekBar?,value: Int,fromUser: Boolean) {
                minute=value; label.text=clock(p.night.samples[minute].at,p.night.place)
                pending?.let(main::removeCallbacks); pending=Runnable { update() }.also { main.postDelayed(it,120) }
            }
        })
        inline(body,"− Zoom" to { chart.zoom=(chart.zoom/1.4f).coerceAtLeast(1f); chart.invalidate() },"+ Zoom" to { chart.zoom=(chart.zoom*1.4f).coerceAtMost(5f); chart.invalidate() },"Rotate" to { chart.chartRotation=(chart.chartRotation+45)%360; chart.invalidate() },"Reset" to { chart.reset() })
        val options=card()
        fun toggle(label: String,value: Boolean,change: (Boolean)->Unit) { options.addView(CheckBox(this).apply { text=label; setTextColor(ink); buttonTintList=android.content.res.ColorStateList.valueOf(gold); isChecked=value; minHeight=dp(48); setOnCheckedChangeListener { _,v -> change(v); chart.invalidate() } }) }
        toggle("Background stars",stars) { stars=it; chart.stars=it }; toggle("Constellation lines",lines) { lines=it; chart.constellations=it }
        toggle("Moon & planets",planets) { planets=it; chart.planets=it }; toggle("Deep-sky objects",deep) { deep=it; chart.deepSky=it }
        toggle("Non-Messier targets",other) { other=it; chart.nonMessier=it }; toggle("Deep-sky labels",labels) { labels=it; chart.labels=it }
        body.addView(text("Look upward: overhead is at the center, the horizon at the edge. East begins on the left. Pinch to zoom; drag to pan. Tap an object for details. The Targets tab provides accessible selection.",13f,muted))
        action(body,"Select an object from the target list") { tab=2; render() }
        update()
    }
    private fun switchSite(dark: Boolean) {
        val old=activePlan(); val at=old?.night?.samples?.get(minute)?.at
        darkerMap=dark
        val next=activePlan()
        if (at!=null && next!=null) minute=next.night.samples.indices.minBy { kotlin.math.abs(Duration.between(at,next.night.samples[it].at).seconds) }
        render()
    }
    private fun newIds(): Set<String> { val home=plan?.sightings?.map { it.target.id }?.toSet() ?: emptySet(); return darkPlan?.sightings?.map { it.target.id }?.filterNot { it in home }?.toSet() ?: emptySet() }
    private fun easier(): Map<String,Sighting> {
        val dark=darkPlan?.sightings?.associateBy { it.target.id } ?: return emptyMap()
        return plan?.sightings?.mapNotNull { home -> dark[home.target.id]?.takeIf { VisibilityModel.ratingRank(it.margin)>VisibilityModel.ratingRank(home.margin) }?.let { home.target.id to it } }?.toMap() ?: emptyMap()
    }
    private fun renderTargets() {
        val home=plan ?: run { body.addView(text("Choose your location on the Plan tab first.")); return }
        inline(body,(if (!darkerTab) "● Tonight’s best" else "Tonight’s best") to { darkerTab=false; render() },(if (darkerTab) "● Darker sky" else "Darker sky") to { darkerTab=true; render() })
        if (darkerTab && darkPlan==null) { body.addView(text("Search for a darker area on the Plan tab to compare.")); return }
        val p=if (darkerTab) darkPlan!! else home
        if (darkerTab) { body.addView(text("${newIds().size} newly visible · ${easier().size} existing targets become easier",14f,gold)); action(body,"Open darker area in Google Maps") { open(maps(p.night.place)) } }
        val filters=row(); val hs=HorizontalScrollView(this); hs.addView(filters); body.addView(hs)
        listOf("All","Easy","Planets","Messier","Other").forEach { name -> filters.addView(button(if (filter==name) "● $name" else name) { filter=name; render() }) }
        val list=column(); val search=EditText(this).apply { hint="Filter targets by name or type"; setTextColor(ink); setHintTextColor(muted); isSingleLine=true; contentDescription="Filter targets" }; body.addView(search); body.addView(list)
        val easier=easier()
        fun populate(query: String) {
            list.removeAllViews()
            val items=p.sightings.filter { s -> (!darkerTab || s.target.id in newIds()) &&
                when(filter) { "Easy" -> s.rating=="Easy"; "Planets" -> s.target.solar; "Messier" -> s.target.id.matches(Regex("M\\d+")); "Other" -> !s.target.solar && !s.target.id.matches(Regex("M\\d+")); else -> true } &&
                (query.isBlank() || (s.target.title+" "+s.target.kind).contains(query,true)) }
            if (items.isEmpty()) list.addView(text("No matching observable targets under these conditions.",15f,muted))
            items.forEach { s ->
                val c=card(list); c.addView(text(s.target.title,19f,ink,true)); c.addView(text("${s.target.kind} · ${s.rating} · ${s.score}/100",14f,gold))
                val position=p.night.samples[s.best].positions[p.night.targets.indexOf(s.target)]
                c.addView(text("Best ${clock(p.night.samples[s.best].at,p.night.place)} · ${position.altitude.roundToInt()}° ${compass(position.azimuth)}",14f,muted))
                if (darkerTab) c.addView(text("New at darker site",13f,gold)) else easier[s.target.id]?.let { c.addView(text("Easier at darker site · ${s.rating} → ${it.rating}",13f,gold)) }
                inline(c,"What to expect" to { details(s.target,s) },"Show on map" to { selectedId=s.target.id; deep=true; other=true; planets=true; darkerMap=darkerTab; minute=s.best; tab=1; render() })
            }
        }
        search.addTextChangedListener(object: android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?,start: Int,count: Int,after: Int) {}
            override fun onTextChanged(s: CharSequence?,start: Int,before: Int,count: Int) { populate(s.toString()) }
            override fun afterTextChanged(s: android.text.Editable?) {}
        }); populate("")
        body.addView(text("Visibility is an estimate. Trees, buildings, local lights, seeing and dark adaptation affect the view. Scores include forecast cloud gaps; overcast intervals are excluded.",13f,muted))
    }
    private fun details(target: Target,sighting: Sighting?=null) {
        val c=column().apply { setPadding(dp(20),dp(8),dp(20),dp(8)) }
        c.addView(text("${target.kind}${if (target.constellation.isBlank()) "" else " · ${target.constellation}"}",14f,gold))
        target.observingMagnitude?.let { c.addView(text("Magnitude ${if (target.estimate!=null) "≈ " else ""}${String.format(Locale.US,"%.1f",it)}${if (target.estimate!=null) " · sourced visual estimate" else ""}",14f)) }
        c.addView(text(catalog.appearance(target,equipment)+(if (sighting?.rating=="Challenging") " At the predicted limit: allow 20 minutes for dark adaptation." else "")))
        if (target.note.isNotBlank()) c.addView(text(target.note,14f,muted))
        if (target.source.isNotBlank()) action(c,"Observing source") { open(target.source) }
        action(c,if (target.id in catalog.wiki) "Read on Wikipedia" else "Open SIMBAD record") { open(catalog.link(target)) }
        val sc=ScrollView(this); sc.addView(c)
        AlertDialog.Builder(this).setTitle(target.title).setView(sc).setPositiveButton("Close",null).show()
    }
    private fun calculate() {
        val p=place ?: return
        if (date.year !in 1900..2050) { date=date.coerceIn(LocalDate.of(1900,1,1),LocalDate.of(2050,12,31)); toast("Choose a date between 1900 and 2050."); return }
        save(); val token=++generation; frameGeneration++; val d=date; val e=equipment; val override=overrideMagnitude
        plan=null; darkPlan=null; darkSite=null; darkerMap=false; busy=true; status="Calculating your night…"; render()
        worker.execute {
            try {
                val night=engine.night(p,d)
                if (token!=generation) return@execute
                val initial=engine.plan(night,e,VisibilityModel.ratio(override ?: 19.5),if (override==null) "Assumed suburban sky · looking up atlas" else "Manual brightness override",null)
                publish(token) { plan=initial; status="Updating sky brightness and forecast…"; render() }
                val notices=mutableListOf<String>()
                val ratio=override?.let(VisibilityModel::ratio) ?: runCatching { services.brightness(p.latitude,p.longitude) }.getOrElse { notices+="Atlas unavailable. Using a suburban-sky assumption; choose a manual override if needed."; VisibilityModel.ratio(19.5) }
                if (token!=generation) return@execute
                val forecast=runCatching { services.forecast(night) }.getOrElse { notices+="Forecast unavailable; assuming clear skies."; null }
                val source=if (override!=null) "Manual brightness override" else if (notices.any { it.startsWith("Atlas") }) "Assumed suburban sky · atlas unavailable" else "Light Pollution Atlas 2025"
                val result=engine.plan(night,e,ratio,source,forecast,notices)
                publish(token) { plan=result; minute=result.window?.best ?: 108; busy=false; status="Night of $d · ${p.zone}"; render() }
            } catch (error: Exception) { publish(token) { busy=false; status="Could not calculate this night. ${error.message ?: "Try again."}"; render() } }
        }
    }
    private fun publish(token: Int,block: ()->Unit) { main.post { if (!isDestroyed && token==generation) block() } }
    private fun findDarker() {
        if (busy) { toast("Wait for conditions to finish updating, then search again."); return }
        val p=plan ?: return; val token=generation; val e=equipment; val miles=travel
        busy=true; status="Searching the atlas within $miles miles…"; render()
        worker.execute {
            try {
                val site=services.darker(p.night.place,miles*1.609344,p.ratio)
                val result=site?.let { val n=engine.night(it.place,p.night.date); val f=runCatching { services.forecast(n) }.getOrNull(); engine.plan(n,e,it.ratio,"Light Pollution Atlas 2025",f) }
                publish(token) { darkSite=site; darkPlan=result; busy=false; status=if (site==null) "No meaningfully darker land area found within $miles miles." else "Darker area found · compare weather and access before travelling."; render() }
            } catch (_: Exception) { publish(token) { busy=false; status="Darker-sky search unavailable. Check your connection and try again."; render() } }
        }
    }
    private fun locationDialog() {
        stopLocation()
        val c=column().apply { setPadding(dp(20),0,dp(20),0) }
        val input=EditText(this).apply { hint="City name"; isSingleLine=true }; c.addView(input)
        val dialog=AlertDialog.Builder(this).setTitle("Observing location").setView(c).setNegativeButton("Cancel",null).create()
        action(c,"Search cities") {
            val query=input.text.toString().trim(); if (query.length<2) { input.error="Enter at least 2 characters"; return@action }
            input.isEnabled=false
            worker.execute { val result=runCatching { services.search(query) }; main.post {
                if (isDestroyed || !dialog.isShowing) return@post
                input.isEnabled=true
                result.onSuccess { places ->
                    if (places.isEmpty()) toast("No cities found. Try coordinates.") else { dialog.dismiss(); AlertDialog.Builder(this).setTitle("Choose a location").setItems(places.map { it.name }.toTypedArray()) { _,i -> place=places[i]; calculate() }.show() }
                }.onFailure { toast("City lookup unavailable. Enter coordinates to continue offline.") }
            } }
        }
        action(c,"Enter coordinates / offline") { dialog.dismiss(); coordinateDialog() }
        action(c,"Use my approximate location") { dialog.dismiss(); locate() }
        dialog.show()
    }
    private fun coordinateDialog() {
        val c=column().apply { setPadding(dp(20),0,dp(20),0) }
        fun field(hintText: String,value: String): EditText = EditText(this).apply { hint=hintText; setText(value); isSingleLine=true; c.addView(this) }
        val lat=field("Latitude (−90 to 90)",place?.latitude?.toString() ?: "")
        val lon=field("Longitude (−180 to 180)",place?.longitude?.toString() ?: "")
        val zone=field("IANA timezone, e.g. America/Chicago",place?.zone ?: ZoneId.systemDefault().id)
        c.addView(text("Set the observing location’s timezone. Coordinates and a timezone work without internet.",13f))
        val dialog=AlertDialog.Builder(this).setTitle("Coordinates").setView(c).setNegativeButton("Cancel",null).setPositiveButton("Use location",null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            runCatching { Place("Selected coordinates",lat.text.toString().toDouble(),lon.text.toString().toDouble(),zone.text.toString().trim()) }
                .onSuccess { place=it; dialog.dismiss(); calculate() }.onFailure { toast("Enter valid coordinates and an IANA timezone.") }
        } }; dialog.show()
    }
    private fun locate() {
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)!=PackageManager.PERMISSION_GRANTED) { requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION),17); return }
        stopLocation(); val request=locationGeneration; val manager=getSystemService(LocationManager::class.java)
        val provider=when { manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER; manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER; else -> null }
        if (provider==null) { toast("Enable device location or enter coordinates."); return }
        val listener=object: LocationListener {
            override fun onLocationChanged(location: Location) {
                if (request!=locationGeneration) return
                stopLocation(); val resolvedRequest=locationGeneration; val fallback=ZoneId.systemDefault().id
                worker.execute { val result=runCatching { services.coordinatePlace(location.latitude,location.longitude) }; main.post {
                    if (isDestroyed || resolvedRequest!=locationGeneration) return@post
                    result.onSuccess { place=it.copy(name="My approximate location"); calculate() }.onFailure { place=Place("My approximate location",location.latitude,location.longitude,fallback); toast("Timezone lookup unavailable. Check the timezone in Coordinates."); calculate() }
                } }
            }
            override fun onProviderDisabled(provider: String) {}
            override fun onProviderEnabled(provider: String) {}
            @Deprecated("Legacy callback") override fun onStatusChanged(provider: String?,status: Int,extras: Bundle?) {}
        }
        locationListener=listener
        try { manager.requestLocationUpdates(provider,0,0f,listener,Looper.getMainLooper()); toast("Getting approximate location…")
            locationTimeout=Runnable { stopLocation(); toast("Location timed out. Enter coordinates or try again.") }.also { main.postDelayed(it,20000) }
        } catch (_: Exception) { stopLocation(); toast("Location unavailable. Enter coordinates instead.") }
    }
    private fun stopLocation() { locationGeneration++; locationListener?.let { runCatching { getSystemService(LocationManager::class.java).removeUpdates(it) } }; locationListener=null; locationTimeout?.let(main::removeCallbacks); locationTimeout=null }
    override fun onRequestPermissionsResult(requestCode: Int,permissions: Array<out String>,grantResults: IntArray) { super.onRequestPermissionsResult(requestCode,permissions,grantResults); if (requestCode==17) { if (grantResults.firstOrNull()==PackageManager.PERMISSION_GRANTED) locate() else toast("You can enter a city or coordinates without location access.") } }
    private fun dateDialog() { DatePickerDialog(this,{ _,y,m,d -> date=LocalDate.of(y,m+1,d); calculate() },date.year,date.monthValue-1,date.dayOfMonth).apply { datePicker.minDate=LocalDate.of(1900,1,1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(); datePicker.maxDate=LocalDate.of(2050,12,31).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() }.show() }
    private fun brightnessDialog() { val values=listOf(null,17.5,19.5,21.0,21.8); AlertDialog.Builder(this).setTitle("Sky brightness").setSingleChoiceItems(arrayOf("Automatic · from location","City centre · 17.5","Suburb · 19.5","Countryside · 21.0","Remote dark site · 21.8"),values.indexOf(overrideMagnitude)) { d,i -> overrideMagnitude=values[i]; d.dismiss(); calculate() }.show() }
    private fun about() { AlertDialog.Builder(this).setTitle("Nox Orbis · 0.1.0").setMessage("A native Android adaptation of Nox Orbis.\n\n238 deep-sky objects: all 110 Messier objects and 128 additional targets. 5,044 background stars to magnitude 6. Moon and seven planets are computed separately.\n\nPositions: Astronomy Engine 2.1.19 (MIT). Deep-sky catalog: OpenNGC / Mattia Verga (CC BY-SA 4.0). Stars and constellation lines: D3-Celestial / Olaf Frohn (BSD 3-Clause). Credits and licenses are bundled with the app.\n\nLight Pollution Atlas: David Lorenz (2025). Forecasts, elevation and place lookup: Open-Meteo. Sky brightness is not a Bortle class.\n\nNo accounts, ads or analytics. Network requests go directly to the data providers. Coordinates are sent only for requested forecasts, atlas lookups or area searches. Settings stay on this device. Location access is optional and stops after a single fix.\n\nVisibility follows the web app’s approximate model: equipment aperture, target size, altitude, twilight, light pollution, moonlight and cloud gaps. Real skies vary.").setPositiveButton("Close",null).setNeutralButton("Licenses") { _,_ -> licenseDialog() }.show() }
    private fun licenseDialog() {
        val content=assets.open("catalog/D3_CELESTIAL_LICENSE.txt").bufferedReader().use { it.readText() }+"\n\n"+assets.open("ASTRONOMY_LICENSE.txt").bufferedReader().use { it.readText() }
        val sc=ScrollView(this); sc.addView(text(content,13f).apply { setPadding(dp(20),dp(10),dp(20),dp(10)) })
        AlertDialog.Builder(this).setTitle("Third-party licenses").setView(sc).setPositiveButton("Close",null).setNeutralButton("CC BY-SA 4.0") { _,_ -> open("https://creativecommons.org/licenses/by-sa/4.0/") }.show()
    }
    private fun darkRange(n: Night): String = if (n.darkStart==null && n.darkEnd==null) { if (n.samples.all { it.context.sun < -18 }) "All night" else "See selected time on the sky map" } else "${clock(n.darkStart,n.place)} – ${clock(n.darkEnd,n.place)}"
    private fun clock(at: Instant?,p: Place): String = at?.atZone(p.zoneId)?.format(DateTimeFormatter.ofPattern("h:mm a z")) ?: "—"
    private fun maps(p: Place)="https://www.google.com/maps/search/?api=1&query=${p.latitude},${p.longitude}"
    private fun lightMap(p: Place)="https://www.lightpollutionmap.info/#zoom=9&lat=${p.latitude}&lon=${p.longitude}"
    private fun open(url: String) { val uri=Uri.parse(url); if (uri.scheme!="https") return; try { startActivity(Intent(Intent.ACTION_VIEW,uri)) } catch (_: ActivityNotFoundException) { toast("No browser or maps app is available.") } }
    private fun toast(message: String) { Toast.makeText(this,message,Toast.LENGTH_LONG).show() }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("stars",stars); outState.putBoolean("planets",planets); outState.putBoolean("deep",deep); outState.putBoolean("other",other); outState.putBoolean("lines",lines); outState.putBoolean("labels",labels)
        outState.putFloat("zoom",skyView?.zoom ?: mapZoom); outState.putFloat("rotation",skyView?.chartRotation ?: mapRotation); outState.putString("selected",selectedId)
    }
    override fun onStop() { stopLocation(); super.onStop() }
    override fun onDestroy() { generation++; frameGeneration++; stopLocation(); main.removeCallbacksAndMessages(null); worker.shutdownNow(); super.onDestroy() }
}
