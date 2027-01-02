import 'dart:convert';

import 'package:crypto/crypto.dart';

import '../../../core/errors/source_issue.dart';
import '../../../core/network/gateway_types.dart';
import '../../../core/network/request_gateway.dart';
import 'source_config.dart';
import 'template.dart';

class SignResult {
  const SignResult({required this.params, this.rawQuery});

  final Map<String, String> params;
  final String? rawQuery;
}

class WbiKeys {
  const WbiKeys({required this.imgKey, required this.subKey});

  final String imgKey;
  final String subKey;
}

abstract interface class WbiKeyProvider {
  Future<WbiKeys> keysFor({required RequestGateway gateway, required String sourceId});
}

class NavWbiKeyProvider implements WbiKeyProvider {
  final Map<String, WbiKeys> _cache = {};

  @override
  Future<WbiKeys> keysFor({
    required RequestGateway gateway,
    required String sourceId,
  }) async {
    final cached = _cache[sourceId];
    if (cached != null) {
      return cached;
    }
    final response = await gateway.send(
      GatewayRequest(
        url: 'https://api.bilibili.com/x/web-interface/nav',
        sourceId: sourceId,
      ),
    );
    try {
      final decoded = jsonDecode(response.body);
      if (decoded is Map<String, dynamic>) {
        final data = decoded['data'];
        if (data is Map<String, dynamic>) {
          final wbiImg = data['wbi_img'];
          if (wbiImg is Map<String, dynamic>) {
            final imgKey = _extractKey(wbiImg['img_url']);
            final subKey = _extractKey(wbiImg['sub_url']);
            if (imgKey.isNotEmpty && subKey.isNotEmpty) {
              final keys = WbiKeys(imgKey: imgKey, subKey: subKey);
              _cache[sourceId] = keys;
              return keys;
            }
          }
        }
      }
    } catch (error) {
      throw SourceIssue.parse(
        'wbi 密钥响应解析失败：$error',
        sourceId: sourceId,
        cause: error,
      );
    }
    throw SourceIssue.parse('wbi 密钥响应缺少 wbi_img', sourceId: sourceId);
  }

  static String _extractKey(Object? url) {
    if (url is! String || url.isEmpty) {
      return '';
    }
    final path = Uri.tryParse(url)?.path ?? url;
    final name = path.split('/').last;
    final dot = name.lastIndexOf('.');
    return dot > 0 ? name.substring(0, dot) : name;
  }
}

abstract final class Signs {
  static const String _wbiMixTable =
      '46,47,18,2,53,8,23,32,15,50,10,31,58,3,45,35,'
      '27,43,5,49,33,9,42,19,29,28,14,39,12,38,41,13,'
      '37,48,7,16,24,55,40,61,26,17,0,1,60,51,30,4,'
      '22,25,54,21,56,59,6,63,57,62,11,36,20,34,44,52';

  static Future<SignResult> apply({
    required SignSpec spec,
    required Map<String, String> params,
    required String path,
    required String sourceId,
    required Map<String, String> variables,
    RequestGateway? gateway,
    WbiKeyProvider? wbiKeyProvider,
    DateTime? now,
  }) async {
    final filled = <String, String>{...params};
    for (final entry in spec.add.entries) {
      filled[entry.key] = fillTemplate(entry.value, variables, sourceId: sourceId);
    }

    if (spec.kind == 'wbi') {
      final provider = wbiKeyProvider ?? NavWbiKeyProvider();
      if (gateway == null) {
        throw SourceIssue.unsupported('wbi 签名需要网络网关', sourceId: sourceId);
      }
      final keys = await provider.keysFor(gateway: gateway, sourceId: sourceId);
      final mixinKey = WbiSigner.mixinKeyFor(keys.imgKey, keys.subKey);
      final wts = (now ?? DateTime.now()).millisecondsSinceEpoch ~/ 1000;
      final query = WbiSigner.buildQuery(
        params: filled,
        mixinKey: mixinKey,
        wts: wts,
      );
      return SignResult(params: const {}, rawQuery: query);
    }

    final digest = digestFor(spec, filled, path);
    filled[spec.param] = digest;
    return SignResult(params: filled);
  }

  static String digestFor(
    SignSpec spec,
    Map<String, String> params,
    String path,
  ) {
    final ordered = params.entries.map((entry) => '${entry.key}=${entry.value}').join('&');
    final sortedKeys = params.keys.toList()..sort();
    final sorted = sortedKeys.map((key) => '$key=${params[key] ?? ''}').join('&');
    final preppedOrdered = _prep(ordered, spec);
    final preppedSorted = _prep(sorted, spec);
    var input = spec.input
        .replaceAll(r'${params}', preppedOrdered)
        .replaceAll(r'${paramsSorted}', preppedSorted)
        .replaceAll(r'${path}', path);
    input = spec.saltFirst ? '${spec.salt}$input' : '$input${spec.salt}';
    final digest = _digest(spec.algo, input);
    return spec.upper ? digest.toUpperCase() : digest;
  }

  static String selfTestDigest({
    required SignSpec spec,
    required SignSelfTest selfTest,
  }) {
    return digestFor(spec, selfTest.params, selfTest.path);
  }

  static String _prep(String input, SignSpec spec) {
    var result = input;
    if (spec.strip == 'alnum') {
      result = result.replaceAll(RegExp(r'[^A-Za-z0-9]'), '');
    }
    if (spec.charSort) {
      final chars = result.split('')..sort();
      result = chars.join();
    }
    return result;
  }

  static String _digest(String algo, String input) {
    final bytes = utf8.encode(input);
    switch (algo) {
      case 'md5':
        return md5.convert(bytes).toString();
      case 'sha1':
        return sha1.convert(bytes).toString();
      case 'sha256':
        return sha256.convert(bytes).toString();
      default:
        throw SourceIssue.parse('不支持的签名算法：$algo');
    }
  }
}

abstract final class WbiSigner {
  static String mixinKeyFor(String imgKey, String subKey) {
    final combined = '$imgKey$subKey';
    final indexes = Signs._wbiMixTable.split(',').map(int.parse).toList();
    final buffer = StringBuffer();
    for (final index in indexes) {
      if (index < combined.length) {
        buffer.write(combined[index]);
      }
    }
    final result = buffer.toString();
    return result.length > 32 ? result.substring(0, 32) : result;
  }

  static String buildQuery({
    required Map<String, String> params,
    required String mixinKey,
    required int wts,
  }) {
    final all = <String, String>{...params, 'wts': '$wts'};
    final keys = all.keys.toList()..sort();
    final pairs = <String>[];
    for (final key in keys) {
      final value = _filterValue(all[key] ?? '');
      pairs.add('${Uri.encodeComponent(key)}=${Uri.encodeComponent(value)}');
    }
    final query = pairs.join('&');
    final wRid = md5.convert(utf8.encode('$query$mixinKey')).toString();
    return '$query&w_rid=$wRid';
  }

  static String _filterValue(String value) {
    return value.replaceAll(RegExp(r"[!'()*]"), '');
  }
}
