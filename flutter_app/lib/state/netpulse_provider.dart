import 'dart:async';
import 'dart:convert';
import 'package:material_ui/material_ui.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../models/radio_schedule.dart';
import '../services/ai_backend_service.dart';
import '../services/native_radio_service.dart';

class NetPulseProvider extends ChangeNotifier {
  NetPulseProvider({
    NativeRadioService? nativeService,
    AiBackendService? aiService,
  })  : _native = nativeService ?? NativeRadioService(),
        _ai = aiService ?? AiBackendService();

  final NativeRadioService _native;
  final AiBackendService _ai;

  DeviceRadioStatus status = const DeviceRadioStatus();
  List<RadioSchedule> schedules = [];
  List<String> activityLogs = [];
  AiInsightsData? insights;
  bool backendOnline = false;
  bool isBusy = false;
  bool liveEventsConnected = false;
  String? automationStatusMessage;
  String deviceId = 'android-device-1';
  String backendUrl = 'http://10.0.2.2:8080';
  String geminiApiKey = '';
  bool geminiAgentEnabled = true;
  String geminiModel = 'gemini-2.5-flash';
  String? lastVerificationSummary;
  bool lastVerificationPassed = true;
  bool initialized = false;
  bool virtualOnly = false;

  StreamSubscription<Map<String, dynamic>>? _eventsSub;
  Completer<Map<String, String>>? _pendingAutomationCompleter;

  Future<void> init() async {
    final prefs = await SharedPreferences.getInstance();
    backendUrl = prefs.getString('backend_url') ?? 'http://10.0.2.2:8080';
    _ai.baseUrl = backendUrl;
    geminiApiKey = prefs.getString('gemini_api_key') ?? '';
    geminiAgentEnabled = prefs.getBool('gemini_agent_enabled') ?? true;
    geminiModel = prefs.getString('gemini_model') ?? 'gemini-2.5-flash';

    // Default to real Hardware-State Android Automation (virtualOnly = false).
    // Migrate users upgrading from v1.1.0 where virtualOnly was forced to true.
    final migratedV12 = prefs.getBool('hw_auto_default_v12') ?? false;
    if (!migratedV12) {
      virtualOnly = false;
      await prefs.setBool('virtual_only', false);
      await prefs.setBool('hw_auto_default_v12', true);
    } else {
      virtualOnly = prefs.getBool('virtual_only') ?? false;
    }
    await _native.setVirtualOnlyPref(virtualOnly);

    _ai.geminiApiKey = geminiApiKey;
    _ai.geminiModel = geminiModel;
    await _native.setGeminiConfig(
      apiKey: geminiApiKey,
      enabled: geminiAgentEnabled,
      model: geminiModel,
    );

    deviceId = prefs.getString('device_id') ??
        'np-${DateTime.now().millisecondsSinceEpoch.toRadixString(36)}';
    await prefs.setString('device_id', deviceId);

    final rawSchedules = prefs.getString('schedules_json');
    if (rawSchedules != null) {
      final list = jsonDecode(rawSchedules) as List<dynamic>;
      schedules = list.map((e) => RadioSchedule.fromJson(e as Map<String, dynamic>)).toList();
    }

    activityLogs = prefs.getStringList('activity_logs') ?? [];
    _subscribeRealtimeEvents();
    initialized = true;
    await refreshAll();

    if (!(prefs.getBool('perms_requested') ?? false)) {
      await prefs.setBool('perms_requested', true);
      await _native.requestRuntimePermissions();
      await refreshHardwareStatus();
    }
  }

  void _subscribeRealtimeEvents() {
    _eventsSub?.cancel();
    try {
      _eventsSub = _native.radioEvents.listen(
        (event) {
          final type = event['type']?.toString();
          if (type == 'status' || type == 'automation') {
            liveEventsConnected = true;
            final rawStatus = event['status'];
            if (rawStatus is Map) {
              status = DeviceRadioStatus.fromMap(rawStatus);
            }
          }
          if (type == 'automation') {
            final phase = event['phase']?.toString() ?? '';
            final msg = event['message']?.toString();
            if (msg != null && msg.isNotEmpty) {
              automationStatusMessage = phase == 'completed' ? null : msg;
            }
            if (phase == 'completed' && _pendingAutomationCompleter != null && !_pendingAutomationCompleter!.isCompleted) {
              final rawRes = event['results'];
              final parsed = <String, String>{};
              if (rawRes is Map) {
                rawRes.forEach((k, v) {
                  parsed[k.toString()] = v.toString();
                });
              }
              _pendingAutomationCompleter!.complete(parsed);
            }
          }
          notifyListeners();
        },
        onError: (_) {
          liveEventsConnected = false;
          notifyListeners();
        },
      );
    } catch (_) {
      liveEventsConnected = false;
    }
  }

  @override
  void dispose() {
    _eventsSub?.cancel();
    if (_pendingAutomationCompleter != null && !_pendingAutomationCompleter!.isCompleted) {
      _pendingAutomationCompleter!.complete(const {});
    }
    super.dispose();
  }

  Future<void> refreshHardwareStatus() async {
    status = await _native.getDeviceStatus();
    notifyListeners();
  }

  Future<void> setVirtualOnly(bool value) async {
    virtualOnly = value;
    final prefs = await SharedPreferences.getInstance();
    await prefs.setBool('virtual_only', value);
    await prefs.setBool('hw_auto_default_v12', true);
    await _native.setVirtualOnlyPref(value);
    if (!value && status.vpnGuardActive) {
      await _native.stopVpnGuard();
      await refreshHardwareStatus();
    }
    notifyListeners();
  }

  Future<void> stopVpnGuard() async {
    await _native.stopVpnGuard();
    await refreshHardwareStatus();
  }

  Future<bool> prepareVpnGuard() async {
    final ok = await _native.prepareVpnGuard();
    await refreshHardwareStatus();
    return ok;
  }

  Future<void> refreshAll() async {
    status = await _native.getDeviceStatus();
    backendOnline = await _ai.checkHealth();
    insights = await _ai.fetchInsights(status, schedulesCount: schedules.length);
    notifyListeners();
  }

  Future<void> updateBackendUrl(String url) async {
    backendUrl = url.trim().replaceAll(RegExp(r'/+$'), '');
    _ai.baseUrl = backendUrl;
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString('backend_url', backendUrl);
    await refreshAll();
  }

  Future<GeminiVerifyResult> saveGeminiSettings({
    required String apiKey,
    required bool agentEnabled,
    bool verify = false,
  }) async {
    geminiApiKey = apiKey.trim();
    geminiAgentEnabled = agentEnabled;
    _ai.geminiApiKey = geminiApiKey;
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString('gemini_api_key', geminiApiKey);
    await prefs.setBool('gemini_agent_enabled', geminiAgentEnabled);

    GeminiVerifyResult result = GeminiVerifyResult(
      ok: geminiApiKey.isNotEmpty,
      model: geminiModel,
      message: 'Saved.',
    );

    if (verify) {
      result = await _ai.testGeminiKey(geminiApiKey);
      if (result.ok) {
        geminiModel = result.model;
        await prefs.setString('gemini_model', geminiModel);
      }
    }

    await _native.setGeminiConfig(
      apiKey: geminiApiKey,
      enabled: geminiAgentEnabled,
      model: geminiModel,
    );
    notifyListeners();
    return result;
  }

  Future<Map<String, String>> _awaitAutomationIfNeeded(Map<String, String> res) async {
    final usedAccessibility = res.values.any((v) => v == 'queued_accessibility');
    if (!usedAccessibility) return res;

    if (liveEventsConnected) {
      final completer = Completer<Map<String, String>>();
      _pendingAutomationCompleter = completer;
      try {
        final autoRes = await completer.future.timeout(const Duration(seconds: 9));
        return {...res, ...autoRes};
      } catch (_) {
        // Timed out waiting for completion event — fall through to real hardware verification
        return res;
      } finally {
        if (identical(_pendingAutomationCompleter, completer)) {
          _pendingAutomationCompleter = null;
        }
      }
    }

    // Fallback wait when running without native EventChannel (e.g., unit tests)
    await Future.delayed(const Duration(milliseconds: 1100));
    return res;
  }

  Future<Map<String, String>> executeTargetsNow(
    List<String> targets, {
    bool turnOn = false,
  }) async {
    isBusy = true;
    automationStatusMessage = 'Checking hardware state...';
    notifyListeners();

    final initialRes = await _native.executeTargets(
      targets,
      turnOn: turnOn,
      allowSettingsFallback: false,
      virtualOnly: virtualOnly,
    );
    final mergedRes = await _awaitAutomationIfNeeded(initialRes);
    await _verifyAndRetry(targets, expectedOn: turnOn, initialResult: mergedRes);
    await _addLog(
      'AI executed (${turnOn ? "ON" : "OFF"}): ${targets.join(", ")} -> ${lastVerificationSummary ?? "done"}',
    );
    await refreshAll();
    automationStatusMessage = null;
    isBusy = false;
    notifyListeners();
    return mergedRes;
  }

  Future<Map<String, String>> toggleRadioNow(String targetId, {required bool turnOn}) async {
    isBusy = true;
    automationStatusMessage =
        '${turnOn ? "Enabling" : "Turning off"} ${targetId.replaceAll("_", " ").toUpperCase()}...';
    notifyListeners();

    final initialRes = await _native.executeTargets(
      [targetId],
      turnOn: turnOn,
      allowSettingsFallback: true,
      virtualOnly: virtualOnly,
    );
    final mergedRes = await _awaitAutomationIfNeeded(initialRes);
    await _verifyAndRetry([targetId], expectedOn: turnOn, initialResult: mergedRes);
    await _addLog(
      '${turnOn ? "Enabled" : "Turned off"} ${targetId.replaceAll("_", " ").toUpperCase()} (${mergedRes[targetId] ?? "done"})',
    );
    await refreshAll();
    automationStatusMessage = null;
    isBusy = false;
    notifyListeners();
    return mergedRes;
  }

  Future<Map<String, String>> killAllRadiosNow() async {
    isBusy = true;
    automationStatusMessage = 'Checking live hardware states...';
    notifyListeners();

    final targets = ['wifi', 'bluetooth', 'mobile_data', 'location', 'nfc'];
    final initialRes = await _native.executeTargets(
      targets,
      turnOn: false,
      allowSettingsFallback: false,
      virtualOnly: virtualOnly,
    );
    if (status.dndPolicyGranted && !status.dnd) {
      await _native.executeTargets(
        ['dnd'],
        turnOn: true,
        allowSettingsFallback: false,
        virtualOnly: virtualOnly,
      );
    }
    final mergedRes = await _awaitAutomationIfNeeded(initialRes);
    await _verifyAndRetry(targets, expectedOn: false, initialResult: mergedRes);
    await _addLog('Cut All Radios -> ${lastVerificationSummary ?? "executed"}');
    await refreshAll();
    automationStatusMessage = null;
    isBusy = false;
    notifyListeners();
    return mergedRes;
  }

  Future<void> _verifyAndRetry(
    List<String> targets, {
    required bool expectedOn,
    required Map<String, String> initialResult,
  }) async {
    var verify = await _native.verifyTargetsState(targets, expectedOn: expectedOn);
    var mismatches = (verify['mismatches'] as List<dynamic>? ?? [])
        .map((e) => e.toString())
        .where((m) =>
            initialResult[m] != 'needs_accessibility' &&
            initialResult[m] != 'needs_vpn_permission' &&
            initialResult[m] != 'os_restricted' &&
            initialResult[m] != 'os_restricted_android13_plus')
        .toList();

    if (mismatches.isNotEmpty && !virtualOnly) {
      automationStatusMessage =
          'Retrying ${mismatches.map((t) => t.replaceAll("_", " ").toUpperCase()).join(", ")}...';
      notifyListeners();
      final retryRes = await _native.executeTargets(
        mismatches,
        turnOn: expectedOn,
        allowSettingsFallback: false,
        virtualOnly: virtualOnly,
      );
      await _awaitAutomationIfNeeded(retryRes);
      verify = await _native.verifyTargetsState(targets, expectedOn: expectedOn);
      mismatches = (verify['mismatches'] as List<dynamic>? ?? [])
          .map((e) => e.toString())
          .toList();
    }

    final vpnActive = verify['vpn_guard_active'] == true;
    final vpnCut = (verify['vpn_cut_targets'] as List<dynamic>? ?? [])
        .map((e) => e.toString())
        .toList();
    final alreadyOk = targets
        .where((t) => initialResult[t] == (expectedOn ? 'already_on' : 'already_off'))
        .toList();
    final changedOk = targets
        .where((t) => !mismatches.contains(t) && !alreadyOk.contains(t))
        .toList();

    String fmt(List<String> list) =>
        list.map((t) => t.replaceAll('_', ' ').toUpperCase()).join(', ');

    if (mismatches.isEmpty) {
      lastVerificationPassed = true;
      if (changedOk.isEmpty && alreadyOk.isNotEmpty) {
        lastVerificationSummary =
            'Already ${expectedOn ? "ON" : "OFF"}: ${fmt(alreadyOk)}';
      } else if (alreadyOk.isNotEmpty && changedOk.isNotEmpty) {
        lastVerificationSummary =
            'Verified ${expectedOn ? "ON" : "OFF"}: ${fmt(changedOk)} (${fmt(alreadyOk)} already ${expectedOn ? "on" : "off"})';
      } else {
        lastVerificationSummary =
            'Verified ${expectedOn ? "ON" : "OFF"}: ${fmt(targets)}';
      }
    } else if (vpnActive && !expectedOn && vpnCut.isNotEmpty && vpnCut.length == mismatches.length) {
      lastVerificationPassed = true;
      lastVerificationSummary =
          'VPN Cut active (HW still ON): ${fmt(vpnCut)}';
    } else {
      lastVerificationPassed = false;
      lastVerificationSummary =
          'Still ${expectedOn ? "OFF" : "ON"}: ${fmt(mismatches)}';
    }
  }

  Future<void> requestShizukuPermission() => _native.requestShizukuPermission();

  Future<void> addOrUpdateSchedule(RadioSchedule schedule) async {
    final idx = schedules.indexWhere((s) => s.id == schedule.id);
    if (idx >= 0) {
      schedules[idx] = schedule;
    } else {
      schedules.insert(0, schedule);
    }
    if (schedule.enabled) {
      await _native.scheduleExact12hAlarm(schedule, virtualOnly: virtualOnly);
    } else {
      await _native.cancelAlarm(schedule.id);
    }
    await _persistSchedules();
    await _ai.syncSchedule(deviceId, schedule);
    await _addLog(
      'Scheduled "${schedule.label}" at ${schedule.formattedTime12h} (${schedule.targets.join(", ")})',
    );
    await refreshAll();
  }

  Future<void> toggleScheduleEnabled(RadioSchedule schedule, bool enabled) async {
    await addOrUpdateSchedule(schedule.copyWith(enabled: enabled));
  }

  Future<void> deleteSchedule(String id) async {
    schedules.removeWhere((s) => s.id == id);
    await _native.cancelAlarm(id);
    await _persistSchedules();
    await _ai.deleteScheduleRemote(deviceId, id);
    await refreshAll();
  }

  Future<AiParsedScheduleResult> parseAndCreateAiSchedule(String prompt) async {
    isBusy = true;
    notifyListeners();
    final parsed = await _ai.parseNaturalLanguageSchedule(prompt);
    isBusy = false;
    notifyListeners();
    return parsed;
  }

  Future<void> requestRuntimePermissions() => _native.requestRuntimePermissions();
  Future<void> openAccessibilitySettings() => _native.openAccessibilitySettings();
  Future<void> openExactAlarmSettings() => _native.openExactAlarmSettings();
  Future<void> openDndSettings() => _native.openDndSettings();
  Future<void> openInternetPanel() => _native.openInternetPanel();

  Future<void> _persistSchedules() async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(
      'schedules_json',
      jsonEncode(schedules.map((s) => s.toJson()).toList()),
    );
  }

  Future<void> _addLog(String message) async {
    final now = TimeOfDay.now();
    final h12 = now.hourOfPeriod == 0 ? 12 : now.hourOfPeriod;
    final m = now.minute.toString().padLeft(2, '0');
    final p = now.period == DayPeriod.am ? 'AM' : 'PM';
    activityLogs.insert(0, '[$h12:$m $p] $message');
    if (activityLogs.length > 25) {
      activityLogs = activityLogs.sublist(0, 25);
    }
    final prefs = await SharedPreferences.getInstance();
    await prefs.setStringList('activity_logs', activityLogs);
  }
}
