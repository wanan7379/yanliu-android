import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/core/config/app_defaults.dart';
import 'package:yanting/core/storage/key_value_store.dart';
import 'package:yanting/core/storage/settings_repository.dart';

void main() {
  test('loads defaults when storage is empty', () async {
    final repository = SettingsRepository(InMemoryKeyValueStore());
    expect(await repository.load(), AppSettings.defaults);
  });

  test('save normalizes ranges and round-trips', () async {
    final store = InMemoryKeyValueStore();
    final repository = SettingsRepository(store);

    final saved = await repository.update(
      (_) => const AppSettings(
        themePreference: ThemePreference.dark,
        concurrency: 999,
        sameHostIntervalMs: 1,
        bilibiliIntervalMs: 2000,
      ),
    );
    expect(saved.themePreference, ThemePreference.dark);
    expect(saved.concurrency, NetworkPacingDefaults.maxConcurrency);
    expect(saved.sameHostIntervalMs, NetworkPacingDefaults.minSameHostIntervalMs);
    expect(saved.bilibiliIntervalMs, NetworkPacingDefaults.maxBilibiliIntervalMs);
    expect(await repository.load(), saved);

    final merged = await repository.update(
      (current) => current.copyWith(sameHostIntervalMs: 120),
    );
    expect(merged.themePreference, ThemePreference.dark);
    expect(merged.concurrency, NetworkPacingDefaults.maxConcurrency);
    expect(merged.sameHostIntervalMs, 120);
  });

  test('invalid persisted values fall back safely', () async {
    final store = InMemoryKeyValueStore();
    await store.setString(SettingsRepository.themeKey, 'neon');
    await store.setString(SettingsRepository.concurrencyKey, 'not-an-int');
    await store.setInt(SettingsRepository.sameHostIntervalKey, -10);
    await store.setInt(SettingsRepository.bilibiliIntervalKey, 9999);

    final settings = await SettingsRepository(store).load();
    expect(settings.themePreference, ThemePreference.system);
    expect(settings.concurrency, NetworkPacingDefaults.defaultConcurrency);
    expect(settings.sameHostIntervalMs, NetworkPacingDefaults.minSameHostIntervalMs);
    expect(settings.bilibiliIntervalMs, NetworkPacingDefaults.maxBilibiliIntervalMs);
  });
}
