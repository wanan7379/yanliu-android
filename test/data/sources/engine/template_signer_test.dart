import 'dart:convert';
import 'dart:math';

import 'package:crypto/crypto.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/core/errors/source_issue.dart';
import 'package:yanting/core/network/cookie_jar.dart';
import 'package:yanting/core/network/gateway_clock.dart';
import 'package:yanting/core/network/request_gateway.dart';
import 'package:yanting/data/sources/engine/signer.dart';
import 'package:yanting/data/sources/engine/source_config.dart';
import 'package:yanting/data/sources/engine/template.dart';
import 'package:yanting/domain/entities/song.dart';

import 'test_support.dart';

class _CountingClock implements GatewayClock {
  _CountingClock(this._now);

  DateTime _now;
  int nowCalls = 0;
  final List<Duration> sleeps = [];

  @override
  DateTime now() {
    nowCalls++;
    return _now;
  }

  @override
  Future<void> sleep(Duration duration) async {
    sleeps.add(duration);
    _now = _now.add(duration);
  }

  void advance(Duration duration) {
    _now = _now.add(duration);
  }
}

class _SequenceRandom implements Random {
  _SequenceRandom(this.values);

  final List<int> values;
  int index = 0;

  @override
  int nextInt(int max) {
    final value = values[index % values.length];
    index++;
    return value % max;
  }

  @override
  bool nextBool() => throw UnimplementedError();

  @override
  double nextDouble() => throw UnimplementedError();
}

class _FakeWbiKeyProvider implements WbiKeyProvider {
  _FakeWbiKeyProvider(this.keys);

  final WbiKeys keys;
  int calls = 0;

  @override
  Future<WbiKeys> keysFor({
    required RequestGateway gateway,
    required String sourceId,
  }) async {
    calls++;
    return keys;
  }
}

Matcher _sourceIssue(IssueKind kind, [String? messageContains]) {
  final matcher = isA<SourceIssue>().having((issue) => issue.kind, 'kind', kind);
  if (messageContains == null) {
    return matcher;
  }
  return matcher.having((issue) => issue.message, 'message', contains(messageContains));
}

SourceConfig _config(Map<String, Object?> extra) {
  return parseConfig({
    'id': 'demo',
    'search': {
      'url': 'https://api.demo.test/search',
      'listPath': 'list',
      'fields': {'id': 'id', 'title': 'name'},
    },
    ...extra,
  });
}

void main() {
  group('fillTemplate', () {
    test('无占位符原样返回', () {
      expect(fillTemplate('https://x.test/a', const {}), 'https://x.test/a');
    });

    test('变量替换与 path/q 修饰符', () {
      const vars = {'keyword': 'a b/c&d', 'page': '2'};
      expect(fillTemplate(r'${keyword}', vars), 'a b/c&d');
      expect(fillTemplate(r'${keyword:path}', vars), 'a%20b%2Fc%26d');
      expect(
        fillTemplate(r'${keyword:q}', vars),
        'a+b%2Fc%26d',
      );
      expect(
        fillTemplate(r'https://x.test/search?q=${keyword:q}&p=${page}', vars),
        'https://x.test/search?q=a+b%2Fc%26d&p=2',
      );
      expect(fillTemplate(r'$keyword ${page}', vars), r'$keyword 2');
    });

    test('未知变量与未知修饰符抛 parse', () {
      expect(
        () => fillTemplate(r'${missing}', const {}, sourceId: 'demo'),
        throwsA(
          _sourceIssue(
            IssueKind.parse,
            r'demo 的配置引用了没定义的变量 ${missing}',
          ),
        ),
      );
      expect(
        () => fillTemplate(r'${keyword:upper}', const {'keyword': 'a'}),
        throwsA(_sourceIssue(IssueKind.parse, '未知模板修饰符')),
      );
      expect(
        () => fillTemplate(r'${keyword:upper}', const {'keyword': 'a'}, sourceId: 'demo'),
        throwsA(_sourceIssue(IssueKind.parse, 'demo 的配置使用了未知模板修饰符')),
      );
    });

    test('fillTemplatedMap 保持键并逐个填充', () {
      final result = fillTemplatedMap(
        {'a': r'${x}', 'b': 'plain'},
        const {'x': '1'},
      );
      expect(result, {'a': '1', 'b': 'plain'});
    });
  });

  group('SourceVariables 基础变量', () {
    test('searchVariables 字段、时区无关时间与每次调用取一次时钟', () {
      final clock = _CountingClock(DateTime.utc(2027, 1, 2, 12, 0, 0));
      final variables = SourceVariables(
        config: _config(const {}),
        clock: clock.now,
        uuidGenerator: () => 'unused',
      );

      final vars = variables.searchVariables(keyword: '周 杰伦', page: 2, size: 15);
      expect(clock.nowCalls, 1);
      final ms = clock.now().millisecondsSinceEpoch;
      final seconds = ms ~/ 1000;
      expect(vars['keyword'], '周 杰伦');
      expect(vars['page'], '2');
      expect(vars['page1'], '3');
      expect(vars['offset'], '30');
      expect(vars['size'], '15');
      expect(vars['ms'], '$ms');
      expect(vars['now'], '$seconds');
      expect(vars['nowSec'], '$seconds');
      expect(clock.nowCalls, 2);

      clock.advance(const Duration(seconds: 1));
      final next = variables.searchVariables(keyword: 'x', page: 0, size: 20);
      expect(next['page'], '0');
      expect(next['page1'], '1');
      expect(next['offset'], '0');
      expect(next['size'], '20');
      expect(next['ms'], '${ms + 1000}');
      expect(next['nowSec'], '${seconds + 1}');

      final overridden = variables.searchVariables(
        keyword: 'x',
        page: 0,
        size: 20,
        extra: const {'keyword': '覆盖'},
      );
      expect(overridden['keyword'], '覆盖');
    });

    test('bootVariables 包含时间变量并合并 extra', () {
      final clock = _CountingClock(DateTime.utc(2027, 1, 2, 12, 0, 0));
      final variables = SourceVariables(
        config: _config(const {}),
        clock: clock.now,
      );
      final vars = variables.bootVariables(extra: const {'token': 'T'});
      expect(vars['token'], 'T');
      expect(vars['nowSec'], '${clock.now().millisecondsSinceEpoch ~/ 1000}');
    });

    test('songVariables 与单层 extra.*', () {
      final clock = _CountingClock(DateTime.utc(2027, 1, 2, 12, 0, 0));
      final variables = SourceVariables(
        config: _config(const {}),
        clock: clock.now,
      );
      const song = Song(
        id: 's1',
        sourceId: 'demo',
        title: '晴天',
        artist: '周杰伦',
        album: '叶惠美',
        durationMs: 123456,
        extra: '{"hash":"h1","sq":"","num":7,"flag":true,"nested":{"a":1},"list":[1,2],"nil":null}',
      );
      final vars = variables.songVariables(song);
      expect(clock.nowCalls, 1);
      expect(vars['songId'], 's1');
      expect(vars['title'], '晴天');
      expect(vars['artist'], '周杰伦');
      expect(vars['durationMs'], '123456');
      expect(vars['extra'], song.extra);
      expect(vars['extra.hash'], 'h1');
      expect(vars['extra.sq'], '');
      expect(vars['extra.num'], '7');
      expect(vars['extra.flag'], 'true');
      expect(vars['ms'], '${clock.now().millisecondsSinceEpoch}');
      expect(vars.containsKey('extra.nested'), isFalse);
      expect(vars.containsKey('extra.nested.a'), isFalse);
      expect(vars.containsKey('extra.list'), isFalse);
      expect(vars.containsKey('extra.nil'), isFalse);

      const plainSong = Song(
        id: 's2',
        sourceId: 'demo',
        title: 't',
        extra: 'plain',
      );
      final plainVars = variables.songVariables(plainSong);
      expect(plainVars['extra'], 'plain');
      expect(plainVars.containsKey('extra.hash'), isFalse);
    });

    test('vars 支持 uuid/md5uuid/rand/字面量且 uuid 恒定', () {
      final uuidValues = ['uuid-A', 'uuid-B', 'uuid-C'];
      var generatorCalls = 0;
      final variables = SourceVariables(
        config: _config({
          'vars': {
            'u': 'uuid',
            'm': 'md5uuid',
            'r': 'rand:10-13',
            'same': 'rand:5-5',
            'bad': 'rand:foo',
            'lit': 'hello',
          },
        }),
        random: _SequenceRandom([2, 0, 1]),
        uuidGenerator: () {
          final value = uuidValues[generatorCalls % uuidValues.length];
          generatorCalls++;
          return value;
        },
      );

      final first = variables.searchVariables(keyword: 'k', page: 0, size: 20);
      expect(first['u'], 'uuid-A');
      expect(first['m'], md5.convert(utf8.encode('uuid-B')).toString());
      expect(first['r'], '12');
      expect(first['same'], '5');
      expect(first['bad'], 'rand:foo');
      expect(first['lit'], 'hello');
      expect(generatorCalls, 2);

      final second = variables.searchVariables(keyword: 'k', page: 0, size: 20);
      expect(second['u'], 'uuid-A');
      expect(second['m'], first['m']);
      expect(second['r'], '10');
      expect(generatorCalls, 2);
    });

    test('cookieVars 正则、trimStart、default、无 pattern 与登录态即时生效', () {
      final jar = SourceCookieJar();
      jar.putCookies('demo', const [
        StoredCookie(name: 'sid', value: 'abc123', domain: 'demo.test'),
        StoredCookie(name: 'csrf', value: 'xTOKEN', domain: 'demo.test'),
      ]);
      final variables = SourceVariables(
        config: _config({
          'cookieVars': {
            'csrf': {
              'domain': 'demo.test',
              'pattern': 'csrf=([^;]+)',
              'group': 1,
              'trimStart': 'x',
              'default': 'fallback',
            },
            'raw': {'domain': 'demo.test'},
            'miss': {
              'domain': 'demo.test',
              'pattern': 'nope=([^;]+)',
              'default': 'fb',
            },
            'other': {
              'domain': 'other.test',
              'pattern': 'csrf=([^;]+)',
              'default': 'none',
            },
          },
        }),
        cookieJar: jar,
      );

      final first = variables.searchVariables(keyword: 'k', page: 0, size: 20);
      expect(first['csrf'], 'TOKEN');
      expect(first['raw'], contains('sid=abc123'));
      expect(first['raw'], contains('csrf=xTOKEN'));
      expect(first['miss'], 'fb');
      expect(first['other'], 'none');

      jar.putCookies('demo', const [
        StoredCookie(name: 'csrf', value: 'z9', domain: 'demo.test'),
      ]);
      final updated = variables.searchVariables(keyword: 'k', page: 0, size: 20);
      expect(updated['csrf'], 'z9');

      jar.clear('demo');
      final cleared = variables.searchVariables(keyword: 'k', page: 0, size: 20);
      expect(cleared['csrf'], 'fallback');
      expect(cleared['raw'], '');
      expect(cleared['miss'], 'fb');
    });
  });

  group('Signs.digestFor 向量与模板', () {
    test('md5 文档向量', () {
      const spec = SignSpec(
        algo: 'md5',
        salt: '0b50b02fd0d73a9c4c8c3a781c30845f',
      );
      final digest = Signs.digestFor(
        spec,
        const {
          'word': '青花瓷',
          'type': '1',
          'pageNo': '1',
          'pageSize': '12',
          'appid': '16073360',
          'timestamp': '1700000000',
        },
        '/v1/search',
      );
      expect(digest, '996aede81097db9ed0d2542f571e608d');
    });

    test('sha1 向量（strip alnum + charSort + saltFirst + path）', () {
      const spec = SignSpec(
        algo: 'sha1',
        input: r'${params}${path}',
        salt: 'kuwotest',
        saltFirst: true,
        strip: 'alnum',
        charSort: true,
      );
      final digest = Signs.digestFor(
        spec,
        const {'a': 'x-y', 'b': '2'},
        '/api/play/music/v2/checkRight',
      );
      expect(digest, 'de576d3b9e0510fa2634b3041a2ff49756bcbca3');
    });

    test('sha256 向量与大写', () {
      const spec = SignSpec(
        algo: 'sha256',
        input: r'${params}${path}',
        salt: 'kuwotest',
        saltFirst: true,
        strip: 'alnum',
        charSort: true,
        upper: true,
      );
      final digest = Signs.digestFor(
        spec,
        const {'a': 'x-y', 'b': '2'},
        '/api/play/music/v2/checkRight',
      );
      expect(digest, 'FBF9937CCBC1FCF7149D096A6EA6DD4618004C7D8451F0AC45936AA6785F8D04');
    });

    test('params 保持顺序与 paramsSorted 排序的差异', () {
      const orderedSpec = SignSpec(algo: 'md5', input: r'${params}');
      const sortedSpec = SignSpec(algo: 'md5', input: r'${paramsSorted}');
      const params = {'b': '2', 'a': '1'};
      expect(
        Signs.digestFor(orderedSpec, params, '/'),
        md5.convert(utf8.encode('b=2&a=1')).toString(),
      );
      expect(
        Signs.digestFor(sortedSpec, params, '/'),
        md5.convert(utf8.encode('a=1&b=2')).toString(),
      );
    });

    test('path 模板与 salt 前后位置', () {
      const pathSpec = SignSpec(algo: 'md5', input: r'${path}');
      expect(
        Signs.digestFor(pathSpec, const {}, '/x/y'),
        md5.convert(utf8.encode('/x/y')).toString(),
      );

      const appendSalt = SignSpec(algo: 'md5', input: r'${params}', salt: 's');
      expect(
        Signs.digestFor(appendSalt, const {'a': '1'}, '/'),
        md5.convert(utf8.encode('a=1s')).toString(),
      );

      const prependSalt = SignSpec(
        algo: 'md5',
        input: r'${params}',
        salt: 's',
        saltFirst: true,
      );
      expect(
        Signs.digestFor(prependSalt, const {'a': '1'}, '/'),
        md5.convert(utf8.encode('sa=1')).toString(),
      );
    });
  });

  group('Signs.apply 与 WBI', () {
    test('md5 签名：add 参与摘要、param 在摘要之后加入', () async {
      const spec = SignSpec(
        algo: 'md5',
        param: 'sign',
        salt: 's',
        add: {'ts': r'${nowSec}'},
      );
      final result = await Signs.apply(
        spec: spec,
        params: const {'a': '1', 'b': '2'},
        path: '/api',
        sourceId: 'demo',
        variables: const {'nowSec': '1700000000'},
      );
      final expected = md5
          .convert(utf8.encode('a=1&b=2&ts=1700000000s'))
          .toString();
      expect(result.params, {
        'a': '1',
        'b': '2',
        'ts': '1700000000',
        'sign': expected,
      });
      expect(result.rawQuery, isNull);
    });

    test('wbi 签名生成 rawQuery 并过滤敏感字符', () async {
      final transport = FakeTransport((request) async {
        throw StateError('wbi 密钥由 fake provider 提供，不应发请求');
      });
      final gateway = testGateway(transport);
      final provider = _FakeWbiKeyProvider(
        const WbiKeys(
          imgKey: '7cd084941338484aae1ad9425b84077c',
          subKey: '4932caff0ff746eab6f01bf08b70ac45',
        ),
      );
      final result = await Signs.apply(
        spec: const SignSpec(kind: 'wbi'),
        params: const {'a': '1', 'foo': "bar!'()* baz"},
        path: '/wbi',
        sourceId: 'demo',
        variables: const {},
        gateway: gateway,
        wbiKeyProvider: provider,
        now: DateTime.utc(2023, 11, 14, 22, 13, 20),
      );
      expect(
        result.rawQuery,
        'a=1&foo=bar%20baz&wts=1700000000&w_rid=0d6cbbd606d3c4ad6323ba0f65dc5f0f',
      );
      expect(result.params, isEmpty);
      expect(provider.calls, 1);
      expect(transport.requests, isEmpty);
    });

    test('wbi 的 add 模板同样生效', () async {
      final gateway = testGateway(
        FakeTransport((request) async => fakeResponse(200)),
      );
      final provider = _FakeWbiKeyProvider(
        const WbiKeys(
          imgKey: '7cd084941338484aae1ad9425b84077c',
          subKey: '4932caff0ff746eab6f01bf08b70ac45',
        ),
      );
      final result = await Signs.apply(
        spec: const SignSpec(kind: 'wbi', add: {'foo': r'${keyword}'}),
        params: const {'a': '1'},
        path: '/wbi',
        sourceId: 'demo',
        variables: const {'keyword': "bar!'()* baz"},
        gateway: gateway,
        wbiKeyProvider: provider,
        now: DateTime.utc(2023, 11, 14, 22, 13, 20),
      );
      expect(
        result.rawQuery,
        'a=1&foo=bar%20baz&wts=1700000000&w_rid=0d6cbbd606d3c4ad6323ba0f65dc5f0f',
      );
    });

    test('wbi 缺少网关报 unsupported', () async {
      final provider = _FakeWbiKeyProvider(
        const WbiKeys(imgKey: 'a', subKey: 'b'),
      );
      await expectLater(
        Signs.apply(
          spec: const SignSpec(kind: 'wbi'),
          params: const {},
          path: '/',
          sourceId: 'demo',
          variables: const {},
          wbiKeyProvider: provider,
        ),
        throwsA(_sourceIssue(IssueKind.unsupported, 'wbi 签名需要网络网关')),
      );
    });

    test('WbiSigner.mixinKeyFor 与 buildQuery 向量', () {
      final mixin = WbiSigner.mixinKeyFor(
        '7cd084941338484aae1ad9425b84077c',
        '4932caff0ff746eab6f01bf08b70ac45',
      );
      expect(mixin, 'ea1db124af3c7062474693fa704f4ff8');
      final query = WbiSigner.buildQuery(
        params: const {'foo': "bar!'()* baz", 'a': '1', 'wts': '1'},
        mixinKey: mixin,
        wts: 1700000000,
      );
      expect(
        query,
        'a=1&foo=bar%20baz&wts=1700000000&w_rid=0d6cbbd606d3c4ad6323ba0f65dc5f0f',
      );
    });
  });

  group('NavWbiKeyProvider', () {
    test('从 nav 响应提取并缓存 key', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: '{"data":{"wbi_img":{'
              '"img_url":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png",'
              '"sub_url":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"'
              '}}}',
        );
      });
      final gateway = testGateway(transport);
      final provider = NavWbiKeyProvider();

      final keys = await provider.keysFor(gateway: gateway, sourceId: 'demo');
      expect(keys.imgKey, '7cd084941338484aae1ad9425b84077c');
      expect(keys.subKey, '4932caff0ff746eab6f01bf08b70ac45');
      expect(transport.requests, hasLength(1));
      expect(
        transport.requests.single.uri.toString(),
        'https://api.bilibili.com/x/web-interface/nav',
      );

      final cached = await provider.keysFor(gateway: gateway, sourceId: 'demo');
      expect(cached.imgKey, keys.imgKey);
      expect(cached.subKey, keys.subKey);
      expect(transport.requests, hasLength(1));
    });

    test('无扩展名 key 提取与解析失败报错', () async {
      final transport = FakeTransport((request) async {
        return fakeResponse(
          200,
          body: '{"data":{"wbi_img":{"img_url":"https://x.test/abc","sub_url":"https://x.test/def.png"}}}',
        );
      });
      final gateway = testGateway(transport);
      final keys = await NavWbiKeyProvider()
          .keysFor(gateway: gateway, sourceId: 'demo');
      expect(keys.imgKey, 'abc');
      expect(keys.subKey, 'def');

      final missingTransport = FakeTransport(
        (request) async => fakeResponse(200, body: '{"data":{}}'),
      );
      final missingGateway = testGateway(missingTransport);
      await expectLater(
        NavWbiKeyProvider().keysFor(gateway: missingGateway, sourceId: 'demo'),
        throwsA(_sourceIssue(IssueKind.parse, '缺少 wbi_img')),
      );

      final badTransport = FakeTransport(
        (request) async => fakeResponse(200, body: 'not json'),
      );
      final badGateway = testGateway(badTransport);
      await expectLater(
        NavWbiKeyProvider().keysFor(gateway: badGateway, sourceId: 'demo'),
        throwsA(_sourceIssue(IssueKind.parse, 'wbi 密钥响应解析失败')),
      );
    });
  });
}
