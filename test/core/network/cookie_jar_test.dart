import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/core/network/cookie_jar.dart';

void main() {
  test('cookie jar parses attributes and isolates sources', () {
    var now = DateTime.utc(2027, 1, 1, 12);
    final jar = SourceCookieJar(clock: () => now);
    final loginUri = Uri.parse('https://api.example.com/v1/login');

    jar.storeFromResponse('source-a', loginUri, [
      'sid=abc123; Path=/; HttpOnly; Secure',
      'lang=zh; Path=/api',
      'theme=dark; Domain=.example.com; Path=/',
    ]);

    expect(
      jar.cookieHeaderFor('source-a', Uri.parse('https://api.example.com/api/song')),
      'lang=zh; sid=abc123; theme=dark',
    );
    expect(jar.cookieHeaderFor('source-b', loginUri), isNull);
    expect(
      jar.cookieHeaderFor('source-a', Uri.parse('https://other.example.com/api/song')),
      'theme=dark',
    );
    expect(
      jar.cookieHeaderFor('source-a', Uri.parse('http://api.example.com/api/song')),
      'lang=zh; theme=dark',
    );
    expect(
      jar.cookieHeaderFor('source-a', Uri.parse('https://api.example.com/other')),
      'sid=abc123; theme=dark',
    );

    jar.storeFromResponse('source-a', loginUri, ['sid=; Path=/; Max-Age=0']);
    expect(
      jar.cookieHeaderFor('source-a', Uri.parse('https://api.example.com/api/song')),
      'lang=zh; theme=dark',
    );

    jar.storeFromResponse('source-a', loginUri, ['expires=1; Max-Age=5; Path=/']);
    now = now.add(const Duration(seconds: 6));
    expect(
      jar.cookieHeaderFor('source-a', Uri.parse('https://api.example.com/api/song')),
      'lang=zh; theme=dark',
    );

    jar.clear('source-a');
    expect(jar.cookieHeaderFor('source-a', loginUri), isNull);
  });

  test('cookie jar rejects cross-domain set-cookie and supports manual import', () {
    final jar = SourceCookieJar(clock: () => DateTime.utc(2027, 1, 1));
    jar.storeFromResponse('source-a', Uri.parse('https://api.example.com/'), [
      'bad=1; Domain=evil.com; Path=/',
    ]);
    expect(jar.cookiesFor('source-a'), isEmpty);

    jar.putCookies('source-a', const [
      StoredCookie(name: 'manual', value: '1', domain: 'api.example.com'),
    ]);
    expect(
      jar.cookieHeaderFor('source-a', Uri.parse('https://api.example.com/x')),
      'manual=1',
    );
  });
}
