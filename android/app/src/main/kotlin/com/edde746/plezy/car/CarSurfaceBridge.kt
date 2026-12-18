package com.edde746.plezy.car

import android.view.Surface
import androidx.car.app.SurfaceCallback
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The Android Auto surface the head unit lends to Plezy, and the player cores
 * that watch for it.
 *
 * On phone projection the head unit renders nothing but what Plezy's
 * [PlezyCarAppService] screen draws, while the Flutter activity stays alive in
 * the background. The car screen hands out a [Surface] through the
 * [androidx.car.app.AppManager] surface callback — a lifecycle of its own,
 * independent of the activity's SurfaceView — and while it is held it is the
 * display for the app's whole picture.
 *
 * The bridge is the one place both sides meet: [PlezyCarScreen] publishes
 * surface lifecycle here (main thread), and the player plugins subscribe as
 * [CarSurfaceListener]s to retarget whichever core they own. Plugins subscribe
 * at engine attach and [addListener] replays the current state, so a core
 * created while the car screen is already up (or a surface that appeared while
 * no engine existed) still finds the picture without waiting for the next
 * event.
 */
object CarSurfaceBridge {

  fun interface CarSurfaceListener {
    fun onCarSurfaceChanged(surface: Surface?, width: Int, height: Int)
  }

  private val listeners = CopyOnWriteArrayList<CarSurfaceListener>()

  @Volatile private var surface: Surface? = null
  @Volatile private var width: Int = 0
  @Volatile private var height: Int = 0

  /**
   * The [SurfaceCallback] instance the host currently holds for this process, tracked so a screen
   * that is torn down under a newer session's screen does not clear the newer registration. The
   * host keeps whatever [androidx.car.app.AppManager.setSurfaceCallback] last handed it, and a
   * stale teardown arriving after the next session's registration would otherwise unregister the
   * live callback and leave the head unit's surface undispatched for the whole session.
   */
  @Volatile var hostCallback: SurfaceCallback? = null

  /**
   * Hooks wired by PlezyActivity while its engine lives; all fire on the main
   * thread. [onSurfaceChanged] tells Dart whether the head unit is showing
   * Plezy — the player reads that to tell "backgrounded" from "playing on the
   * car screen" — and the transport hooks route a tap on the car screen to
   * Dart's playback controls: the middle of the screen toggles play/pause,
   * the outer quarters skip one configured step.
   */
  @Volatile var onSurfaceChanged: ((Boolean) -> Unit)? = null
  @Volatile var onTogglePlayPause: (() -> Unit)? = null
  @Volatile var onSkipForward: (() -> Unit)? = null
  @Volatile var onSkipBackward: (() -> Unit)? = null

  /**
   * Whether a video player is open to drive, announced by Dart when the open
   * player screen registers or releases itself. [PlezyCarScreen] spends its
   * idle template on the message that replaces the black surface until one is.
   */
  @Volatile var playerOpen: Boolean = false
    set(value) {
      if (field == value) return
      field = value
      onPlayerOpenChanged?.invoke(value)
    }

  /** Notified on every [playerOpen] change so the car screen re-renders. Main thread. */
  @Volatile var onPlayerOpenChanged: ((Boolean) -> Unit)? = null

  /** Whether the head unit currently holds Plezy's surface. */
  val isAttached: Boolean
    get() = surface?.isValid == true

  /**
   * Whether a Flutter engine is alive to receive surface events and transport
   * taps: PlezyActivity wires [onSurfaceChanged]/[onTogglePlayPause] while its
   * engine lives. [PlezyCarScreen] reads it to tell "the app is already up"
   * from "the head unit created this session on a cold phone", which is when
   * the activity has to be launched to have a player at all.
   */
  val hasDartHooks: Boolean
    get() = onSurfaceChanged != null || onTogglePlayPause != null

  fun currentSurface(): Surface? = surface?.takeIf { it.isValid }

  fun currentWidth(): Int = width

  fun currentHeight(): Int = height

  /**
   * Subscribes to surface changes, replaying the current state immediately so
   * a late joiner — a core created mid-session — sees the same picture as the
   * others.
   */
  fun addListener(listener: CarSurfaceListener) {
    if (!listeners.addIfAbsent(listener)) return
    listener.onCarSurfaceChanged(currentSurface(), width, height)
  }

  fun removeListener(listener: CarSurfaceListener) {
    listeners.remove(listener)
  }

  /** Called by [PlezyCarScreen] when the head unit offers its surface. Main thread. */
  fun onSurfaceAvailable(surface: Surface?, width: Int, height: Int) {
    if (surface == null || !surface.isValid) return
    // The one place the framework's own surface geometry lands: everything
    // the picture is rendered at starts here, and the projection scales it
    // onto the head unit from here. Ungated on purpose — it is one line per
    // handoff and the pixelation questions answer from it.
    android.util.Log.i("CarSurfaceBridge", "Car surface offered: ${width}x${height}")
    this.surface = surface
    this.width = width
    this.height = height
    val attached = currentSurface()
    for (listener in listeners) listener.onCarSurfaceChanged(attached, width, height)
    onSurfaceChanged?.invoke(true)
  }

  /** Called by [PlezyCarScreen] when the head unit takes its surface back. Main thread. */
  fun onSurfaceDestroyed() {
    if (surface == null) return
    surface = null
    width = 0
    height = 0
    for (listener in listeners) listener.onCarSurfaceChanged(null, 0, 0)
    onSurfaceChanged?.invoke(false)
  }

  /** A tap anywhere on the car screen: route it to Dart's play/pause toggle. */
  fun requestTogglePlayPause() {
    onTogglePlayPause?.invoke()
  }

  /** A tap in the car screen's skip zones: route it to Dart's seek controls. */
  fun requestSkipForward() {
    onSkipForward?.invoke()
  }

  fun requestSkipBackward() {
    onSkipBackward?.invoke()
  }
}