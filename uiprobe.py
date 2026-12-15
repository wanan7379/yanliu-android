import subprocess, re, sys, time
ADB="/home/user/toolchain/android-sdk/platform-tools/adb"
def sh(*a):
    return subprocess.run([ADB,*a],capture_output=True,text=True).stdout
def dump():
    sh("shell","uiautomator","dump","/sdcard/u.xml")
    sh("pull","/sdcard/u.xml","/home/user/Doubao/chats/38451429259256834/u.xml")
    return open("/home/user/Doubao/chats/38451429259256834/u.xml").read()
def nodes(xml):
    out=[]
    for m in re.finditer(r'<node[^>]*>', xml):
        tag=m.group(0)
        g=lambda k: (re.search(rf'{k}="([^"]*)"',tag) or [None,'' ])[1] if re.search(rf'{k}="([^"]*)"',tag) else ''
        t=g('text'); d=g('content-desc'); b=g('bounds'); c=g('clickable')
        if t or d:
            out.append((t,d,b,c))
    return out
def tap(x,y):
    sh("shell","input","tap",str(x),str(y))
def tapText(sub, xml=None):
    xml = xml or dump()
    for t,d,b,c in nodes(xml):
        if sub in t or sub in d:
            nums=list(map(int,re.findall(r'\d+',b)))
            x=(nums[0]+nums[2])//2; y=(nums[1]+nums[3])//2
            tap(x,y); return True
    return False
def texts(xml=None):
    xml=xml or dump()
    return [t for t,d,b,c in nodes(xml) if t.strip()]
if __name__=="__main__":
    cmd=sys.argv[1]
    if cmd=="dump":
        for t in texts(): print(t)
    elif cmd=="tap":
        print(tapText(sys.argv[2]))
