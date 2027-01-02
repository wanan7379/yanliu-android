import '../config/app_defaults.dart';
import 'key_value_store.dart';

enum ThemePreference {
  system('system'),
  light('light'),
  dark('dark');

  const ThemePreference(this.wireName);

  final String wireName;

  static ThemePreference parse(String? value) {
    for (final preference in ThemePreference.values) {
      if (preference.wireName == value) {
        return preference;
      }
    }
    return ThemePreference.system;
  }
}

class AppSettings {
  const AppSettings({
    this.themePreference = ThemePreference.system,
    this.concurrency = NetworkPacingDefaults.defaultConcurrency,
    this.sameHostIntervalMs = NetworkPacingDefaults.defaultSameHostIntervalMs,
    this.bilibiliIntervalMs = NetworkPacingDefaults.defaultBilibiliIntervalMs,
  });

  static const AppSettings defaults = AppSettings();

  final ThemePreference themePreference;
  final int concurrency;
  final int sameHostIntervalMs;
  final int bilibiliIntervalMs;

  AppSettings normalized() {
    return AppSettings(
      themePreference: themePreference,
      concurrency: concurrency.clamp(
        NetworkPacingDefaults.minConcurrency,
        NetworkPacingDefaults.maxConcurrency,
      ),
      sameHostIntervalMs: sameHostIntervalMs.clamp(
        NetworkPacingDefaults.minSameHostIntervalMs,
        NetworkPacingDefaults.maxSameHostIntervalMs,
      ),
      bilibiliIntervalMs: bilibiliIntervalMs.clamp(
        NetworkPacingDefaults.minBilibiliIntervalMs,
        NetworkPacingDefaults.maxBilibiliIntervalMs,
      ),
    );
  }

  AppSettings copyWith({
    ThemePreference? themePreference,
    int? concurrency,
    int? sameHostIntervalMs,
    int? bilibiliIntervalMs,
  }) {
    return AppSettings(
      themePreference: themePreference ?? this.themePreference,
      concurrency: concurrency ?? this.concurrency,
      sameHostIntervalMs: sameHostIntervalMs ?? this.sameHostIntervalMs,
      bilibiliIntervalMs: bilibiliIntervalMs ?? this.bilibiliIntervalMs,
    );
  }

  @override
  bool operator ==(Object other) {
    return identical(this, other) ||
        other is AppSettings &&
            other.themePreference == themePreference &&
            other.concurrency == concurrency &&
            other.sameHostIntervalMs == sameHostIntervalMs &&
            other.bilibiliIntervalMs == bilibiliIntervalMs;
  }

  @override
  int get hashCode =>
      Object.hash(themePreference, concurrency, sameHostIntervalMs, bilibiliIntervalMs);

  @override
  String toString() {
    return 'AppSettings(theme=$themePreference, concurrency=$concurrency, '
        'sameHost=${sameHostIntervalMs}ms, bilibili=$bilibiliIntervalMs ms)';
  }
}

class SettingsRepository {
  SettingsRepository(this._store);

  static const String themeKey = 'settings.appearance.themeMode';
  static const String concurrencyKey = 'settings.network.concurrency';
  static const String sameHostIntervalKey = 'settings.network.sameHostIntervalMs';
  static const String bilibiliIntervalKey = 'settings.network.bilibiliIntervalMs';

  final KeyValueStore _store;

  Future<AppSettings> load() async {
    final theme = ThemePreference.parse(await _store.getString(themeKey));
    final concurrency = await _store.getInt(concurrencyKey);
    final sameHost = await _store.getInt(sameHostIntervalKey);
    final bilibili = await _store.getInt(bilibiliIntervalKey);
    return AppSettings(
      themePreference: theme,
      concurrency:
          concurrency ?? NetworkPacingDefaults.defaultConcurrency,
      sameHostIntervalMs:
          sameHost ?? NetworkPacingDefaults.defaultSameHostIntervalMs,
      bilibiliIntervalMs:
          bilibili ?? NetworkPacingDefaults.defaultBilibiliIntervalMs,
    ).normalized();
  }

  Future<void> save(AppSettings settings) async {
    final normalized = settings.normalized();
    await _store.setString(themeKey, normalized.themePreference.wireName);
    await _store.setInt(concurrencyKey, normalized.concurrency);
    await _store.setInt(sameHostIntervalKey, normalized.sameHostIntervalMs);
    await _store.setInt(bilibiliIntervalKey, normalized.bilibiliIntervalMs);
  }

  Future<AppSettings> update(AppSettings Function(AppSettings current) transform) async {
    final current = await load();
    final next = transform(current).normalized();
    await save(next);
    return next;
  }
}
