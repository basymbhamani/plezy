package com.edde746.plezy.car

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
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
  }

  /** This screen's registration as the idle-template listener; replaced by the next session. */
  private val onPlayerOpenChanged = { _: Boolean -> invalidate() }

  private val surfaceCallback = object : SurfaceCallback {
    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
      CarSurfaceBridge.onSurfaceAvailable(
        surfaceContainer.surface,
        surfaceContainer.width,
        surfaceContainer.height
      )
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
      CarSurfaceBridge.onSurfaceDestroyed()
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
    carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCallback)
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

  override fun onDestroy(owner: LifecycleOwner) {
    // The host may not fire onSurfaceDestroyed for a screen that is torn down
    // under it; the bridge is idempotent, so clearing both is safe.
    carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
    CarSurfaceBridge.onSurfaceDestroyed()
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