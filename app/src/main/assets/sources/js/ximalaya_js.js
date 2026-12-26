// 喜马拉雅 · 脚本源（引擎验证用，id 与手写 ximalaya 并存，互不影响）
//
// 为什么拿它当第一个：它的搜索接口 `revision/search` 不需要签名，
// 所以在脚本里只要证明「同源 fetch + 取 docs + 映射字段」这条路通，
// 剩下那些要现算签名的站（xm-sign / a_bogus / wbi）就只是同一个壳里的不同算法。
//
// 返回约定见 JsSource 的 KDoc：一律返回可 JSON 化的普通对象，异常直接抛。

var VG = {
  _base: 'https://www.ximalaya.com',

  async _get(path, params) {
    var q = Object.keys(params || {}).map(function (k) {
      return encodeURIComponent(k) + '=' + encodeURIComponent(params[k]);
    }).join('&');
    var url = this._base + path + (q ? ('?' + q) : '');
    var r = await fetch(url, {
      method: 'GET',
      credentials: 'include',
      headers: {
        'Accept': 'application/json, text/plain, */*',
        'Referer': this._base + '/',
      },
    });
    if (!r.ok) throw new Error('HTTP ' + r.status + ' ' + path);
    var t = await r.text();
    if (!t) throw new Error('空响应 ' + path);
    return JSON.parse(t);
  },

  // a = {keyword, page, size}
  async search(a) {
    var root = await this._get('/revision/search', {
      core: 'track',
      kw: a.keyword,
      page: (a.page || 0) + 1,
      rows: a.size || 20,
      spellchecker: 'true',
      condition: 'relation',
      device: 'web',
    });
    var docs = root && root.data && root.data.result &&
      root.data.result.response && root.data.result.response.docs;
    if (!docs) throw new Error('没有 docs 字段：' + JSON.stringify(root).slice(0, 160));
    var out = [];
    for (var i = 0; i < docs.length; i++) {
      var o = docs[i];
      if (!o || !o.id || !o.title) continue;
      var cover = o.cover_path || o.album_cover_path || o.coverMiddle || o.coverPath || '';
      if (cover.indexOf('//') === 0) cover = 'https:' + cover;
      out.push({
        id: String(o.id),
        title: o.title,
        artist: o.nickname || '',
        album: o.album_title || o.albumTitle || '',
        cover: cover,
        // 搜索接口的 duration 是秒且带小数（5967.0）
        duration: typeof o.duration === 'number' ? o.duration : parseFloat(o.duration || '0'),
        extra: '',
      });
    }
    return out;
  },
};
