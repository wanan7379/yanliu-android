// B 站直播 · 列表能力（脚本源）
//
// 为什么不进配置（判据见《砚听-声明式源》§27.8）：
//   1. 分区树 `Area/getList` 一份响应就带 `list[]` 子分区，还要按一级 id 做跨源归组
//      （「赛事(13)」并进「网游」），配置只能「一页一个一级 + 名字写死」；
//   2. 搜索标题带 `<em class="keyword">` 高亮标签，要剥；封面/头像常是 `//i0.hdslb.com/...`，要补协议；
//   3. 搜索必须带真 `buvid3`（自拼指纹一律 412），得先问 `finger/spi` 现取再带上去；
//   4. 推荐 `get_user_recommend` 是「换一批」语义，源自己封顶前三页，配置没有「到底」。
//
// 取流（dash 合流）/ 弹幕 / 关注 / 批量状态仍归手写 BilibiliLiveSource（Kotlin 按 base 转发），
// 一行未动。
//
// 取数走 `__vgFetch`（原生 OkHttp）：`api.live.bilibili.com` 与 `api.bilibili.com` 是两个 host，
// 页面里的 fetch 跨站会被 CORS 拦。

var VG = {
  _UA: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36',
  _REC_PAGES: 3,          // 推荐是「换一批」，第 4 页起自认到底
  _buvid: null,
  _areas: null,
  _areasAt: 0,
  _AREAS_TTL: 6 * 3600 * 1000,

  _h: function (referer, cookie) {
    var h = {
      'User-Agent': this._UA,
      'Referer': referer,
      'Accept': 'application/json, text/plain, */*',
    };
    if (cookie) h['Cookie'] = cookie;
    return h;
  },

  async _json(url, opts) {
    var text = await __vgFetch(url, opts || {});
    try {
      return JSON.parse(text);
    } catch (e) {
      throw new Error('不是 JSON（' + String(text).slice(0, 100) + '）');
    }
  },

  // `//i0.hdslb.com/x.jpg` → `https://...`；已经是完整地址的原样给
  _url: function (v) {
    var s = String(v === undefined || v === null ? '' : v);
    if (s.slice(0, 2) === '//') return 'https:' + s;
    return s;
  },

  // 搜索/分区名里带高亮标签：`<em class="keyword">英雄</em>联盟` → `英雄联盟`
  _strip: function (v) {
    return String(v === undefined || v === null ? '' : v).replace(/<[^>]+>/g, '').trim();
  },

  // live_status：1 在播 / 0 未开播 / 2 轮播；其它当「没查到」，回空串不猜
  _status: function (v) {
    var n = Number(v);
    if (n === 1) return 'ON';
    if (n === 0) return 'OFF';
    if (n === 2) return 'ROUND';
    return '';
  },

  // 一条房间。推荐 / 分区房间 / 搜索三套字段名不完全一样，一次收齐：
  //   头像 face(推荐) / uface(搜索)；封面 user_cover(推荐) / cover / system_cover；
  //   分区 areaName(推荐) / cate_name(搜索，带标签) / area_v2_name(分区)
  _room: function (o) {
    if (!o) return null;
    var rid = Number(o.roomid || 0);
    if (!(rid > 0)) return null;
    var title = this._strip(o.title);
    var cover = this._url(o.user_cover || o.cover || o.system_cover || o.room_cover || '');
    if (!title && !cover) return null;
    var watched = Number((o.watched_show && o.watched_show.num) || 0) || 0;
    return {
      id: String(rid),
      uid: Number(o.uid || 0) || 0,
      title: title,
      anchor: this._strip(o.uname),
      avatar: this._url(o.face || o.uface || ''),
      cover: cover,
      online: Number(o.online || 0) || 0,
      second: watched,
      area: this._strip(o.areaName || o.cate_name || o.area_v2_name || o.area_name || ''),
      liveStatus: this._status(o.live_status),
    };
  },

  // 搜索要真 buvid3（自拼 `UUIDinfoc` 一律 412）。spi 现取，一次就够
  async _buvidOrThrow() {
    if (this._buvid) return this._buvid;
    var root = await this._json('https://api.bilibili.com/x/frontend/finger/spi', {
      headers: this._h('https://www.bilibili.com/'),
    });
    var data = (root && root.data) || {};
    if (!data.b_3) throw new Error('spi 没给 b_3（code=' + (root && root.code) + '）');
    this._buvid = 'buvid3=' + data.b_3 + (data.b_4 ? '; buvid4=' + data.b_4 : '');
    return this._buvid;
  },

  // a = {page, size}
  async liveRecommend(a) {
    var page = Number(a.page) || 0;
    if (page >= this._REC_PAGES) return [];   // 换一批语义：源自己说「到底了」
    var size = Math.min(Math.max(Number(a.size) || 30, 1), 30);
    var root = await this._json(
      'https://api.live.bilibili.com/room/v1/room/get_user_recommend?page=' + (page + 1) + '&page_size=' + size,
      { headers: this._h('https://live.bilibili.com/') }
    );
    if (!root || root.code !== 0) throw new Error('推荐 code=' + (root && root.code));
    var arr = root.data;
    if (!arr || !arr.length) return [];
    var out = [];
    for (var i = 0; i < arr.length; i++) {
      var r = this._room(arr[i]);
      if (r) out.push(r);
    }
    return out;
  },

  // a = {keyword, page, size}
  async liveSearch(a) {
    var kw = a.keyword || '';
    if (!kw) return [];
    var cookie = await this._buvidOrThrow();
    var root = await this._json(
      'https://api.bilibili.com/x/web-interface/search/type?search_type=live&keyword=' +
        encodeURIComponent(kw) + '&page=' + ((Number(a.page) || 0) + 1),
      { headers: this._h('https://search.bilibili.com/', cookie) }
    );
    if (!root || root.code !== 0) {
      // -412 是风控、-101 是没登录；都抛出去让上层转手写源，别假装「没结果」
      throw new Error('搜索 code=' + (root && root.code) + ' ' + ((root && root.message) || ''));
    }
    var result = (root.data && root.data.result) || {};
    var arr = result.live_room || result;
    if (!arr || !arr.length) return [];
    var out = [];
    for (var i = 0; i < arr.length; i++) {
      var r = this._room(arr[i]);
      if (r) out.push(r);
    }
    return out;
  },

  // {} → 一级 + 二级摊平，二级带 parentId
  async liveAreas(a) {
    var now = Date.now();
    if (this._areas && now - this._areasAt < this._AREAS_TTL) return this._areas;
    var root = await this._json(
      'https://api.live.bilibili.com/room/v1/Area/getList?show_pinyin=1',
      { headers: this._h('https://live.bilibili.com/') }
    );
    if (!root || root.code !== 0) throw new Error('分区树 code=' + (root && root.code));
    var tops = root.data || [];
    // 跨源归并组：和虎牙同类的并到一起，界面第一排 chip 才会只出现一次「网游」
    //   2 网游 / 13 赛事(电竞比赛，虎牙放在网游竞技下) → 网游；3 → 手游；6 → 单机游戏；1 → 娱乐
    var GROUP = { '2': '网游', '13': '网游', '3': '手游', '6': '单机游戏', '1': '娱乐' };
    var out = [];
    for (var i = 0; i < tops.length; i++) {
      var p = tops[i] || {};
      if (!p.id || !p.name) continue;
      var pid = String(p.id);
      var group = GROUP[pid] || String(p.name);
      out.push({ id: pid, name: String(p.name), group: group });
      var list = p.list || [];
      for (var j = 0; j < list.length; j++) {
        var c = list[j] || {};
        var cname = this._strip(c.name || c.subName || '');
        if (!c.id || !cname) continue;
        out.push({ id: String(c.id), name: cname, parentId: pid, group: group });
      }
    }
    this._areas = out;
    this._areasAt = now;
    return out;
  },

  // a = {parentId, areaId, page, size, sort}
  async liveAreaRooms(a) {
    if (!a.parentId) return [];
    var sortType = a.sort === 'latest' ? 'live_time' : 'online';
    var size = Math.min(Math.max(Number(a.size) || 30, 1), 30);
    var area = a.areaId ? String(a.areaId) : '0';
    var root = await this._json(
      'https://api.live.bilibili.com/room/v3/area/getRoomList?platform=web&parent_area_id=' +
        String(a.parentId) + '&area_id=' + area + '&sort_type=' + sortType +
        '&page=' + ((Number(a.page) || 0) + 1) + '&page_size=' + size,
      { headers: this._h('https://live.bilibili.com/') }
    );
    if (!root || root.code !== 0) {
      throw new Error('分区房间 code=' + (root && root.code) + ' parent=' + a.parentId + ' area=' + area);
    }
    var arr = (root.data && root.data.list) || [];
    var out = [];
    for (var i = 0; i < arr.length; i++) {
      var r = this._room(arr[i]);
      if (r) out.push(r);
    }
    return out;
  },
};
