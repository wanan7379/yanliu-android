import 'package:flutter/material.dart';

import '../../../core/widgets/placeholder_page.dart';

class MinePage extends StatelessWidget {
  const MinePage({super.key});

  @override
  Widget build(BuildContext context) {
    return const PlaceholderPage(
      title: '我的',
      description: '我的页 · 收藏、历史、缓存与设置入口（迁移中）',
    );
  }
}
