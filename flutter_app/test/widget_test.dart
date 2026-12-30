import 'package:flutter_test/flutter_test.dart';
import 'package:netpulse_ai/main.dart';
import 'package:netpulse_ai/models/radio_schedule.dart';
import 'package:netpulse_ai/services/ai_backend_service.dart';

void main() {
  testWidgets('NetPulse AI renders Control Hub and 12h Timers navigation', (tester) async {
    await tester.pumpWidget(const NetPulseApp());
    await tester.pump();
    expect(find.text('NetPulse AI'), findsOneWidget);
    expect(find.text('Radios'), findsOneWidget);
    expect(find.text('12h Timers'), findsOneWidget);
    expect(find.text('AI Copilot'), findsOneWidget);
  });

  test('12h AM/PM conversion and AI on-device NLP parser work accurately', () async {
    final sched = RadioSchedule(
      id: '1',
      label: 'Bedtime',
      hour12: 11,
      minute: 45,
      period: 'PM',
      targets: ['wifi', 'bluetooth', 'mobile_data'],
    );
    expect(sched.hour24, 23);
    expect(sched.formattedTime12h, '11:45 PM');

    final ai = AiBackendService(baseUrl: 'http://127.0.0.1:59999');
    final parsed = await ai.parseNaturalLanguageSchedule(
      'Turn off Wi-Fi and Bluetooth at 10:30 PM every night',
    );
    expect(parsed.schedule.hour12, 10);
    expect(parsed.schedule.minute, 30);
    expect(parsed.schedule.period, 'PM');
    expect(parsed.schedule.repeatDaily, isTrue);
  });
}
