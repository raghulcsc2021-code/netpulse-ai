import 'dart:async';
import 'package:material_ui/material_ui.dart';
import 'package:intl/intl.dart';
import 'package:provider/provider.dart';
import '../models/radio_schedule.dart';
import '../services/ai_backend_service.dart';
import '../state/netpulse_provider.dart';
import '../widgets/am_pm_timer_sheet.dart';

class HomeScreen extends StatefulWidget {
  const HomeScreen({super.key});

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> with WidgetsBindingObserver {
  int _tabIndex = 0;
  late Timer _clockTimer;
  late Timer _hwTimer;
  DateTime _now = DateTime.now();
  final TextEditingController _aiPromptController = TextEditingController();
  final TextEditingController _backendUrlController = TextEditingController();
  final TextEditingController _geminiKeyController = TextEditingController();
  bool _obscureGeminiKey = true;
  bool _syncedInitialControllers = false;
  AiParsedScheduleResult? _lastParsed;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _clockTimer = Timer.periodic(const Duration(seconds: 15), (_) {
      if (mounted) setState(() => _now = DateTime.now());
    });
    _hwTimer = Timer.periodic(const Duration(seconds: 4), (_) {
      if (mounted) {
        context.read<NetPulseProvider>().refreshHardwareStatus();
      }
    });
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && mounted) {
      context.read<NetPulseProvider>().refreshHardwareStatus();
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _clockTimer.cancel();
    _hwTimer.cancel();
    _aiPromptController.dispose();
    _backendUrlController.dispose();
    _geminiKeyController.dispose();
    super.dispose();
  }

  Future<void> _openTimerSheet([RadioSchedule? existing]) async {
    final provider = context.read<NetPulseProvider>();
    final result = await showModalBottomSheet<RadioSchedule>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (_) => AmPmTimerSheet(initialSchedule: existing),
    );
    if (result != null) {
      await provider.addOrUpdateSchedule(result);
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(
            content: Text('Armed ${result.label} for ${result.formattedTime12h}'),
            backgroundColor: const Color(0xFF0E7490),
          ),
        );
      }
    }
  }

  Future<void> _runAiCommand(String prompt) async {
    if (prompt.trim().isEmpty) return;
    final messenger = ScaffoldMessenger.of(context);
    final provider = context.read<NetPulseProvider>();
    final parsed = await provider.parseAndCreateAiSchedule(prompt);
    setState(() => _lastParsed = parsed);
    if (parsed.executeNow) {
      final res = await provider.executeTargetsNow(
        parsed.schedule.targets,
        turnOn: parsed.schedule.turnOn,
      );
      if (!mounted) return;
      if (res.values.any((v) => v == 'needs_vpn_permission')) {
        await _showVpnGuardDialog(provider);
      } else if (res.values.any((v) => v == 'needs_accessibility')) {
        await _showAccessibilityDialog(provider);
      } else {
        messenger.showSnackBar(
          SnackBar(
            content: Text(
              provider.lastVerificationSummary ?? 'Executed: ${parsed.explanation}',
            ),
            backgroundColor: provider.lastVerificationPassed
                ? const Color(0xFF059669)
                : const Color(0xFFB45309),
          ),
        );
      }
    }
  }

  Future<void> _showAccessibilityDialog(NetPulseProvider provider) async {
    await showDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: const Color(0xFF0E1628),
        title: const Row(
          children: [
            Icon(Icons.auto_fix_high_rounded, color: Color(0xFF22D3EE)),
            SizedBox(width: 10),
            Expanded(child: Text('Enable 1-Tap Direct Shutoff')),
          ],
        ),
        content: const Text(
          'Android 10–17 blocks third-party apps from turning off Wi-Fi, Bluetooth & Mobile Data hardware silently unless NetPulse Accessibility is enabled.\n\n'
          'Enable "NetPulse AI" in Accessibility Settings once, and NetPulse will read real hardware state and turn off only the active radios automatically.',
          style: TextStyle(fontSize: 13, color: Colors.white70),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(ctx).pop(),
            child: const Text('Later'),
          ),
          FilledButton.icon(
            style: FilledButton.styleFrom(
              backgroundColor: const Color(0xFF06B6D4),
              foregroundColor: const Color(0xFF04101B),
            ),
            onPressed: () {
              Navigator.of(ctx).pop();
              provider.openAccessibilitySettings();
            },
            icon: const Icon(Icons.settings_accessibility_rounded, size: 18),
            label: const Text('Enable Auto-Toggle'),
          ),
        ],
      ),
    );
  }

  Future<void> _showVpnGuardDialog(NetPulseProvider provider) async {
    await showDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: const Color(0xFF0E1628),
        title: const Row(
          children: [
            Icon(Icons.shield_rounded, color: Color(0xFF22D3EE)),
            SizedBox(width: 10),
            Expanded(child: Text('Enable Virtual Radio Guard')),
          ],
        ),
        content: const Text(
          'VPN Blackhole Mode blocks Wi-Fi & Mobile Data traffic in the background without opening Quick Settings tiles. Hardware switches remain physically ON.',
          style: TextStyle(fontSize: 13, color: Colors.white70),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(ctx).pop(),
            child: const Text('Cancel'),
          ),
          FilledButton.icon(
            style: FilledButton.styleFrom(
              backgroundColor: const Color(0xFF06B6D4),
              foregroundColor: const Color(0xFF04101B),
            ),
            onPressed: () async {
              Navigator.of(ctx).pop();
              final ok = await provider.prepareVpnGuard();
              if (ok) {
                await provider.killAllRadiosNow();
              }
            },
            icon: const Icon(Icons.verified_user_rounded, size: 18),
            label: const Text('Allow Virtual Guard'),
          ),
        ],
      ),
    );
  }

  Future<void> _handleCutAllRadios(NetPulseProvider provider) async {
    final messenger = ScaffoldMessenger.of(context);
    final res = await provider.killAllRadiosNow();
    if (!mounted) return;

    if (res.values.any((v) => v == 'needs_vpn_permission')) {
      await _showVpnGuardDialog(provider);
      return;
    }

    final needsAccess = res.values.any((v) => v == 'needs_accessibility');
    if (needsAccess) {
      await _showAccessibilityDialog(provider);
    } else {
      messenger.showSnackBar(
        SnackBar(
          content: Text(
            provider.lastVerificationSummary ?? 'All required radios turned off & verified!',
          ),
          backgroundColor: provider.lastVerificationPassed
              ? const Color(0xFF059669)
              : const Color(0xFFB45309),
        ),
      );
    }
  }

  @override
  Widget build(BuildContext context) {
    final provider = context.watch<NetPulseProvider>();
    if (provider.initialized && !_syncedInitialControllers) {
      _syncedInitialControllers = true;
      if (_geminiKeyController.text.isEmpty && provider.geminiApiKey.isNotEmpty) {
        _geminiKeyController.text = provider.geminiApiKey;
      }
      if (_backendUrlController.text.isEmpty) {
        _backendUrlController.text = provider.backendUrl;
      }
    }
    final status = provider.status;
    final formatted12h = DateFormat('hh:mm a').format(_now);

    return Scaffold(
      backgroundColor: const Color(0xFF070B14),
      body: SafeArea(
        child: Column(
          children: [
            _buildTopHeader(context, provider, formatted12h),
            Expanded(
              child: IndexedStack(
                index: _tabIndex,
                children: [
                  _buildControlHub(context, provider, status),
                  _buildTimersTab(context, provider),
                  _buildAiCopilotTab(context, provider),
                  _buildSystemFullstackTab(context, provider, status),
                ],
              ),
            ),
          ],
        ),
      ),
      floatingActionButton: _tabIndex == 1 || _tabIndex == 0
          ? FloatingActionButton.extended(
              backgroundColor: const Color(0xFF06B6D4),
              foregroundColor: const Color(0xFF04101B),
              onPressed: () => _openTimerSheet(),
              icon: const Icon(Icons.alarm_add_rounded),
              label: const Text('12h Timer', style: TextStyle(fontWeight: FontWeight.w800)),
            )
          : null,
      bottomNavigationBar: NavigationBar(
        backgroundColor: const Color(0xFF0B1120),
        indicatorColor: const Color(0xFF06B6D4).withValues(alpha: 0.22),
        selectedIndex: _tabIndex,
        onDestinationSelected: (i) => setState(() => _tabIndex = i),
        destinations: const [
          NavigationDestination(
            icon: Icon(Icons.dashboard_outlined),
            selectedIcon: Icon(Icons.dashboard_rounded, color: Color(0xFF22D3EE)),
            label: 'Radios',
          ),
          NavigationDestination(
            icon: Icon(Icons.schedule_outlined),
            selectedIcon: Icon(Icons.schedule_rounded, color: Color(0xFF22D3EE)),
            label: '12h Timers',
          ),
          NavigationDestination(
            icon: Icon(Icons.auto_awesome_outlined),
            selectedIcon: Icon(Icons.auto_awesome_rounded, color: Color(0xFFA78BFA)),
            label: 'AI Copilot',
          ),
          NavigationDestination(
            icon: Icon(Icons.tune_outlined),
            selectedIcon: Icon(Icons.tune_rounded, color: Color(0xFF10B981)),
            label: 'Android 10-17',
          ),
        ],
      ),
    );
  }

  Widget _buildTopHeader(
    BuildContext context,
    NetPulseProvider provider,
    String formatted12h,
  ) {
    final status = provider.status;
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 12, 16, 8),
      child: Row(
        children: [
          Container(
            width: 42,
            height: 42,
            decoration: BoxDecoration(
              gradient: const LinearGradient(
                colors: [Color(0xFF06B6D4), Color(0xFF8B5CF6)],
              ),
              borderRadius: BorderRadius.circular(14),
            ),
            child: const Icon(Icons.bolt_rounded, color: Colors.white, size: 24),
          ),
          const SizedBox(width: 12),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    const Text(
                      'NetPulse AI',
                      style: TextStyle(fontSize: 18, fontWeight: FontWeight.w800),
                    ),
                    const SizedBox(width: 8),
                    Container(
                      padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2),
                      decoration: BoxDecoration(
                        color: (provider.liveEventsConnected
                                ? const Color(0xFF10B981)
                                : const Color(0xFFF59E0B))
                            .withValues(alpha: 0.16),
                        borderRadius: BorderRadius.circular(10),
                      ),
                      child: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Container(
                            width: 6,
                            height: 6,
                            decoration: BoxDecoration(
                              shape: BoxShape.circle,
                              color: provider.liveEventsConnected
                                  ? const Color(0xFF34D399)
                                  : const Color(0xFFFBBF24),
                            ),
                          ),
                          const SizedBox(width: 4),
                          Text(
                            provider.liveEventsConnected ? 'LIVE' : 'SYNC',
                            style: TextStyle(
                              fontSize: 9,
                              fontWeight: FontWeight.w800,
                              color: provider.liveEventsConnected
                                  ? const Color(0xFF34D399)
                                  : const Color(0xFFFBBF24),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ],
                ),
                Text(
                  'Android ${status.androidRelease} (SDK ${status.androidSdk}) • $formatted12h',
                  style: const TextStyle(fontSize: 12, color: Colors.white60),
                  overflow: TextOverflow.ellipsis,
                ),
              ],
            ),
          ),
          IconButton(
            onPressed: provider.refreshAll,
            tooltip: 'Refresh Radio Status',
            icon: const Icon(Icons.refresh_rounded, color: Color(0xFF22D3EE)),
          ),
        ],
      ),
    );
  }

  Widget _buildControlHub(
    BuildContext context,
    NetPulseProvider provider,
    DeviceRadioStatus status,
  ) {
    final insights = provider.insights;
    return RefreshIndicator(
      onRefresh: provider.refreshAll,
      child: LayoutBuilder(
        builder: (context, constraints) {
          final cols = constraints.maxWidth >= 700
              ? 4
              : constraints.maxWidth >= 480
                  ? 3
                  : 2;
          return ListView(
            padding: const EdgeInsets.fromLTRB(16, 8, 16, 96),
            children: [
              // Hero AI Efficiency & Kill All Card
              Container(
                padding: const EdgeInsets.all(18),
                decoration: BoxDecoration(
                  gradient: const LinearGradient(
                    begin: Alignment.topLeft,
                    end: Alignment.bottomRight,
                    colors: [Color(0xFF0F1D36), Color(0xFF1A1438)],
                  ),
                  borderRadius: BorderRadius.circular(24),
                  border: Border.all(color: const Color(0xFF22D3EE).withValues(alpha: 0.28)),
                ),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        _ScoreBadge(score: insights?.efficiencyScore ?? 78),
                        const SizedBox(width: 14),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                'Battery ${status.batteryLevel}% • ${status.activeHardwareCount} HW ON • Score ${insights?.efficiencyScore ?? 78}/100',
                                style: const TextStyle(
                                  fontWeight: FontWeight.w700,
                                  fontSize: 14,
                                ),
                              ),
                              const SizedBox(height: 4),
                              Text(
                                insights?.aiSummary ??
                                    'Turns off only active radios by reading real hardware state.',
                                style: const TextStyle(fontSize: 12, color: Colors.white70),
                              ),
                            ],
                          ),
                        ),
                      ],
                    ),
                    const SizedBox(height: 12),
                    Wrap(
                      spacing: 8,
                      runSpacing: 6,
                      children: [
                        ChoiceChip(
                          label: const Text('HW Auto (Real State)', style: TextStyle(fontSize: 11, fontWeight: FontWeight.w700)),
                          selected: !provider.virtualOnly,
                          selectedColor: const Color(0xFF06B6D4).withValues(alpha: 0.28),
                          onSelected: (selected) {
                            if (selected) provider.setVirtualOnly(false);
                          },
                        ),
                        ChoiceChip(
                          label: const Text('VPN Cut (No Tiles)', style: TextStyle(fontSize: 11, fontWeight: FontWeight.w700)),
                          selected: provider.virtualOnly,
                          selectedColor: const Color(0xFF8B5CF6).withValues(alpha: 0.3),
                          onSelected: (selected) {
                            if (selected) provider.setVirtualOnly(true);
                          },
                        ),
                      ],
                    ),
                    if (provider.automationStatusMessage != null) ...[
                      const SizedBox(height: 10),
                      Row(
                        children: [
                          const SizedBox(
                            width: 14,
                            height: 14,
                            child: CircularProgressIndicator(strokeWidth: 2, color: Color(0xFF22D3EE)),
                          ),
                          const SizedBox(width: 8),
                          Expanded(
                            child: Text(
                              provider.automationStatusMessage!,
                              style: const TextStyle(fontSize: 12, color: Color(0xFF67E8F9)),
                            ),
                          ),
                        ],
                      ),
                    ] else if (provider.lastVerificationSummary != null) ...[
                      const SizedBox(height: 10),
                      Container(
                        width: double.infinity,
                        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7),
                        decoration: BoxDecoration(
                          color: (provider.lastVerificationPassed
                                  ? const Color(0xFF10B981)
                                  : const Color(0xFFF59E0B))
                              .withValues(alpha: 0.14),
                          borderRadius: BorderRadius.circular(10),
                        ),
                        child: Text(
                          provider.lastVerificationSummary!,
                          style: TextStyle(
                            fontSize: 11,
                            fontWeight: FontWeight.w600,
                            color: provider.lastVerificationPassed
                                ? const Color(0xFF6EE7B7)
                                : const Color(0xFFFCD34D),
                          ),
                        ),
                      ),
                    ],
                    const SizedBox(height: 14),
                    Row(
                      children: [
                        Expanded(
                          child: FilledButton.icon(
                            style: FilledButton.styleFrom(
                              backgroundColor: const Color(0xFFEF4444),
                              foregroundColor: Colors.white,
                              padding: const EdgeInsets.symmetric(vertical: 13),
                              shape: RoundedRectangleBorder(
                                borderRadius: BorderRadius.circular(14),
                              ),
                            ),
                            onPressed: provider.isBusy
                                ? null
                                : () => _handleCutAllRadios(provider),
                            icon: provider.isBusy
                                ? const SizedBox(
                                    width: 16,
                                    height: 16,
                                    child: CircularProgressIndicator(strokeWidth: 2, color: Colors.white),
                                  )
                                : const Icon(Icons.power_settings_new_rounded, size: 19),
                            label: Text(
                              provider.isBusy ? 'Automating...' : 'Cut All Radios Now',
                              style: const TextStyle(fontWeight: FontWeight.w700),
                            ),
                          ),
                        ),
                        const SizedBox(width: 10),
                        IconButton.filledTonal(
                          style: IconButton.styleFrom(
                            backgroundColor: const Color(0xFF1E293B),
                            padding: const EdgeInsets.all(13),
                          ),
                          onPressed: provider.openInternetPanel,
                          tooltip: 'Android Internet Panel',
                          icon: const Icon(Icons.settings_input_antenna_rounded, color: Color(0xFF22D3EE)),
                        ),
                      ],
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 16),

              if (status.vpnGuardActive)
                Container(
                  margin: const EdgeInsets.only(bottom: 12),
                  padding: const EdgeInsets.all(12),
                  decoration: BoxDecoration(
                    color: const Color(0xFF8B5CF6).withValues(alpha: 0.14),
                    borderRadius: BorderRadius.circular(14),
                    border: Border.all(color: const Color(0xFF8B5CF6).withValues(alpha: 0.45)),
                  ),
                  child: Row(
                    children: [
                      const Icon(Icons.shield_rounded, color: Color(0xFFC4B5FD), size: 20),
                      const SizedBox(width: 10),
                      const Expanded(
                        child: Text(
                          'VPN Blackhole active: Wi-Fi & Data traffic blocked while hardware stays ON.',
                          style: TextStyle(fontSize: 12, color: Colors.white70),
                        ),
                      ),
                      TextButton(
                        onPressed: provider.stopVpnGuard,
                        child: const Text('Stop'),
                      ),
                    ],
                  ),
                ),

              if (!provider.virtualOnly && !status.accessibilityEnabled)
                Container(
                  margin: const EdgeInsets.only(bottom: 16),
                  padding: const EdgeInsets.all(14),
                  decoration: BoxDecoration(
                    color: const Color(0xFFF59E0B).withValues(alpha: 0.12),
                    borderRadius: BorderRadius.circular(16),
                    border: Border.all(color: const Color(0xFFF59E0B).withValues(alpha: 0.4)),
                  ),
                  child: Row(
                    children: [
                      const Icon(Icons.auto_fix_high_rounded, color: Color(0xFFFBBF24)),
                      const SizedBox(width: 10),
                      const Expanded(
                        child: Text(
                          'Enable NetPulse Accessibility for automatic hardware-state shutoff of Wi-Fi, Bluetooth, Mobile Data, Location & NFC.',
                          style: TextStyle(fontSize: 12, color: Colors.white70),
                        ),
                      ),
                      TextButton(
                        onPressed: provider.openAccessibilitySettings,
                        child: const Text('Enable'),
                      ),
                    ],
                  ),
                ),

              const Text(
                'Live Hardware Radio Controls',
                style: TextStyle(fontSize: 16, fontWeight: FontWeight.w700),
              ),
              const SizedBox(height: 10),
              GridView.builder(
                shrinkWrap: true,
                physics: const NeverScrollableScrollPhysics(),
                itemCount: RadioTarget.values.length,
                gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
                  crossAxisCount: cols,
                  crossAxisSpacing: 12,
                  mainAxisSpacing: 12,
                  childAspectRatio: 1.25,
                ),
                itemBuilder: (context, idx) {
                  final target = RadioTarget.values[idx];
                  final isOn = status.isTargetOn(target.id);
                  final isVpnCut = status.isTargetVpnCut(target.id);
                  return _RadioControlCard(
                    target: target,
                    isOn: isOn,
                    isVpnCut: isVpnCut,
                    onTap: () => provider.toggleRadioNow(target.id, turnOn: !isOn),
                  );
                },
              ),
            ],
          );
        },
      ),
    );
  }

  Widget _buildTimersTab(BuildContext context, NetPulseProvider provider) {
    final schedules = provider.schedules;
    return ListView(
      padding: const EdgeInsets.fromLTRB(16, 8, 16, 96),
      children: [
        Container(
          padding: const EdgeInsets.all(16),
          decoration: BoxDecoration(
            color: const Color(0xFF0F172A),
            borderRadius: BorderRadius.circular(20),
            border: Border.all(color: Colors.white10),
          ),
          child: Row(
            children: [
              const Icon(Icons.access_time_filled_rounded, color: Color(0xFF22D3EE), size: 28),
              const SizedBox(width: 12),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    const Text(
                      '12-Hour AM/PM Exact Schedules',
                      style: TextStyle(fontWeight: FontWeight.w700, fontSize: 15),
                    ),
                    Text(
                      '${schedules.where((s) => s.enabled).length} active timers • Runs via Exact AlarmManager',
                      style: const TextStyle(fontSize: 12, color: Colors.white60),
                    ),
                  ],
                ),
              ),
            ],
          ),
        ),
        const SizedBox(height: 14),
        if (schedules.isEmpty)
          Container(
            padding: const EdgeInsets.symmetric(vertical: 42, horizontal: 20),
            decoration: BoxDecoration(
              color: const Color(0xFF0B1221),
              borderRadius: BorderRadius.circular(20),
              border: Border.all(color: Colors.white10),
            ),
            child: Column(
              children: [
                const Icon(Icons.alarm_off_rounded, size: 48, color: Colors.white30),
                const SizedBox(height: 12),
                const Text(
                  'No 12h AM/PM Timers Yet',
                  style: TextStyle(fontSize: 16, fontWeight: FontWeight.w700),
                ),
                const SizedBox(height: 6),
                const Text(
                  'Tap "+ 12h Timer" or ask AI Copilot to schedule Wi-Fi, Bluetooth & Mobile Data shutoffs.',
                  textAlign: TextAlign.center,
                  style: TextStyle(fontSize: 13, color: Colors.white60),
                ),
                const SizedBox(height: 16),
                FilledButton.icon(
                  onPressed: () => _openTimerSheet(),
                  icon: const Icon(Icons.add_alarm_rounded),
                  label: const Text('Create 12h AM/PM Timer'),
                ),
              ],
            ),
          )
        else
          ...schedules.map((s) {
            return Container(
              margin: const EdgeInsets.only(bottom: 12),
              padding: const EdgeInsets.all(16),
              decoration: BoxDecoration(
                color: const Color(0xFF0E1628),
                borderRadius: BorderRadius.circular(20),
                border: Border.all(
                  color: s.enabled
                      ? const Color(0xFF06B6D4).withValues(alpha: 0.4)
                      : Colors.white10,
                ),
              ),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(
                    children: [
                      Expanded(
                        child: InkWell(
                          onTap: () => _openTimerSheet(s),
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                s.formattedTime12h,
                                style: TextStyle(
                                  fontSize: 28,
                                  fontWeight: FontWeight.w800,
                                  color: s.enabled ? const Color(0xFF22D3EE) : Colors.white38,
                                ),
                              ),
                              Text(
                                '${s.label} • ${s.turnOn ? "Turn ON" : "Turn OFF"} • ${s.countdownText()}',
                                style: const TextStyle(fontSize: 12, color: Colors.white70),
                              ),
                            ],
                          ),
                        ),
                      ),
                      Switch.adaptive(
                        value: s.enabled,
                        activeTrackColor: const Color(0xFF06B6D4),
                        onChanged: (v) => provider.toggleScheduleEnabled(s, v),
                      ),
                      IconButton(
                        onPressed: () => provider.deleteSchedule(s.id),
                        icon: const Icon(Icons.delete_outline_rounded, color: Colors.white38),
                      ),
                    ],
                  ),
                  const SizedBox(height: 10),
                  Wrap(
                    spacing: 6,
                    runSpacing: 6,
                    children: [
                      ...s.targets.map((id) {
                        final t = RadioTarget.fromId(id);
                        return Chip(
                          visualDensity: VisualDensity.compact,
                          backgroundColor: (t?.accent ?? Colors.cyan).withValues(alpha: 0.16),
                          side: BorderSide.none,
                          label: Text(
                            t?.label ?? id,
                            style: const TextStyle(fontSize: 11, fontWeight: FontWeight.w600),
                          ),
                        );
                      }),
                      if (s.repeatDaily)
                        const Chip(
                          visualDensity: VisualDensity.compact,
                          backgroundColor: Color(0xFF1E293B),
                          side: BorderSide.none,
                          label: Text('Daily', style: TextStyle(fontSize: 11)),
                        ),
                    ],
                  ),
                ],
              ),
            );
          }),
      ],
    );
  }

  Widget _buildAiCopilotTab(BuildContext context, NetPulseProvider provider) {
    final insights = provider.insights;
    return ListView(
      padding: const EdgeInsets.fromLTRB(16, 8, 16, 32),
      children: [
        Container(
          margin: const EdgeInsets.only(bottom: 14),
          padding: const EdgeInsets.all(16),
          decoration: BoxDecoration(
            color: const Color(0xFF0E1628),
            borderRadius: BorderRadius.circular(22),
            border: Border.all(
              color: provider.geminiApiKey.isNotEmpty
                  ? const Color(0xFF10B981).withValues(alpha: 0.5)
                  : const Color(0xFF06B6D4).withValues(alpha: 0.35),
            ),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  const Icon(Icons.bolt_rounded, color: Color(0xFF22D3EE)),
                  const SizedBox(width: 8),
                  const Expanded(
                    child: Text(
                      'Gemini 3.5 Flash Automation',
                      style: TextStyle(fontSize: 15, fontWeight: FontWeight.w800),
                    ),
                  ),
                  Container(
                    padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
                    decoration: BoxDecoration(
                      color: (provider.geminiApiKey.isNotEmpty
                              ? const Color(0xFF10B981)
                              : Colors.amber)
                          .withValues(alpha: 0.18),
                      borderRadius: BorderRadius.circular(12),
                    ),
                    child: Text(
                      provider.geminiApiKey.isNotEmpty ? 'KEY SET' : 'NO KEY',
                      style: TextStyle(
                        fontSize: 10,
                        fontWeight: FontWeight.w800,
                        color: provider.geminiApiKey.isNotEmpty
                            ? const Color(0xFF34D399)
                            : Colors.amber,
                      ),
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 6),
              const Text(
                'Uses Gemini 3.5 Flash for natural-language radio commands and Android Accessibility UI-tree automation across OEM Quick Settings.',
                style: TextStyle(fontSize: 12, color: Colors.white60),
              ),
              const SizedBox(height: 10),
              TextField(
                controller: _geminiKeyController,
                obscureText: _obscureGeminiKey,
                decoration: InputDecoration(
                  labelText: 'Gemini 3.5 Flash API Key',
                  hintText: 'AIza...',
                  filled: true,
                  fillColor: const Color(0xFF090F1D),
                  border: OutlineInputBorder(
                    borderRadius: BorderRadius.circular(12),
                    borderSide: BorderSide.none,
                  ),
                  suffixIcon: IconButton(
                    icon: Icon(
                      _obscureGeminiKey ? Icons.visibility_off : Icons.visibility,
                      size: 18,
                    ),
                    onPressed: () =>
                        setState(() => _obscureGeminiKey = !_obscureGeminiKey),
                  ),
                ),
              ),
              const SizedBox(height: 6),
              Material(
                color: Colors.transparent,
                child: SwitchListTile.adaptive(
                  contentPadding: EdgeInsets.zero,
                  title: const Text(
                    'Gemini 3.5 Flash UI-Tree Agent',
                    style: TextStyle(fontSize: 13, fontWeight: FontWeight.w600),
                  ),
                  subtitle: const Text(
                    'AI inspects Quick Settings nodes on custom OEMs',
                    style: TextStyle(fontSize: 11, color: Colors.white54),
                  ),
                  value: provider.geminiAgentEnabled,
                  activeTrackColor: const Color(0xFF06B6D4),
                  onChanged: (v) => provider.saveGeminiSettings(
                    apiKey: _geminiKeyController.text,
                    agentEnabled: v,
                  ),
                ),
              ),
              SizedBox(
                width: double.infinity,
                child: FilledButton.icon(
                  style: FilledButton.styleFrom(
                    backgroundColor: const Color(0xFF06B6D4),
                    foregroundColor: const Color(0xFF04101B),
                  ),
                  onPressed: () async {
                    final messenger = ScaffoldMessenger.of(context);
                    final res = await provider.saveGeminiSettings(
                      apiKey: _geminiKeyController.text,
                      agentEnabled: provider.geminiAgentEnabled,
                      verify: true,
                    );
                    if (mounted) {
                      messenger.showSnackBar(
                        SnackBar(
                          content: Text(res.message),
                          backgroundColor:
                              res.ok ? const Color(0xFF059669) : const Color(0xFFB45309),
                        ),
                      );
                    }
                  },
                  icon: const Icon(Icons.verified_rounded, size: 18),
                  label: const Text(
                    'Save & Verify Gemini 3.5 Flash Key',
                    style: TextStyle(fontWeight: FontWeight.w700),
                  ),
                ),
              ),
            ],
          ),
        ),
        Container(
          padding: const EdgeInsets.all(16),
          decoration: BoxDecoration(
            gradient: const LinearGradient(
              colors: [Color(0xFF191339), Color(0xFF0F1B33)],
            ),
            borderRadius: BorderRadius.circular(22),
            border: Border.all(color: const Color(0xFF8B5CF6).withValues(alpha: 0.4)),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  const Icon(Icons.auto_awesome_rounded, color: Color(0xFFA78BFA)),
                  const SizedBox(width: 8),
                  const Expanded(
                    child: Text(
                      'AI Natural Language Automation',
                      style: TextStyle(fontSize: 16, fontWeight: FontWeight.w800),
                    ),
                  ),
                  InkWell(
                    onTap: provider.status.accessibilityEnabled
                        ? null
                        : provider.openAccessibilitySettings,
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
                      decoration: BoxDecoration(
                        color: (provider.status.accessibilityEnabled
                                ? const Color(0xFF10B981)
                                : Colors.amber)
                            .withValues(alpha: 0.18),
                        borderRadius: BorderRadius.circular(12),
                      ),
                      child: Text(
                        provider.status.accessibilityEnabled
                            ? 'AUTO-TOGGLE ON'
                            : 'ENABLE AUTO-TOGGLE',
                        style: TextStyle(
                          fontSize: 10,
                          fontWeight: FontWeight.w800,
                          color: provider.status.accessibilityEnabled
                              ? const Color(0xFF34D399)
                              : Colors.amber,
                        ),
                      ),
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 6),
              const Text(
                'Type e.g. "turn off all radios" to execute immediately, or add a 12h AM/PM time to schedule.',
                style: TextStyle(fontSize: 12, color: Colors.white70),
              ),
              const SizedBox(height: 12),
              TextField(
                controller: _aiPromptController,
                maxLines: 2,
                decoration: InputDecoration(
                  hintText: 'e.g. Turn off Wi-Fi and Bluetooth at 11:30 PM every night',
                  filled: true,
                  fillColor: const Color(0xFF090F1D),
                  border: OutlineInputBorder(
                    borderRadius: BorderRadius.circular(14),
                    borderSide: BorderSide.none,
                  ),
                ),
              ),
              const SizedBox(height: 10),
              Wrap(
                spacing: 8,
                runSpacing: 6,
                children: [
                  _PromptSuggestion(
                    label: 'Cut all radios now',
                    onTap: () {
                      _aiPromptController.text =
                          'Turn off Wi-Fi, Bluetooth and Mobile Data right now';
                      _runAiCommand(_aiPromptController.text);
                    },
                  ),
                  _PromptSuggestion(
                    label: 'Sleep mode 11:30 PM',
                    onTap: () {
                      _aiPromptController.text =
                          'Turn off Wi-Fi, Bluetooth and Mobile Data at 11:30 PM every night';
                      _runAiCommand(_aiPromptController.text);
                    },
                  ),
                  _PromptSuggestion(
                    label: 'Cut Bluetooth in 30m',
                    onTap: () {
                      _aiPromptController.text = 'Disable Bluetooth and Location in 30 minutes';
                      _runAiCommand(_aiPromptController.text);
                    },
                  ),
                ],
              ),
              const SizedBox(height: 12),
              SizedBox(
                width: double.infinity,
                child: FilledButton.icon(
                  style: FilledButton.styleFrom(
                    backgroundColor: const Color(0xFF8B5CF6),
                    foregroundColor: Colors.white,
                    padding: const EdgeInsets.symmetric(vertical: 13),
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
                  ),
                  onPressed: () => _runAiCommand(_aiPromptController.text),
                  icon: const Icon(Icons.psychology_rounded),
                  label: const Text('Parse with NetPulse AI', style: TextStyle(fontWeight: FontWeight.w700)),
                ),
              ),
              if (_lastParsed != null) ...[
                const SizedBox(height: 14),
                Container(
                  padding: const EdgeInsets.all(14),
                  decoration: BoxDecoration(
                    color: const Color(0xFF090F1D),
                    borderRadius: BorderRadius.circular(14),
                    border: Border.all(color: const Color(0xFF22D3EE).withValues(alpha: 0.4)),
                  ),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        '${_lastParsed!.schedule.formattedTime12h} • ${_lastParsed!.schedule.label}',
                        style: const TextStyle(
                          fontWeight: FontWeight.w800,
                          color: Color(0xFF22D3EE),
                          fontSize: 16,
                        ),
                      ),
                      const SizedBox(height: 4),
                      Text(_lastParsed!.explanation, style: const TextStyle(fontSize: 12)),
                      const SizedBox(height: 8),
                      Row(
                        mainAxisAlignment: MainAxisAlignment.spaceBetween,
                        children: [
                          Text(
                            'Engine: ${_lastParsed!.source} (${(_lastParsed!.confidence * 100).round()}%)',
                            style: const TextStyle(fontSize: 11, color: Colors.white54),
                          ),
                          FilledButton(
                            onPressed: () async {
                              final messenger = ScaffoldMessenger.of(context);
                              await provider.addOrUpdateSchedule(_lastParsed!.schedule);
                              if (mounted) {
                                messenger.showSnackBar(
                                  const SnackBar(content: Text('AI Schedule Activated!')),
                                );
                              }
                            },
                            child: const Text('Activate Timer'),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
              ],
            ],
          ),
        ),
        const SizedBox(height: 18),
        const Text(
          'AI Smart Battery Recommendations',
          style: TextStyle(fontSize: 16, fontWeight: FontWeight.w700),
        ),
        const SizedBox(height: 10),
        ...(insights?.recommendations ?? []).map(
          (rec) => Container(
            margin: const EdgeInsets.only(bottom: 10),
            padding: const EdgeInsets.all(14),
            decoration: BoxDecoration(
              color: const Color(0xFF0E1628),
              borderRadius: BorderRadius.circular(18),
              border: Border.all(color: Colors.white10),
            ),
            child: Row(
              children: [
                const Icon(Icons.tips_and_updates_rounded, color: Color(0xFF10B981)),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(rec.title, style: const TextStyle(fontWeight: FontWeight.w700)),
                      const SizedBox(height: 2),
                      Text(rec.subtitle, style: const TextStyle(fontSize: 12, color: Colors.white60)),
                    ],
                  ),
                ),
                TextButton(
                  onPressed: () => _openTimerSheet(
                    RadioSchedule(
                      id: DateTime.now().millisecondsSinceEpoch.toString(),
                      label: rec.title,
                      hour12: 11,
                      minute: 30,
                      period: 'PM',
                      targets: rec.targets,
                    ),
                  ),
                  child: const Text('Apply'),
                ),
              ],
            ),
          ),
        ),
        if (provider.activityLogs.isNotEmpty) ...[
          const SizedBox(height: 14),
          const Text(
            'Recent Automation Logs',
            style: TextStyle(fontSize: 15, fontWeight: FontWeight.w700),
          ),
          const SizedBox(height: 8),
          ...provider.activityLogs.take(6).map(
                (log) => Padding(
                  padding: const EdgeInsets.only(bottom: 6),
                  child: Text(log, style: const TextStyle(fontSize: 12, color: Colors.white60)),
                ),
              ),
        ],
      ],
    );
  }

  Widget _buildSystemFullstackTab(
    BuildContext context,
    NetPulseProvider provider,
    DeviceRadioStatus status,
  ) {
    return ListView(
      padding: const EdgeInsets.fromLTRB(16, 8, 16, 32),
      children: [
        Container(
          padding: const EdgeInsets.all(16),
          decoration: BoxDecoration(
            color: const Color(0xFF0E1628),
            borderRadius: BorderRadius.circular(20),
            border: Border.all(color: const Color(0xFF10B981).withValues(alpha: 0.35)),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              const Text(
                'Android 10–17 Compatibility Matrix',
                style: TextStyle(fontSize: 16, fontWeight: FontWeight.w800),
              ),
              const SizedBox(height: 6),
              Text(
                'Running on Android ${status.androidRelease} (API ${status.androidSdk}). Min SDK 29 (Android 10) • Target SDK 35/36 (Android 15-17).',
                style: const TextStyle(fontSize: 12, color: Colors.white70),
              ),
              const SizedBox(height: 12),
              _PermissionTile(
                title: 'Runtime Radio & Notification Permissions',
                subtitle: 'Bluetooth Connect, Nearby Wi-Fi, Post Notifications',
                granted: true,
                onTap: provider.requestRuntimePermissions,
                actionLabel: 'Grant',
              ),
              _PermissionTile(
                title: 'NetPulse Accessibility Auto-Toggler',
                subtitle: 'Enables 100% hands-free Wi-Fi, Bluetooth & Mobile Data shutoff',
                granted: status.accessibilityEnabled,
                onTap: provider.openAccessibilitySettings,
                actionLabel: 'Configure',
              ),
              Material(
                color: Colors.transparent,
                child: SwitchListTile.adaptive(
                  contentPadding: EdgeInsets.zero,
                  title: const Text(
                    'VPN Blackhole Mode (No Tiles)',
                    style: TextStyle(fontSize: 13, fontWeight: FontWeight.w700),
                  ),
                  subtitle: const Text(
                    'Optional: skip Accessibility tiles and block Wi-Fi/Data traffic only (hardware stays ON)',
                    style: TextStyle(fontSize: 11, color: Colors.white60),
                  ),
                  value: provider.virtualOnly,
                  activeTrackColor: const Color(0xFF06B6D4),
                  onChanged: (v) => provider.setVirtualOnly(v),
                ),
              ),
              _PermissionTile(
                title: 'Virtual Radio Guard (VPN Blackhole)',
                subtitle: status.vpnGuardActive
                    ? 'ACTIVE — Wi-Fi & Mobile Data traffic blocked (hardware still ON)'
                    : 'Optional fallback to block traffic without opening Quick Settings tiles',
                granted: status.vpnPermissionGranted,
                onTap: status.vpnGuardActive ? provider.stopVpnGuard : provider.prepareVpnGuard,
                actionLabel: status.vpnGuardActive ? 'Stop' : 'Authorize',
              ),
              _PermissionTile(
                title: 'Exact 12h AM/PM Alarms',
                subtitle: 'Required on Android 12–17 for exact-minute timers',
                granted: status.exactAlarmGranted,
                onTap: provider.openExactAlarmSettings,
                actionLabel: 'Allow',
              ),
              _PermissionTile(
                title: 'Do Not Disturb Policy Access',
                subtitle: 'Direct native DND & silent mode toggling',
                granted: status.dndPolicyGranted,
                onTap: provider.openDndSettings,
                actionLabel: 'Allow',
              ),
            ],
          ),
        ),
        const SizedBox(height: 16),
        Container(
          padding: const EdgeInsets.all(16),
          decoration: BoxDecoration(
            color: const Color(0xFF0E1628),
            borderRadius: BorderRadius.circular(20),
            border: Border.all(color: Colors.white10),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Icon(
                    provider.backendOnline ? Icons.cloud_done_rounded : Icons.cloud_off_rounded,
                    color: provider.backendOnline ? const Color(0xFF10B981) : Colors.amber,
                  ),
                  const SizedBox(width: 8),
                  Text(
                    provider.backendOnline
                        ? 'Fullstack Cloud Backend Connected'
                        : 'Offline On-Device AI Mode',
                    style: const TextStyle(fontWeight: FontWeight.w700, fontSize: 15),
                  ),
                ],
              ),
              const SizedBox(height: 8),
              TextField(
                controller: _backendUrlController,
                decoration: InputDecoration(
                  labelText: 'FastAPI Backend URL',
                  hintText: 'http://10.0.2.2:8080',
                  filled: true,
                  fillColor: const Color(0xFF090F1D),
                  border: OutlineInputBorder(
                    borderRadius: BorderRadius.circular(12),
                    borderSide: BorderSide.none,
                  ),
                ),
              ),
              const SizedBox(height: 8),
              Wrap(
                spacing: 8,
                runSpacing: 6,
                children: [
                  _PromptSuggestion(
                    label: 'Emulator (10.0.2.2:8080)',
                    onTap: () => _backendUrlController.text = 'http://10.0.2.2:8080',
                  ),
                  _PromptSuggestion(
                    label: 'Localhost (127.0.0.1:8080)',
                    onTap: () => _backendUrlController.text = 'http://127.0.0.1:8080',
                  ),
                  _PromptSuggestion(
                    label: 'LAN (192.168.1.100:8080)',
                    onTap: () => _backendUrlController.text = 'http://192.168.1.100:8080',
                  ),
                ],
              ),
              const SizedBox(height: 10),
              SizedBox(
                width: double.infinity,
                child: FilledButton(
                  onPressed: () async {
                    final messenger = ScaffoldMessenger.of(context);
                    final url = _backendUrlController.text.trim().isEmpty
                        ? 'http://10.0.2.2:8080'
                        : _backendUrlController.text.trim();
                    _backendUrlController.text = url;
                    await provider.updateBackendUrl(url);
                    if (mounted) {
                      messenger.showSnackBar(
                        SnackBar(
                          content: Text(
                            provider.backendOnline
                                ? 'Connected to FastAPI backend ($url)'
                                : 'Saved $url (offline — using on-device AI)',
                          ),
                        ),
                      );
                    }
                  },
                  child: const Text('Save & Test Backend Connection'),
                ),
              ),
            ],
          ),
        ),
      ],
    );
  }
}

class _RadioControlCard extends StatelessWidget {
  const _RadioControlCard({
    required this.target,
    required this.isOn,
    this.isVpnCut = false,
    required this.onTap,
  });

  final RadioTarget target;
  final bool isOn;
  final bool isVpnCut;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final badgeColor = isVpnCut
        ? const Color(0xFF8B5CF6)
        : (isOn ? target.accent : Colors.white10);
    final badgeLabel = isVpnCut ? 'VPN CUT' : (isOn ? 'ON' : 'OFF');
    final cardBorderColor = isVpnCut
        ? const Color(0xFF8B5CF6).withValues(alpha: 0.7)
        : (isOn ? target.accent.withValues(alpha: 0.7) : Colors.white10);
    final cardBgColor = isVpnCut
        ? const Color(0xFF8B5CF6).withValues(alpha: 0.14)
        : (isOn ? target.accent.withValues(alpha: 0.16) : const Color(0xFF0E1628));

    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(20),
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 200),
        padding: const EdgeInsets.all(14),
        decoration: BoxDecoration(
          color: cardBgColor,
          borderRadius: BorderRadius.circular(20),
          border: Border.all(color: cardBorderColor),
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            Row(
              mainAxisAlignment: MainAxisAlignment.spaceBetween,
              children: [
                Container(
                  padding: const EdgeInsets.all(8),
                  decoration: BoxDecoration(
                    color: (isOn ? target.accent : Colors.white24).withValues(alpha: 0.2),
                    borderRadius: BorderRadius.circular(12),
                  ),
                  child: Icon(target.icon, color: isOn ? target.accent : Colors.white54, size: 22),
                ),
                Container(
                  padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
                  decoration: BoxDecoration(
                    color: badgeColor,
                    borderRadius: BorderRadius.circular(12),
                  ),
                  child: Text(
                    badgeLabel,
                    style: TextStyle(
                      fontSize: 10,
                      fontWeight: FontWeight.w800,
                      color: isVpnCut
                          ? Colors.white
                          : (isOn ? const Color(0xFF04101B) : Colors.white54),
                    ),
                  ),
                ),
              ],
            ),
            Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  target.label,
                  style: const TextStyle(fontWeight: FontWeight.w700, fontSize: 14),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
                Text(
                  isVpnCut
                      ? 'HW ON • Traffic blocked'
                      : '~${target.mahPerHour.toStringAsFixed(0)} mAh/hr',
                  style: const TextStyle(fontSize: 11, color: Colors.white54),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }
}

class _ScoreBadge extends StatelessWidget {
  const _ScoreBadge({required this.score});
  final int score;

  @override
  Widget build(BuildContext context) {
    return Container(
      width: 56,
      height: 56,
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        border: Border.all(color: const Color(0xFF22D3EE), width: 3),
        color: const Color(0xFF090F1D),
      ),
      alignment: Alignment.center,
      child: Text(
        '$score',
        style: const TextStyle(
          fontSize: 18,
          fontWeight: FontWeight.w800,
          color: Color(0xFF22D3EE),
        ),
      ),
    );
  }
}

class _PromptSuggestion extends StatelessWidget {
  const _PromptSuggestion({required this.label, required this.onTap});
  final String label;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return ActionChip(
      label: Text(label, style: const TextStyle(fontSize: 11)),
      backgroundColor: const Color(0xFF131D31),
      side: const BorderSide(color: Colors.white12),
      onPressed: onTap,
    );
  }
}

class _PermissionTile extends StatelessWidget {
  const _PermissionTile({
    required this.title,
    required this.subtitle,
    required this.granted,
    required this.onTap,
    required this.actionLabel,
  });

  final String title;
  final String subtitle;
  final bool granted;
  final VoidCallback onTap;
  final String actionLabel;

  @override
  Widget build(BuildContext context) {
    return ListTile(
      contentPadding: EdgeInsets.zero,
      leading: Icon(
        granted ? Icons.check_circle_rounded : Icons.warning_amber_rounded,
        color: granted ? const Color(0xFF10B981) : const Color(0xFFFBBF24),
      ),
      title: Text(title, style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w700)),
      subtitle: Text(subtitle, style: const TextStyle(fontSize: 11, color: Colors.white60)),
      trailing: TextButton(
        onPressed: onTap,
        child: Text(granted ? 'OK' : actionLabel),
      ),
    );
  }
}
