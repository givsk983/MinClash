"""Two real Android package UIDs, default resolver, no forced network binding."""
import concurrent.futures
import http.client
import json
import re
import secrets
import subprocess
import time
from contextlib import contextmanager
from pathlib import Path
from emulator import adb, env, run, verify, out

work = "/data/local/tmp/mc-dns-lab"
config = Path(__file__).with_name("profile.yaml")
package = "io.minclash.dnslab."
main = "io.minclash.dnslab.ResolverNetwork"
cl = f"CLASSPATH={work}/classes.dex:/apex/com.android.tethering/javalib/service-connectivity.jar:/system/framework/services.jar"
helper = f"{cl} app_process /system/bin {main}"

def shell(cmd):
    return run("shell",cmd)

def query(letter, name, expected=None, cold=True):
    if cold: shell("am force-stop " + package+letter)
    text = shell(f"am broadcast --user 0 -f 0x20 -n {package}{letter}/io.minclash.dnslab.Query --es name {name}.test")
    line = text.splitlines()[-1]
    print(letter, name, line, flush=True)
    assert "uid=" in line and (not expected or expected in line), text
    return line

def switch(target):
    connection = http.client.HTTPConnection("127.0.0.1",15567,timeout=4)
    connection.request("PUT","/proxies/%E7%A7%81%E4%BA%BA%E5%87%BA%E5%8F%A3",json.dumps({"name":target}),
                       {"Content-Type":"application/json"})
    result=connection.getresponse()
    assert result.status in (200,204),result.read()
    connection.close()
    print("selected",target,flush=True)

def install():
    verify()
    assert shell("id -u")=="0"
    shell(f"mkdir -p {work}")
    for letter in "ab":
        assert "Success" in run("install","-r",out/(letter+".apk"),timeout=90)
    core = out/"lab-core/x86_64-linux-android"
    for f in (out/"ResolverNetwork/classes.dex",core/"meow",core/"libc++_shared.so",config):
        run("push",f,work+"/"+f.name)
    shell(f"chmod 755 {work}/meow && chmod 444 {work}/classes.dex")
    print(shell(helper))

@contextmanager
def tunnel():
    cmd = f"cd {work} && export LD_LIBRARY_PATH={work} MINCLASH_MODULE_TRIAL=1 && exec ./meow -d {work} -f {work}/profile.yaml --ext-ctl-unix {work}/ctl"
    core = subprocess.Popen([*adb,"shell","-T",cmd],env=env,stdout=open(out/"core.log","wb"),stderr=subprocess.STDOUT)
    try:
        for _ in range(80):
            if core.poll() is not None: raise RuntimeError((out/"core.log").read_text(errors="replace")[-1000:])
            if shell(f"if [ -S {work}/ctl ] && [ -e /sys/class/net/minclash0 ]; then echo ok; fi")=="ok": break
            time.sleep(.15)
        else: raise TimeoutError("TUN not ready")
        run("forward","--no-rebind","tcp:15567","localfilesystem:"+work+"/ctl")
        # No default route changes. Only the resolver's test destination enters the TUN.
        shell("ip route add 192.0.2.53/32 dev minclash0 table 20882")
        shell("ip rule add pref 8788 to 192.0.2.53/32 lookup 20882")
        try:
            yield
        finally:
            shell("ip rule del pref 8788 to 192.0.2.53/32 lookup 20882")
    finally:
        if core.poll() is None:
            shell(f'for pid in $(pidof meow); do [ "$(readlink /proc/$pid/exe)" = "{work}/meow" ] && kill "$pid"; done')
            core.wait(timeout=10)
        run("forward","--remove","tcp:15567")

@contextmanager
def network():
    proc = subprocess.Popen([*adb,"shell","-T",helper+" 192.0.2.53"],env=env,stdin=subprocess.PIPE,
                            stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,encoding="utf8",errors="replace")
    def wait(expected):
        for line in proc.stdout:
            print(line.strip(),flush=True)
            if line.strip()==expected: return
        raise RuntimeError("missing acknowledgement "+expected)
    def send(cmd):
        print(cmd,file=proc.stdin,flush=True)
        wait("OK "+cmd)
    try:
        wait("READY")
        yield send
    finally:
        proc.stdin.close()
        if proc.poll() is None: wait("CLOSED")
        proc.wait(timeout=8)

def check():
    verify()
    assert shell("id -u")=="0"
    uid = lambda l: re.search(r"uid:(\d+)",shell("cmd package list packages -U "+package+l)).group(1)
    a,b=uid("a"),uid("b")
    assert a != b and min(int(a),int(b))>=10000
    print("UIDs",a,b,flush=True)
    tag = "mc-"+secrets.token_hex(4)
    normal,private,other="192.0.2.10","192.0.2.11","192.0.2.12"
    query("b",tag,normal)
    query("a",tag,normal)
    with tunnel(),network() as send:
        switch("labA")
        # Populate the Java cache immediately before changing the UID policy.
        query("a",tag,normal,cold=False)
        send("+"+a)
        query("a",tag,cold=False)
        query("a",tag,private)
        query("b",tag,normal)
        query("a",tag+"-reverse",private)
        query("b",tag+"-reverse",normal)
        with concurrent.futures.ThreadPoolExecutor(2) as pool:
            calls=[pool.submit(query,l,tag+"-concurrent",ip) for l,ip in [("a",private),("b",normal)]]
            for task in calls: task.result()
        switch("labB")
        started=time.monotonic()
        while True:
            value = query("a",tag+"-concurrent",cold=False)
            if other in value: break
            assert private in value and time.monotonic()-started<6, value
            time.sleep(.12)
        print("warm process B observed after ms",round((time.monotonic()-started)*1000))
        query("a",tag+"-concurrent",other)
        query("b",tag+"-concurrent",normal)
        switch("dead")
        query("a",tag+"-offline","UnknownHostException")
        query("b",tag+"-offline",normal)
        switch("labA")
        query("a",tag+"-recover",private)
        send("-"+a)
        query("a",tag,normal)
    query("b",tag,normal)

if __name__ == "__main__":
    import sys
    if sys.argv[1:] == ["install"]: install()
    else: check()
