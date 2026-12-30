import 'package:material_ui/material_ui.dart';
import 'package:provider/provider.dart';
import 'screens/home_screen.dart';
import 'state/netpulse_provider.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(const NetPulseApp());
}

class NetPulseApp extends StatelessWidget {
  const NetPulseApp({super.key});

  @override
  Widget build(BuildContext context) {
    return ChangeNotifierProvider(
      create: (_) => NetPulseProvider()..init(),
      child: MaterialApp(
        title: 'NetPulse AI',
        debugShowCheckedModeBanner: false,
        theme: ThemeData(
          useMaterial3: true,
          brightness: Brightness.dark,
          scaffoldBackgroundColor: const Color(0xFF070B14),
          colorScheme: const ColorScheme.dark(
            primary: Color(0xFF06B6D4),
            secondary: Color(0xFF8B5CF6),
            surface: Color(0xFF0E1628),
          ),
        ),
        home: const HomeScreen(),
      ),
    );
  }
}
