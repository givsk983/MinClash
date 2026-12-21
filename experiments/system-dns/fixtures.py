"""Loopback-only DNS and SOCKS5/DoH fixtures. No upstream network access."""
import socketserver
import ssl
import struct
import threading
from http.server import BaseHTTPRequestHandler
from build_lab import out

def reply(request, index):
    # Single ordinary IN question. Never log arbitrary names, including emulator background traffic.
    pos = 12
    labels = []
    while request[pos]:
        n = request[pos]
        if n > 63:
            raise ValueError("compressed test question")
        labels.append(request[pos+1:pos+1+n].lower())
        pos += n+1
    kind, cls = struct.unpack_from("!HH", request, pos+1)
    valid = len(labels) == 2 and labels[-1] == b"test" and labels[0].startswith(b"mc-") and cls == 1
    answer = valid and kind == 1
    if valid:
        print("dns",index,labels[0].decode("ascii"),kind,flush=True)
    flags = 0x8180 if valid else 0x8183
    head = request[:2]+struct.pack("!HHHHH",flags,1,int(answer),0,0)+request[12:pos+5]
    return head + (bytes.fromhex("c00c00010001000000780004c00002")+bytes([10+index]) if answer else b"")

class Ordinary(socketserver.BaseRequestHandler):
    def handle(self):
        q, socket = self.request
        socket.sendto(reply(q,0),self.client_address)

class Doh(BaseHTTPRequestHandler):
    def log_message(self,*args): pass
    def do_POST(self):
        if self.path != "/dns-query": return self.send_error(404)
        q = self.rfile.read(int(self.headers["Content-Length"]))
        data = reply(q,self.server.index)
        self.send_response(200)
        self.send_header("Content-Type","application/dns-message")
        self.send_header("Content-Length",str(len(data)))
        self.end_headers()
        self.wfile.write(data)

class Socks(socketserver.BaseRequestHandler):
    def handle(self):
        conn = self.request
        conn.settimeout(8)
        with conn.makefile("rb", buffering=0) as f:
            def read(n):
                data = b""
                while len(data) < n:
                    part = f.read(n-len(data))
                    if not part: raise EOFError()
                    data += part
                return data
            if read(1) != b"\5": return
            if 0 not in read(read(1)[0]): return
            conn.sendall(b"\5\0")
            if read(3) != b"\5\1\0": return
            typ = read(1)[0]
            if typ == 1: target = read(4) == b"\1\1\1\1"
            elif typ == 3: target = read(read(1)[0]) == b"1.1.1.1"
            else: return
            if not target or read(2) != b"\1\xbb": return
            print("proxy",self.server.index,"1.1.1.1:443",flush=True)
            conn.sendall(b"\5\0\0\1\x7f\0\0\1\0\0")
        with self.server.context.wrap_socket(conn,server_side=True) as tls:
            Doh(tls,self.client_address,self.server)

if __name__ == "__main__":
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(out/"cert.pem",out/"key.pem")
    for i in [1,2]:
        server = socketserver.ThreadingTCPServer(("127.0.0.1",15450+i),Socks)
        server.index = i
        server.context = context
        threading.Thread(target=server.serve_forever,daemon=True).start()
    with socketserver.UDPServer(("127.0.0.2",53),Ordinary) as server:
        print("READY",flush=True)
        server.serve_forever()
