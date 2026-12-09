"""Loopback TLS relay for the Iskra X Android instrumentation probe."""

import base64
import argparse
import hashlib
import http.server
import json
import ssl
import struct
import subprocess
import tempfile
import threading
from pathlib import Path


HOST = 'relay-fixture.invalid'
MAX_FRAME = 128 * 1024
GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11'
PLAINTEXT = ('Synthetic Android pinned relay text', 'Android verified guest delivery', 'Android verified owner delivery',
             'Android private text after removal', 'Synthetic Apple to Android delivery')


class Relay(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def do_POST(self):
        witness = self.server.witness
        length = self.headers.get('Content-Length', '')
        if self.path != '/iskra-x/live-head' or witness is None or not length.isascii() or not length.isdigit():
            self.send_error(404)
            return
        count = int(length)
        if not 0 < count <= 4096:
            self.send_error(400)
            return
        self.connection.settimeout(4)
        with tempfile.TemporaryDirectory() as work:
            request = Path(work) / 'request.json'
            request.write_bytes(self.read_exact(count))
            answer = subprocess.run([*witness, 'answer-live', request], capture_output=True, timeout=3)
        if answer.returncode:
            self.send_error(409)
            return
        print('SIGNED FRESH HEAD', flush=True)
        self.send_response(200)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(answer.stdout)))
        self.send_header('Connection', 'close')
        self.end_headers()
        self.wfile.write(answer.stdout)
        self.wfile.flush()
        self.close_connection = True
        try:
            self.connection.unwrap()  # Rustls requires a clean TLS EOF for this response.
        except OSError:
            pass

    def do_GET(self):
        self.close_connection = True
        self.connection.settimeout(4)
        key = self.headers.get('Sec-WebSocket-Key')
        if self.server.witness is not None or self.path not in ('/', '/without-ack', '/drop-before-ack') or self.headers.get('Upgrade', '').lower() != 'websocket' or not key:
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
                    if any(text in body for text in PLAINTEXT) or not event['content'] or len(event['sig']) != 128:
                        raise ValueError('invalid encrypted event')
                    fields = [0, event['pubkey'], event['created_at'], event['kind'], event['tags'], event['content']]
                    canonical = json.dumps(fields, ensure_ascii=False, separators=(',', ':')).encode()
                    if hashlib.sha256(canonical).hexdigest() != event['id']:
                        raise ValueError('invalid event identity')
                    print(f"EVENT {event['id']}", flush=True)
                    print(f"WIRE {event['id']} {hashlib.sha256(body.encode()).hexdigest()}", flush=True)
                    for tag in event['tags']:
                        if event['kind'] == 9106 and len(tag) == 2 and tag[0] == 'g':
                            print(f"MLS ROUTE {tag[1]}", flush=True)
                    if self.path != '/drop-before-ack' and 1_000 <= event['kind'] < 10_000:
                        with self.server.history_lock:
                            self.server.history[event['id']] = event
                    if self.path in ('/without-ack', '/drop-before-ack'):
                        print(f"ACK WITHHELD {event['id']}", flush=True)
                        return
                    self.write_text(['OK', event['id'], True, ''])
                elif message[0] == 'REQ':
                    print('REQ', flush=True)
                    for route in message[2].get('#g', ()):
                        print(f'MLS QUERY {route}', flush=True)
                    with self.server.history_lock:
                        history = tuple(self.server.history.values())
                    for event in history:
                        if matches(event, message[2]):
                            print(f"REPLAY {event['id']}", flush=True)
                            self.write_text(['EVENT', message[1], event])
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
        if len(body) > MAX_FRAME:
            raise ValueError('response too large')
        if len(body) < 126:
            length = bytes([len(body)])
        elif len(body) <= 65535:
            length = b'\x7e' + struct.pack('!H', len(body))
        else:
            length = b'\x7f' + struct.pack('!Q', len(body))
        self.wfile.write(b'\x81' + length + body)


def require_sni(_socket, name, _context):
    if name != HOST:
        return ssl.ALERT_DESCRIPTION_UNRECOGNIZED_NAME


def matches(event, selected):
    if event['kind'] not in selected.get('kinds', ()) or event['created_at'] < selected.get('since', 0):
        return False
    return all(any(len(tag) >= 2 and tag[0] == key[1:] and tag[1] in values for tag in event['tags'])
               for key, values in selected.items() if key.startswith('#'))


if __name__ == '__main__':
    arguments = argparse.ArgumentParser(description=__doc__)
    arguments.add_argument('port', type=int)
    arguments.add_argument('cert')
    arguments.add_argument('key')
    arguments.add_argument('--witness', nargs=2, metavar=('BINARY', 'DIRECTORY'))
    settings = arguments.parse_args()
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(settings.cert, settings.key)
    context.set_servername_callback(require_sni)
    with http.server.ThreadingHTTPServer(('127.0.0.1', settings.port), Relay) as server:
        server.witness = settings.witness
        server.history = {}
        server.history_lock = threading.Lock()
        server.socket = context.wrap_socket(server.socket, server_side=True)
        print(f'Listening on 127.0.0.1:{server.server_port}', flush=True)
        server.serve_forever()
