class Song {
  const Song({
    required this.id,
    required this.sourceId,
    required this.title,
    this.artist = '',
    this.album = '',
    this.cover = '',
    this.durationMs = 0,
    this.paid = false,
    this.extra = '',
  });

  final String id;
  final String sourceId;
  final String title;
  final String artist;
  final String album;
  final String cover;
  final int durationMs;
  final bool paid;
  final String extra;

  @override
  bool operator ==(Object other) {
    return identical(this, other) ||
        other is Song &&
            other.id == id &&
            other.sourceId == sourceId &&
            other.title == title &&
            other.artist == artist &&
            other.album == album &&
            other.cover == cover &&
            other.durationMs == durationMs &&
            other.paid == paid &&
            other.extra == extra;
  }

  @override
  int get hashCode =>
      Object.hash(id, sourceId, title, artist, album, cover, durationMs, paid, extra);

  @override
  String toString() => 'Song($sourceId:$id, title=$title, artist=$artist)';
}
