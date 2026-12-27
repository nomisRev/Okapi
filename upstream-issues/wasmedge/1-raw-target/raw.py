"""Send the original HTTP/1.1 bytes, bypassing URL encoding."""
import socket
import sys
from http.client import HTTPResponse

port = int(sys.argv[1])
cases = [
    (b"/", b"x.example"),
    (b"/caf%C3%A9", b"x.example"),
    (b"/caf\xc3\xa9", b"x.example"),
    (b"/caf\xe9", b"x.example"),
    (b'/a"{}|^', b"x.example"),
    (b"/a`", b"x.example"),
    (b'/a"{}|^`', b"x.example"),
    (b"/", b"%78.example"),
]
for target, host in cases:
    with socket.create_connection(("127.0.0.1", port), timeout=5) as conn:
        conn.sendall(b"GET %s HTTP/1.1\r\nHost: %s\r\nConnection: close\r\n\r\n" % (target, host))
        with HTTPResponse(conn) as response:
            response.begin()
            print(target, host, response.status)
