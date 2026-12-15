#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""弹幕「图片弹幕」探针（宿主机用，不进 App）。

目的：B 站的弹幕表情已经不是文本码，而是 `action = picture:<url>` 的图片弹幕（0.18.7 实测）。
所以「哪条视频有图片弹幕」是能事先查出来的 —— 本脚本就是用来找靶子的：拉热门视频，
逐条下 seg.so（protobuf），统计 action(字段10) 与 content(字段6) 里的方括号码数量。

用法：
    python3 tools/danmaku_picture_probe.py            # 默认 12 条热门
    python3 tools/danmaku_picture_probe.py 30         # 探 30 条

输出：每条视频一行「cid / picture 条数 / 文本码条数 / 总条数」，最后打印 picture 最多的那条。
"""
import json
import subprocess
import sys
import zlib

UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36")


def curl(url, referer="https://www.bilibili.com/"):
    out = subprocess.run(
        ["curl", "-sS", "--max-time", "20", "-H", f"User-Agent: {UA}", "-H", f"Referer: {referer}", url],
        capture_output=True)
    return out.stdout


def varint(b, i):
    v = 0
    shift = 0
    while True:
        c = b[i]
        v |= (c & 0x7f) << shift
        i += 1
        if not c & 0x80:
            return v, i
        shift += 7


def fields(buf):
    """只拆一层：返回 [(字段号, 值bytes)]，够取 6/10 用。"""
    i = 0
    out = []
    n = len(buf)
    while i < n:
        try:
            key, i = varint(buf, i)
        except IndexError:
            break
        fn, wt = key >> 3, key & 7
        if wt == 0:
            v, i = varint(buf, i)
            out.append((fn, v))
        elif wt == 2:
            ln, i = varint(buf, i)
            out.append((fn, buf[i:i + ln]))
            i += ln
        elif wt == 1:
            i += 8
        elif wt == 5:
            i += 4
        else:
            break
    return out


def inflate(raw):
    for wbits in (-15, 15):
        try:
            d = zlib.decompress(raw, wbits)
            if d:
                return d
        except Exception:
            continue
    return b""


def payload(raw):
    """seg.so 有时直接回明文 protobuf（首字节 0x0a/0x08，实测 44407785329 段1 87KB 就是明文），
    有时是 deflate。先看像不像 protobuf，不像再解压 —— 反过来做会把明文误判成"坏包"。"""
    if raw and raw[0] in (0x08, 0x0a, 0x10, 0x12) and len(raw) > 20:
        return raw
    return inflate(raw)


def danmaku_stat(cid):
    pictures, codes, total = 0, 0, 0
    pic_urls = []
    for seg in range(1, 6):
        raw = curl(f"https://api.bilibili.com/x/v2/dm/web/seg.so?type=1&oid={cid}&segment_index={seg}")
        if not raw or raw[:1] == b"{":
            break
        data = payload(raw)
        if not data:
            break
        # 外层是 DanmakuSeg：repeated DanmakuElem elems = 1
        for fn, val in fields(data):
            if fn != 1 or not isinstance(val, bytes):
                continue
            total += 1
            for f2, v2 in fields(val):
                if f2 == 10 and isinstance(v2, bytes):
                    s = v2.decode("utf-8", "ignore")
                    if s.startswith("picture:"):
                        pictures += 1
                        pic_urls.append(s[8:])
                elif f2 == 6 and isinstance(v2, bytes):
                    if "[" in v2.decode("utf-8", "ignore"):
                        codes += 1
        if total > 6000:
            break
    return pictures, codes, total, pic_urls


def main():
    want = int(sys.argv[1]) if len(sys.argv) > 1 else 12
    feed = curl("https://api.bilibili.com/x/web-interface/popular?ps=30&pn=1")
    try:
        arr = json.loads(feed)["data"]["list"]
    except Exception:
        print("热门接口没拿到 JSON：", feed[:200])
        return
    rows = []
    for v in arr[:want]:
        bvid, title = v.get("bvid"), (v.get("title") or "")[:28]
        # 用 pagelist 而不是 view：`x/web-interface/view` 不带 buvid 会被风控回 HTML(412)，
        # pagelist 免签直接给 cid（实测 code=0）。
        page = curl(f"https://api.bilibili.com/x/player/pagelist?bvid={bvid}")
        try:
            cid = json.loads(page)["data"][0]["cid"]
        except Exception:
            print(f"{bvid} 取 cid 失败：{page[:60]}")
            continue
        p, c, t, urls = danmaku_stat(cid)
        rows.append((p, c, t, cid, bvid, title, urls))
        print(f"cid={cid} bvid={bvid} 图片弹幕={p} 文本码={c} 总数={t}  {title}")
    rows.sort(reverse=True)
    if rows and rows[0][0] > 0:
        best = rows[0]
        print("\n图片弹幕最多的一条：")
        print(f"  bvid={best[4]}  cid={best[3]}  图片弹幕 {best[0]} 条 / 共 {best[2]} 条  {best[5]}")
        print(f"  页面：https://www.bilibili.com/video/{best[4]}")
        for u in best[6][:2]:
            print(f"  样例图：{'https:' + u if u.startswith('//') else u}")
    elif rows:
        print("\n这批热门里一条图片弹幕都没有（上面每行 图片弹幕=0）")


if __name__ == "__main__":
    main()
