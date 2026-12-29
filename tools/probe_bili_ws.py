#!/usr/bin/env python3
"""宿主机实测 B 站直播弹幕 WS：只想回答一个问题——uid=0 游客身份到底还收不收 DANMU_MSG。

用法：python3 tools/probe_bili_ws.py [roomid]

链路：nav 取 wbi key -> getDanmuInfo（签名）-> /sub 认证(op=7) -> 数 15 秒内收到几条 DANMU_MSG。
会对比四种组合：无 Cookie / 只带 buvid3 / 带整条登录 Cookie / 带整条 Cookie + auth 里塞 buvid。
"""
import hashlib
import json
import re
import struct
import sys
import time
import urllib.parse
import zlib

import requests
import websocket

UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36")
AUTH = "/home/user/Doubao/chats/38451429259256834/buildlogs/tmp/auth.json"

MIXIN = [46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35, 27, 43, 5, 49,
         33, 9, 42, 19, 41, 52, 48, 44, 22, 6, 38, 24, 11, 4, 1, 28, 55, 40, 12, 13,
         39, 34, 30, 54, 21, 37, 7, 25, 20, 36, 26, 57, 16, 14, 51, 29, 17, 56, 0, 60,
         59, 61, 62, 63]


def cookies_for(dom):
    try:
        d = json.load(open(AUTH, encoding="utf-8"))
        return d.get("cookies", {}).get(dom, "")
    except Exception:
        return ""


def wbi_key(sess):
    nav = sess.get("https://api.bilibili.com/x/web-interface/nav",
                   headers={"User-Agent": UA, "Referer": "https://www.bilibili.com/"}, timeout=10).json()
    img = nav["data"]["wbi_img"]["img_url"].rsplit("/", 1)[-1].split(".")[0]
    sub = nav["data"]["wbi_img"]["sub_url"].rsplit("/", 1)[-1].split(".")[0]
    raw = img + sub
    return "".join(raw[i] for i in MIXIN)[:32]


def live_room(sess):
    j = sess.get("https://api.live.bilibili.com/xlive/web-interface/v1/second/getList"
                 "?platform=web&parent_area_id=1&page=1",
                 headers={"User-Agent": UA, "Referer": "https://live.bilibili.com/"}, timeout=10).json()
    for r in j.get("data", {}).get("list", []):
        if r.get("live_status") == 1:
            return str(r.get("roomid")), r.get("title", "")
    return None, None


def handshake(op, body):
    return struct.pack(">IHHI", 16 + len(body), 16, 1, op) + body


def count_frames(host, token, roomid, cookie, with_buvid, seconds=15):
    auth = {"uid": 0, "roomid": int(roomid), "protover": 2, "platform": "web", "type": 2, "key": token}
    if with_buvid:
        m = re.search(r"buvid3=([^;]+)", cookie or "")
        if m:
            auth["buvid"] = m.group(1)
    headers = ["User-Agent: " + UA, "Origin: https://live.bilibili.com",
               "Referer: https://live.bilibili.com/%s" % roomid]
    if cookie:
        headers.append("Cookie: " + cookie)
    ws = websocket.create_connection("wss://%s/sub" % host, header=headers, timeout=10)
    ws.send_binary(handshake(7, json.dumps(auth).encode()))
    ack = None
    danmu = 0
    other = {}
    end = time.time() + seconds
    ws.settimeout(3)
    while time.time() < end:
        try:
            msg = ws.recv()
        except Exception:
            break
        if isinstance(msg, str):
            continue
        data = msg
        p = 0
        while p + 16 <= len(data):
            ln, hd, ver, op = struct.unpack(">IHHI", data[p:p + 12])
            if ln < 16 or p + ln > len(data):
                break
            body = data[p + 16:p + ln]
            p += ln
            if op == 8:
                ack = body.decode("utf-8", "ignore")[:120]
                continue
            if op != 5:
                continue
            plain = zlib.decompress(body) if ver == 2 else body
            q = 0
            while q + 16 <= len(plain):
                l2, _, _, o2 = struct.unpack(">IHHI", plain[q:q + 12])
                if l2 < 16 or q + l2 > len(plain):
                    break
                txt = plain[q + 16:q + l2]
                q += l2
                try:
                    o = json.loads(txt.decode("utf-8", "ignore"))
                except Exception:
                    continue
                cmd = str(o.get("cmd", ""))
                if cmd.startswith("DANMU_MSG"):
                    danmu += 1
                else:
                    other[cmd.split(":")[0]] = other.get(cmd.split(":")[0], 0) + 1
    try:
        ws.close()
    except Exception:
        pass
    return ack, danmu, other


def main():
    roomid = sys.argv[1] if len(sys.argv) > 1 else None
    sess = requests.Session()
    full_cookie = cookies_for("www.bilibili.com")
    if full_cookie:
        sess.headers["Cookie"] = full_cookie
    if not roomid:
        roomid, title = live_room(sess)
        print("取样房间", roomid, title)
        if not roomid:
            print("列表里没在播房间，放弃")
            return
    key = wbi_key(sess)
    q = {"id": roomid, "type": "0", "wts": int(time.time()), "w_rid": ""}
    query = "&".join("%s=%s" % (k, urllib.parse.quote(str(v))) for k, v in q.items() if k != "w_rid")
    q["w_rid"] = hashlib.md5((query + key).encode()).hexdigest()
    url = ("https://api.live.bilibili.com/xlive/web-room/v1/index/getDanmuInfo?"
           + urllib.parse.urlencode(q))
    info = sess.get(url, headers={"User-Agent": UA, "Referer": "https://live.bilibili.com/%s" % roomid},
                    timeout=10).json()
    print("getDanmuInfo code=", info.get("code"), info.get("message"))
    if info.get("code") != 0:
        return
    token = info["data"]["token"]
    host = info["data"]["host_list"][0]["host"]
    print("host", host)
    buvid_only = "; ".join(p.strip() for p in full_cookie.split(";") if "buvid" in p)

    for label, ck, wb in [
        ("无 Cookie", "", False),
        ("只带 buvid", buvid_only, False),
        ("整条登录 Cookie", full_cookie, False),
        ("整条 Cookie + auth.buvid", full_cookie, True),
    ]:
        ack, danmu, other = count_frames(host, token, roomid, ck, wb, seconds=12)
        print("\n[%s] 认证回包=%s" % (label, ack))
        print("  DANMU_MSG %d 条；其它 %s" % (danmu, dict(sorted(other.items(), key=lambda kv: -kv[1])[:5])))


if __name__ == "__main__":
    main()
