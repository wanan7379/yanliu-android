import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/core/config/app_defaults.dart';

void main() {
  test('网络节奏默认值与范围对齐 master 0.28.1', () {
    expect(NetworkPacingDefaults.minConcurrency, 16);
    expect(NetworkPacingDefaults.defaultConcurrency, 48);
    expect(NetworkPacingDefaults.maxConcurrency, 96);
    expect(NetworkPacingDefaults.minSameHostIntervalMs, 30);
    expect(NetworkPacingDefaults.defaultSameHostIntervalMs, 80);
    expect(NetworkPacingDefaults.maxSameHostIntervalMs, 500);
    expect(NetworkPacingDefaults.minBilibiliIntervalMs, 60);
    expect(NetworkPacingDefaults.defaultBilibiliIntervalMs, 240);
    expect(NetworkPacingDefaults.maxBilibiliIntervalMs, 1000);
  });
}
