#!/usr/bin/env python3
"""抖音现签探针（宿主机侧，用于在没有可用模拟器时核对「页面到底发不发那条请求」）。

做什么：
  1. 用 Playwright 的 Chromium 打开抖音网页（手机 UA、可选灌入 App 导出的登录 Cookie），
     监听 Network，记录页面自己发出的 `tab/feed` / `user/profile/other` / `comment/list` /
     `aweme/post` 的真实签名 URL，以及它们在页面开始加载后第几毫秒发出；
  2. 拿第一条抓到的 URL 用 requests 原样复放（同 UA / 同 Cookie / 同 Referer），
     打印 HTTP 状态、字节数、耗时。

为什么在宿主机做：lite30 与 yt34 上 WebView 113 加载抖音页都会 renderer 崩溃（TCG 无硬件加速），
83 版能跑但页面 JS 不工作。宿主机 Chromium 能跑，可以用来回答「接口发不发得出来 / 复放能不能过」
这两个问题；App 端的 OkHttp 复放与这里的 requests 复放条件相同。

用法：
  python3 tools/douyin_sign_probe.py                       # 匿名
  python3 tools/douyin_sign_probe.py cookie.txt            # 每行一条 name=value
  python3 tools/douyin_sign_probe.py cookie.txt 40        # 观察 40 秒
"""

import json
import sys
import time
from urllib.parse import urlparse

import sys
sys.path.insert(0, "/home/user/.doubao/agent_mode/workspace/.skills/html/scripts")
import shot  # noqa: F401  导入即给 Playwright launch 打上「自动寻路宿主 Chromium」的补丁
from playwright.sync_api import sync_playwright

UA = ("Mozilla/5.0 (Linux; Android 13; PGT-AN10) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")

WANT = ["tab/feed", "module/feed", "user/profile/other", "comment/list", "aweme/post"]


def load_cookie(path):
    pairs = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line or "=" not in line:
                continue
            if line.startswith(";") or "path=" in line or "domain=" in line:
                continue
            k, v = line.split("=", 1)
            pairs.append((k.strip(), v.strip()))
    return pairs


def main():
    cookie_path = sys.argv[1] if len(sys.argv) > 1 else None
    secs = int(sys.argv[2]) if len(sys.argv) > 2 else 40
    cookies = load_cookie(cookie_path) if cookie_path else []
    print(f"Cookie {len(cookies)} 条；观察 {secs}s")

    hits = []
    t0 = time.time()

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True, args=["--no-sandbox"])
        ctx = browser.new_context(
            user_agent=UA,
            viewport={"width": 412, "height": 892},
            locale="zh-CN",
            is_mobile=True,
            has_touch=True,
        )
        if cookies:
            ctx.add_cookies([
                {"name": k, "value": v, "domain": ".douyin.com", "path": "/"} for k, v in cookies
            ])
        page = ctx.new_page()

        def on_req(req):
            u = req.url
            for w in WANT:
                if w in u:
                    ms = int((time.time() - t0) * 1000)
                    hits.append((ms, w, u))
                    print(f"  +{ms}ms  {w}  {len(u)} 字节 URL")
                    break

        page.on("request", on_req)
        page.goto("https://www.douyin.com/", wait_until="domcontentloaded", timeout=60000)
        # 抖音首页是瀑布流，滚一滚会继续取
        for i in range(secs // 3):
            page.mouse.wheel(0, 1600)
            page.wait_for_timeout(3000)
            if any(w == "tab/feed" or w == "module/feed" for _, w, _ in hits):
                if i >= 2:
                    break

        final_url = page.url
        title = page.title()
        ctx.close()
        browser.close()

    print(f"\n页面停留: {final_url}  title={title[:40]!r}")
    print(f"抓到的接口请求 {len(hits)} 条")
    for w in WANT:
        sub = [h for h in hits if h[1] == w]
        print(f"  {w}: {len(sub)} 条" + (f"，首发于 +{sub[0][0]}ms" if sub else "（页面没发）"))

    import requests
    feed = [h for h in hits if h[1] in ("tab/feed", "module/feed")]
    if not feed:
        print("\n没有可复放的 feed URL，跳过复放")
        return
    u = feed[0][2]
    jar = {k: v for k, v in cookies}
    print(f"\n复放第一条：host={urlparse(u).netloc}  query 长度={len(urlparse(u).query)}")
    t = time.time()
    r = requests.get(u, headers={
        "User-Agent": UA,
        "Referer": "https://www.douyin.com/",
        "Cookie": "; ".join(f"{k}={v}" for k, v in jar.items()),
        "Accept": "application/json, text/plain, */*",
    }, timeout=20)
    cost = int((time.time() - t) * 1000)
    body = r.text
    print(f"HTTP {r.status_code} / {len(body)} 字节 / {cost}ms")
    try:
        j = json.loads(body)
        print(f"status_code={j.get('status_code')} aweme_list={len(j.get('aweme_list') or [])} "
              f"has_more={j.get('has_more')}")
    except Exception as e:
        print(f"不是 JSON：{e}；前 120 字：{body[:120]!r}")


if __name__ == "__main__":
    main()
