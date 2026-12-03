package com.ulix.noxorbis

import android.content.Context
import android.graphics.*
import android.view.*
import kotlin.math.*

/** Native, upward-looking azimuthal chart; east is left before chartRotation. */
class SkyMapView(context: Context) : View(context) {
    var frame: Frame?=null
        set(value) { field=value; contentDescription="Sky chart. ${value?.objects?.size ?: 0} observable targets. Use the target list for accessible object selection."; invalidate() }
    var catalog: Catalog?=null
    var red=false
    var stars=true
    var planets=true
    var deepSky=true
    var nonMessier=true
    var constellations=true
    var labels=false
    var selected: String?=null
    var newIds: Set<String> = emptySet()
    var onSelect: ((Target)->Unit)?=null
    var zoom=1f
        set(value) { field=value.coerceIn(1f,5f); constrainPan(); invalidate() }
    var chartRotation=0f
    private var panX=0f; private var panY=0f; private var downX=0f; private var downY=0f
    private var lastX=0f; private var lastY=0f; private var moved=false
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip=Path()
    private val diamond=Path()
    private val messier=Regex("M\\d+")
    private val horizonDirections=(0..315 step 45).map { Horizontal(0.0,it.toDouble()) }
    private val hits=mutableListOf<Pair<PointF,MapObject>>()
    private val scale=ScaleGestureDetector(context,object: ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean { zoom=(zoom*detector.scaleFactor).coerceIn(1f,5f); constrainPan(); invalidate(); return true }
    })
    init { isClickable=true; isFocusable=true; minimumHeight=(300*resources.displayMetrics.density).toInt() }
    override fun onMeasure(widthSpec: Int,heightSpec: Int) { val w=MeasureSpec.getSize(widthSpec); setMeasuredDimension(w,w) }
    private val radius get()=width*0.43f
    private fun point(p: Horizontal): PointF {
        val r=(90-p.altitude)/90*radius*zoom
        val a=rad(p.azimuth+chartRotation)
        return PointF((width/2f+panX-r*sin(a)).toFloat(),(height/2f+panY-r*cos(a)).toFloat())
    }
    private fun color(normal: Int) = if (red) Color.rgb(196,53,61) else normal
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas); canvas.drawColor(if (red) Color.BLACK else Color.rgb(8,12,17)); hits.clear()
        val cx=width/2f; val cy=height/2f
        paint.style=Paint.Style.STROKE; paint.strokeWidth=1.3f; paint.color=color(Color.rgb(56,66,80))
        canvas.drawCircle(cx,cy,radius,paint)
        canvas.save(); clip.rewind(); clip.addCircle(cx,cy,radius,Path.Direction.CW); canvas.clipPath(clip)
        for (alt in listOf(0.0,30.0,60.0)) canvas.drawCircle(cx+panX,cy+panY,((90-alt)/90*radius*zoom).toFloat(),paint)
        for (direction in horizonDirections) { val p=point(direction); canvas.drawLine(cx+panX,cy+panY,p.x,p.y,paint) }
        val f=frame
        if (f!=null) {
            if (constellations && stars) {
                paint.color=color(Color.rgb(42,58,78)); paint.strokeWidth=1.5f
                catalog?.lines?.forEach { (a,b) ->
                    val aa=f.stars.getOrNull(a); val bb=f.stars.getOrNull(b)
                    if (aa!=null && bb!=null) { val p=point(aa.position); val q=point(bb.position); canvas.drawLine(p.x,p.y,q.x,q.y,paint) }
                }
            }
            paint.style=Paint.Style.FILL
            if (stars) f.stars.filterNotNull().forEach { obj ->
                val p=point(obj.position); paint.color=color(if (obj.target.id in newIds) Color.rgb(105,215,172) else Color.rgb(191,207,223))
                canvas.drawCircle(p.x,p.y,((6.8-(obj.target.magnitude ?: 6.0))*0.6).toFloat().coerceIn(1f,4.5f),paint)
                if (selected==obj.target.id) {
                    paint.style=Paint.Style.STROKE; paint.strokeWidth=2f; canvas.drawCircle(p.x,p.y,15f,paint); paint.style=Paint.Style.FILL
                    paint.textSize=12*resources.displayMetrics.scaledDensity; canvas.drawText(obj.target.name.ifBlank { obj.target.id },p.x+10,p.y-10,paint)
                }
                hits+=p to obj
            }
            f.objects.forEach { obj ->
                if (obj.target.solar && !planets || !obj.target.solar && (!deepSky || !nonMessier && !obj.target.id.matches(messier))) return@forEach
                val p=point(obj.position)
                paint.color=color(if (obj.target.id in newIds) Color.rgb(105,215,172) else Color.rgb(224,189,112))
                if (obj.target.solar) { paint.style=Paint.Style.FILL; canvas.drawCircle(p.x,p.y,if (obj.target.kind=="Moon") 9f else 5f,paint) }
                else { paint.style=Paint.Style.STROKE; paint.strokeWidth=2f
                    diamond.rewind(); diamond.moveTo(p.x,p.y-5); diamond.lineTo(p.x+5,p.y); diamond.lineTo(p.x,p.y+5); diamond.lineTo(p.x-5,p.y); diamond.close(); canvas.drawPath(diamond,paint) }
                if (selected==obj.target.id) { paint.style=Paint.Style.STROKE; paint.strokeWidth=2f; canvas.drawCircle(p.x,p.y,15f,paint) }
                paint.style=Paint.Style.FILL
                if (labels || selected==obj.target.id || obj.target.solar) { paint.textSize=12*resources.displayMetrics.scaledDensity; canvas.drawText(obj.target.id,p.x+10,p.y-10,paint) }
                hits+=p to obj
            }
        }
        canvas.restore(); paint.style=Paint.Style.FILL; paint.color=color(Color.rgb(211,183,127)); paint.textSize=14*resources.displayMetrics.scaledDensity; paint.textAlign=Paint.Align.CENTER
        for ((az,label) in listOf(0 to "N",90 to "E",180 to "S",270 to "W")) {
            val a=rad((az+chartRotation).toDouble()); canvas.drawText(label,(cx-(radius+width*0.035)*sin(a)).toFloat(),(cy-(radius+width*0.035)*cos(a)+paint.textSize/3).toFloat(),paint)
        }
        paint.textAlign=Paint.Align.LEFT
        if (f?.overcast==true || f!=null && f.context.sun>=-6) {
            paint.textAlign=Paint.Align.CENTER; paint.textSize=14*resources.displayMetrics.scaledDensity
            canvas.drawText(if (f.overcast) "No observing expected · overcast" else "Daylight / bright twilight",cx,cy,paint); paint.textAlign=Paint.Align.LEFT
        }
    }
    private fun constrainPan() { val max=radius*(zoom-1); panX=panX.coerceIn(-max,max); panY=panY.coerceIn(-max,max) }
    fun reset() { zoom=1f; chartRotation=0f; panX=0f; panY=0f; invalidate() }
    override fun performClick(): Boolean { super.performClick(); return true }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scale.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX=event.x; downY=event.y; lastX=event.x; lastY=event.y; moved=false; parent.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_MOVE -> {
                if (hypot(event.x-downX,event.y-downY)>12 || scale.isInProgress) moved=true
                if (!scale.isInProgress && zoom>1 && event.pointerCount==1) { panX+=event.x-lastX; panY+=event.y-lastY; constrainPan(); invalidate() }
                lastX=event.x; lastY=event.y
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) { performClick(); val best=hits.minByOrNull { hypot(it.first.x-event.x,it.first.y-event.y) }
                    if (best!=null && hypot(best.first.x-event.x,best.first.y-event.y)<32*resources.displayMetrics.density) { selected=best.second.target.id; onSelect?.invoke(best.second.target); invalidate() } }
                parent.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL -> parent.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }
}

class MoonView @JvmOverloads constructor(context: Context, private val phase: Double = 0.0, private val south: Boolean = false, private val red: Boolean = false) : View(context) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    init { contentDescription="Illustration of the Moon's illuminated phase"; importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_YES }
    override fun onDraw(canvas: Canvas) {
        val r=min(width,height)*0.45f; val cx=width/2f; val cy=height/2f
        paint.color=if (red) Color.rgb(28,4,6) else Color.rgb(37,43,53); canvas.drawCircle(cx,cy,r,paint)
        val phaseRad=rad(phase); val waxing=phase<180
        // Integrate the projected sunlit hemisphere along horizontal scan lines.
        paint.color=if (red) Color.rgb(191,49,55) else Color.rgb(221,220,208)
        for (dy in -r.toInt()..r.toInt()) {
            val extent=sqrt(max(0f,r*r-dy*dy)); val terminator=extent*cos(phaseRad).toFloat()
            val litRight=if (south) !waxing else waxing
            val left=if (litRight) terminator else -extent; val right=if (litRight) extent else -terminator
            canvas.drawRect(cx+left,cy+dy,cx+right,cy+dy+1,paint)
        }
    }
}
