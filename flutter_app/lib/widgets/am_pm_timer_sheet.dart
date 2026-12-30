import 'package:material_ui/material_ui.dart';
import '../models/radio_schedule.dart';

class AmPmTimerSheet extends StatefulWidget {
  const AmPmTimerSheet({super.key, this.initialSchedule});

  final RadioSchedule? initialSchedule;

  @override
  State<AmPmTimerSheet> createState() => _AmPmTimerSheetState();
}

class _AmPmTimerSheetState extends State<AmPmTimerSheet> {
  late int _hour12;
  late int _minute;
  late String _period;
  late TextEditingController _labelController;
  late Set<String> _selectedTargets;
  late bool _turnOn;
  late bool _repeatDaily;

  @override
  void initState() {
    super.initState();
    final init = widget.initialSchedule;
    if (init != null) {
      _hour12 = init.hour12;
      _minute = init.minute;
      _period = init.period;
      _labelController = TextEditingController(text: init.label);
      _selectedTargets = init.targets.toSet();
      _turnOn = init.turnOn;
      _repeatDaily = init.repeatDaily;
    } else {
      final now = DateTime.now().add(const Duration(minutes: 30));
      _period = now.hour < 12 ? 'AM' : 'PM';
      _hour12 = now.hour % 12 == 0 ? 12 : now.hour % 12;
      _minute = now.minute;
      _labelController = TextEditingController(text: 'Night Radio Shutoff');
      _selectedTargets = {'wifi', 'bluetooth', 'mobile_data'};
      _turnOn = false;
      _repeatDaily = true;
    }
  }

  @override
  void dispose() {
    _labelController.dispose();
    super.dispose();
  }

  void _applyQuickMinutes(int addMinutes) {
    final target = DateTime.now().add(Duration(minutes: addMinutes));
    setState(() {
      _period = target.hour < 12 ? 'AM' : 'PM';
      _hour12 = target.hour % 12 == 0 ? 12 : target.hour % 12;
      _minute = target.minute;
      _repeatDaily = false;
    });
  }

  void _applyFixed12h(int h, int m, String p) {
    setState(() {
      _hour12 = h;
      _minute = m;
      _period = p;
      _repeatDaily = true;
    });
  }

  @override
  Widget build(BuildContext context) {
    final bottomInset = MediaQuery.of(context).viewInsets.bottom;
    return Container(
      padding: EdgeInsets.fromLTRB(20, 14, 20, 20 + bottomInset),
      decoration: const BoxDecoration(
        color: Color(0xFF0D1424),
        borderRadius: BorderRadius.vertical(top: Radius.circular(28)),
        border: Border(top: BorderSide(color: Color(0xFF1E293B))),
      ),
      child: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Center(
              child: Container(
                width: 44,
                height: 4,
                decoration: BoxDecoration(
                  color: Colors.white24,
                  borderRadius: BorderRadius.circular(4),
                ),
              ),
            ),
            const SizedBox(height: 16),
            Row(
              children: [
                const Icon(Icons.schedule_rounded, color: Color(0xFF06B6D4)),
                const SizedBox(width: 10),
                const Expanded(
                  child: Text(
                    '12-Hour AM/PM Timer',
                    style: TextStyle(fontSize: 19, fontWeight: FontWeight.w700),
                  ),
                ),
                Container(
                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
                  decoration: BoxDecoration(
                    color: const Color(0xFF06B6D4).withValues(alpha: 0.15),
                    borderRadius: BorderRadius.circular(20),
                  ),
                  child: const Text(
                    'EXACT ALARM',
                    style: TextStyle(
                      fontSize: 10,
                      fontWeight: FontWeight.w700,
                      color: Color(0xFF22D3EE),
                      letterSpacing: 0.8,
                    ),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 16),

            // 12-Hour AM/PM Drum Display
            Container(
              padding: const EdgeInsets.symmetric(vertical: 16, horizontal: 14),
              decoration: BoxDecoration(
                gradient: const LinearGradient(
                  colors: [Color(0xFF111C33), Color(0xFF161F38)],
                ),
                borderRadius: BorderRadius.circular(22),
                border: Border.all(color: const Color(0xFF22D3EE).withValues(alpha: 0.3)),
              ),
              child: Row(
                mainAxisAlignment: MainAxisAlignment.center,
                children: [
                  _TimeSpinnerBox(
                    label: 'HOUR',
                    value: _hour12.toString().padLeft(2, '0'),
                    onUp: () => setState(() => _hour12 = _hour12 == 12 ? 1 : _hour12 + 1),
                    onDown: () => setState(() => _hour12 = _hour12 == 1 ? 12 : _hour12 - 1),
                  ),
                  const Padding(
                    padding: EdgeInsets.symmetric(horizontal: 10),
                    child: Text(
                      ':',
                      style: TextStyle(
                        fontSize: 36,
                        fontWeight: FontWeight.w800,
                        color: Color(0xFF22D3EE),
                      ),
                    ),
                  ),
                  _TimeSpinnerBox(
                    label: 'MIN',
                    value: _minute.toString().padLeft(2, '0'),
                    onUp: () => setState(() => _minute = (_minute + 1) % 60),
                    onDown: () => setState(() => _minute = (_minute - 1 + 60) % 60),
                  ),
                  const SizedBox(width: 16),
                  Column(
                    children: [
                      _PeriodButton(
                        text: 'AM',
                        selected: _period == 'AM',
                        onTap: () => setState(() => _period = 'AM'),
                      ),
                      const SizedBox(height: 8),
                      _PeriodButton(
                        text: 'PM',
                        selected: _period == 'PM',
                        onTap: () => setState(() => _period = 'PM'),
                      ),
                    ],
                  ),
                ],
              ),
            ),

            const SizedBox(height: 12),
            SingleChildScrollView(
              scrollDirection: Axis.horizontal,
              child: Row(
                children: [
                  _QuickChip(label: '+15 min', onTap: () => _applyQuickMinutes(15)),
                  _QuickChip(label: '+30 min', onTap: () => _applyQuickMinutes(30)),
                  _QuickChip(label: '+1 hr', onTap: () => _applyQuickMinutes(60)),
                  _QuickChip(label: '11:00 PM', onTap: () => _applyFixed12h(11, 0, 'PM')),
                  _QuickChip(label: '11:30 PM', onTap: () => _applyFixed12h(11, 30, 'PM')),
                  _QuickChip(label: '12:00 AM', onTap: () => _applyFixed12h(12, 0, 'AM')),
                  _QuickChip(label: '06:30 AM', onTap: () => _applyFixed12h(6, 30, 'AM')),
                ],
              ),
            ),

            const SizedBox(height: 16),
            TextField(
              controller: _labelController,
              decoration: InputDecoration(
                labelText: 'Schedule Label',
                filled: true,
                fillColor: const Color(0xFF131D31),
                border: OutlineInputBorder(
                  borderRadius: BorderRadius.circular(14),
                  borderSide: BorderSide.none,
                ),
              ),
            ),
            const SizedBox(height: 14),
            const Text(
              'Radios & Controls to Trigger',
              style: TextStyle(fontSize: 13, fontWeight: FontWeight.w600, color: Colors.white70),
            ),
            const SizedBox(height: 8),
            Wrap(
              spacing: 8,
              runSpacing: 8,
              children: RadioTarget.values.map((t) {
                final selected = _selectedTargets.contains(t.id);
                return FilterChip(
                  selected: selected,
                  label: Text(t.label),
                  avatar: Icon(t.icon, size: 16, color: selected ? Colors.white : t.accent),
                  selectedColor: t.accent.withValues(alpha: 0.35),
                  backgroundColor: const Color(0xFF131D31),
                  checkmarkColor: Colors.white,
                  side: BorderSide(
                    color: selected ? t.accent : Colors.white12,
                  ),
                  onSelected: (val) {
                    setState(() {
                      if (val) {
                        _selectedTargets.add(t.id);
                      } else if (_selectedTargets.length > 1) {
                        _selectedTargets.remove(t.id);
                      }
                    });
                  },
                );
              }).toList(),
            ),
            const SizedBox(height: 14),

            Row(
              children: [
                Expanded(
                  child: SegmentedButton<bool>(
                    segments: const [
                      ButtonSegment(value: false, label: Text('Turn OFF'), icon: Icon(Icons.power_off_rounded, size: 16)),
                      ButtonSegment(value: true, label: Text('Turn ON'), icon: Icon(Icons.power_rounded, size: 16)),
                    ],
                    selected: {_turnOn},
                    onSelectionChanged: (v) => setState(() => _turnOn = v.first),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 8),
            SwitchListTile.adaptive(
              contentPadding: EdgeInsets.zero,
              title: const Text('Repeat Daily', style: TextStyle(fontWeight: FontWeight.w600)),
              subtitle: const Text('Automatically re-arms for next day in 12h AM/PM'),
              value: _repeatDaily,
              activeTrackColor: const Color(0xFF06B6D4),
              onChanged: (v) => setState(() => _repeatDaily = v),
            ),
            const SizedBox(height: 12),
            SizedBox(
              width: double.infinity,
              height: 52,
              child: FilledButton.icon(
                style: FilledButton.styleFrom(
                  backgroundColor: const Color(0xFF06B6D4),
                  foregroundColor: const Color(0xFF04101B),
                  shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
                ),
                onPressed: () {
                  final schedule = RadioSchedule(
                    id: widget.initialSchedule?.id ??
                        DateTime.now().millisecondsSinceEpoch.toString(),
                    label: _labelController.text.trim().isEmpty
                        ? 'Scheduled Timer'
                        : _labelController.text.trim(),
                    hour12: _hour12,
                    minute: _minute,
                    period: _period,
                    targets: _selectedTargets.toList(),
                    turnOn: _turnOn,
                    repeatDaily: _repeatDaily,
                    enabled: true,
                  );
                  Navigator.of(context).pop(schedule);
                },
                icon: const Icon(Icons.alarm_add_rounded),
                label: Text(
                  'Save ${_hour12.toString().padLeft(2, '0')}:${_minute.toString().padLeft(2, '0')} $_period Timer',
                  style: const TextStyle(fontSize: 15, fontWeight: FontWeight.w800),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _TimeSpinnerBox extends StatelessWidget {
  const _TimeSpinnerBox({
    required this.label,
    required this.value,
    required this.onUp,
    required this.onDown,
  });

  final String label;
  final String value;
  final VoidCallback onUp;
  final VoidCallback onDown;

  @override
  Widget build(BuildContext context) {
    return Column(
      children: [
        IconButton(
          onPressed: onUp,
          icon: const Icon(Icons.keyboard_arrow_up_rounded, color: Color(0xFF22D3EE)),
        ),
        Container(
          width: 76,
          padding: const EdgeInsets.symmetric(vertical: 10),
          decoration: BoxDecoration(
            color: const Color(0xFF090F1D),
            borderRadius: BorderRadius.circular(14),
            border: Border.all(color: Colors.white12),
          ),
          alignment: Alignment.center,
          child: Text(
            value,
            style: const TextStyle(fontSize: 34, fontWeight: FontWeight.w800, letterSpacing: 1.5),
          ),
        ),
        IconButton(
          onPressed: onDown,
          icon: const Icon(Icons.keyboard_arrow_down_rounded, color: Color(0xFF22D3EE)),
        ),
        Text(label, style: const TextStyle(fontSize: 10, color: Colors.white54, letterSpacing: 1)),
      ],
    );
  }
}

class _PeriodButton extends StatelessWidget {
  const _PeriodButton({required this.text, required this.selected, required this.onTap});

  final String text;
  final bool selected;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      onTap: onTap,
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 180),
        width: 58,
        padding: const EdgeInsets.symmetric(vertical: 10),
        decoration: BoxDecoration(
          color: selected ? const Color(0xFF06B6D4) : const Color(0xFF090F1D),
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: selected ? const Color(0xFF22D3EE) : Colors.white12),
        ),
        alignment: Alignment.center,
        child: Text(
          text,
          style: TextStyle(
            fontWeight: FontWeight.w800,
            color: selected ? const Color(0xFF04101B) : Colors.white70,
          ),
        ),
      ),
    );
  }
}

class _QuickChip extends StatelessWidget {
  const _QuickChip({required this.label, required this.onTap});
  final String label;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(right: 8),
      child: ActionChip(
        label: Text(label, style: const TextStyle(fontSize: 12, fontWeight: FontWeight.w600)),
        backgroundColor: const Color(0xFF131D31),
        side: const BorderSide(color: Colors.white12),
        onPressed: onTap,
      ),
    );
  }
}
