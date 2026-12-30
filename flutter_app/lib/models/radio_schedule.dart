import 'package:material_ui/material_ui.dart';

enum RadioTarget {
  wifi('wifi', 'Wi-Fi', Icons.wifi_rounded, Color(0xFF06B6D4), 24.0),
  bluetooth('bluetooth', 'Bluetooth', Icons.bluetooth_rounded, Color(0xFF3B82F6), 14.5),
  mobileData('mobile_data', 'Mobile Data', Icons.signal_cellular_alt_rounded, Color(0xFF8B5CF6), 38.0),
  dnd('dnd', 'Do Not Disturb', Icons.do_not_disturb_on_rounded, Color(0xFFF59E0B), 5.0),
  location('location', 'Location / GPS', Icons.location_on_rounded, Color(0xFF10B981), 18.0),
  hotspot('hotspot', 'Hotspot', Icons.wifi_tethering_rounded, Color(0xFFEC4899), 42.0),
  nfc('nfc', 'NFC', Icons.nfc_rounded, Color(0xFF14B8A6), 4.0),
  airplaneMode('airplane_mode', 'Airplane Mode', Icons.airplanemode_active_rounded, Color(0xFFEF4444), 55.0);

  const RadioTarget(this.id, this.label, this.icon, this.accent, this.mahPerHour);
  final String id;
  final String label;
  final IconData icon;
  final Color accent;
  final double mahPerHour;

  static RadioTarget? fromId(String id) {
    for (final t in RadioTarget.values) {
      if (t.id == id) return t;
    }
    return null;
  }
}

class RadioSchedule {
  RadioSchedule({
    required this.id,
    required this.label,
    required this.hour12,
    required this.minute,
    required this.period,
    required this.targets,
    this.turnOn = false,
    this.repeatDaily = true,
    this.enabled = true,
  });

  final String id;
  final String label;
  final int hour12; // 1..12
  final int minute; // 0..59
  final String period; // 'AM' | 'PM'
  final List<String> targets;
  final bool turnOn;
  final bool repeatDaily;
  final bool enabled;

  String get formattedTime12h =>
      '${hour12.toString().padLeft(2, '0')}:${minute.toString().padLeft(2, '0')} $period';

  int get hour24 {
    if (period == 'AM' && hour12 == 12) return 0;
    if (period == 'PM' && hour12 != 12) return hour12 + 12;
    return hour12;
  }

  DateTime nextTriggerDateTime([DateTime? from]) {
    final now = from ?? DateTime.now();
    var next = DateTime(now.year, now.month, now.day, hour24, minute);
    if (!next.isAfter(now)) {
      next = next.add(const Duration(days: 1));
    }
    return next;
  }

  String countdownText([DateTime? from]) {
    final diff = nextTriggerDateTime(from).difference(from ?? DateTime.now());
    final hrs = diff.inHours;
    final mins = diff.inMinutes % 60;
    if (hrs > 0) return 'in ${hrs}h ${mins}m';
    return 'in ${mins}m';
  }

  RadioSchedule copyWith({
    String? label,
    int? hour12,
    int? minute,
    String? period,
    List<String>? targets,
    bool? turnOn,
    bool? repeatDaily,
    bool? enabled,
  }) {
    return RadioSchedule(
      id: id,
      label: label ?? this.label,
      hour12: hour12 ?? this.hour12,
      minute: minute ?? this.minute,
      period: period ?? this.period,
      targets: targets ?? this.targets,
      turnOn: turnOn ?? this.turnOn,
      repeatDaily: repeatDaily ?? this.repeatDaily,
      enabled: enabled ?? this.enabled,
    );
  }

  Map<String, dynamic> toJson() => {
        'id': id,
        'label': label,
        'hour_12': hour12,
        'minute': minute,
        'period': period,
        'targets': targets,
        'action': turnOn ? 'turn_on' : 'turn_off',
        'repeat_daily': repeatDaily,
        'enabled': enabled,
      };

  factory RadioSchedule.fromJson(Map<String, dynamic> json) {
    return RadioSchedule(
      id: json['id']?.toString() ?? DateTime.now().millisecondsSinceEpoch.toString(),
      label: json['label']?.toString() ?? 'Scheduled Timer',
      hour12: (json['hour_12'] as num?)?.toInt() ?? 11,
      minute: (json['minute'] as num?)?.toInt() ?? 0,
      period: json['period']?.toString().toUpperCase() == 'AM' ? 'AM' : 'PM',
      targets: (json['targets'] as List<dynamic>?)?.map((e) => e.toString()).toList() ??
          ['wifi', 'bluetooth'],
      turnOn: json['action'] == 'turn_on' || json['turn_on'] == true,
      repeatDaily: json['repeat_daily'] ?? true,
      enabled: json['enabled'] ?? true,
    );
  }
}

class DeviceRadioStatus {
  const DeviceRadioStatus({
    this.wifi = false,
    this.bluetooth = false,
    this.mobileData = false,
    this.dnd = false,
    this.location = false,
    this.nfc = false,
    this.airplaneMode = false,
    this.hotspot = false,
    this.hotspotReadable = false,
    this.batteryLevel = 80,
    this.androidSdk = 35,
    this.androidRelease = '15',
    this.accessibilityEnabled = false,
    this.exactAlarmGranted = true,
    this.dndPolicyGranted = false,
    this.rootAvailable = false,
    this.shizukuAvailable = false,
    this.shizukuGranted = false,
    this.vpnGuardActive = false,
    this.vpnPermissionGranted = false,
  });

  final bool wifi;
  final bool bluetooth;
  final bool mobileData;
  final bool dnd;
  final bool location;
  final bool nfc;
  final bool airplaneMode;
  final bool hotspot;
  final bool hotspotReadable;
  final int batteryLevel;
  final int androidSdk;
  final String androidRelease;
  final bool accessibilityEnabled;
  final bool exactAlarmGranted;
  final bool dndPolicyGranted;
  final bool rootAvailable;
  final bool shizukuAvailable;
  final bool shizukuGranted;
  final bool vpnGuardActive;
  final bool vpnPermissionGranted;

  /// Always returns the real Android hardware state (never masked by VPN Guard).
  bool isTargetOn(String id) {
    switch (id) {
      case 'wifi':
        return wifi;
      case 'bluetooth':
        return bluetooth;
      case 'mobile_data':
        return mobileData;
      case 'dnd':
        return dnd;
      case 'location':
        return location;
      case 'nfc':
        return nfc;
      case 'airplane_mode':
        return airplaneMode;
      case 'hotspot':
        return hotspot;
      default:
        return false;
    }
  }

  /// True when optional VPN Guard is blocking traffic for a radio that is still physically ON.
  bool isTargetVpnCut(String id) {
    if (!vpnGuardActive) return false;
    if (id == 'wifi') return wifi;
    if (id == 'mobile_data') return mobileData;
    return false;
  }

  int get activeHardwareCount {
    var count = 0;
    if (wifi) count++;
    if (bluetooth) count++;
    if (mobileData) count++;
    if (location) count++;
    if (nfc) count++;
    if (hotspot) count++;
    return count;
  }

  factory DeviceRadioStatus.fromMap(Map<dynamic, dynamic> map) {
    return DeviceRadioStatus(
      wifi: map['wifi'] == true,
      bluetooth: map['bluetooth'] == true,
      mobileData: map['mobile_data'] == true,
      dnd: map['dnd'] == true,
      location: map['location'] == true,
      nfc: map['nfc'] == true,
      airplaneMode: map['airplane_mode'] == true,
      hotspot: map['hotspot'] == true,
      hotspotReadable: map['hotspot_readable'] == true,
      batteryLevel: (map['battery_level'] as num?)?.toInt() ?? 80,
      androidSdk: (map['android_sdk'] as num?)?.toInt() ?? 35,
      androidRelease: map['android_release']?.toString() ?? '15',
      accessibilityEnabled: map['accessibility_enabled'] == true,
      exactAlarmGranted: map['exact_alarm_granted'] ?? true,
      dndPolicyGranted: map['dnd_policy_granted'] == true,
      rootAvailable: map['root_available'] == true,
      shizukuAvailable: map['shizuku_available'] == true,
      shizukuGranted: map['shizuku_granted'] == true,
      vpnGuardActive: map['vpn_guard_active'] == true,
      vpnPermissionGranted: map['vpn_permission_granted'] == true,
    );
  }
}
