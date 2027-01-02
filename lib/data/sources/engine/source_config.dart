import '../../../domain/entities/quality.dart';

class FieldRule {
  const FieldRule({
    this.path,
    this.group,
    this.selector,
    this.attr,
    this.pattern,
    this.join,
    this.prefix = '',
    this.suffix = '',
    this.trim = true,
    this.stripTags = false,
    this.before,
    this.replace = const [],
    this.required = false,
    this.unit = 'sec',
    this.fixed,
    this.defaultValue,
    this.decode,
    this.thenPattern,
    this.thenPath,
  });

  final String? path;
  final int? group;
  final String? selector;
  final String? attr;
  final String? pattern;
  final String? join;
  final String prefix;
  final String suffix;
  final bool trim;
  final bool stripTags;
  final String? before;
  final List<(String, String)> replace;
  final bool required;
  final String unit;
  final String? fixed;
  final String? defaultValue;
  final String? decode;
  final String? thenPattern;
  final String? thenPath;
}

class RegexExtractSpec {
  const RegexExtractSpec({
    required this.items,
    this.dotall = true,
    this.multiline = true,
  });

  final String items;
  final bool dotall;
  final bool multiline;
}

class DomExtractSpec {
  const DomExtractSpec({required this.items});

  final String items;
}

class FilterSpec {
  const FilterSpec({
    required this.path,
    this.startsWith,
    this.contains,
    this.notContains,
    this.equals,
  });

  final String path;
  final String? startsWith;
  final String? contains;
  final String? notContains;
  final String? equals;
}

class FallbackSpec {
  const FallbackSpec({
    this.params = const {},
    this.body = const {},
    this.min,
  });

  final Map<String, String> params;
  final Map<String, String> body;
  final int? min;
}

class SignSelfTest {
  const SignSelfTest({
    required this.params,
    required this.path,
    required this.expect,
  });

  final Map<String, String> params;
  final String path;
  final String expect;
}

class SignSpec {
  const SignSpec({
    this.kind,
    this.param = 'sign',
    this.algo = 'md5',
    this.input = r'${paramsSorted}',
    this.salt = '',
    this.saltFirst = false,
    this.strip,
    this.charSort = false,
    this.upper = false,
    this.add = const {},
    this.selfTest,
  });

  final String? kind;
  final String param;
  final String algo;
  final String input;
  final String salt;
  final bool saltFirst;
  final String? strip;
  final bool charSort;
  final bool upper;
  final Map<String, String> add;
  final SignSelfTest? selfTest;
}

class ViaSpec {
  const ViaSpec({
    required this.web,
    required this.match,
    this.waitMs = 20000,
    this.cookieHost,
    this.mobileUa = true,
    this.click,
  });

  final String web;
  final String match;
  final int waitMs;
  final String? cookieHost;
  final bool mobileUa;
  final String? click;
}

class SearchSpec {
  const SearchSpec({
    this.url,
    this.method = 'GET',
    this.headers = const {},
    this.params = const {},
    this.body = const {},
    this.contentType,
    this.raw = false,
    this.limit,
    this.coverBase,
    this.listPath,
    this.regex,
    this.dom,
    required this.fields,
    this.sign,
    this.extraFields = const {},
    this.emptyOn = const {},
    this.retryOn = const {},
    this.retryTimes = 0,
    this.retryDelayMs = 1000,
    this.filter,
    this.fallbacks = const [],
    this.retryFirstWord = false,
    this.via,
  });

  final String? url;
  final String method;
  final Map<String, String> headers;
  final Map<String, String> params;
  final Map<String, String> body;
  final String? contentType;
  final bool raw;
  final String? limit;
  final String? coverBase;
  final String? listPath;
  final RegexExtractSpec? regex;
  final DomExtractSpec? dom;
  final Map<String, FieldRule> fields;
  final SignSpec? sign;
  final Map<String, FieldRule> extraFields;
  final Set<int> emptyOn;
  final Set<int> retryOn;
  final int retryTimes;
  final int retryDelayMs;
  final FilterSpec? filter;
  final List<FallbackSpec> fallbacks;
  final bool retryFirstWord;
  final ViaSpec? via;
}

class TierSpec {
  const TierSpec({
    this.params = const {},
    this.quality,
    this.format,
    this.urlPath,
    this.sizeFrom,
    this.formatFrom,
  });

  final Map<String, String> params;
  final String? quality;
  final String? format;
  final String? urlPath;
  final String? sizeFrom;
  final String? formatFrom;
}

class QualityRule {
  const QualityRule({
    required this.path,
    required this.quality,
    this.min,
    this.equals,
    this.contains,
  });

  final String path;
  final Quality quality;
  final double? min;
  final String? equals;
  final String? contains;
}

class PollSpec {
  const PollSpec({
    required this.path,
    required this.until,
    this.times = 6,
    this.delayMs = 800,
  });

  final String path;
  final String until;
  final int times;
  final int delayMs;
}

class StepSpec {
  const StepSpec({
    required this.url,
    this.method = 'GET',
    this.headers = const {},
    this.params = const {},
    this.body = const {},
    this.bodyJson,
    this.contentType,
    this.raw = false,
    this.take = const {},
    this.poll,
    this.alt = const [],
    this.altBodies = const [],
    this.urlPath,
  });

  final String url;
  final String method;
  final Map<String, String> headers;
  final Map<String, String> params;
  final Map<String, String> body;
  final String? bodyJson;
  final String? contentType;
  final bool raw;
  final Map<String, FieldRule> take;
  final PollSpec? poll;
  final List<String> alt;
  final List<String> altBodies;
  final String? urlPath;
}

class LiveSpec {
  const LiveSpec({
    required this.url,
    this.prefix = 'live:',
    this.quality = 'STANDARD',
    this.format = 'mp3',
    this.headers = const {},
  });

  final String url;
  final String prefix;
  final String quality;
  final String format;
  final Map<String, String> headers;
}

class StreamSpec {
  const StreamSpec({
    this.direct,
    this.quality = 'EXHIGH',
    this.format = 'mp3',
    this.headers = const {},
    this.playHeaders,
    this.playHeadersOff = const {},
    this.params = const {},
    this.body = const {},
    this.contentType,
    this.url,
    this.method = 'GET',
    this.raw = false,
    this.urlPath,
    this.matchPatterns,
    this.join = '',
    this.replace = const [],
    this.formatFromUrl = false,
    this.qualityFromUrl = false,
    this.formatFrom,
    this.sizeFrom,
    this.qualityBy = const [],
    this.tiers = const [],
    this.tryAllTiers = false,
    this.prepare,
    this.follow = false,
    this.followNotHost,
    this.probe = false,
    this.sign,
    this.live,
  });

  final String? direct;
  final String quality;
  final String format;
  final Map<String, String> headers;
  final Map<String, String>? playHeaders;
  final Map<String, List<String>> playHeadersOff;
  final Map<String, String> params;
  final Map<String, String> body;
  final String? contentType;
  final String? url;
  final String method;
  final bool raw;
  final String? urlPath;
  final List<String>? matchPatterns;
  final String join;
  final List<(String, String)> replace;
  final bool formatFromUrl;
  final bool qualityFromUrl;
  final String? formatFrom;
  final String? sizeFrom;
  final List<QualityRule> qualityBy;
  final List<TierSpec> tiers;
  final bool tryAllTiers;
  final StepSpec? prepare;
  final bool follow;
  final String? followNotHost;
  final bool probe;
  final SignSpec? sign;
  final LiveSpec? live;
}

class LyricSearchSpec {
  const LyricSearchSpec({
    required this.url,
    this.method = 'GET',
    this.headers = const {},
    this.params = const {},
    this.body = const {},
    this.contentType,
    this.listPath,
    required this.idPath,
    required this.keyPath,
  });

  final String url;
  final String method;
  final Map<String, String> headers;
  final Map<String, String> params;
  final Map<String, String> body;
  final String? contentType;
  final String? listPath;
  final String idPath;
  final String keyPath;
}

class LyricDownloadSpec {
  const LyricDownloadSpec({
    required this.url,
    this.method = 'GET',
    this.headers = const {},
    this.params = const {},
    this.body = const {},
    this.contentType,
    this.contentPath = 'content',
    this.base64 = false,
    this.mustContain = '[0',
    this.selector,
  });

  final String url;
  final String method;
  final Map<String, String> headers;
  final Map<String, String> params;
  final Map<String, String> body;
  final String? contentType;
  final String contentPath;
  final bool base64;
  final String mustContain;
  final String? selector;
}

class LyricSpec {
  const LyricSpec({this.search, this.download});

  final LyricSearchSpec? search;
  final LyricDownloadSpec? download;
}

class BootSpec {
  const BootSpec({
    required this.step,
    this.cookieVar,
    this.header = const {},
  });

  final StepSpec step;
  final String? cookieVar;
  final Map<String, String> header;
}

class CookieVarSpec {
  const CookieVarSpec({
    required this.domain,
    this.pattern,
    this.group = 1,
    this.trimStart,
    this.defaultValue,
  });

  final String domain;
  final String? pattern;
  final int group;
  final String? trimStart;
  final String? defaultValue;
}

class EnrichSpec {
  const EnrichSpec({
    required this.url,
    required this.durationPath,
    this.unit = 's',
  });

  final String url;
  final String durationPath;
  final String unit;
}

class SourceConfig {
  const SourceConfig({
    this.schema = 1,
    required this.id,
    required this.displayName,
    this.group = '聚合',
    this.note = '',
    this.probeUrl,
    this.musicdlClient,
    this.login = false,
    this.kinds = const ['AUDIO'],
    this.qualities = Quality.defaultDeclared,
    this.vars = const {},
    required this.search,
    this.stream,
    this.lyric,
    this.boot,
    this.cookieVars = const {},
    this.decode,
    this.enrich,
  });

  static const List<String> validKinds = ['AUDIO', 'VIDEO', 'AUDIOBOOK', 'RADIO'];
  static const List<String> validGroups = ['平台', '聚合', '其他'];

  final int schema;
  final String id;
  final String displayName;
  final String group;
  final String note;
  final String? probeUrl;
  final String? musicdlClient;
  final bool login;
  final List<String> kinds;
  final List<Quality> qualities;
  final Map<String, String> vars;
  final SearchSpec search;
  final StreamSpec? stream;
  final LyricSpec? lyric;
  final BootSpec? boot;
  final Map<String, CookieVarSpec> cookieVars;
  final String? decode;
  final EnrichSpec? enrich;
}
