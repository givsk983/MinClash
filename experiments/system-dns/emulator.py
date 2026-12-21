"""Disposable lab AVD launcher. No USB transport, default adb server, snapshots or user AVDs."""
from build_lab import sdk, out
import os
from pathlib import Path
import socket
import subprocess
import sys

avd = out/"avd"
home = out/"home"
name = "MinClashIsolatedDNS34"
port = 5592
adbport = 5079
serial = "emulator-" + str(port)
env = dict(os.environ,ANDROID_AVD_HOME=str(avd),ANDROID_USER_HOME=str(home/".android"),
           ANDROID_SDK_HOME=str(home),ANDROID_ADB_SERVER_PORT=str(adbport),
           ADB_MDNS_AUTO_CONNECT="0",ADB_LOCAL_TRANSPORT_MAX_PORT=str(port+1),
           ANDROID_SDK_ROOT=str(sdk))
exe = sdk/"platform-tools/adb.exe"
adb = [str(exe),"-P",str(adbport),"-s",serial]

def run(*args,timeout=30):
    return subprocess.check_output([*adb,*args],env=env,timeout=timeout,encoding="utf8",errors="replace").strip()

def verify():
    if run("emu","avd","name").splitlines()[0].strip() != name or run("shell","getprop ro.kernel.qemu") != "1":
        raise RuntimeError("refusing non-lab device")

if __name__ == "__main__":
    image = out.parent/"pdns-image/x86_64"
    assert (image/"system.img").is_file()
    folder = avd/(name+".avd")
    folder.mkdir(exist_ok=True,parents=True)
    (home/".android").mkdir(exist_ok=True,parents=True)
    for p in (port,port+1,adbport):
        with socket.socket() as sock:
            sock.bind(("127.0.0.1",p))
    (avd/(name+".ini")).write_text(f"avd.ini.encoding=UTF-8\npath={folder}\ntarget=android-34\n")
    (folder/"config.ini").write_text(f"""AvdId = {name}
avd.ini.displayname = {name}
abi.type = x86_64
hw.cpu.arch = x86_64
hw.cpu.ncore = 2
hw.ramSize = 2048
hw.lcd.width = 720
hw.lcd.height = 1280
hw.lcd.density = 320
hw.gpu.enabled = yes
hw.gpu.mode = swiftshader
disk.dataPartition.size = 4294967296
image.sysdir.1 = {image}{os.sep}
tag.id = google_apis
tag.display = Google APIs
PlayStore.enabled = false
showDeviceFrame = no
fastboot.forceColdBoot = yes
""")
    subprocess.run([exe,"-P",str(adbport),"--one-device",serial,"start-server"],env=env,check=True)
    try:
        sys.exit(subprocess.call([sdk/"emulator/emulator.exe","-avd",name,"-port",str(port),
            "-no-window","-feature","-Vulkan","-no-snapshot","-no-audio","-no-boot-anim","-gpu","swiftshader_indirect",
            "-dns-server","127.0.0.2","-no-metrics"],env=env))
    finally:
        subprocess.run([exe,"-P",str(adbport),"kill-server"],env=env)
