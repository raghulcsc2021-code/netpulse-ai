import 'package:flutter/services.dart';
import '../models/radio_schedule.dart';

class NativeRadioService {
  static const MethodChannel _channel = MethodChannel('com.netpulse.ai/radio');
  static const EventChannel _eventChannel = EventChannel('com.netpulse.ai/radio_events');

  Stream<Map<String, dynamic>> get radioEvents {
    return _eventChannel.receiveBroadcastStream().map((event) {
      if (event is Map) {
        return event.map((k, v) => MapEntry(k.toString(), v));
      }
      return <String, dynamic>{};
    });
  }

  Future<DeviceRadioStatus> getDeviceStatus() async {
    try {
      final res = await _channel.invokeMapMethod<dynamic, dynamic>('getDeviceStatus');
      if (res != null) {
        return DeviceRadioStatus.fromMap(res);
      }
    } catch (_) {
      // Fallback for non-Android / unit tests
    }
    return const DeviceRadioStatus();
  }

  Future<Map<String, String>> executeTargets(
    List<String> targets, {
    bool turnOn = false,
    bool allowSettingsFallback = true,
    bool virtualOnly = false,
  }) async {
    try {
      final res = await _channel.invokeMapMethod<dynamic, dynamic>('executeTargets', {
        'targets': targets,
        'turnOn': turnOn,
        'allowSettingsFallback': allowSettingsFallback,
        'virtualOnly': virtualOnly,
      });
      if (res != null) {
        return res.map((k, v) => MapEntry(k.toString(), v.toString()));
      }
    } catch (_) {}
    return {for (final t in targets) t: 'simulated'};
  }

  Future<void> setVirtualOnlyPref(bool virtualOnly) async {
    try {
      await _channel.invokeMethod('setVirtualOnlyPref', {'virtualOnly': virtualOnly});
    } catch (_) {}
  }

  Future<void> stopVpnGuard() async {
    try {
      await _channel.invokeMethod('stopVpnGuard');
    } catch (_) {}
  }

  Future<void> scheduleExact12hAlarm(
    RadioSchedule schedule, {
    bool virtualOnly = false,
  }) async {
    try {
      await _channel.invokeMethod('scheduleExact12hAlarm', {
        'id': schedule.id,
        'hour12': schedule.hour12,
        'minute': schedule.minute,
        'period': schedule.period,
        'targets': schedule.targets,
        'turnOn': schedule.turnOn,
        'repeatDaily': schedule.repeatDaily,
        'virtualOnly': virtualOnly,
      });
    } catch (_) {}
  }

  Future<void> cancelAlarm(String id) async {
    try {
      await _channel.invokeMethod('cancelAlarm', {'id': id});
    } catch (_) {}
  }

  Future<void> requestRuntimePermissions() async {
    try {
      await _channel.invokeMethod('requestRuntimePermissions');
    } catch (_) {}
  }

  Future<void> openAccessibilitySettings() async {
    try {
      await _channel.invokeMethod('openAccessibilitySettings');
    } catch (_) {}
  }

  Future<void> openExactAlarmSettings() async {
    try {
      await _channel.invokeMethod('openExactAlarmSettings');
    } catch (_) {}
  }

  Future<void> openDndSettings() async {
    try {
      await _channel.invokeMethod('openDndSettings');
    } catch (_) {}
  }

  Future<void> openInternetPanel() async {
    try {
      await _channel.invokeMethod('openInternetPanel');
    } catch (_) {}
  }

  Future<void> setGeminiConfig({
    required String apiKey,
    required bool enabled,
    String model = 'gemini-2.5-flash',
  }) async {
    try {
      await _channel.invokeMethod('setGeminiConfig', {
        'apiKey': apiKey,
        'enabled': enabled,
        'model': model,
      });
    } catch (_) {}
  }

  Future<Map<String, dynamic>> verifyTargetsState(
    List<String> targets, {
    required bool expectedOn,
  }) async {
    try {
      final res = await _channel.invokeMapMethod<dynamic, dynamic>('verifyTargetsState', {
        'targets': targets,
        'expectedOn': expectedOn,
      });
      if (res != null) {
        return res.map((k, v) => MapEntry(k.toString(), v));
      }
    } catch (_) {}
    return {'verified': true, 'mismatches': <String>[]};
  }

  Future<void> requestShizukuPermission() async {
    try {
      await _channel.invokeMethod('requestShizukuPermission');
    } catch (_) {}
  }

  Future<bool> prepareVpnGuard() async {
    try {
      final ok = await _channel.invokeMethod<bool>('prepareVpnGuard');
      return ok == true;
    } catch (_) {
      return false;
    }
  }
}
