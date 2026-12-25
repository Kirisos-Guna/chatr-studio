package com.chatr.studio

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chatr.studio.ui.screens.ZoomState
import com.chatr.studio.ui.screens.ZoomableImage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ZoomableImageComposeTest {

    private fun buildEvent(
        downTime: Long,
        eventTime: Long,
        action: Int,
        xs: FloatArray,
        ys: FloatArray
    ): MotionEvent {
        val n = xs.size
        val props = Array(n) { i ->
            MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }
        val coords = Array(n) { i ->
            MotionEvent.PointerCoords().apply { x = xs[i]; y = ys[i]; pressure = 1f; size = 1f }
        }
        return MotionEvent.obtain(downTime, eventTime, action, n, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    private fun sendToView(view: View, ev: MotionEvent) {
        val inst = InstrumentationRegistry.getInstrumentation()
        inst.runOnMainSync {
            view.dispatchTouchEvent(ev)
        }
        ev.recycle()
        inst.waitForIdleSync()
    }

    @Test
    fun pinchOutThenPinchInAndPanOnLiveComposeView() = runBlocking {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val zoomState = ZoomState()
            scenario.onActivity { activity ->
                activity.setContent {
                    androidx.compose.foundation.layout.Box(
                        modifier = androidx.compose.ui.Modifier
                            .fillMaxSize()
                            .background(androidx.compose.ui.graphics.Color.Black)
                    ) {
                        ZoomableImage(
                            model = "https://example.invalid/test.jpg",
                            contentDescription = "Test image",
                            zoomState = zoomState
                        )
                    }
                }
            }
            Thread.sleep(1500)

            val rootView = scenario.onActivityGetView()
            assertTrue(rootView.width > 0 && rootView.height > 0)
            val cx = rootView.width / 2f
            val cy = rootView.height / 2f

            assertEquals(1f, zoomState.scale, 0.001f)

            // Build proper 2-finger pinch-out sequence dispatched straight to Compose view
            val dt = SystemClock.uptimeMillis()
            var t = dt
            sendToView(rootView, buildEvent(dt, t, MotionEvent.ACTION_DOWN, floatArrayOf(cx - 80f), floatArrayOf(cy)))
            t += 30
            sendToView(rootView, buildEvent(dt, t, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), floatArrayOf(cx - 80f, cx + 80f), floatArrayOf(cy, cy)))
            for (step in 1..10) {
                t += 35
                val off = 80f + step * 20f // fingers move from 80px apart to 280px apart -> ~3.5x scale
                sendToView(rootView, buildEvent(dt, t, MotionEvent.ACTION_MOVE, floatArrayOf(cx - off, cx + off), floatArrayOf(cy, cy)))
                Thread.sleep(20)
            }
            t += 30
            sendToView(rootView, buildEvent(dt, t, MotionEvent.ACTION_POINTER_UP or (1 shl 8), floatArrayOf(cx - 280f, cx + 280f), floatArrayOf(cy, cy)))
            t += 30
            sendToView(rootView, buildEvent(dt, t, MotionEvent.ACTION_UP, floatArrayOf(cx - 280f), floatArrayOf(cy)))

            val afterPinchOut = zoomState.scale
            println("PINCH_TEST afterPinchOut scale=$afterPinchOut")
            assertTrue("Expected pinch-out to scale > 1.5f, got $afterPinchOut", afterPinchOut > 1.5f)

            // Pan while zoomed (single finger drag) -> offset changes
            val t2 = SystemClock.uptimeMillis()
            sendToView(rootView, buildEvent(t2, t2, MotionEvent.ACTION_DOWN, floatArrayOf(cx), floatArrayOf(cy)))
            for (step in 1..6) {
                sendToView(rootView, buildEvent(t2, t2 + step * 30L, MotionEvent.ACTION_MOVE, floatArrayOf(cx + step * 12f), floatArrayOf(cy)))
            }
            sendToView(rootView, buildEvent(t2, t2 + 220L, MotionEvent.ACTION_UP, floatArrayOf(cx + 72f), floatArrayOf(cy)))
            println("PINCH_TEST pan offset=${zoomState.offset}")
            assertTrue("Expected non-zero pan offset while zoomed", zoomState.offset != androidx.compose.ui.geometry.Offset.Zero)

            // Pinch-in back toward 1x
            val dt3 = SystemClock.uptimeMillis()
            var t3 = dt3
            sendToView(rootView, buildEvent(dt3, t3, MotionEvent.ACTION_DOWN, floatArrayOf(cx - 280f), floatArrayOf(cy)))
            t3 += 30
            sendToView(rootView, buildEvent(dt3, t3, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), floatArrayOf(cx - 280f, cx + 280f), floatArrayOf(cy, cy)))
            for (step in 1..10) {
                t3 += 35
                val off = 280f - step * 20f
                sendToView(rootView, buildEvent(dt3, t3, MotionEvent.ACTION_MOVE, floatArrayOf(cx - off, cx + off), floatArrayOf(cy, cy)))
                Thread.sleep(20)
            }
            t3 += 30
            sendToView(rootView, buildEvent(dt3, t3, MotionEvent.ACTION_POINTER_UP or (1 shl 8), floatArrayOf(cx - 80f, cx + 80f), floatArrayOf(cy, cy)))
            t3 += 30
            sendToView(rootView, buildEvent(dt3, t3, MotionEvent.ACTION_UP, floatArrayOf(cx - 80f), floatArrayOf(cy)))

            println("PINCH_TEST afterPinchIn scale=${zoomState.scale}")
            assertTrue("Expected pinch-in to reduce scale, got ${zoomState.scale}", zoomState.scale < afterPinchOut)
        } finally {
            scenario.close()
        }
    }

    private fun ActivityScenario<MainActivity>.onActivityGetView(): View {
        var v: View? = null
        val root = java.util.concurrent.atomic.AtomicReference<View>()
        this.onActivity { activity ->
            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            root.set(content.getChildAt(0) ?: content)
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        return root.get()
    }
}
