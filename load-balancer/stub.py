"""A fake gateway or Keycloak for test.sh. It counts every request that arrives completely.

Port 8080 answers requests, and port 9000 controls it: /mode/NAME, /count and /last.
Modes: ok, 503, close (reads the request, then closes without an answer), hang (reads it and never
answers) and refuse (closes every connection and accepts no new one).
"""
import os
import re
import socket
import threading

NAME = os.environ["STUB_NAME"]
state = {"mode": "ok", "count": 0, "last": b""}
lock = threading.Lock()
listener = None
open_connections = set()


def listen(port):
    return socket.create_server(("", port), backlog=512)


def read_request(stream):
    head = b""
    while not head.endswith(b"\r\n\r\n"):
        line = stream.readline()
        if not line:
            return None
        head += line
    length = re.search(rb"(?im)^content-length: *(\d+)", head)
    return head + (stream.read(int(length[1])) if length else b"")


def answer(connection, status, body, extra=""):
    data = body if isinstance(body, bytes) else body.encode()
    connection.sendall(f"HTTP/1.1 {status}\r\nContent-Length: {len(data)}\r\n{extra}\r\n".encode() + data)


def handle(connection):
    open_connections.add(connection)
    try:
        serve(connection)
    except OSError:
        pass  # the other side has gone, or the mode is now "refuse"
    finally:
        open_connections.discard(connection)


def serve(connection):
    with connection, connection.makefile("rb") as stream:
        while (request := read_request(stream)) is not None:
            with lock:
                state["count"] += 1
                state["last"] = request
                mode = state["mode"]
            if mode == "close":
                return
            if mode == "hang":
                stream.read(1)  # returns when NGINX gives up
                return
            status = "503 Service Unavailable" if mode == "503" else "200 OK"
            answer(connection, status, f'{{"stub":"{NAME}"}}', f"X-Served-By: {NAME}\r\nX-Frame-Options: STUB\r\n")


def control(connection):
    with connection, connection.makefile("rb") as stream:
        path = read_request(stream).split()[1].decode()
        if path.startswith("/mode/"):
            with lock:
                state.update(mode=path.removeprefix("/mode/"), count=0, last=b"")
            if state["mode"] == "refuse":
                stop_serving()
            else:
                start_serving()
        answer(connection, "200 OK", state["last"] if path == "/last" else str(state["count"]), "Connection: close\r\n")


def accept(server, handler):
    while True:
        try:
            connection, _ = server.accept()
        except OSError:
            return
        threading.Thread(target=handler, args=(connection,), daemon=True).start()


def start_serving():
    global listener
    if listener is None:
        listener = listen(8080)
        threading.Thread(target=accept, args=(listener, handle), daemon=True).start()


def stop_serving():
    global listener
    if listener is not None:
        listener.shutdown(socket.SHUT_RDWR)
        listener.close()
        listener = None
        for connection in list(open_connections):
            connection.shutdown(socket.SHUT_RDWR)


start_serving()
accept(listen(9000), control)
