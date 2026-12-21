"""Build only lab APKs and root helper. No device commands."""
from pathlib import Path
import os
import subprocess
import zipfile

source = Path(__file__).resolve().parent
out = source.parents[1]/"build/system-dns"
sdk = Path(os.environ["ANDROID_HOME"])
tools = sdk/"build-tools/36.0.0"
android = sdk/"platforms/android-36/android.jar"

def run(*args):
    subprocess.run(args, check=True)

def dex(name):
    tmp = out/name
    tmp.mkdir(exist_ok=True,parents=True)
    run("javac","-encoding","UTF-8","--release","17","-classpath",android,"-d",tmp,source/(name+".java"))
    run("java","-cp",tools/"lib/d8.jar","com.android.tools.r8.D8","--min-api","31","--lib",android,
        "--output",tmp,*tmp.rglob("*.class"))
    return tmp/"classes.dex"

if __name__ == "__main__":
    dex("ResolverNetwork")
    query = dex("Query")
    for letter in ("a","b"):
        manifest = out/"AndroidManifest.xml"
        manifest.write_text(f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android"
            android:versionCode="1" android:versionName="0.1-test" package="io.minclash.dnslab.{letter}">
            <uses-sdk android:minSdkVersion="31" android:targetSdkVersion="34"/>
            <uses-permission android:name="android.permission.INTERNET"/>
            <application android:allowBackup="false" android:label="MinClash DNS {letter}">
            <activity android:name="io.minclash.dnslab.Query$Foreground" android:exported="true">
            <intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter>
            </activity>
            <receiver android:name="io.minclash.dnslab.Query" android:exported="true"/>
            </application></manifest>""",encoding="utf8")
        base = out/"unsigned.apk"
        run(tools/"aapt2.exe","link","-I",android,"--manifest",manifest,"-o",base)
        with zipfile.ZipFile(base,"a") as z:
            z.write(query,"classes.dex",compress_type=zipfile.ZIP_DEFLATED)
        key = out/"fixture.jks"
        if not key.exists():
            run("keytool","-genkeypair","-keystore",key,"-alias","lab","-storepass","android",
                "-keypass","android","-keyalg","RSA","-dname","CN=MinClash Emulator Test","-validity","365")
        run("java","-jar",tools/"lib/apksigner.jar","sign","--ks",key,"--ks-pass","pass:android",
            "--v4-signing-enabled","false","--out",out/(letter+".apk"),base)
