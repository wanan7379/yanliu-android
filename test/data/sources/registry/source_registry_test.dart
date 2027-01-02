import 'dart:convert';
import 'dart:io';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/core/errors/source_issue.dart';
import 'package:yanting/data/sources/registry/asset_source_loader.dart';
import 'package:yanting/data/sources/registry/source_registry.dart';
import 'package:yanting/domain/entities/quality.dart';

import '../engine/test_support.dart';

class _FileAssetBundle extends AssetBundle {
  @override
  Future<ByteData> load(String key) async {
    final bytes = File(key).readAsBytesSync();
    return ByteData.sublistView(Uint8List.fromList(bytes));
  }

  @override
  Future<String> loadString(String key, {bool cache = true}) {
    return File(key).readAsString();
  }

  @override
  void evict(String key) {}
}

Map<String, dynamic> _config(String id, {List<String> kinds = const ['AUDIO']}) {
  return {
    'id': id,
    'displayName': 'Source $id',
    'kinds': kinds,
    'search': {
      'url': 'https://api.demo.test/search',
      'listPath': 'list',
      'fields': {'id': 'id', 'title': 'name'},
    },
  };
}

void main() {
  test('imports single and array documents and exports round-trip JSON', () {
    final registry = SourceRegistry();
    expect(registry.importJson(jsonEncode(_config('alpha'))).single.id, 'alpha');
    expect(
      registry
          .importJson(jsonEncode([_config('beta'), _config('gamma')]))
          .map((entry) => entry.id)
          .toList(),
      ['beta', 'gamma'],
    );
    expect(registry.length, 3);

    final exported = registry.exportJson();
    final reloaded = SourceRegistry()..importJson(exported);
    expect(reloaded.entries.map((entry) => entry.id).toList(), [
      'alpha',
      'beta',
      'gamma',
    ]);
    expect(reloaded.get('beta')?.config.displayName, 'Source beta');
  });

  test('rejects invalid JSON or config without partial import', () {
    final registry = SourceRegistry();
    expect(() => registry.importJson('{bad'), throwsA(isA<SourceIssue>()));
    expect(
      () => registry.importJson(jsonEncode([_config('ok'), {'id': ''}])),
      throwsA(isA<SourceIssue>()),
    );
    expect(registry.isEmpty, true);
  });

  test('priority, enabled, kind filter, fallback and removal', () {
    final registry = SourceRegistry()
      ..importJson(jsonEncode([
        _config('a', kinds: const ['AUDIO', 'VIDEO']),
        _config('b'),
        _config('c', kinds: const ['VIDEO']),
      ]));

    expect(registry.primary('AUDIO')?.id, 'a');
    expect(registry.nextFallback('AUDIO', 'a')?.id, 'b');
    expect(
      registry.sourcesFor('VIDEO').map((entry) => entry.id).toList(),
      ['a', 'c'],
    );

    registry.setPriority('b', 10);
    expect(registry.primary('AUDIO')?.id, 'b');
    expect(registry.nextFallback('AUDIO', 'b')?.id, 'a');

    registry.setEnabled('b', false);
    expect(registry.primary('AUDIO')?.id, 'a');
    expect(registry.sourcesFor('AUDIO', includeDisabled: true).length, 2);

    expect(registry.remove('a'), true);
    expect(registry.primary('AUDIO'), isNull);
    expect(registry.remove('missing'), false);
  });

  test('re-import preserves user settings and tracks health/cooldown', () {
    final registry = SourceRegistry()..importJson(jsonEncode(_config('a')));
    registry
      ..setPriority('a', 5)
      ..setEnabled('a', false)
      ..recordFailure('a', SourceIssue.network('timeout'),
          now: DateTime.utc(2027, 1, 2, 12));

    expect(registry.get('a')?.health.failures, 1);
    expect(registry.get('a')?.health.status, SourceHealthStatus.healthy);

    registry.importJson(jsonEncode(_config('a')));
    expect(registry.get('a')?.priority, 5);
    expect(registry.get('a')?.enabled, false);
    expect(registry.get('a')?.health.failures, 1);

    final now = DateTime.utc(2027, 1, 2, 12);
    registry
      ..recordFailure('a', SourceIssue.network('timeout'), now: now)
      ..recordFailure('a', SourceIssue.network('timeout'), now: now);
    expect(registry.get('a')?.health.status, SourceHealthStatus.cooling);
    expect(registry.sourcesFor('AUDIO', now: now), isEmpty);
    registry.setEnabled('a', true);
    expect(registry.sourcesFor('AUDIO', now: now), isEmpty);
    expect(registry.sourcesFor('AUDIO', includeCooling: true, now: now).length, 1);
    expect(
      registry.sourcesFor('AUDIO', now: now.add(const Duration(seconds: 16))).length,
      1,
    );

    registry.recordFailure(
      'a',
      SourceIssue.rateLimited('429', statusCode: 429),
      now: now,
    );
    expect(
      registry.get('a')?.health.cooldownUntil,
      now.add(SourceRegistry.riskCooldown),
    );

    registry.recordSuccess('a');
    expect(registry.get('a')?.health.status, SourceHealthStatus.healthy);
    expect(registry.get('a')?.health.failures, 0);
    expect(registry.get('a')?.health.lastIssue, isNull);
  });

  test('bundled kuwo source loads via AssetBundle and passes offline fixture',
      () async {
    const assetPath = 'assets/sources/kuwo.json';
    final registry = SourceRegistry();
    final loaded = await AssetSourceLoader(
      bundle: _FileAssetBundle(),
      paths: [assetPath],
    ).loadInto(registry);

    expect(loaded.single.id, 'kuwo');
    expect(registry.primary('AUDIO')?.config.displayName, '酷我');
    expect(
      registry.primary('AUDIO')?.config.qualities,
      contains(Quality.lossless),
    );

    final transport = FakeTransport((request) async {
      if (request.uri.host.contains('bd-api.kuwo.cn')) {
        return fakeResponse(
          200,
          body: jsonEncode({
            'data': {
              'resultList': [
                {
                  'id': 12345,
                  'name': '晴空',
                  'artist': '测试歌手',
                  'album': '测试专辑',
                  'albumPic': 'https://img.test/cover.jpg',
                  'duration': 200,
                },
              ],
            },
          }),
        );
      }
      if (request.uri.host.contains('mobi.kuwo.cn')) {
        return fakeResponse(
          200,
          body: jsonEncode({'data': {'url': 'https://cdn.test/audio.flac'}}),
        );
      }
      return fakeResponse(404, body: 'not found');
    });

    final source = buildSource(registry.get('kuwo')!.document, transport: transport);
    final songs = await source.search('晴空');
    expect(songs.length, 1);
    expect(songs.first.id, '12345');
    expect(songs.first.title, '晴空');
    expect(songs.first.durationMs, 200000);

    final stream = await source.resolveStream(
      songs.first,
      preferredQuality: Quality.lossless,
    );
    expect(stream, isNotNull);
    expect(stream!.url, 'https://cdn.test/audio.flac');
    expect(stream.quality, Quality.lossless);
    expect(stream.format, 'flac');
    expect(
      transport.requests.any((request) =>
          request.uri.queryParameters['br'] == '2000kflac' &&
          request.uri.queryParameters['rid'] == '12345'),
      true,
    );
  });
}
