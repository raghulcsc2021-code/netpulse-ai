import 'dart:convert';
import 'package:http/http.dart' as http;
import '../models/radio_schedule.dart';

class AiParsedScheduleResult {
  AiParsedScheduleResult({
    required this.schedule,
    required this.explanation,
    required this.confidence,
    required this.source,
    this.executeNow = false,
  });

  final RadioSchedule schedule;
  final String explanation;
  final double confidence;
  final String source;
  final bool executeNow;
}

class AiInsightRecommendation {
  AiInsightRecommendation({
    required this.title,
    required this.subtitle,
    required this.suggestedTime12h,
    required this.targets,
    required this.priority,
  });

  final String title;
  final String subtitle;
  final String suggestedTime12h;
  final List<String> targets;
  final String priority;

  factory AiInsightRecommendation.fromJson(Map<String, dynamic> json) {
    return AiInsightRecommendation(
      title: json['title']?.toString() ?? 'Smart Routine',
      subtitle: json['subtitle']?.toString() ?? '',
      suggestedTime12h: json['suggested_time_12h']?.toString() ?? '11:00 PM',
      targets: (json['targets'] as List<dynamic>?)?.map((e) => e.toString()).toList() ??
          ['wifi', 'bluetooth'],
      priority: json['priority']?.toString() ?? 'medium',
    );
  }
}

class AiInsightsData {
  AiInsightsData({
    required this.efficiencyScore,
    required this.estimatedOvernightMahDrain,
    required this.estimatedBatteryPctSaved,
    required this.aiSummary,
    required this.recommendations,
    required this.fromCloud,
  });

  final int efficiencyScore;
  final double estimatedOvernightMahDrain;
  final double estimatedBatteryPctSaved;
  final String aiSummary;
  final List<AiInsightRecommendation> recommendations;
  final bool fromCloud;
}

class GeminiVerifyResult {
  GeminiVerifyResult({
    required this.ok,
    required this.model,
    required this.message,
  });

  final bool ok;
  final String model;
  final String message;
}

class AiBackendService {
  AiBackendService({
    this.baseUrl = 'http://10.0.2.2:8080',
    this.geminiApiKey = '',
    this.geminiModel = 'gemini-2.5-flash',
  });

  String baseUrl;
  String geminiApiKey;
  String geminiModel;

  Future<bool> checkHealth() async {
    try {
      final resp = await http
          .get(Uri.parse('$baseUrl/health'))
          .timeout(const Duration(seconds: 3));
      return resp.statusCode == 200;
    } catch (_) {
      return false;
    }
  }

  Future<GeminiVerifyResult> testGeminiKey(String apiKey) async {
    final trimmed = apiKey.trim();
    if (trimmed.isEmpty) {
      return GeminiVerifyResult(
        ok: false,
        model: geminiModel,
        message: 'API key is empty.',
      );
    }
    try {
      final url = Uri.parse(
        'https://generativelanguage.googleapis.com/v1beta/models?key=$trimmed',
      );
      final resp = await http.get(url).timeout(const Duration(seconds: 10));
      if (resp.statusCode == 200) {
        final data = jsonDecode(resp.body) as Map<String, dynamic>;
        final models = (data['models'] as List<dynamic>? ?? [])
            .map((m) => (m['name']?.toString() ?? '').replaceFirst('models/', ''))
            .where((name) => name.isNotEmpty)
            .toList();

        const preferred = [
          'gemini-3.5-flash',
          'gemini-3.0-flash',
          'gemini-2.5-flash',
          'gemini-2.0-flash',
          'gemini-1.5-flash',
        ];
        String chosen = preferred.firstWhere(
          (p) => models.contains(p),
          orElse: () => models.firstWhere(
            (m) => m.contains('flash') && !m.contains('embedding'),
            orElse: () => models.isNotEmpty ? models.first : 'gemini-2.5-flash',
          ),
        );
        geminiModel = chosen;
        return GeminiVerifyResult(
          ok: true,
          model: chosen,
          message: 'Verified! Active model: $chosen',
        );
      }

      String detail = 'HTTP ${resp.statusCode}';
      try {
        final err = jsonDecode(resp.body) as Map<String, dynamic>;
        final msg = err['error']?['message']?.toString();
        if (msg != null && msg.isNotEmpty) detail = '$detail: $msg';
      } catch (_) {}
      return GeminiVerifyResult(ok: false, model: geminiModel, message: detail);
    } catch (e) {
      return GeminiVerifyResult(
        ok: false,
        model: geminiModel,
        message: 'Network error: $e',
      );
    }
  }

  Future<AiParsedScheduleResult> parseNaturalLanguageSchedule(String prompt) async {
    final now = DateTime.now();

    // 1. Direct Gemini 3.5 Flash API call if user configured their API key
    if (geminiApiKey.trim().isNotEmpty) {
      final geminiRes = await _parseWithGemini35Flash(prompt, now);
      if (geminiRes != null) return geminiRes;
    }

    // 2. FastAPI backend fallback
    try {
      final resp = await http
          .post(
            Uri.parse('$baseUrl/api/ai/parse-schedule'),
            headers: {'Content-Type': 'application/json'},
            body: jsonEncode({
              'prompt': prompt,
              'current_hour_24': now.hour,
              'current_minute': now.minute,
            }),
          )
          .timeout(const Duration(seconds: 4));

      if (resp.statusCode == 200) {
        final data = jsonDecode(resp.body) as Map<String, dynamic>;
        final schedule = RadioSchedule(
          id: DateTime.now().millisecondsSinceEpoch.toString(),
          label: data['label']?.toString() ?? 'AI Schedule',
          hour12: (data['hour_12'] as num?)?.toInt() ?? 11,
          minute: (data['minute'] as num?)?.toInt() ?? 0,
          period: data['period']?.toString().toUpperCase() == 'AM' ? 'AM' : 'PM',
          targets: (data['targets'] as List<dynamic>?)?.map((e) => e.toString()).toList() ??
              ['wifi', 'bluetooth'],
          turnOn: data['action'] == 'turn_on',
          repeatDaily: data['repeat_daily'] ?? true,
          enabled: true,
        );
        return AiParsedScheduleResult(
          schedule: schedule,
          explanation: data['explanation']?.toString() ?? 'Parsed via NetPulse Cloud AI.',
          confidence: (data['confidence'] as num?)?.toDouble() ?? 0.94,
          source: data['source']?.toString() ?? 'cloud-ai',
          executeNow: data['execute_now'] == true,
        );
      }
    } catch (_) {
      // Fall back seamlessly to on-device NLP engine
    }

    return _parseOnDevice(prompt, now);
  }

  Future<AiParsedScheduleResult?> _parseWithGemini35Flash(
    String prompt,
    DateTime now,
  ) async {
    final modelsToTry = <String>{
      geminiModel,
      'gemini-2.5-flash',
      'gemini-2.0-flash',
    }.toList();
    final systemPrompt =
        'You are NetPulse AI Android radio automation planner. Current local time: ${now.hour}:${now.minute.toString().padLeft(2, '0')}. '
        'Extract radio automation from the user command. Return strict JSON only with keys: '
        'label (string), execute_now (boolean, true if the user gives an immediate command with NO future time/schedule, e.g. "turn off all radios", "disable wifi", "cut bluetooth now"; false only if a time/duration/daily schedule is specified), '
        'hour_12 (1..12), minute (0..59), period ("AM" or "PM"), '
        'targets (non-empty array from: wifi, bluetooth, mobile_data, dnd, location, hotspot, nfc, airplane_mode; for "all radios" use ["wifi","bluetooth","mobile_data","location","nfc"]), '
        'action ("turn_off" or "turn_on"), repeat_daily (boolean), explanation (string).';

    for (final modelId in modelsToTry) {
      try {
        final url = Uri.parse(
          'https://generativelanguage.googleapis.com/v1beta/models/$modelId:generateContent?key=${geminiApiKey.trim()}',
        );
        final resp = await http
            .post(
              url,
              headers: {'Content-Type': 'application/json'},
              body: jsonEncode({
                'contents': [
                  {
                    'parts': [
                      {'text': '$systemPrompt\nUser: $prompt'}
                    ]
                  }
                ],
                'generationConfig': {'responseMimeType': 'application/json'},
              }),
            )
            .timeout(const Duration(seconds: 8));

        if (resp.statusCode == 200) {
        final body = jsonDecode(resp.body) as Map<String, dynamic>;
        final rawText =
            body['candidates'][0]['content']['parts'][0]['text'] as String;
        final parsed = jsonDecode(rawText) as Map<String, dynamic>;
        final targets =
            (parsed['targets'] as List<dynamic>?)?.map((e) => e.toString()).toList() ??
                ['wifi', 'bluetooth', 'mobile_data'];
        final executeNow = parsed['execute_now'] == true;
        final schedule = RadioSchedule(
          id: DateTime.now().millisecondsSinceEpoch.toString(),
          label: parsed['label']?.toString() ?? 'Gemini Automation',
          hour12: ((parsed['hour_12'] as num?)?.toInt() ?? 11).clamp(1, 12),
          minute: ((parsed['minute'] as num?)?.toInt() ?? 0).clamp(0, 59),
          period: parsed['period']?.toString().toUpperCase() == 'AM' ? 'AM' : 'PM',
          targets: targets.isEmpty ? ['wifi', 'bluetooth', 'mobile_data'] : targets,
          turnOn: parsed['action'] == 'turn_on',
          repeatDaily: parsed['repeat_daily'] ?? false,
          enabled: true,
        );
        return AiParsedScheduleResult(
          schedule: schedule,
          explanation: parsed['explanation']?.toString() ??
              'Planned by $modelId.',
          confidence: 0.99,
          source: modelId,
          executeNow: executeNow,
        );
      }
        if (resp.statusCode != 404) break;
      } catch (_) {}
    }
    return null;
  }

  AiParsedScheduleResult _parseOnDevice(String prompt, DateTime now) {
    final text = prompt.toLowerCase().trim();
    final targets = <String>[];

    const keywords = {
      'wifi': ['wifi', 'wi-fi', 'wireless', 'wlan'],
      'bluetooth': ['bluetooth', 'bt', 'ble', 'earbuds'],
      'mobile_data': ['mobile data', 'cellular', '5g', '4g', 'lte', 'data'],
      'dnd': ['dnd', 'do not disturb', 'silent', 'mute', 'focus'],
      'location': ['location', 'gps'],
      'hotspot': ['hotspot', 'tether'],
      'nfc': ['nfc'],
      'airplane_mode': ['airplane', 'flight mode'],
    };

    keywords.forEach((key, kws) {
      if (kws.any((k) => text.contains(k))) {
        targets.add(key);
      }
    });

    if (text.contains('all radios') ||
        text.contains('everything') ||
        text.contains('all connections') ||
        text.contains('cut off all') ||
        text.contains('turn off all') ||
        text.contains('shut off all') ||
        text.contains('kill all')) {
      for (final t in ['wifi', 'bluetooth', 'mobile_data', 'location', 'nfc']) {
        if (!targets.contains(t)) targets.add(t);
      }
    } else if (text.contains('sleep') || text.contains('bed') || text.contains('night')) {
      for (final t in ['wifi', 'bluetooth', 'mobile_data']) {
        if (!targets.contains(t)) targets.add(t);
      }
    }
    if (targets.isEmpty) {
      targets.addAll(['wifi', 'bluetooth', 'mobile_data']);
    }

    final turnOn = (text.contains('turn on') || text.contains('enable') || text.contains('switch on')) &&
        !(text.contains('turn off') ||
            text.contains('switch off') ||
            text.contains('shut off') ||
            text.contains('shut down') ||
            text.contains('disable') ||
            text.contains('kill') ||
            text.contains('cut'));

    int hour12 = 11;
    int minute = 0;
    String period = 'PM';
    bool timeFound = false;

    final relMatch =
        RegExp(r'(?:in|after)\s+(\d+)\s*(hours?|hrs?|h|minutes?|mins?|m)').firstMatch(text);
    if (relMatch != null) {
      final val = int.tryParse(relMatch.group(1) ?? '30') ?? 30;
      final unit = relMatch.group(2) ?? 'm';
      final dt = now.add(unit.startsWith('h') ? Duration(hours: val) : Duration(minutes: val));
      period = dt.hour < 12 ? 'AM' : 'PM';
      hour12 = dt.hour % 12 == 0 ? 12 : dt.hour % 12;
      minute = dt.minute;
      timeFound = true;
    }

    if (!timeFound) {
      final m12 = RegExp(r'\b(1[0-2]|0?[1-9])(?::([0-5]\d))?\s*(am|pm)\b').firstMatch(text);
      if (m12 != null) {
        hour12 = int.parse(m12.group(1)!);
        minute = int.tryParse(m12.group(2) ?? '0') ?? 0;
        period = m12.group(3)!.toUpperCase();
        timeFound = true;
      }
    }

    if (!timeFound) {
      final dt = now.add(const Duration(minutes: 30));
      period = dt.hour < 12 ? 'AM' : 'PM';
      hour12 = dt.hour % 12 == 0 ? 12 : dt.hour % 12;
      minute = dt.minute;
    }

    final repeatDaily = text.contains('every') ||
        text.contains('daily') ||
        text.contains('night') ||
        text.contains('routine');

    final hasExplicitSchedule = timeFound ||
        text.contains('every') ||
        text.contains('daily') ||
        text.contains('schedule') ||
        text.contains('timer') ||
        text.contains('tonight') ||
        text.contains('morning') ||
        text.contains('midnight');

    final executeNow = text.contains('right now') ||
        text.contains('immediately') ||
        RegExp(r'\bnow\b').hasMatch(text) ||
        !hasExplicitSchedule;

    final schedule = RadioSchedule(
      id: DateTime.now().millisecondsSinceEpoch.toString(),
      label: text.contains('sleep') || text.contains('bed')
          ? 'AI Sleep Guard'
          : text.contains('focus')
              ? 'AI Focus Shield'
              : 'AI Smart Timer',
      hour12: hour12,
      minute: minute,
      period: period,
      targets: targets,
      turnOn: turnOn,
      repeatDaily: repeatDaily,
      enabled: true,
    );

    final prettyTargets = targets.map((t) => t.replaceAll('_', ' ').toUpperCase()).join(', ');
    return AiParsedScheduleResult(
      schedule: schedule,
      explanation: executeNow
          ? 'Immediate execution for $prettyTargets.'
          : 'On-Device AI scheduled ${turnOn ? "enable" : "shutoff"} for $prettyTargets at ${schedule.formattedTime12h}.',
      confidence: timeFound || executeNow ? 0.93 : 0.81,
      source: 'on-device-nlp',
      executeNow: executeNow,
    );
  }

  Future<AiInsightsData> fetchInsights(
    DeviceRadioStatus status, {
    required int schedulesCount,
  }) async {
    final now = DateTime.now();
    try {
      final resp = await http
          .post(
            Uri.parse('$baseUrl/api/ai/insights'),
            headers: {'Content-Type': 'application/json'},
            body: jsonEncode({
              'battery_level': status.batteryLevel,
              'wifi_on': status.wifi,
              'bluetooth_on': status.bluetooth,
              'mobile_data_on': status.mobileData,
              'dnd_on': status.dnd,
              'location_on': status.location,
              'current_hour_24': now.hour,
              'schedules_count': schedulesCount,
            }),
          )
          .timeout(const Duration(seconds: 3));

      if (resp.statusCode == 200) {
        final data = jsonDecode(resp.body) as Map<String, dynamic>;
        final recs = (data['recommendations'] as List<dynamic>? ?? [])
            .map((e) => AiInsightRecommendation.fromJson(e as Map<String, dynamic>))
            .toList();
        return AiInsightsData(
          efficiencyScore: (data['efficiency_score'] as num?)?.toInt() ?? 75,
          estimatedOvernightMahDrain:
              (data['estimated_overnight_mah_drain'] as num?)?.toDouble() ?? 180.0,
          estimatedBatteryPctSaved:
              (data['estimated_battery_pct_saved'] as num?)?.toDouble() ?? 4.0,
          aiSummary: data['ai_summary']?.toString() ?? '',
          recommendations: recs,
          fromCloud: true,
        );
      }
    } catch (_) {}

    double drainPerHr = 0;
    int active = 0;
    if (status.wifi) {
      drainPerHr += 24;
      active++;
    }
    if (status.bluetooth) {
      drainPerHr += 14.5;
      active++;
    }
    if (status.mobileData) {
      drainPerHr += 38;
      active++;
    }
    if (status.location) {
      drainPerHr += 18;
      active++;
    }
    final overnightMah = double.parse((drainPerHr * 7.5).toStringAsFixed(1));
    final pctSaved = double.parse(((overnightMah / 45.0).clamp(0, 28)).toStringAsFixed(1));
    final score = (100 - active * 14 + (status.dnd ? 10 : 0)).clamp(15, 100);

    return AiInsightsData(
      efficiencyScore: score,
      estimatedOvernightMahDrain: overnightMah,
      estimatedBatteryPctSaved: pctSaved,
      aiSummary:
          '$active radios currently active. Scheduling an 11:30 PM shutoff saves ~$overnightMah mAh ($pctSaved% battery) overnight.',
      recommendations: [
        AiInsightRecommendation(
          title: 'Nightly Deep-Sleep Radio Cut',
          subtitle: 'Cut Wi-Fi, Bluetooth & Mobile Data at 11:30 PM to save ~$pctSaved% battery.',
          suggestedTime12h: '11:30 PM',
          targets: ['wifi', 'bluetooth', 'mobile_data', 'dnd'],
          priority: 'high',
        ),
        AiInsightRecommendation(
          title: 'Quick 30-Min Focus Shield',
          subtitle: 'Silence notifications & cut Bluetooth in 30 minutes.',
          suggestedTime12h: 'In 30 mins',
          targets: ['bluetooth', 'dnd'],
          priority: 'medium',
        ),
      ],
      fromCloud: false,
    );
  }

  Future<void> syncSchedule(String deviceId, RadioSchedule schedule) async {
    try {
      await http
          .post(
            Uri.parse('$baseUrl/api/schedules/$deviceId'),
            headers: {'Content-Type': 'application/json'},
            body: jsonEncode(schedule.toJson()),
          )
          .timeout(const Duration(seconds: 3));
    } catch (_) {}
  }

  Future<void> deleteScheduleRemote(String deviceId, String scheduleId) async {
    try {
      await http
          .delete(Uri.parse('$baseUrl/api/schedules/$deviceId/$scheduleId'))
          .timeout(const Duration(seconds: 3));
    } catch (_) {}
  }
}
