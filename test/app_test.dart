import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:yanting/app/app.dart';

void main() {
  testWidgets('底部五栏导航可切换', (tester) async {
    await tester.pumpWidget(const ProviderScope(child: YantingApp()));
    await tester.pumpAndSettle();

    expect(find.byType(NavigationBar), findsOneWidget);
    expect(find.text('发现页 · 聚合推荐与分类入口（迁移中）'), findsOneWidget);

    await tester.tap(find.text('音乐'));
    await tester.pumpAndSettle();
    expect(find.text('音乐页 · 搜索、专辑、歌单与本地音乐入口（迁移中）'), findsOneWidget);

    await tester.tap(find.text('直播'));
    await tester.pumpAndSettle();
    expect(find.text('直播页 · 多平台直播聚合（迁移中）'), findsOneWidget);
  });
}
