class JsonPath {
  const JsonPath._();

  static Object? resolve(Object? root, String path) {
    final steps = _parse(path);
    Object? current = root;
    for (final step in steps) {
      if (current == null) {
        return null;
      }
      if (step is _KeyStep) {
        current = _applyKey(current, step.key);
      } else if (step is _IndexStep) {
        final list = _asList(current);
        final index = step.index;
        if (list == null || index == null || index < 0 || index >= list.length) {
          return null;
        }
        current = list[index];
      } else if (step is _StarStep) {
        final list = _asList(current);
        current = list == null ? null : List<Object?>.of(list);
      }
    }
    return current;
  }

  static Object? _applyKey(Object? current, String key) {
    if (current is Map<String, dynamic>) {
      return current[key];
    }
    final list = _asList(current);
    if (list != null) {
      final collected = <Object?>[];
      for (final item in list) {
        if (item is Map<String, dynamic>) {
          final value = item[key];
          if (value != null) {
            collected.add(value);
          }
        }
      }
      return collected;
    }
    return null;
  }

  static List<Object?>? _asList(Object? value) {
    if (value is List<Object?>) {
      return value;
    }
    return null;
  }

  static List<_Step> _parse(String path) {
    final steps = <_Step>[];
    final buffer = StringBuffer();
    var index = 0;

    void flushKey() {
      if (buffer.isNotEmpty) {
        steps.add(_KeyStep(buffer.toString()));
        buffer.clear();
      }
    }

    while (index < path.length) {
      final char = path[index];
      if (char == '.') {
        flushKey();
        index++;
      } else if (char == '[') {
        flushKey();
        final end = path.indexOf(']', index);
        if (end < 0) {
          buffer.write(path.substring(index));
          break;
        }
        final inner = path.substring(index + 1, end);
        if (inner == '*') {
          steps.add(const _StarStep());
        } else {
          steps.add(_IndexStep(int.tryParse(inner)));
        }
        index = end + 1;
        if (index < path.length && path[index] == '.') {
          index++;
        }
      } else {
        buffer.write(char);
        index++;
      }
    }
    flushKey();
    return steps;
  }
}

sealed class _Step {
  const _Step();
}

class _KeyStep extends _Step {
  const _KeyStep(this.key);

  final String key;
}

class _IndexStep extends _Step {
  const _IndexStep(this.index);

  final int? index;
}

class _StarStep extends _Step {
  const _StarStep();
}
