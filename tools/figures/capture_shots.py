# -*- coding: utf-8 -*-
"""用 CDP 抓取毕业设计文档需要的界面截图（T177）。

为什么需要这个脚本
------------------
工单给的截图集里 02-register.png 实际是首页，注册页没截到（路由跳走了）。
本脚本用同一条 CDP 通道补截，并且**不改动默认 profile 的登录态**：

* 先 Target.createBrowserContext() 开一个独立上下文（等价无痕），
* 截完 Target.disposeBrowserContext() 整个销毁，
* 全程不重启任何进程，不碰用户现有的采集标签页。

产出（out/shots/）：
    03-register.png        注册页（无需登录）
    06-home-demo1.png      以演示主线账号 demo1 登录后的首页

账号来自用户提供的演示账号表：demo1@example.com / 123456（求职者·演示主线）。
"""
import base64
import json
import os
import socket
import struct
import sys
import time
import urllib.request

CDP, PORT = "127.0.0.1", 9444
ORIGIN = "http://127.0.0.1:8088"
OUT_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "out", "shots")
VW, VH, DPR = 1280, 780, 1.5          # 1920 x 1170

DEMO_USER = "demo1@example.com"
DEMO_PASS = "123456"


# ------------------------------------------------------------------ 最小 WS 客户端
class WS:
    def __init__(self, ws_url):
        rest = ws_url[5:]
        hostport, path = rest.split("/", 1)
        host, port = hostport.split(":")
        self.sock = socket.create_connection((host, int(port)), timeout=30)
        key = base64.b64encode(os.urandom(16)).decode()
        req = ("GET /%s HTTP/1.1\r\nHost: %s\r\nUpgrade: websocket\r\n"
               "Connection: Upgrade\r\nSec-WebSocket-Key: %s\r\n"
               "Sec-WebSocket-Version: 13\r\n\r\n") % (path, hostport, key)
        self.sock.sendall(req.encode())
        buf = b""
        while b"\r\n\r\n" not in buf:
            buf += self.sock.recv(4096)
        if b"101" not in buf.split(b"\r\n")[0]:
            raise RuntimeError("handshake failed")
        self.buf = buf.split(b"\r\n\r\n", 1)[1]

    def _recv_exact(self, n):
        while len(self.buf) < n:
            chunk = self.sock.recv(65536)
            if not chunk:
                raise RuntimeError("socket closed")
            self.buf += chunk
        out, self.buf = self.buf[:n], self.buf[n:]
        return out

    def send(self, text):
        data = text.encode()
        header = bytearray([0x81])
        n = len(data)
        if n < 126:
            header.append(0x80 | n)
        elif n < (1 << 16):
            header.append(0x80 | 126)
            header += struct.pack(">H", n)
        else:
            header.append(0x80 | 127)
            header += struct.pack(">Q", n)
        mask = os.urandom(4)
        header += mask
        self.sock.sendall(bytes(header) +
                          bytes(b ^ mask[i % 4] for i, b in enumerate(data)))

    def recv(self):
        payload = b""
        while True:
            b1, b2 = self._recv_exact(2)
            fin, opcode, n = b1 & 0x80, b1 & 0x0F, b2 & 0x7F
            if n == 126:
                n = struct.unpack(">H", self._recv_exact(2))[0]
            elif n == 127:
                n = struct.unpack(">Q", self._recv_exact(8))[0]
            chunk = self._recv_exact(n) if n else b""
            if opcode == 0x8:
                raise RuntimeError("ws closed by peer")
            payload += chunk
            if fin:
                return payload.decode("utf-8", "ignore")

    def close(self):
        try:
            self.sock.close()
        except Exception:
            pass


class Client:
    def __init__(self, ws_url):
        self.ws = WS(ws_url)
        self.i = 0

    def cmd(self, method, sid=None, **params):
        self.i += 1
        mid = self.i
        msg = {"id": mid, "method": method, "params": params}
        if sid:
            msg["sessionId"] = sid
        self.ws.send(json.dumps(msg))
        while True:
            m = json.loads(self.ws.recv())
            if m.get("id") == mid:
                if "error" in m:
                    raise RuntimeError("%s → %s" % (method, m["error"]))
                return m.get("result", {})

    def eval(self, expr, sid):
        r = self.cmd("Runtime.evaluate", sid=sid, expression=expr,
                     returnByValue=True, awaitPromise=True)
        return r.get("result", {}).get("value")


def open_page(c, url):
    ctx = c.cmd("Target.createBrowserContext")["browserContextId"]
    tid = c.cmd("Target.createTarget", url="about:blank",
                browserContextId=ctx)["targetId"]
    sid = c.cmd("Target.attachToTarget", targetId=tid, flatten=True)["sessionId"]
    c.cmd("Page.enable", sid=sid)
    c.cmd("Runtime.enable", sid=sid)
    c.cmd("Emulation.setDeviceMetricsOverride", sid=sid, width=VW, height=VH,
          deviceScaleFactor=DPR, mobile=False)
    c.cmd("Page.navigate", sid=sid, url=url)
    time.sleep(3.5)
    return ctx, sid


def shoot(c, sid, name):
    shot = c.cmd("Page.captureScreenshot", sid=sid, format="png")
    os.makedirs(OUT_DIR, exist_ok=True)
    p = os.path.join(OUT_DIR, name)
    open(p, "wb").write(base64.b64decode(shot["data"]))
    print("  saved", p)


def main():
    with urllib.request.urlopen("http://%s:%d/json/version" % (CDP, PORT),
                                timeout=10) as r:
        ws_url = json.loads(r.read().decode())["webSocketDebuggerUrl"]
    c = Client(ws_url)

    # ---------------- 注册页（登录页内切换 mode，不是独立路由）
    ctx, sid = open_page(c, ORIGIN + "/login")
    try:
        print("register: click 立即注册 →", c.eval("""(()=>{
            const els=Array.from(document.querySelectorAll('a,span,div,button'));
            const t=els.find(e=>e.children.length===0 && /^立即注册$/.test(e.innerText.trim()));
            if(!t) return 'not-found';
            t.click(); return 'clicked';
        })()""", sid))
        time.sleep(1.8)
        print("  url:", c.eval("location.href", sid))
        print("  inputs:", c.eval("document.querySelectorAll('input').length", sid))
        print("  text:", c.eval("document.body.innerText.replace(/\\n+/g,' | ').slice(0,180)", sid))
        shoot(c, sid, "03-register.png")
    finally:
        c.cmd("Target.disposeBrowserContext", browserContextId=ctx)

    # ---------------- 登录 demo1 -> 首页
    ctx, sid = open_page(c, ORIGIN + "/login")
    try:
        c.eval("document.querySelectorAll('input')[0].focus()", sid)
        c.cmd("Input.insertText", sid=sid, text=DEMO_USER)
        c.eval("document.querySelectorAll('input')[1].focus()", sid)
        c.cmd("Input.insertText", sid=sid, text=DEMO_PASS)
        print("login:", c.eval("""(()=>{
            const cbs=document.querySelectorAll('.el-checkbox,input[type=checkbox]');
            if(cbs.length){cbs[0].click();}
            const b=Array.from(document.querySelectorAll('button'))
                   .find(x=>/进入工作空间/.test(x.innerText));
            if(!b) return 'no-button'; b.click(); return 'clicked';
        })()""", sid))
        time.sleep(4.0)
        print("  after login url:", c.eval("location.href", sid))
        print("  who:", c.eval("(document.body.innerText.match(/demo1|user_[0-9a-f]+/)||[''])[0]", sid))
        c.eval("window.scrollTo(0,0)", sid)
        time.sleep(0.6)
        shoot(c, sid, "06-home-demo1.png")
    finally:
        c.cmd("Target.disposeBrowserContext", browserContextId=ctx)
    c.ws.close()


if __name__ == "__main__":
    sys.exit(main())
