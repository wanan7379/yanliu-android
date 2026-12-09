#!/usr/bin/env python3
"""砚听模拟器巡检脚本：uiautomator dump -> 解析节点 -> 点按/滑动/截图。
所有动作靠真实节点 text/content-desc 定位，不用硬编码坐标。
"""
import os, re, subprocess, sys, time, xml.etree.ElementTree as ET

SDK = "/home/user/toolchain/android-sdk"
ADB = f"{SDK}/platform-tools/adb"
OUT = "/home/user/Doubao/chats/38451429259256834/reports/yanting-0.13.13/shots"
PKG = "com.yanchi.music"


def sh(*args, timeout=180):
    return subprocess.run([ADB, *args], capture_output=True, text=True, timeout=timeout)


def shell(cmd, timeout=180):
    return sh("shell", cmd, timeout=timeout)


def wait_boot(limit=1200):
    t0 = time.time()
    while time.time() - t0 < limit:
        p = shell("getprop sys.boot_completed").stdout.strip()
        if p == "1":
            return True
        time.sleep(10)
    return False


def dump():
    """返回 (root, rawxml)。节点用 index 路径定位。"""
    for _ in range(4):
        shell("rm -f /data/local/tmp/ui.xml")
        r = shell("uiautomator dump /data/local/tmp/ui.xml")
        if "dumped" in (r.stdout + r.stderr):
            break
        time.sleep(2)
    xml = shell("cat /data/local/tmp/ui.xml").stdout
    if not xml.strip().startswith("<?xml"):
        return None, ""
    return ET.fromstring(xml), xml


def bounds(node):
    b = node.get("bounds") or ""
    m = re.findall(r"-?\d+", b)
    if len(m) != 4:
        return None
    x1, y1, x2, y2 = map(int, m)
    return x1, y1, x2, y2


def center(node):
    b = bounds(node)
    if not b:
        return None
    return ((b[0] + b[2]) // 2, (b[1] + b[3]) // 2)


def find(root, text=None, contains=None, desc=None, verbose=False):
    for n in root.iter("node"):
        t = n.get("text") or ""
        d = n.get("content-desc") or ""
        if text is not None and t == text:
            return n
        if desc is not None and d == desc:
            return n
        if contains is not None and (contains in t or contains in d):
            return n
    if verbose:
        for n in root.iter("node"):
            t, d = n.get("text") or "", n.get("content-desc") or ""
            if t or d:
                print("   node:", repr(t), repr(d), n.get("bounds"), n.get("class"))
    return None


def tap(node=None, xy=None, label=""):
    if xy is None:
        xy = center(node)
    if not xy:
        print(f"!! tap 失败 无坐标: {label}")
        return False
    shell(f"input tap {xy[0]} {xy[1]}")
    print(f"tap {label or xy} -> {xy}")
    time.sleep(1.2)
    return True


def tap_text(contains=None, text=None, desc=None, label=None, verbose=False):
    root, _ = dump()
    if root is None:
        print("!! dump 失败")
        return False
    n = find(root, text=text, contains=contains, desc=desc)
    if n is None:
        print(f"!! 找不到节点: {label or contains or text or desc}")
        if verbose:
            find(root, verbose=True)
        return False
    return tap(n, label=label or contains or text or desc)


def screenshot(name):
    os.makedirs(OUT, exist_ok=True)
    p = f"{OUT}/{name}.png"
    sh("exec-out", f"screencap -p > {p}", timeout=120)
    if not os.path.exists(p) or os.path.getsize(p) < 20000:
        # exec-out 重定向在部分 shell 下不吃，退回 pull
        shell("screencap -p /data/local/tmp/s.png")
        sh("pull", "/data/local/tmp/s.png", p)
    print("shot", name, os.path.getsize(p) if os.path.exists(p) else "MISSING")
    return p


def swipe(x1, y1, x2, y2, dur=300):
    shell(f"input swipe {x1} {y1} {x2} {y2} {dur}")
    time.sleep(1.0)


def texts():
    root, _ = dump()
    if root is None:
        return []
    out = []
    for n in root.iter("node"):
        t = (n.get("text") or "").strip()
        d = (n.get("content-desc") or "").strip()
        if t or d:
            out.append((t, d, n.get("bounds"), n.get("clickable")))
    return out


if __name__ == "__main__":
    cmd = sys.argv[1]
    if cmd == "boot":
        print("BOOTED" if wait_boot() else "TIMEOUT")
    elif cmd == "dump":
        for t in texts():
            print(t)
    elif cmd == "shot":
        screenshot(sys.argv[2])
    elif cmd == "tap":
        tap_text(contains=sys.argv[2], verbose=True)
    elif cmd == "swipe":
        swipe(*map(int, sys.argv[2:7]))
