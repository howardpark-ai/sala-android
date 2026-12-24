"""retry-test-server.py PORT LOG_FILE   A throwaway page server for scripts/emulator-check.sh's retry check.

Listens on 127.0.0.1:PORT (the emulator reaches it as 10.0.2.2:PORT), answers every GET with a small page that says RETRYOK, and appends one line
"GET <path>" per request to LOG_FILE. The check starts it only after the app has shown its failed-start screen for this port, so the first request it
logs is the one the retry button makes. Serves until SIGTERM.
"""

from __future__ import annotations

import signal
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer

PAGE = b"<!doctype html><html><head><meta charset='utf-8'><title>retry-ok</title></head><body style='font-size:28px'><p>RETRYOK the page answered</p></body></html>"


def main(port: int, log_file: str) -> None:
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            with open(log_file, "a", encoding="utf-8") as log:
                log.write(f"GET {self.path}\n")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(PAGE)))
            self.end_headers()
            self.wfile.write(PAGE)

        def log_message(self, *args: object) -> None:
            pass

    server = HTTPServer(("127.0.0.1", port), Handler)
    signal.signal(signal.SIGTERM, lambda *_: (_ for _ in ()).throw(SystemExit(0)))
    server.serve_forever()


if __name__ == "__main__":
    main(int(sys.argv[1]), sys.argv[2])
