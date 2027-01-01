"""Show which socket carries the tail of a duplex POST. Only Python is needed."""
from contextlib import closing
from http.client import HTTPConnection, HTTPResponse
from socket import create_server


def expect(stream, data):
    observed = stream.read(len(data))
    if observed != data:
        raise AssertionError(f"Expected {data!r}, received {observed!r}")


def exchange(direct):
    with create_server(("127.0.0.1", 0)) as server, closing(
        HTTPConnection(*server.getsockname(), timeout=5)
    ) as client:
        server.settimeout(5)
        client.request("POST", "/", b"AbC", {"Content-Length": "7"})
        first, address = server.accept()
        with first, first.makefile("rb") as source:
            first.settimeout(5)
            while line := source.readline():
                if line == b"\r\n":
                    break
            expect(source, b"AbC")
            # RFC 9112, 9.6. This connection ends after the response.
            first.sendall(b"HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: 7\r\n\r\nAbC")
            reader = HTTPResponse(client.sock) if direct else client.getresponse()
            with reader as response:
                if direct:
                    response.begin()
                expect(response, b"AbC")
                client.send(b"defg")
                if client.sock.getsockname() != address:
                    second, _ = server.accept()
                    with second, second.makefile("rb") as tail:
                        second.settimeout(5)
                        expect(tail, b"defg")
                    return "second socket"
                expect(source, b"defg")
                first.sendall(b"defg")
                expect(response, b"defg")
                return "original socket"


if __name__ == "__main__":
    print("getresponse():", exchange(False))
    print("HTTPResponse(sock):", exchange(True))
