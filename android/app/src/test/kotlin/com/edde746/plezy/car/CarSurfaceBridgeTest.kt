package com.edde746.plezy.car

import android.graphics.SurfaceTexture
import android.view.Surface
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CarSurfaceBridgeTest {

  /** A [Surface] whose validity the test controls: what the constructor
   * reports on its own is not something to depend on. The unit-test
   * classpath and the default test SDK both predate the convenient
   * constructors, so the texture-backed one is the only reachable pair. */
  private class TestSurface(private val valid: Boolean = true) : Surface(SurfaceTexture(0)) {
    override fun isValid(): Boolean = valid
  }

  /** The bridge is a singleton, so every registration is tracked and dropped
   * with the test — a stale listener would otherwise keep seeing the next
   * test's surfaces. */
  private val registered = mutableListOf<CarSurfaceBridge.CarSurfaceListener>()

  private fun watch(listener: CarSurfaceBridge.CarSurfaceListener) {
    registered.add(listener)
    CarSurfaceBridge.addListener(listener)
  }

  @After
  fun tearDown() {
    for (listener in registered) CarSurfaceBridge.removeListener(listener)
    registered.clear()
    CarSurfaceBridge.onSurfaceChanged = null
    CarSurfaceBridge.onTogglePlayPause = null
    CarSurfaceBridge.onSurfaceDestroyed()
  }

  @Test
  fun surfaceAvailabilityNotifiesListenersAndPushesToDart() {
    val surface = TestSurface()
    var pushed: Boolean? = null
    CarSurfaceBridge.onSurfaceChanged = { pushed = it }
    val seen = mutableListOf<Triple<Surface?, Int, Int>>()
    watch { s, w, h -> seen.add(Triple(s, w, h)) }

    CarSurfaceBridge.onSurfaceAvailable(surface, 1280, 720)

    assertTrue(CarSurfaceBridge.isAttached)
    assertSame(surface, CarSurfaceBridge.currentSurface())
    assertEquals(1280, CarSurfaceBridge.currentWidth())
    assertEquals(720, CarSurfaceBridge.currentHeight())
    assertEquals(true, pushed)
    // Two notifications: the watch above registered before the surface
    // existed, so its addListener replay delivered the bridge's then-empty
    // state, and the availability itself delivered the surface, size and all.
    assertEquals(2, seen.size)
    assertNull(seen[0].first)
    assertEquals(0, seen[0].second)
    assertSame(surface, seen[1].first)
    assertEquals(1280, seen[1].second)
    assertEquals(720, seen[1].third)
  }

  @Test
  fun lateJoinerReplaysTheCurrentSurface() {
    val surface = TestSurface()
    CarSurfaceBridge.onSurfaceAvailable(surface, 640, 360)
    val seen = mutableListOf<Surface?>()
    watch { s, _, _ -> seen.add(s) }
    assertEquals(1, seen.size)
    assertSame(surface, seen[0])
  }

  @Test
  fun destroyClearsTheSurfaceAndNotifiesListeners() {
    CarSurfaceBridge.onSurfaceAvailable(TestSurface(), 640, 360)
    var pushed: Boolean? = null
    CarSurfaceBridge.onSurfaceChanged = { pushed = it }
    var clears = 0
    watch { s, _, _ -> if (s == null) clears++ }

    CarSurfaceBridge.onSurfaceDestroyed()

    assertEquals(false, CarSurfaceBridge.isAttached)
    assertNull(CarSurfaceBridge.currentSurface())
    assertEquals(0, CarSurfaceBridge.currentWidth())
    assertEquals(0, CarSurfaceBridge.currentHeight())
    assertEquals(false, pushed)
    assertEquals(1, clears)

    // A second destroy — a screen torn down after the host already reclaimed
    // the surface — is a no-op, not a second notification.
    CarSurfaceBridge.onSurfaceDestroyed()
    assertEquals(1, clears)
  }

  @Test
  fun removedListenerStopsReceivingEvents() {
    var events = 0
    val listener = CarSurfaceBridge.CarSurfaceListener { _, _, _ -> events++ }
    CarSurfaceBridge.addListener(listener)
    // The addListener replay above already counted as one event.
    assertEquals(1, events)
    CarSurfaceBridge.onSurfaceAvailable(TestSurface(), 100, 100)
    assertEquals(2, events)
    CarSurfaceBridge.removeListener(listener)
    CarSurfaceBridge.onSurfaceDestroyed()
    CarSurfaceBridge.onSurfaceAvailable(TestSurface(), 100, 100)
    assertEquals(2, events)
  }

  @Test
  fun tapRoutesToTheToggleHook() {
    var toggles = 0
    CarSurfaceBridge.onTogglePlayPause = { toggles++ }
    CarSurfaceBridge.requestTogglePlayPause()
    assertEquals(1, toggles)
  }

  @Test
  fun invalidSurfaceIsNotAttached() {
    var attached: Boolean? = null
    CarSurfaceBridge.onSurfaceChanged = { attached = it }
    CarSurfaceBridge.onSurfaceAvailable(TestSurface(valid = false), 100, 100)
    // An invalid surface changes nothing and notifies nothing: the state the
    // bridge already held stays the state.
    assertEquals(false, CarSurfaceBridge.isAttached)
    assertNull(CarSurfaceBridge.currentSurface())
    assertNull(attached)
  }

  @Test
  fun nullSurfaceIsNotAttached() {
    var attached: Boolean? = null
    CarSurfaceBridge.onSurfaceChanged = { attached = it }
    // What a SurfaceContainer without a surface yet looks like from the
    // screen's callback: nothing to remember, nothing to notify.
    CarSurfaceBridge.onSurfaceAvailable(null, 100, 100)
    assertEquals(false, CarSurfaceBridge.isAttached)
    assertNull(CarSurfaceBridge.currentSurface())
    assertNull(attached)
  }
}
