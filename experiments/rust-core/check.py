"""Run the Rust outbound against a local ClashRS or Mihomo executable."""
import argparse
import http.client
import json
import socket
import subprocess
import tempfile
import time
from contextlib import closing
from pathlib import Path


def api(port, path):
    with closing(http.client.HTTPConnection("127.0.0.1", port, timeout=1)) as client:
        client.request("GET", path)
        response = client.getresponse()
        return response.status, response.read()


def run(core, probe, directory):
    # Reserve two distinct ephemeral ports until immediately before launch.
    with socket.socket() as socks, socket.socket() as api_socket:
        socks.bind(("127.0.0.1", 0))
        api_socket.bind(("127.0.0.1", 0))
        port, controller = socks.getsockname()[1], api_socket.getsockname()[1]
        config = directory / "config.yaml"
        config.write_text(
            f"socks-port: {port}\nexternal-controller: 127.0.0.1:{controller}\n"
            "bind-address: 127.0.0.1\nallow-lan: false\nmode: rule\nipv6: true\n"
            "dns: {enable: false}\ntun: {enable: false}\n"
            "rules: ['IP-CIDR,127.0.0.0/8,DIRECT,no-resolve', "
            "'IP-CIDR6,::1/128,DIRECT,no-resolve', 'MATCH,REJECT']\n",
            encoding="utf-8",
        )

    log_path = directory / "core.log"
    with log_path.open("w+b") as log:
        process = subprocess.Popen(
            [core, "-d", directory, "-f", config], cwd=directory,
            stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT,
        )
        try:
            deadline = time.monotonic() + 15
            while time.monotonic() < deadline and process.poll() is None:
                try:
                    status, body = api(controller, "/version")
                except OSError:
                    time.sleep(0.05)
                    continue
                if status == 200 and "version" in json.loads(body):
                    print("GET /version:", json.loads(body)["version"], flush=True)
                    break
            else:
                raise RuntimeError("controller did not start")
            status, body = api(controller, "/configs")
            if status != 200 or json.loads(body).get("mode", "").lower() != "rule":
                raise RuntimeError("GET /configs did not report rule mode")
            print("GET /configs: rule", flush=True)
            status, _ = api(controller, "/minclash/statistics")
            print("GET /minclash/statistics:", status, flush=True)
            subprocess.run([probe, f"127.0.0.1:{port}"], check=True, timeout=15)
        except Exception:
            log.seek(0)
            print(log.read().decode("utf-8", errors="replace"))
            raise
        finally:
            if process.poll() is None:
                process.kill()
            process.wait(timeout=5)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("core", type=Path)
    parser.add_argument("probe", type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as temporary:
        run(args.core.resolve(strict=True), args.probe.resolve(strict=True), Path(temporary))
