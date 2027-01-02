import 'quality.dart';

class StreamInfo {
  const StreamInfo({
    required this.url,
    required this.quality,
    required this.format,
    this.headers = const {},
    this.sizeBytes = 0,
  });

  final String url;
  final Quality quality;
  final String format;
  final Map<String, String> headers;
  final int sizeBytes;

  @override
  String toString() => 'StreamInfo($url, ${quality.wireName}, $format, $sizeBytes bytes)';
}
