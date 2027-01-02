import 'package:flutter/services.dart' show AssetBundle, rootBundle;

import '../../../core/errors/source_issue.dart';
import 'source_registry.dart';

/// 随应用打包的内置源配置清单。
const List<String> bundledSourceAssets = <String>[
  'assets/sources/kuwo.json',
];

/// 从 Flutter AssetBundle 装载内置源到注册表；可注入 AssetBundle 便于测试。
class AssetSourceLoader {
  const AssetSourceLoader({
    this.bundle,
    this.paths = bundledSourceAssets,
  });

  final AssetBundle? bundle;
  final List<String> paths;

  Future<List<SourceEntry>> loadInto(SourceRegistry registry) async {
    final effectiveBundle = bundle ?? rootBundle;
    final loaded = <SourceEntry>[];
    for (final path in paths) {
      final String text;
      try {
        text = await effectiveBundle.loadString(path);
      } catch (error) {
        throw SourceIssue.parse(
          '内置源资源加载失败：$path',
          cause: error,
        );
      }
      loaded.addAll(registry.importJson(text));
    }
    return loaded;
  }
}
