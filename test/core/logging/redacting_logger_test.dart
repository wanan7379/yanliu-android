import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/core/logging/redacting_logger.dart';

void main() {
  test('redactSensitive masks URLs, headers, JSON and auth schemes', () {
    const url =
        'https://api.example.com/search?keyword=hello&token=secret123&page=1&accesskey=abc';
    final redactedUrl = redactSensitive(url);
    expect(redactedUrl, contains('keyword=hello'));
    expect(redactedUrl, contains('page=1'));
    expect(redactedUrl, contains('token=<redacted>'));
    expect(redactedUrl, contains('accesskey=<redacted>'));
    expect(redactedUrl, isNot(contains('secret123')));
    expect(redactedUrl, isNot(contains('abc')));

    final cookie = redactSensitive('Cookie: SESSDATA=abc; bili_jct=def');
    expect(cookie, 'Cookie: <redacted>');
    expect(cookie, isNot(contains('SESSDATA')));

    final auth = redactSensitive(
      'Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig',
    );
    expect(auth, 'Authorization: <redacted>');
    expect(auth, isNot(contains('eyJ')));

    final basic = redactSensitive('Basic dXNlcjpwYXNz');
    expect(basic, 'Basic <redacted>');

    const json = '{"access_token":"tok-1","uin":123456,"ok":true}';
    final redactedJson = redactSensitive(json);
    expect(redactedJson, contains('"access_token":"<redacted>"'));
    expect(redactedJson, contains('"uin":"<redacted>"'));
    expect(redactedJson, contains('"ok":true'));
    expect(redactedJson, isNot(contains('tok-1')));
    expect(redactedJson, isNot(contains('123456')));

    expect(
      redactSensitive('https://user:pass@example.com/path'),
      'https://<redacted>@example.com/path',
    );

    const normal = 'https://example.com/list?page=2&keyword=hello';
    expect(redactSensitive(normal), normal);
  });

  test('logger redacts message and error and respects level filter', () {
    final sink = InMemoryLogSink();
    final logger = RedactingLogger(
      sink: sink,
      minLevel: LogLevel.info,
      clock: () => DateTime.utc(2027, 1, 2, 12),
    );

    logger.debug('test', 'debug-token=secret');
    logger.info('source', 'GET https://example.com/a?token=seg-1');
    logger.error(
      'player',
      'failed password=hunter2',
      error: 'Authorization: Bearer abc.def.ghi',
    );
    logger.warning('ui', 'password=topsecret');

    expect(sink.entries, hasLength(3));
    expect(sink.entries.first.level, LogLevel.info);
    expect(sink.entries[0].message, contains('token=<redacted>'));
    expect(sink.entries[0].message, isNot(contains('seg-1')));
    expect(sink.entries[1].level, LogLevel.error);
    expect(sink.entries[1].message, contains('password=<redacted>'));
    expect(sink.entries[1].message, isNot(contains('hunter2')));
    expect(sink.entries[1].message, contains('Authorization: <redacted>'));
    expect(sink.entries[1].message, isNot(contains('abc.def.ghi')));
    expect(sink.entries[2].message, contains('password=<redacted>'));
    expect(sink.entries[2].message, isNot(contains('topsecret')));
    expect(sink.entries.first.timestamp, DateTime.utc(2027, 1, 2, 12));
  });

  test('in-memory sink keeps only the newest entries', () {
    final sink = InMemoryLogSink(maxEntries: 3);
    final logger = RedactingLogger(sink: sink);
    for (var i = 0; i < 5; i++) {
      logger.info('tag', 'entry-$i');
    }
    expect(sink.entries, hasLength(3));
    expect(sink.entries.map((e) => e.message), ['entry-2', 'entry-3', 'entry-4']);
    sink.clear();
    expect(sink.entries, isEmpty);
  });
}
