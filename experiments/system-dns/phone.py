"""Android 16 fixture-only DNS test. Requires a dedicated serial, two installed probe APKs and helper dex."""
import concurrent.futures
import secrets
import subprocess
import sys
import time

adb = ["adb","-s",sys.argv[1]]
prefix = "io.minclash.dnslab."
classpath = "/data/local/tmp/mc-dnslab-64520/classes.dex:/apex/com.android.tethering/javalib/service-connectivity.jar:/system/framework/services.jar"
cmd = "su -c 'CLASSPATH="+classpath+" app_process /system/bin io.minclash.dnslab.ResolverNetwork fixtures'"
if "--proxy" in sys.argv: cmd=cmd.replace(" fixtures"," proxy")
proc = subprocess.Popen([*adb,"shell","-T",cmd],stdin=subprocess.PIPE,stdout=subprocess.PIPE,
                        stderr=subprocess.STDOUT,text=True,encoding="utf8",errors="replace")
def wait(token):
    for line in proc.stdout:
        print(line.strip(),flush=True)
        if line.startswith(token): return
    raise RuntimeError(token)
def send(s):
    print(s,file=proc.stdin,flush=True)
    wait("OK "+s)
def shell(s):
    return subprocess.check_output([*adb,"shell",s],timeout=15,text=True,encoding="utf8",errors="replace")
tag="mc-"+secrets.token_hex(4)
def ask(letter,expected,suffix="",cold=True):
    pkg=prefix+letter
    if cold: shell("am force-stop "+pkg)
    line=shell(f"am broadcast --user 0 -f 0x20 -n {pkg}/io.minclash.dnslab.Query --es name {tag}{suffix}.test").strip().splitlines()[-1]
    print(letter,line,flush=True)
    assert "uid=" in line and (not expected or expected in line),line
    return line
normal,first,second="192.0.2.10","192.0.2.11","192.0.2.12"
try:
    wait("READY")
    ask("b",normal)
    ask("a",normal)
    send("split")
    ask("a",None,cold=False)
    ask("a",first)
    ask("b",normal)
    ask("a",first,"-rev")
    ask("b",normal,"-rev")
    with concurrent.futures.ThreadPoolExecutor(2) as pool:
        jobs=[pool.submit(ask,l,ip,"-parallel") for l,ip in [("a",first),("b",normal)]]
        for j in jobs: j.result()
    send("switch")
    start=time.monotonic()
    while second not in ask("a",None,"-parallel",False):
        assert time.monotonic()-start<6
        time.sleep(.15)
    print("warm switch ms",round((time.monotonic()-start)*1000))
    ask("a",second)
    ask("b",normal)
    send("fail")
    ask("a","UnknownHostException","-fail")
    ask("b",normal,"-fail")
    send("recover")
    ask("a",first,"-recover")
    send("join")
    ask("a",normal)
finally:
    proc.stdin.close()
    for line in proc.stdout: print(line.strip())
    assert proc.wait(timeout=10)==0
