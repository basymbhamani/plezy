import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:plezy/services/car_auto_service.dart';

/// A target that counts taps instead of playing a video.
class FakeTarget implements CarPlaybackTarget {
  int toggles = 0;
  int skipForwards = 0;
  int skipBackwards = 0;

  @override
  void togglePlayPauseFromCar() => toggles++;

  @override
  void skipForwardFromCar() => skipForwards++;

  @override
  void skipBackwardFromCar() => skipBackwards++;
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  late List<String> calls;

  /// The platform answer to the initial `isSurfaceAttached` read.
  void answerWith(bool attached) {
    messenger.setMockMethodCallHandler(CarAutoService.channel, (call) async {
      calls.add(call.method);
      if (call.method == 'isSurfaceAttached') return attached;
      return null;
    });
  }

  /// Delivers what PlezyActivity pushes when the head unit takes or gives back
  /// the surface, or when the car screen is tapped.
  Future<void> push(String method, [Object? arguments]) async {
    await messenger.handlePlatformMessage(
      CarAutoService.channel.name,
      CarAutoService.channel.codec.encodeMethodCall(MethodCall(method, arguments)),
      (_) {},
    );
  }

  setUp(() {
    calls = [];
    CarAutoService.instance.debugReset();
    CarAutoService.debugAndroidOverride = true;
  });

  tearDown(() {
    messenger.setMockMethodCallHandler(CarAutoService.channel, null);
    CarAutoService.instance.debugReset();
  });

  test('stays detached off Android and never touches the platform', () async {
    answerWith(true);
    CarAutoService.debugAndroidOverride = false;

    CarAutoService.instance.ensureStarted();
    await pumpEventQueue();

    expect(calls, isEmpty, reason: 'a phone without a head unit must not query the bridge');
    expect(CarAutoService.instance.isSurfaceAttached, isFalse);
  });

  test('reads the surface state on start, so an early attach is not lost', () async {
    answerWith(true);

    CarAutoService.instance.ensureStarted();
    await pumpEventQueue();

    expect(calls, ['isSurfaceAttached']);
    expect(CarAutoService.instance.isSurfaceAttached, isTrue);
  });

  test('ensureStarted is idempotent', () async {
    answerWith(false);

    CarAutoService.instance
      ..ensureStarted()
      ..ensureStarted();
    await pumpEventQueue();

    expect(calls, ['isSurfaceAttached'], reason: 'one read, whoever asks first');
  });

  test('platform pushes flip the state and notify listeners', () async {
    answerWith(false);
    CarAutoService.instance.ensureStarted();
    await pumpEventQueue();

    final seen = <bool>[];
    void listener() => seen.add(CarAutoService.instance.surfaceAttachedListenable.value);
    CarAutoService.instance.surfaceAttachedListenable.addListener(listener);
    addTearDown(() => CarAutoService.instance.surfaceAttachedListenable.removeListener(listener));

    await push('onSurfaceChanged', true);
    await push('onSurfaceChanged', true);
    await push('onSurfaceChanged', false);

    expect(seen, [true, false], reason: 'no notification for a repeat of the current state');
    expect(CarAutoService.instance.isSurfaceAttached, isFalse);
  });

  test('a car-screen tap drives the registered target', () async {
    answerWith(false);
    CarAutoService.instance.ensureStarted();
    await pumpEventQueue();

    final target = FakeTarget();
    CarAutoService.instance.setTarget(target);

    await push('togglePlayPause');
    expect(target.toggles, 1);
  });

  test('skip-zone taps drive the registered target', () async {
    answerWith(false);
    CarAutoService.instance.ensureStarted();
    await pumpEventQueue();

    final target = FakeTarget();
    CarAutoService.instance.setTarget(target);

    await push('skipForward');
    await push('skipBackward');
    expect(target.skipForwards, 1);
    expect(target.skipBackwards, 1);
  });

  test('the car screen hears when a player opens and closes', () async {
    answerWith(false);
    CarAutoService.instance.ensureStarted();
    await pumpEventQueue();

    final target = FakeTarget();
    CarAutoService.instance.setTarget(target);
    await pumpEventQueue();
    expect(calls.where((call) => call == 'setPlayerOpen').length, 1,
        reason: 'the idle template must flip as soon as the player registers');

    CarAutoService.instance.clearTarget(target);
    await pumpEventQueue();
    expect(calls.where((call) => call == 'setPlayerOpen').length, 2);
  });

  test('a tap with no target is dropped, not thrown', () async {
    answerWith(false);
    CarAutoService.instance.ensureStarted();
    await pumpEventQueue();

    await push('togglePlayPause');
    // No assertion beyond survival: the point is the unhandled push.
    expect(CarAutoService.instance.isSurfaceAttached, isFalse);
  });

  test('clearTarget releases only the current registration', () async {
    answerWith(false);
    CarAutoService.instance.ensureStarted();
    await pumpEventQueue();

    final first = FakeTarget();
    final second = FakeTarget();
    CarAutoService.instance
      ..setTarget(first)
      ..setTarget(second)
      // A replaced screen tearing down must not take the successor with it.
      ..clearTarget(first);

    await push('togglePlayPause');
    expect(first.toggles, 0);
    expect(second.toggles, 1);

    CarAutoService.instance.clearTarget(second);
    await push('togglePlayPause');
    expect(second.toggles, 1, reason: 'the released target stops receiving taps');
  });

  test('a missing platform channel degrades to detached instead of throwing', () async {
    messenger.setMockMethodCallHandler(CarAutoService.channel, null);

    CarAutoService.instance.ensureStarted();
    await pumpEventQueue();

    expect(CarAutoService.instance.isSurfaceAttached, isFalse);
  });
}
