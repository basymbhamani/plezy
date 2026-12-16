import 'dart:async';
import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import '../utils/app_logger.dart';

/// What a tap on the Android Auto car screen acts on: the open video player.
abstract class CarPlaybackTarget {
  /// A tap in the middle of the car screen.
  void togglePlayPauseFromCar();

  /// A tap in the car screen's forward skip zone.
  void skipForwardFromCar();

  /// A tap in the car screen's backward skip zone.
  void skipBackwardFromCar();
}

/// Live Android Auto (phone projection) state, mirrored from the Android side.
///
/// On phone projection the head unit renders only Plezy's CarAppService, while
/// the Flutter activity keeps running in the background — so lifecycle state
/// alone cannot tell "the user left the app" from "the user is watching on the
/// car screen". The native CarSurfaceBridge knows the difference; this service
/// carries that knowledge to Dart, where the player reads it to keep playback
/// (and the media session) alive while the phone itself is backgrounded, and
/// routes the car screen's transport taps back into the player.
///
/// Mirrors CarUxRestrictionsService: the platform owns the signal, Dart only
/// reflects it.
class CarAutoService {
  CarAutoService._();

  static final CarAutoService instance = CarAutoService._();

  @visibleForTesting
  static const MethodChannel channel = MethodChannel('com.plezy/car_auto');

  final ValueNotifier<bool> _surfaceAttached = ValueNotifier<bool>(false);
  bool _started = false;
  CarPlaybackTarget? _target;

  @visibleForTesting
  static bool? debugAndroidOverride;

  bool get _isAndroid => debugAndroidOverride ?? Platform.isAndroid;

  /// Whether the head unit currently shows Plezy's car screen.
  ///
  /// Synchronous: false until the first platform answer lands (the initial
  /// read in [ensureStarted], then every bridge event).
  bool get isSurfaceAttached => _surfaceAttached.value;

  /// Notifies on every surface attach/detach.
  ValueListenable<bool> get surfaceAttachedListenable => _surfaceAttached;

  /// Begins listening to the platform. Idempotent, and a no-op off Android.
  void ensureStarted() {
    if (_started || !_isAndroid) return;
    _started = true;
    channel.setMethodCallHandler(_handlePlatformCall);
    unawaited(_readInitialSurfaceState());
  }

  /// Registers the screen whose player the car screen's taps drive. One at a
  /// time: the open video player owns video, so it owns the transport. The
  /// platform hears about it — the car screen spends its idle template on a
  /// message while no player is open.
  void setTarget(CarPlaybackTarget? target) {
    _target = target;
    _announcePlayerOpen(target != null);
  }

  /// Releases [target] only if it is still the registration — a replaced
  /// screen must not tear down its successor's registration.
  void clearTarget(CarPlaybackTarget target) {
    if (_target == target) {
      _target = null;
      _announcePlayerOpen(false);
    }
  }

  void _announcePlayerOpen(bool open) {
    if (!_isAndroid) return;
    unawaited(channel.invokeMethod<void>('setPlayerOpen', open).catchError((_) {}));
  }

  /// A surface that appeared before this service started listening is not
  /// lost: the platform answers with the current state.
  Future<void> _readInitialSurfaceState() async {
    try {
      final attached = await channel.invokeMethod<bool>('isSurfaceAttached');
      _applySurfaceAttached(attached == true);
    } on MissingPluginException {
      // An engine without the car channel (tests, desktop hosts): stay detached.
    } catch (e, stackTrace) {
      appLogger.w('Failed to read Android Auto surface state', error: e, stackTrace: stackTrace);
    }
  }

  Future<dynamic> _handlePlatformCall(MethodCall call) async {
    switch (call.method) {
      case 'onSurfaceChanged':
        _applySurfaceAttached(call.arguments == true);
      case 'togglePlayPause':
        _target?.togglePlayPauseFromCar();
      case 'skipForward':
        _target?.skipForwardFromCar();
      case 'skipBackward':
        _target?.skipBackwardFromCar();
    }
    return null;
  }

  void _applySurfaceAttached(bool attached) {
    if (_surfaceAttached.value == attached) return;
    appLogger.d('Android Auto surface ${attached ? 'attached' : 'detached'}');
    _surfaceAttached.value = attached;
  }

  @visibleForTesting
  void debugReset() {
    debugAndroidOverride = null;
    _started = false;
    _target = null;
    _surfaceAttached.value = false;
    channel.setMethodCallHandler(null);
  }
}
