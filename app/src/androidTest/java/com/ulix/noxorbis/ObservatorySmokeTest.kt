package com.ulix.noxorbis

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ObservatorySmokeTest {
    @Test fun offlinePlanNativeMapTargetTabAndRedPreference() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        context.getSharedPreferences("observatory",0).edit().clear()
            .putString("name","Fayetteville").putString("lat","36.0626").putString("lon","-94.1574")
            .putString("zone","America/Chicago").putString("date","2020-12-03").putString("sky","21.0").commit()
        val activity=instrumentation.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun views(view: View): List<View> = listOf(view)+(if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList())
        fun click(label: String) { instrumentation.runOnMainSync { val v=views(activity.window.decorView).filterIsInstance<TextView>().first { it.text.toString()==label }; assertTrue(v.performClick()) }; instrumentation.waitForIdleSync() }
        try {
            val deadline=System.currentTimeMillis()+20000
            var ready=false
            while (!ready && System.currentTimeMillis()<deadline) {
                instrumentation.runOnMainSync { ready=views(activity.window.decorView).filterIsInstance<TextView>().any { it.text.toString().contains("Night of 2020-12-03") } }
                if (!ready) Thread.sleep(100)
            }
            assertTrue("Offline plan did not finish",ready)
            fun screenshot(name: String) {
                val bitmap=instrumentation.uiAutomation.takeScreenshot() ?: return
                val directory=context.getExternalFilesDir("screenshots")!!; directory.mkdirs()
                java.io.File(directory,"$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
                bitmap.recycle()
            }
            screenshot("plan")
            click("Sky map")
            var chartReady=false; val chartDeadline=System.currentTimeMillis()+10000
            while (!chartReady && System.currentTimeMillis()<chartDeadline) {
                instrumentation.runOnMainSync { chartReady=views(activity.window.decorView).filterIsInstance<SkyMapView>().any { it.frame!=null } }
                if (!chartReady) Thread.sleep(100)
            }
            assertTrue("Native chart did not receive a frame",chartReady)
            screenshot("sky-map")
            click("Targets")
            instrumentation.runOnMainSync { assertTrue(views(activity.window.decorView).filterIsInstance<TextView>().any { it.text.toString()=="● Tonight’s best" }) }
            click("Red light")
            screenshot("red-light-targets")
            assertTrue(context.getSharedPreferences("observatory",0).getBoolean("red",false))
        } finally { instrumentation.runOnMainSync { activity.finish() } }
    }
}
