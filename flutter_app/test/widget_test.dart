import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:netpulse_ai/main.dart';
import 'package:netpulse_ai/models/radio_schedule.dart';
import 'package:netpulse_ai/screens/home_screen.dart';
import 'package:netpulse_ai/services/ai_backend_service.dart';
import 'package:netpulse_ai/services/native_radio_service.dart';
import 'package:netpulse_ai/state/netpulse_provider.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

class FakeNativeRadioService extends NativeRadioService {
  FakeNativeRadioService({required this.accessibilityEnabled, this.dndGranted = true});

  final bool accessibilityEnabled;
  final bool dndGranted;
  final List<Map<String, dynamic>> calls = [];

  @override
  Future<DeviceRadioStatus> getDeviceStatus() async {
    return DeviceRadioStatus(
      wifi: true,
      bluetooth: true,
      mobileData: true,
      location: true,
      nfc: true,
      dnd: false,
      batteryLevel: 82,
      androidSdk: 36,
      androidRelease: '16',
      accessibilityEnabled: accessibilityEnabled,
      exactAlarmGranted: true,
      dndPolicyGranted: dndGranted,
      rootAvailable: false,
    );
  }

  @override
  Future<Map<String, String>> executeTargets(
    List<String> targets, {
    bool turnOn = false,
    bool allowSettingsFallback = true,
    bool virtualOnly = true,
  }) async {
    calls.add({
      'targets': targets,
      'turnOn': turnOn,
      'allowSettingsFallback': allowSettingsFallback,
      'virtualOnly': virtualOnly,
    });
    if (targets.contains('dnd')) {
      return {'dnd': dndGranted ? 'toggled_native' : 'needs_dnd_permission'};
    }
    if (virtualOnly) {
      return {
        for (final t in targets)
          t: (t == 'wifi' || t == 'mobile_data')
              ? 'toggled_virtual_vpn'
              : 'toggled_virtual_native',
      };
    }
    return {
      for (final t in targets)
        t: accessibilityEnabled ? 'queued_accessibility' : 'needs_accessibility',
    };
  }

  @override
  Future<void> requestRuntimePermissions() async {}

  @override
  Future<void> setGeminiConfig({
    required String apiKey,
    required bool enabled,
    String model = 'gemini-2.5-flash',
  }) async {}

  int verifyCalls = 0;
  bool simulateInitialWifiMismatch = false;

  @override
  Future<Map<String, dynamic>> verifyTargetsState(
    List<String> targets, {
    required bool expectedOn,
  }) async {
    verifyCalls++;
    if (simulateInitialWifiMismatch && verifyCalls == 1 && targets.contains('wifi')) {
      return {
        'verified': false,
        'mismatches': ['wifi'],
      };
    }
    return {'verified': true, 'mismatches': <String>[]};
  }

  @override
  Future<void> requestShizukuPermission() async {}
}

void main() {
  setUp(() {
    SharedPreferences.setMockInitialValues({});
  });

  testWidgets('NetPulse AI renders Control Hub and 12h Timers navigation', (tester) async {
    await tester.pumpWidget(const NetPulseApp());
    await tester.pump();
    expect(find.text('NetPulse AI'), findsOneWidget);
    expect(find.text('Radios'), findsOneWidget);
    expect(find.text('12h Timers'), findsOneWidget);
    expect(find.text('AI Copilot'), findsOneWidget);
  });

  test('12h AM/PM conversion and AI on-device NLP parser work accurately', () async {
    final schedNight = RadioSchedule(
      id: '1',
      label: 'Bedtime',
      hour12: 11,
      minute: 45,
      period: 'PM',
      targets: ['wifi', 'bluetooth', 'mobile_data'],
    );
    expect(schedNight.hour24, 23);
    expect(schedNight.formattedTime12h, '11:45 PM');

    final schedMidnight = RadioSchedule(
      id: '2',
      label: 'Midnight',
      hour12: 12,
      minute: 0,
      period: 'AM',
      targets: ['wifi'],
    );
    expect(schedMidnight.hour24, 0);

    final schedNoon = RadioSchedule(
      id: '3',
      label: 'Noon',
      hour12: 12,
      minute: 0,
      period: 'PM',
      targets: ['bluetooth'],
    );
    expect(schedNoon.hour24, 12);

    final ai = AiBackendService(baseUrl: 'http://127.0.0.1:59999');
    final parsed = await ai.parseNaturalLanguageSchedule(
      'Turn off Wi-Fi and Bluetooth at 10:30 PM every night',
    );
    expect(parsed.schedule.hour12, 10);
    expect(parsed.schedule.minute, 30);
    expect(parsed.schedule.period, 'PM');
    expect(parsed.schedule.repeatDaily, isTrue);
    expect(parsed.executeNow, isFalse);

    final immediate = await ai.parseNaturalLanguageSchedule('turn off all radios');
    expect(immediate.executeNow, isTrue);
    expect(immediate.schedule.turnOn, isFalse);
    expect(
      immediate.schedule.targets,
      containsAll(['wifi', 'bluetooth', 'mobile_data', 'location', 'nfc']),
    );
  });

  test('killAllRadiosNow uses Virtual Silent Mode by default without opening tiles', () async {
    final fakeNative = FakeNativeRadioService(accessibilityEnabled: false, dndGranted: true);
    final provider = NetPulseProvider(
      nativeService: fakeNative,
      aiService: AiBackendService(baseUrl: 'http://127.0.0.1:59999'),
    );
    await provider.init();
    expect(provider.virtualOnly, isTrue);

    final res = await provider.killAllRadiosNow();
    expect(res['wifi'], 'toggled_virtual_vpn');
    expect(res['mobile_data'], 'toggled_virtual_vpn');
    expect(res['bluetooth'], 'toggled_virtual_native');
    expect(fakeNative.calls.first['virtualOnly'], isTrue);
    expect(provider.lastVerificationPassed, isTrue);
  });

  test('killAllRadiosNow turns off all radios via Accessibility when virtualOnly is false', () async {
    final fakeNative = FakeNativeRadioService(accessibilityEnabled: true, dndGranted: true);
    final provider = NetPulseProvider(
      nativeService: fakeNative,
      aiService: AiBackendService(baseUrl: 'http://127.0.0.1:59999'),
    );
    await provider.init();
    await provider.setVirtualOnly(false);
    final res = await provider.killAllRadiosNow();

    expect(res.values.every((v) => v == 'queued_accessibility'), isTrue);
    expect(fakeNative.calls.first['allowSettingsFallback'], isFalse);
    expect(fakeNative.calls.first['turnOn'], isFalse);
    expect(fakeNative.calls.first['targets'], ['wifi', 'bluetooth', 'mobile_data', 'location', 'nfc']);
    expect(fakeNative.calls.last['targets'], ['dnd']);
    expect(fakeNative.calls.last['turnOn'], isTrue);
    expect(provider.lastVerificationPassed, isTrue);
    expect(provider.lastVerificationSummary, contains('Verified OFF'));
  });

  test('verifyAndRetry automatically retries mismatched radio and verifies OFF', () async {
    final fakeNative = FakeNativeRadioService(accessibilityEnabled: true, dndGranted: false)
      ..simulateInitialWifiMismatch = true;
    final provider = NetPulseProvider(
      nativeService: fakeNative,
      aiService: AiBackendService(baseUrl: 'http://127.0.0.1:59999'),
    );
    await provider.init();
    await provider.setVirtualOnly(false);
    await provider.executeTargetsNow(['wifi', 'bluetooth'], turnOn: false);

    expect(fakeNative.verifyCalls, 2);
    expect(fakeNative.calls.length, 2);
    expect(fakeNative.calls[1]['targets'], ['wifi']);
    expect(provider.lastVerificationPassed, isTrue);
    expect(provider.lastVerificationSummary, contains('Verified OFF'));
  });

  testWidgets('Cut All Radios Now shows 1-tap Accessibility setup when virtualOnly is false', (tester) async {
    final fakeNative = FakeNativeRadioService(accessibilityEnabled: false);
    final provider = NetPulseProvider(
      nativeService: fakeNative,
      aiService: AiBackendService(baseUrl: 'http://127.0.0.1:59999'),
    );
    await tester.runAsync(() async {
      await provider.init();
      await provider.setVirtualOnly(false);
    });

    await tester.pumpWidget(
      ChangeNotifierProvider<NetPulseProvider>.value(
        value: provider,
        child: const MaterialApp(home: HomeScreen()),
      ),
    );
    await tester.pump(const Duration(milliseconds: 200));

    await tester.tap(find.text('Cut All Radios Now'));
    await tester.pump(const Duration(milliseconds: 500));
    await tester.pump(const Duration(milliseconds: 300));

    expect(find.text('Enable 1-Tap Direct Shutoff'), findsOneWidget);
    expect(find.text('Enable Auto-Toggle'), findsOneWidget);
  });
}
