package com.edde746.plezy.car

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.edde746.plezy.PlezyActivity

/**
 * Plezy on the head unit: a full-bleed video surface instead of a list of
 * rows.
 *
 * Android Auto only gives a drawable [android.view.Surface] to navigation/POI-category
 * apps (the dedicated video category is still rolling out), so the screen
 * claims the navigation template and spends it on the picture: a disabled,
 * fully transparent action strip keeps the template chrome out of the way,
 * and the [SurfaceCallback] hands the surface wholesale to
 * [CarSurfaceBridge], where the player core retargets its video output onto
 * it. The screen draws nothing itself — the core owns every pixel.
 *
 * A tap is a transport control without any on-screen buttons: the middle of
 * the screen toggles play/pause, the outer quarters skip one configured step
 * backwards/forwards. When no player is open to drive the surface, the screen
 * says so in a message instead of holding the head unit with a black picture.
 */
class PlezyCarScreen(carContext: CarContext) : Screen(carContext), DefaultLifecycleObserver {

  private companion object {
    /** How much of the screen's width each skip zone covers; the rest toggles. */
    const val SKIP_ZONE_FRACTION = 0.25f

    const val TAG = "PlezyCarScreen"

    /**
     * How long after the session resumes to wait for the head unit's surface handoff before
     * re-asserting the registration. The warm flow (app already running when the car screen
     * opens) creates the surface holder and dispatches it in one tight window while the session
     * is still being set up; if the handoff is missed there, an in-place template change never
     * recreates the surface, so the session would sit without a picture forever. This delay is
     * past that window and well under a frame the driver would notice.
     */
    const val SURFACE_WATCHDOG_MS = 700L
  }

  /** This screen's registration as the idle-template listener; replaced by the next session. */
  private val onPlayerOpenChanged = { _: Boolean -> invalidate() }

  /** Dedup state for the host's area-change logging; the template is static, repeats are noise. */
  private var lastVisibleArea: Rect? = null
  private var lastStableArea: Rect? = null

  private val handler = Handler(Looper.getMainLooper())

  /**
   * Warm-flow recovery: the head unit creates the template's surface holder and dispatches it to
   * the registered callback in one tight window while the session is still being set up. When the
   * app was already running, that window can close before the handoff lands — and an in-place
   * template change (idle message to video surface) never recreates the holder, so there is no
   * second dispatch and the session sits without a picture forever. Re-asserting the registration
   * after the session is up gives the host a fresh callback to dispatch against.
   */
  private val surfaceWatchdog = Runnable {
    if (CarSurfaceBridge.isAttached) {
      Log.i(TAG, "surface watchdog: host surface already attached, nothing to do")
      return@Runnable
    }
    Log.i(
      TAG,
      "surface watchdog: no surface ${SURFACE_WATCHDOG_MS}ms after resume — " +
        "re-asserting registration and invalidating"
    )
    registerSurfaceCallback()
    invalidate()
  }

  /**
   * Hands this screen's callback to the host and tracks it on the bridge, so a screen torn down
   * under a newer session's screen does not unregister the newer registration (the host keeps
   * whatever [AppManager.setSurfaceCallback] last handed it).
   */
  private fun registerSurfaceCallback() {
    carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCallback)
    CarSurfaceBridge.hostCallback = surfaceCallback
    Log.i(TAG, "surface callback registered with host")
  }

  private val surfaceCallback = object : SurfaceCallback {
    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
      val surface = surfaceContainer.surface
      // Logged before the bridge's validity gate so a dispatch with a dead surface is
      // distinguishable from a dispatch that never arrived at all.
      Log.i(
        TAG,
        "host onSurfaceAvailable: surfaceValid=${surface?.isValid} " +
          "${surfaceContainer.width}x${surfaceContainer.height}"
      )
      CarSurfaceBridge.onSurfaceAvailable(
        surface,
        surfaceContainer.width,
        surfaceContainer.height
      )
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
      Log.i(TAG, "host onSurfaceDestroyed")
      CarSurfaceBridge.onSurfaceDestroyed()
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
      // Proof the host holds a live callback even when the surface handoff itself is missed.
      if (visibleArea != lastVisibleArea) {
        lastVisibleArea = Rect(visibleArea)
        Log.i(TAG, "host onVisibleAreaChanged: $visibleArea")
      }
    }

    override fun onStableAreaChanged(stableArea: Rect) {
      if (stableArea != lastStableArea) {
        lastStableArea = Rect(stableArea)
        Log.i(TAG, "host onStableAreaChanged: $stableArea")
      }
    }

    override fun onClick(x: Float, y: Float) {
      // The driver should not have to aim: the skip zones are wide, and a tap
      // with no size to zone against stays a play/pause toggle.
      val width = CarSurfaceBridge.currentWidth()
      when {
        width <= 0 -> CarSurfaceBridge.requestTogglePlayPause()
        x < width * SKIP_ZONE_FRACTION -> CarSurfaceBridge.requestSkipBackward()
        x > width * (1f - SKIP_ZONE_FRACTION) -> CarSurfaceBridge.requestSkipForward()
        else -> CarSurfaceBridge.requestTogglePlayPause()
      }
    }
  }

  init {
    lifecycle.addObserver(this)
    CarSurfaceBridge.onPlayerOpenChanged = onPlayerOpenChanged
  }

  override fun onCreate(owner: LifecycleOwner) {
    Log.i(TAG, "screen onCreate: hasDartHooks=${CarSurfaceBridge.hasDartHooks}")
    registerSurfaceCallback()
    // A session can be created on a cold phone — the head unit's app tap may
    // reach only the service, leaving no engine (and no player) to feed the
    // surface. Launch the app's own activity then; singleTop reuses the
    // running one, so an app that is already up is merely confirmed, never
    // duplicated. The hooks answer exactly that question: they live and die
    // with the engine.
    //
    // The launch goes through the plain application context, not carContext:
    // CarContext tags every start with the head unit's virtual display as the
    // launch display, and Android 15+ denies that unless the caller already
    // has a task on the display — a cold phone never does, so SafeActivityOptions
    // throws SecurityException and the session degrades to the error template.
    // A context without the display option launches on the default display
    // (the phone's screen under projection, the car's screen on Automotive OS),
    // which is where the engine and player have to live either way.
    if (!CarSurfaceBridge.hasDartHooks) {
      carContext.applicationContext.startActivity(
        Intent(carContext, PlezyActivity::class.java)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      )
    }
  }

  override fun onStart(owner: LifecycleOwner) {
    Log.i(TAG, "screen onStart")
  }

  override fun onResume(owner: LifecycleOwner) {
    Log.i(TAG, "screen onResume: surfaceAttached=${CarSurfaceBridge.isAttached}")
    handler.removeCallbacks(surfaceWatchdog)
    if (!CarSurfaceBridge.isAttached) {
      handler.postDelayed(surfaceWatchdog, SURFACE_WATCHDOG_MS)
    }
  }

  override fun onPause(owner: LifecycleOwner) {
    Log.i(TAG, "screen onPause")
    handler.removeCallbacks(surfaceWatchdog)
  }

  override fun onStop(owner: LifecycleOwner) {
    Log.i(TAG, "screen onStop")
    handler.removeCallbacks(surfaceWatchdog)
  }

  override fun onDestroy(owner: LifecycleOwner) {
    Log.i(TAG, "screen onDestroy")
    handler.removeCallbacks(surfaceWatchdog)
    // Only unregister if this screen's callback is still the one the host holds: a session torn
    // down under a newer session's screen must not clear the newer registration, or the head
    // unit's surface goes undispatched for the rest of the newer session.
    if (CarSurfaceBridge.hostCallback === surfaceCallback) {
      // The host may not fire onSurfaceDestroyed for a screen that is torn down under it; the
      // bridge is idempotent, so clearing both is safe.
      carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
      CarSurfaceBridge.hostCallback = null
      CarSurfaceBridge.onSurfaceDestroyed()
    } else {
      Log.i(TAG, "screen onDestroy: newer screen owns the host callback; leaving it in place")
    }
    if (CarSurfaceBridge.onPlayerOpenChanged === onPlayerOpenChanged) {
      CarSurfaceBridge.onPlayerOpenChanged = null
    }
  }

  override fun onGetTemplate(): Template {
    // No player open to drive the surface: say so, instead of holding the
    // head unit's screen with a black picture. The moment the player screen
    // registers itself the template flips back to the surface.
    if (!CarSurfaceBridge.playerOpen) {
      return MessageTemplate.Builder("Play something from your phone").build()
    }
    // A navigation template whose only action is disabled and fully
    // transparent, so nothing but the surface the bridge owns is drawn.
    val strip = ActionStrip.Builder()
      .addAction(
        Action.Builder()
          .setIcon(transparentIcon())
          .setFlags(Action.FLAG_PRIMARY)
          .setBackgroundColor(CarColor.createCustom(Color.TRANSPARENT, Color.TRANSPARENT))
          .setEnabled(false)
          .build()
      )
      .build()
    return NavigationTemplate.Builder()
      .setActionStrip(strip)
      .build()
  }

  private fun transparentIcon(): CarIcon {
    val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    return CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
  }
}