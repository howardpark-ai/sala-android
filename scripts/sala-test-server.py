"""sala-test-server.py PORT_FILE   A throwaway sala-web on a free loopback port with fake data, for scripts/emulator-check.sh's bar check.

Run from a clone of the salamander repo's web/ folder, with its dev group (uv run --group dev python <this file> <port file>). It is the `served` fixture of
web/tests/conftest.py (one fake live session and a sample transcript in a temporary folder, no real board, no real tmux, the sala settings of the CI run) and
nothing else of the real sala: no sign-in, no real data. It writes its port to PORT_FILE once it listens, then serves until it gets SIGTERM.

The chat page's data is what the CI browser tests give it (tests/helpers_chat_session_view_ui.py: `stub`, `api_chat`): `api/chat` answers a fake document with
N waiting moves and M open lines, and the layer files are absent (NO_LAYER). A test sets that through the browser; here a small ASGI wrapper puts the same two
scripts in the head of the page, with N and M taken from the address (/chat?counts=10-8). The Korean language is saved as in the 360 px CI test.
"""

from __future__ import annotations

import json
import os
import re
import signal
import socket
import sys
import tempfile
import threading
import time
import urllib.request
from pathlib import Path

HERE = Path.cwd()
sys.path.insert(0, str(HERE / "src"))
sys.path.insert(0, str(HERE / "tests"))

import conftest as C  # sets the settings of the CI run before sala_web is imported
import uvicorn
from helpers_chat_session_view_ui import NO_LAYER
from sala_web import sessions as S
from sala_web import transcript as TR
from sala_web.app import create_app
from sala_web.config import Settings


def head_script(counts: tuple[int, int]) -> str:
    waiting = [{"id": f"item#{n}", "subject": f"Move number {n}", "url": f"https://example.com/moves/{n}"} for n in range(counts[0])]
    motion = [{"text": f"Open line {n}", "at": int(time.time()) - 600} for n in range(counts[1])]
    doc = {"configured": True, "session": C.NAME, "name": "Ada", "present": "live", "busy": False, "keptToday": 7, "keptTodayFloor": False,
           "waiting": waiting, "motion": motion, "count": len(motion)}   # `count`: the header number of the second tab is the server's, the page counts nothing (the CI stub adds it the same way)
    stub = """(() => {
  const real = window.fetch.bind(window), json = (o) => new Response(JSON.stringify(o), { headers: { "Content-Type": "application/json" } });
  window.__chat = %s;
  window.fetch = (url, opts) => String(url).startsWith("api/chat") ? Promise.resolve(json(window.__chat)) : real(url, opts);
})()""" % json.dumps(doc)
    return f"<script>{NO_LAYER};{stub}</script>"


class Inject:
    """ASGI wrapper: the fake-data scripts go in front of the page's own scripts in the HTML of /chat (/v3/chat redirects there)."""

    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http" or scope["path"] != "/chat":
            return await self.app(scope, receive, send)
        m = re.search(r"counts=(\d+)-(\d+)", scope.get("query_string", b"").decode())
        tag = head_script((int(m.group(1)), int(m.group(2))) if m else (2, 1)).encode()
        start, parts = None, []

        async def grab(message):
            nonlocal start
            if message["type"] == "http.response.start":
                start = message
            elif message["type"] == "http.response.body":
                parts.append(message.get("body", b""))
                if not message.get("more_body"):
                    body = b"".join(parts)
                    if b"<head>" in body:
                        body = body.replace(b"<head>", b"<head>" + tag, 1)
                    headers = [(k, v) for k, v in start["headers"] if k.lower() != b"content-length"] + [(b"content-length", str(len(body)).encode())]
                    await send({**start, "headers": headers})
                    await send({"type": "http.response.body", "body": body})

        await self.app(scope, receive, grab)


def main() -> None:
    port_file = Path(sys.argv[1])
    work = Path(tempfile.mkdtemp(prefix="sala-test-server."))
    claude = work / "claude"
    (claude / "sessions").mkdir(parents=True)
    pid = os.getpid()
    (claude / "sessions" / f"{pid}.json").write_text(json.dumps(
        {"pid": pid, "sessionId": C.SID, "name": C.NAME, "cwd": C.CWD, "status": "idle", "tmux": "x:@0.%0", "procStart": S.proc_start(pid)}))
    proj = claude / "projects" / TR.project_slug(C.CWD)
    proj.mkdir(parents=True)
    (proj / f"{C.SID}.jsonl").write_text(C.SAMPLE_TRANSCRIPT)
    S.live_tmux_names = lambda: {}  # never the default tmux server's names
    os.environ["SALA_CHAT_SESSION"] = C.NAME
    settings = Settings(socket=work / "s.sock", state_dir=work / "state", claude_dir=claude, tmux_socket_name="salaweb-pytest-none", roles_cmd=["false"],
                        sala_models=work / "none.tsv", admin_key=work / "none-key")
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    server = uvicorn.Server(uvicorn.Config(Inject(create_app(settings)), host="127.0.0.1", port=port, log_level="warning"))
    stop = threading.Event()
    signal.signal(signal.SIGTERM, lambda *_: stop.set())
    signal.signal(signal.SIGINT, lambda *_: stop.set())
    t = threading.Thread(target=server.run, daemon=True)
    t.start()
    try:
        for _ in range(200):
            if server.started:
                break
            time.sleep(0.05)
        assert server.started, "the server did not start"
        req = urllib.request.Request(f"http://127.0.0.1:{port}/api/prefs", data=json.dumps({"lang": "ko"}).encode(), method="PUT", headers={"Content-Type": "application/json"})
        urllib.request.urlopen(req, timeout=10).read()
        port_file.write_text(str(port))
        stop.wait()
    finally:
        server.should_exit = True
        t.join(timeout=10)
        import shutil
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    main()
