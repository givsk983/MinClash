"""Run the production hot reload dispatcher and recovery on an isolated Android Mihomo.

Run LiveRoutingCheck first, then this script with the ADB serial. The installed
Mihomo is used as an executable only. The fixture has no TUN, DNS or external traffic.
"""
import argparse
import base64
import concurrent.futures
import hashlib
import json
from pathlib import Path
import secrets
import shlex
import socket
import subprocess
import tempfile
import time


ROOT = Path(__file__).resolve().parents[1]
INSTALLED = '/data/adb/modules/minclash'
FIXTURES = ROOT / 'build/checks-0.2.3'
TOKEN = '0123456789abcdef' * 2


def digest(data):
    return hashlib.sha256(data).hexdigest()


def packet(saved, runtime, previous):
    return f'{len(saved)}\n{len(runtime)}\n{digest(previous)}:{TOKEN}\n'.encode() + saved + runtime


class DeviceCommandError(subprocess.CalledProcessError):
    def __str__(self):
        return f'Android command exited {self.returncode}: stdout={self.stdout!r}, stderr={self.stderr!r}'


class Android:
    def __init__(self, adb, serial):
        self.adb = [adb, '-s', serial]
        self.directory = self.run('shell', '-T', 'mktemp -d /data/local/tmp/mcp.XXXXXXXX',
                                  check=True).stdout.decode().strip()
        suffix = self.directory.removeprefix('/data/local/tmp/mcp.')
        if self.directory == suffix or len(suffix) != 8 or not suffix.isalnum():
            raise RuntimeError(f'Unexpected fixture directory: {self.directory!r}')

    def run(self, *args, **kwargs):
        return subprocess.run(self.adb + list(args), capture_output=True, timeout=25, **kwargs)

    def command(self, script):
        return self.adb + ['shell', '-T', 'su -c ' + shlex.quote(script)]

    def push_input(self, data):
        remote = f'{self.directory}/stdin.{secrets.token_hex(8)}'
        with tempfile.TemporaryDirectory(dir=ROOT / 'build') as directory:
            local = Path(directory) / 'stdin'
            local.write_bytes(data)
            self.run('push', str(local), remote, check=True)
        return remote

    def shell(self, script, data=None, check=True):
        remote = self.push_input(data) if data is not None else None
        try:
            if remote is not None:
                script = f'exec 0<{remote}\n{script}'
            result = subprocess.run(self.command(script), stdin=subprocess.DEVNULL, capture_output=True, timeout=25)
        finally:
            if remote is not None:
                self.run('shell', '-T', f'rm -f {remote}')
        if check and result.returncode:
            raise DeviceCommandError(result.returncode, result.args, result.stdout, result.stderr)
        return result

    def write(self, name, content):
        self.shell(f'cat > {self.directory}/{name}', content)

    def read(self, name):
        return base64.b64decode(self.shell(f'base64 < {self.directory}/{name}').stdout)

    def script(self, filename):
        return (FIXTURES / filename).read_text(encoding='utf-8').replace(INSTALLED, self.directory) \
            .replace('/data/adb/minclash', self.directory)

    def api(self, path):
        request = f'GET {path} HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n\r\n'.encode()
        reply = self.shell(f'{self.directory}/bin/socket-request {self.directory}/control.sock', request)
        headers, separator, body = reply.stdout.replace(b'\r\r\n', b'\r\n').partition(b'\r\n\r\n')
        if not separator or headers.split()[1:2] != [b'200']:
            raise ValueError(f'Invalid controller reply: stdout={reply.stdout[:160]!r}, stderr={reply.stderr[:160]!r}')
        return json.loads(body)

    def core_pid(self):
        return int(self.read('core.pid').split()[0])

    def start_core(self):
        work = self.directory
        self.shell(f'rm -f {work}/control.sock; '
                   f'{INSTALLED}/bin/mihomo -d {work} -f {work}/config.yaml -ext-ctl-unix {work}/control.sock '
                   f'</dev/null >{work}/core.log 2>&1 & pid=$!; '
                   f'printf "%s %s %s\n" "$pid" "$(awk \'{{print $22}}\' /proc/$pid/stat)" '
                   f'"$(cat /proc/sys/kernel/random/boot_id)" > {work}/core.pid')
        deadline = time.monotonic() + 8
        last_error = None
        while time.monotonic() < deadline:
            try:
                return self.api('/configs')
            except (subprocess.CalledProcessError, ValueError) as error:
                last_error = error
                time.sleep(0.1)
        raise RuntimeError(f'Isolated Mihomo did not start: {self.read("core.log")!r}') from last_error

    def stop_core(self):
        work = self.directory
        self.shell(f'if read -r pid stamp boot < {work}/core.pid; then '
                   'if [ "$(awk \'{print $22}\' /proc/$pid/stat 2>/dev/null)" = "$stamp" ]; then '
                   'kill -KILL "$pid" 2>/dev/null || true; fi; fi; '
                   f'rm -f {work}/core.pid {work}/control.sock', check=False)

    def close(self):
        self.stop_core()
        self.shell(f'rm -rf {self.directory}')


def failure(result, marker):
    assert result.returncode != 0 and result.stdout.strip() == marker.encode(), result


def wait_for(condition):
    deadline = time.monotonic() + 5
    while time.monotonic() < deadline:
        if condition():
            return
        time.sleep(0.05)
    raise AssertionError('Fixture did not reach the expected state')


def start_interrupted_write(device, core_pid, dispatch, request):
    work = device.directory
    device.shell(f'rm -f {work}/routing-live.pending; kill -STOP {core_pid}')
    remote = device.push_input(request)
    script = f'exec 0<{remote}\necho $$ > {work}/writer.pid\n{dispatch}'
    return subprocess.Popen(device.command(script), stdin=subprocess.DEVNULL,
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE)


def check(args):
    device = Android(args.adb, args.serial)
    work = device.directory
    authorization = f'{work}/routing-apply.token'
    reverse_port = host_forward = None
    try:
        device.run('push', str(args.helper), f'{work}/live-profile', check=True)
        checksum = device.shell(f'sha256sum {work}/live-profile').stdout.decode().split()[0]
        assert checksum == digest(args.helper.read_bytes()), checksum
        device.shell(f'mkdir {work}/bin; mv {work}/live-profile {work}/bin/live-profile')
        device.shell(f'cp {INSTALLED}/bin/socket-request {work}/bin/ && chmod 755 {work}/bin/*')
        device.write('root-env.sh', (ROOT / 'module/root-env.sh').read_bytes())
        device.write('state', b'running\n')
        device.write('routing-apply.token', (TOKEN + '\n').encode())
        dispatch = device.script('live-dispatch.sh')
        recovery = device.script('live-recovery.sh')
        assert device.shell(f'{work}/bin/live-profile --protocol').stdout.strip() == b'1'

        proxy = 20000 + secrets.randbelow(20000)
        source = f'''mode: rule
log-level: silent
mixed-port: {proxy}
bind-address: 127.0.0.1
tun: {{enable: false}}
dns: {{enable: false}}
rules: ['MATCH,DIRECT']
'''.encode()
        saved = source + ('# 保存 "反斜线\\"\t😀\n' * 8000).encode()
        runtime = saved.replace(b'mode: rule', b'mode: global')
        device.write('config.yaml', source)
        assert device.start_core()['mode'] == 'rule'
        pid = device.core_pid()
        with socket.create_server(('127.0.0.1', 0)) as server:
            server.settimeout(5)
            reverse_port = int(device.run('reverse', 'tcp:0', f'tcp:{server.getsockname()[1]}', check=True).stdout)
            host_forward = int(device.run('forward', 'tcp:0', f'tcp:{proxy}', check=True).stdout)
            with socket.create_connection(('127.0.0.1', host_forward), 5) as client, client.makefile('rb') as response:
                target = f'127.0.0.1:{reverse_port}'
                client.sendall(f'CONNECT {target} HTTP/1.1\r\nHost: {target}\r\n\r\n'.encode())
                upstream, _ = server.accept()
                with upstream, upstream.makefile('rb') as received:
                    upstream.settimeout(5)
                    assert response.readline().split()[1] == b'200'
                    while response.readline() not in (b'\r\n', b''):
                        pass
                    client.sendall(b'before\n')
                    assert received.readline() == b'before\n'
                    device.shell(dispatch, packet(saved, runtime, source))
                    client.sendall(b'after\n')
                    assert received.readline() == b'after\n'
        assert device.core_pid() == pid and device.api('/configs')['mode'] == 'global'
        assert device.read('config.yaml') == saved
        print('PASS: real Mihomo reload preserves the PID, established TCP connection, and exact persistent UTF-8.', flush=True)

        next_profile = saved + b'# next\n'
        next_packet = packet(next_profile, next_profile, saved)
        for malformed in (next_packet[:-1], next_packet + b'X', b'2097153\n1\n'):
            failure(device.shell(dispatch, malformed, check=False), 'MINCLASH_LIVE_UNCHANGED')
        failure(device.shell(dispatch, packet(source, source, source), check=False), 'MINCLASH_LIVE_UNCHANGED_PROFILE')
        failure(device.shell(dispatch, packet(next_profile, b'invalid: [', saved), check=False),
                'MINCLASH_LIVE_UNCHANGED_REJECTED')
        assert device.read('config.yaml') == saved and device.api('/configs')['mode'] == 'global'
        assert device.shell(f'test ! -e {work}/routing-live.pending').returncode == 0

        for flock in ('/system/bin/flock', '"$BB" flock'):
            lock = (f'. {work}/root-env.sh; exec 9>{work}/action.lock; '
                    f'{flock} -n 9 9>&9 || exit 1; echo locked; sleep 4')
            if flock.startswith('/') and device.shell(f'test -x {flock}', check=False).returncode:
                continue
            with subprocess.Popen(device.command(lock), stdout=subprocess.PIPE, stderr=subprocess.PIPE) as holder:
                assert holder.stdout.readline().strip() == b'locked'
                failure(device.shell(dispatch, next_packet, check=False), 'MINCLASH_LIVE_UNCHANGED_BUSY')
                assert holder.wait(10) == 0
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            writes = [pool.submit(device.shell, dispatch, next_packet, False) for _ in range(2)]
            results = sorted((write.result() for write in writes), key=lambda result: result.returncode)
        assert results[0].returncode == 0, results
        failure(results[1], 'MINCLASH_LIVE_UNCHANGED_PROFILE')
        assert device.read('config.yaml') == next_profile
        print('PASS: malformed/stale/rejected updates leave the live profile unchanged; system flock, BusyBox flock and competing saves exclude each other.', flush=True)

        # Remove the temporary file after the intent is durable, then let Mihomo acknowledge
        # the reload. This makes the final rename fail after the live configuration changes.
        with start_interrupted_write(device, pid, dispatch, packet(source, runtime, next_profile)) as writer:
            wait_for(lambda: device.shell(f'test -s {work}/routing-live.pending', check=False).returncode == 0)
            device.shell(f'rm {work}/.live-profile.new && kill -CONT {pid}')
            assert writer.wait(12) != 0
            assert writer.stdout.read().strip() == b'MINCLASH_LIVE_UNCERTAIN'
        assert device.api('/configs')['mode'] == 'global'
        assert device.read('config.yaml') == next_profile
        state = device.shell(recovery, (TOKEN + '\n').encode()).stdout.decode().splitlines()
        assert state == [digest(next_profile), '1'], state
        device.stop_core()
        assert device.start_core()['mode'] == 'rule'
        pid = device.core_pid()
        device.write('routing-apply.token', (TOKEN + '\n').encode())
        print('PASS: a failed rename after Mihomo acknowledges the reload preserves the previous disk copy and reports uncertain runtime.', flush=True)

        with start_interrupted_write(device, pid, dispatch, packet(source, source, next_profile)) as writer:
            wait_for(lambda: device.shell(f'test -s {work}/routing-live.pending', check=False).returncode == 0)
            assert writer.wait(12) != 0
            assert writer.stdout.read().strip() == b'MINCLASH_LIVE_UNCERTAIN'
        state = device.shell(recovery, (TOKEN + '\n').encode()).stdout.decode().splitlines()
        assert state == [digest(next_profile), '1'], state
        device.stop_core()
        assert device.start_core()['mode'] == 'rule'
        pid = device.core_pid()
        device.write('routing-apply.token', (TOKEN + '\n').encode())
        print('PASS: a stalled controller times out and leaves a recoverable record without replacing the old profile.', flush=True)

        # Kill the writer after it records its intent, leaving the App's existing recovery
        # code to handle the unacknowledged request.
        with start_interrupted_write(device, pid, dispatch, packet(source, source, next_profile)) as writer:
            wait_for(lambda: device.shell(f'test -s {work}/routing-live.pending', check=False).returncode == 0)
            writer_pid = int(device.read('writer.pid'))
            device.shell(f'kill -KILL {writer_pid}')
            assert writer.wait(10) != 0
        state = device.shell(recovery, (TOKEN + '\n').encode()).stdout.decode().splitlines()
        assert state == [digest(next_profile), '1'], state
        assert device.shell(f'test ! -e {authorization}').returncode == 0
        assert device.read('config.yaml') == next_profile
        device.stop_core()
        state = device.shell(recovery, (TOKEN + '\n').encode()).stdout.decode().splitlines()
        assert state == [digest(next_profile), '0'], state
        assert device.start_core()['mode'] == 'rule'
        device.write('routing-apply.token', (TOKEN + '\n').encode())
        device.shell(dispatch, packet(source, source, next_profile))
        assert device.shell(f'test ! -e {work}/.live-profile.new').returncode == 0
        print('PASS: forced writer death leaves recoverable intent; recovery revokes the stale token and restart uses the previous persistent profile.', flush=True)

        device.shell(f'mv {work}/bin/live-profile {work}/bin/native')
        extended = source + b'# legacy shell\n'
        device.shell(dispatch, packet(extended, extended, source))
        assert device.read('config.yaml') == extended
        device.write('bin/live-profile', b'#!/system/bin/sh\nprintf "2\\n"\n')
        device.shell(f'chmod 755 {work}/bin/live-profile')
        device.shell(dispatch, packet(source, source, extended))
        assert device.read('config.yaml') == source
        print('PASS: the App falls back when the helper is missing or advertises a different protocol.', flush=True)
    finally:
        if host_forward is not None:
            device.run('forward', '--remove', f'tcp:{host_forward}')
        if reverse_port is not None:
            device.run('reverse', '--remove', f'tcp:{reverse_port}')
        device.close()


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('serial')
    parser.add_argument('--adb', default='adb')
    parser.add_argument('--helper', type=Path, default=ROOT / 'build/live-profile')
    check(parser.parse_args())
