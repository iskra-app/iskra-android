"""Loopback-only SOCKS5 / CONNECT fixture for the isolated Android TLS probe."""

import argparse
import socket
import socketserver
import struct
import threading


class Tunnel(socketserver.StreamRequestHandler):
    timeout = 8

    def handle(self):
        kind = self.server.kind
        if kind == 'canary':
            print('DIRECT CONNECTION', flush=True)
            return
        if kind == 'http_connect':
            line = self.rfile.readline(512).decode('ascii')
            method, authority, version = line.strip().split(' ')
            if (method, version) != ('CONNECT', 'HTTP/1.1'):
                return
            if self.rfile.readline(512).decode('ascii').strip() != 'Host: ' + authority:
                return
            if self.rfile.readline(16) != b'\r\n':
                return
        else:
            if self.rfile.read(3) != b'\x05\x01\x00':
                return
            self.wfile.write(b'\x05\x00')
            header = self.rfile.read(5)
            # ATYP=3 подтверждает, что клиент передал имя, а не результат своего DNS.
            if len(header) != 5 or header[:4] != b'\x05\x01\x00\x03':
                return
            name = self.rfile.read(header[4]).decode('ascii')
            port, = struct.unpack('!H', self.rfile.read(2))
            authority = f'{name}:{port}'
        target = self.server.targets.get(authority)
        if target is None:
            print(f'REFUSE {kind} {authority}', flush=True)
            reply = b'HTTP/1.1 403 Forbidden\r\n\r\n' if kind == 'http_connect' else b'\x05\x02\x00\x01\x00\x00\x00\x00\x00\x00'
            self.wfile.write(reply)
            return
        with socket.create_connection(('127.0.0.1', target), timeout=self.timeout) as origin:
            print(f'TUNNEL {kind} {authority}', flush=True)
            reply = b'HTTP/1.1 200 Connection Established\r\n\r\n' if kind == 'http_connect' else b'\x05\x00\x00\x01\x7f\x00\x00\x01\x00\x00'
            self.wfile.write(reply)

            def forward(source, connection):
                read_some = getattr(source, 'read1', source.read)
                try:
                    while chunk := read_some(65536):
                        connection.sendall(chunk)
                except OSError:
                    pass
                finally:
                    try:
                        connection.shutdown(socket.SHUT_WR)
                    except OSError:
                        pass

            with origin.makefile('rb', buffering=0) as reader:
                upload = threading.Thread(target=forward, args=(self.rfile, origin), daemon=True)
                upload.start()
                forward(reader, self.connection)
                upload.join(self.timeout)


class Server(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('kind', choices=['socks5', 'http_connect', 'canary'])
    parser.add_argument('port', type=int)
    parser.add_argument('target', nargs='*', help='fixture.invalid:remote-port=loopback-port')
    args = parser.parse_args()
    targets = {}
    for pair in args.target:
        authority, separator, local_port = pair.partition('=')
        if not separator or authority.rsplit(':', 1)[0] != 'relay-fixture.invalid':
            parser.error('expected relay-fixture.invalid and a port')
        targets[authority] = int(local_port)
    with Server(('127.0.0.1', args.port), Tunnel) as server:
        server.kind = args.kind
        server.targets = targets
        print(f'LISTEN {args.kind} {server.server_address[1]}', flush=True)
        server.serve_forever()


if __name__ == '__main__':
    main()
