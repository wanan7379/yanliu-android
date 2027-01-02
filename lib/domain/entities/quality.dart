enum Quality {
  standard('STANDARD', 1),
  high('HIGH', 2),
  exhigh('EXHIGH', 3),
  dolby('DOLBY', 4),
  lossless('LOSSLESS', 5),
  hires('HIRES', 6),
  jymaster('JYMASTER', 7);

  const Quality(this.wireName, this.rank);

  final String wireName;
  final int rank;

  static Quality? tryParse(String? value) {
    if (value == null) {
      return null;
    }
    final normalized = value.trim().toUpperCase();
    for (final quality in Quality.values) {
      if (quality.wireName == normalized) {
        return quality;
      }
    }
    return null;
  }

  static Quality parseOrDefault(String? value, Quality fallback) {
    return tryParse(value) ?? fallback;
  }

  static const List<Quality> defaultDeclared = [
    standard,
    high,
    exhigh,
    lossless,
    hires,
    jymaster,
  ];
}
