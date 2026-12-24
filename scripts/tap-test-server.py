#!/usr/bin/env python3
"""tap-test-server.py PORT LOG: the tap check's throwaway pages (scripts/tap-check.sh), on this host's loopback only.

A chat page and board item pages, each one solid colour so a screenshot says which is on the screen, each answered late as a real server is:
/chat after 1 s (green, and it names the message of a #m= fragment), /s/one redirected to /sessions/s/one (the same page), an item after 3 s at either of its addresses, /?item=alpha/N and /alpha/items/N. Item 1 (blue) is answered at whichever is
asked; item 2 (magenta) has its ?item= address redirected to its path one. Item 500 answers 500, item 999 answers only after 30 s (past the app's 20 s
limit). Item 3 (cyan) opens a panel (yellow) on a tap, as the web does: a history entry
with the page's own address. Every GET is appended to LOG. No sign-in, no data.
"""
import http.server
import re
import sys
import time
import urllib.parse

PAGE = ('<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>{name}</title></head>'
        '<body style="margin:0;min-height:100vh;background:{colour};color:#fff;font-size:28px"><p style="margin:0;padding:24px">{name}</p></body></html>')
PANEL = ("<script>const b=document.body,page=b.style.background;onclick=()=>{history.pushState({panel:1},'');b.style.background='#ffff00'};"
         "onpopstate=()=>{b.style.background=page}</script>")
# as sala's chat does with a notice's address: it shows the message the fragment names and takes the fragment out of the address
MESSAGE = ("<script>const show=()=>{if(location.hash.startsWith('#m=')){document.querySelector('p').textContent='CALLTEST-MESSAGE '+location.hash.slice(3);"
           "history.replaceState(history.state,'',location.pathname)}};onhashchange=show;show()</script>")
ITEMS = {"alpha/1": (3, "#0000ff"), "alpha/2": (3, "#ff00ff"), "alpha/3": (3, "#00ffff"), "alpha/500": (1, None), "alpha/999": (30, "#0000ff")}


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        with open(sys.argv[2], "a", encoding="utf-8") as log:
            log.write(f"GET {self.path}\n")
        url = urllib.parse.urlsplit(self.path)
        item = urllib.parse.parse_qs(url.query).get("item", [""])[0]
        if url.path == "/" and item == "alpha/2":
            self.send_response(302)
            self.send_header("Location", "/alpha/items/2")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        if url.path == "/s/one":  # a session's notice on a board that answers it under /sessions/
            self.send_response(302)
            self.send_header("Location", "/sessions/s/one")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        path = re.fullmatch(r"/alpha/items/(\d+)", url.path)
        if path:
            item = f"alpha/{path[1]}"
        if url.path in ("/chat", "/sessions/s/one"):
            delay, colour, name = 1, "#00c000", "CALLTEST-CHAT"
        elif (url.path == "/" or path) and item in ITEMS:
            (delay, colour), name = ITEMS[item], f"CALLTEST-ITEM {item}"
        else:
            self.send_error(404)
            return
        time.sleep(delay)
        if colour is None:
            self.send_error(500)
            return
        body = (PAGE.format(name=name, colour=colour) + (PANEL if item == "alpha/3" else "") + (MESSAGE if colour == "#00c000" else "")).encode()
        try:
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass  # the app gave this load up for another one

    def log_message(self, *args):
        pass


server = http.server.ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), Handler)
server.daemon_threads = True
server.serve_forever()
