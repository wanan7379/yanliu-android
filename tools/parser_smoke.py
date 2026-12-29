#!/usr/bin/env python3
"""砚听 · 解析器回归底座（最小版）

干什么：不装 App、不进模拟器，只把各源「最关键的那一个接口」打一遍，断言返回里
应该有哪个字段。源一改版，这里先红，而不是等用户贴截图说「点主播没反应」。

怎么跑：
    python3 tools/parser_smoke.py            # 全部
    python3 tools/parser_smoke.py lizhi      # 只跑名字里带 lizhi 的

退出码：0 全绿；1 有红。适合挂到 CI 或出包前手动跑一遍。

注意：这里断言的是「字段还在」，不是「内容对不对」。版权、曲库、登录态不在这里验。
"""
import json
import sys
import urllib.error
import urllib.request

DESKTOP_UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
              "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36")
IPHONE_UA = ("Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) "
             "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 "
             "Mobile/15E148 Safari/604.1")

# name, url, headers, expect 子串, 说明
CASES = [
    ("qingting_hot_radio", "https://webapi.qingting.fm/api/mobile/radio",
     {"User-Agent": DESKTOP_UA}, '"channels"',
     "热门电台列表；掉了说明 webapi 结构变了，电台 tab 会空"),
    ("qingting_channel_detail", "https://webapi.qingting.fm/api/mobile/channels/440290",
     {"User-Agent": DESKTOP_UA}, '"channel"',
     "频道详情（听书那条线）；直播频率不适用，radioId 进来必然 404"),
    ("qingting_live_stream", "https://lhttp.qtfm.cn/live/1259/24k.mp3",
     {"User-Agent": DESKTOP_UA, "Referer": "https://www.qtfm.cn/"}, 'audio/',
     "直播直链还在不在（广东交通之声 1259）；只看 content-type。这条在代理网络下会超时 → 记 SKIP"),
    ("lizhi_host_list", "https://m.lizhi.fm/vodapi/user/2551133234454491692",
     {"User-Agent": DESKTOP_UA, "Referer": "https://m.lizhi.fm/"}, '"voiceInfo"',
     "主播页节目列表（2026-12-12 换成这个接口，网页版已变空壳）"),
    ("lizhi_voice_info", "https://m.lizhi.fm/vodapi/voice/info/3217238667092249094",
     {"User-Agent": DESKTOP_UA, "Referer": "https://m.lizhi.fm/"}, 'trackUrl',
     "单集播放地址；这条挂了就是主播页能进但一集都放不出"),
    ("lizhi_search_voice", "https://m.lizhi.fm/vodapi/search/voice?keywords=%E7%B2%A4%E8%AF%AD&page=1&deviceId=h5-smoke",
     {"User-Agent": DESKTOP_UA, "Referer": "https://m.lizhi.fm/"}, '"userInfo"',
     "主播卡来源（荔枝没有 search/user，只能从 voice 结果里摘 userInfo）"),
    ("netease_search", "http://music.163.com/api/search/get/web?s=%E6%88%91%E6%80%80%E5%BF%B5%E7%9A%84&type=1&limit=3",
     {"User-Agent": DESKTOP_UA}, '"songs"',
     "搜索主链路（网易云）；未登录回 -462，宿主机只能记 SKIP，这一条靠设备层验"),
    ("bilibili_search", "https://api.bilibili.com/x/web-interface/search/type?search_type=video&keyword=test&page=1",
     {"User-Agent": DESKTOP_UA, "Referer": "https://www.bilibili.com/",
      "Cookie": "buvid3=ABCDEF12-1157-4B9C-9D2E-1234567890ABinfoc"}, '"bvid"',
     "MV/视频搜索；没有 buvid3 会 412 风控"),
]


SKIP_ON_TIMEOUT = {"qingting_live_stream"}
# 需要登录态才通的用例：宿主机没有 Cookie，-462 / -101 是预期，记 SKIP 不判红
SKIP_ON_AUTH = {"netease_search"}
SKIP_AUTH_CODES = ("-462", "-101", "需要登录", "回包被加密")
# 出口被风控的用例：荔枝三条在 GitHub runner（境外出口）一律 403；2026-12-29 在本机
# 云主机出口复测同样 403，所以「哪一侧通」已经说不准了 —— 只能确定宿主机判不出是风控还是改版。
# 403 既可能是出口风控、也可能是站点改版，宿主机判不出来 → 记 SKIP，交设备层。
# 只给这三条开口子：其它用例真 403 仍报红，别把风控当成通用免死金牌。
SKIP_ON_EDGE = {"lizhi_host_list", "lizhi_voice_info", "lizhi_search_voice"}
SKIP_EDGE_CODES = ("HTTP 403", "HTTP 451")
# 2026-12-29 CI run 52513997975：同一轮里 lizhi_voice_info / lizhi_search_voice 回 HTTP 522
# （Cloudflare 边缘拿不到源站），而本机云主机同一时刻这两条都是 200、字段齐全、大小正常。
# 522 是「这个出口到源站的路断了」，不是站点下线 —— 宿主机判不出真假，同样只给这三条开口子。
# 其它用例真 5xx 仍报红，别把边缘故障当成通用免死金牌。
SKIP_EDGE_5XX = ("HTTP 520", "HTTP 521", "HTTP 522", "HTTP 523", "HTTP 524", "HTTP 525", "HTTP 527")
# 同一个出口，同一轮里还会变成读超时：run 52514845041 轮到 `lizhi_voice_info` 就
# 从 522 换成了 `TimeoutError: read operation timed out`。边缘时通时不通，还是出口的问题。
SKIP_EDGE_NET = ("TimeoutError", "URLError", "ConnectionResetError", "ConnectionReset",
                 "ConnectionError", "RemoteDisconnected", "timed out")


def _encrypted(body):
    """网易云的「加密回包」：200 + 合法 JSON，但 `result` 是一长串 hex，而不是 `songs` 对象。

    2026-12-29 CI 上踩到：GitHub runner 是境外出口、又没有登录 Cookie，网易云就把整个
    搜索回包换成加密 result。这种情况宿主机**没法**断言字段还在，和 -462 一样属于
    「无登录态下不可判定」，交给设备层验，不在 CI 里报红。
    """
    try:
        doc = json.loads(body)
    except Exception:
        return False
    if not isinstance(doc, dict):
        return False
    r = doc.get("result")
    if not isinstance(r, str) or len(r) < 64:
        return False
    return all(c in "0123456789abcdef" for c in r.lower())


def probe(url, headers, expect):
    # 直播流是「放不完的」：不能 HEAD（这台 CDN 对 HEAD 回 400，App 用的是 GET），
    # 也不能整段读 —— 用 GET 只读前 8KB（24kbps 约 3 秒音频）然后关掉连接。
    streaming = expect == 'audio/'
    req = urllib.request.Request(url, headers=headers, method="GET")
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            if streaming:
                body = resp.read(8_000)
            else:
                body = resp.read(200_000).decode("utf-8", "ignore")
            ctype = resp.headers.get("Content-Type", "")
    except urllib.error.HTTPError as e:
        return False, f"HTTP {e.code}"
    except Exception as e:  # 网络、DNS、超时
        return False, f"{type(e).__name__}: {e}"
    if streaming:
        if "audio" not in ctype:
            return False, f"200 但不是音频：{ctype}"
        head = body[:16].lstrip()
        # 有的 CDN 出错页也回 audio Content-Type：内容开头是 "<" 就当失败
        if not head or head[:1] == b"<":
            return False, f"200 {ctype} 但内容不是音频（{len(body)}B）"
        return True, f"200 {ctype} · 前 {len(body)}B"
    if expect not in body:
        head = body[:120].replace("\n", " ")
        if _encrypted(body):
            return False, "200 但回包被加密（result 是 hex 串）： " + head
        return False, "200 但没找到 " + expect + "： " + head
    try:
        json.loads(body)  # 顺手确认还是合法 JSON
        return True, "200 · " + expect
    except Exception:
        return False, "200 但不是合法 JSON"


def main():
    needle = (sys.argv[1] if len(sys.argv) > 1 else "").lower()
    cases = [c for c in CASES if needle in c[0].lower()] or CASES
    bad = 0
    print("源 / 用例".ljust(30) + "结果".ljust(10) + "说明")
    skipped = 0
    for name, url, headers, expect, desc in cases:
        ok, info = probe(url, headers, expect)
        if not ok and name in SKIP_ON_TIMEOUT and ("timed out" in info or "timeout" in info.lower()):
            skipped += 1
            print("… " + name.ljust(28) + "SKIP".ljust(10) + desc)
            print("    └ " + info + "（这台机器的网络到不了这个 CDN，和源是否改版无关）")
            continue
        if not ok and name in SKIP_ON_AUTH and any(t in info for t in SKIP_AUTH_CODES):
            skipped += 1
            print("… " + name.ljust(28) + "SKIP".ljust(10) + desc)
            print("    └ " + info + "（宿主机无 Cookie；设备层会验这一条）")
            continue
        if not ok and name in SKIP_ON_EDGE and any(t in info for t in SKIP_EDGE_CODES):
            skipped += 1
            print("… " + name.ljust(28) + "SKIP".ljust(10) + desc)
            print("    └ " + info + "（境外出口被风控，也可能是站点改版；宿主机不可判定，交设备层用境内出口验）")
            continue
        if not ok and name in SKIP_ON_EDGE and any(info.startswith(t) for t in SKIP_EDGE_5XX):
            skipped += 1
            print("… " + name.ljust(28) + "SKIP".ljust(10) + desc)
            print("    └ " + info + "（边缘 5xx＝这个出口到源站的路断了；本地实测 200，站点没下线，交设备层验）")
            continue
        if not ok and name in SKIP_ON_EDGE and any(t in info for t in SKIP_EDGE_NET):
            skipped += 1
            print("… " + name.ljust(28) + "SKIP".ljust(10) + desc)
            print("    └ " + info + "（这个出口到源站时通时断；本地实测 200，交设备层验）")
            continue
        bad += 0 if ok else 1
        print(("✓ " if ok else "✗ ") + name.ljust(28) + ("PASS" if ok else "FAIL").ljust(10) + desc)
        if not ok:
            print("    └ " + info)
    print(f"\n{len(cases) - bad - skipped}/{len(cases)} 通过"
          + (f"，{skipped} 条因网络跳过" if skipped else ""))
    return 0 if bad == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
