"""Loopback TLS relay for the Iskra X Android instrumentation probe."""

import base64
import hashlib
import http.server
import json
import ssl
import struct
import sys


HOST = 'relay-fixture.invalid'
MAX_FRAME = 128 * 1024
GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11'
PLAINTEXT = 'Synthetic Android pinned relay text'


class Relay(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def do_GET(self):
        self.close_connection = True
        self.connection.settimeout(4)
        key = self.headers.get('Sec-WebSocket-Key')
        if self.path != '/' or self.headers.get('Upgrade', '').lower() != 'websocket' or not key:
            self.send_error(400)
            return
        proof = hashlib.sha1((key + GUID).encode('ascii')).digest()
        self.send_response(101)
        self.send_header('Upgrade', 'websocket')
        self.send_header('Connection', 'Upgrade')
        self.send_header('Sec-WebSocket-Accept', base64.b64encode(proof).decode('ascii'))
        self.end_headers()
        try:
            while (body := self.read_text()) is not None:
                message = json.loads(body)
                if message[0] == 'EVENT':
                    event = message[1]
                    if PLAINTEXT in body or not event['content'] or len(event['sig']) != 128:
                        raise ValueError('invalid encrypted event')
                    fields = [0, event['pubkey'], event['created_at'], event['kind'], event['tags'], event['content']]
                    canonical = json.dumps(fields, ensure_ascii=False, separators=(',', ':')).encode()
                    if hashlib.sha256(canonical).hexdigest() != event['id']:
                        raise ValueError('invalid event identity')
                    print(f"EVENT {event['id']}", flush=True)
                    self.write_text(['OK', event['id'], True, ''])
                elif message[0] == 'REQ':
                    print('REQ', flush=True)
                    self.write_text(['EOSE', message[1]])
                elif message[0] == 'CLOSE':
                    return
                else:
                    raise ValueError('unexpected NIP-01 message')
        except (BrokenPipeError, ConnectionResetError, TimeoutError, ssl.SSLError):
            return

    def read_exact(self, size):
        result = self.rfile.read(size)
        if len(result) != size:
            raise ConnectionResetError()
        return result

    def read_text(self):
        head = self.rfile.read(2)
        if not head or head[0] == 0x88:
            return None
        if len(head) != 2 or head[0] != 0x81 or not head[1] & 0x80:
            raise ValueError('expected one masked text frame')
        size = head[1] & 0x7f
        if size in (126, 127):
            size = int.from_bytes(self.read_exact(2 if size == 126 else 8), 'big')
        if size > MAX_FRAME:
            raise ValueError('request too large')
        mask = self.read_exact(4)
        return bytes(byte ^ mask[index % 4] for index, byte in enumerate(self.read_exact(size))).decode()

    def write_text(self, message):
        body = json.dumps(message, separators=(',', ':')).encode()
        length = bytes([len(body)]) if len(body) < 126 else b'\x7e' + struct.pack('!H', len(body))
        self.wfile.write(b'\x81' + length + body)


def require_sni(_socket, name, _context):
    if name != HOST:
        return ssl.ALERT_DESCRIPTION_UNRECOGNIZED_NAME


if __name__ == '__main__':
    port, cert, key = sys.argv[1:]
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(cert, key)
    context.set_servername_callback(require_sni)
    with http.server.ThreadingHTTPServer(('127.0.0.1', int(port)), Relay) as server:
        server.socket = context.wrap_socket(server.socket, server_side=True)
        print(f'Listening on 127.0.0.1:{server.server_port}', flush=True)
        server.serve_forever()
