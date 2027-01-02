/// 网络节奏默认值与范围，对齐 `master` 0.28.1 的设置口径。
abstract final class NetworkPacingDefaults {
  static const int minConcurrency = 16;
  static const int maxConcurrency = 96;
  static const int defaultConcurrency = 48;

  static const int minSameHostIntervalMs = 30;
  static const int maxSameHostIntervalMs = 500;
  static const int defaultSameHostIntervalMs = 80;

  static const int minBilibiliIntervalMs = 60;
  static const int maxBilibiliIntervalMs = 1000;
  static const int defaultBilibiliIntervalMs = 240;
}
