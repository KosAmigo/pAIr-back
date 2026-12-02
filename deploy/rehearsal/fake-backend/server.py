"""리허설용 가짜 백엔드.
앱(8180):  /api/whoami → 버전, /api/slow → 12초 동안 1초마다 글자를 흘려 보내는 스트림(AI 답변 흉내), /api/tasks → 401
관리(8181): /actuator/health/core, /actuator/livesessions (/tmp/live 에 1 이 있으면 진행 중인 회차 있음)
MODE: normal | badhealth(관리 상태가 DOWN) | badapp(앱이 모두 500)
종료 신호(SIGTERM)를 받으면 새 연결은 받지 않고, 하던 스트림이 끝나면 종료한다(Spring 의 graceful shutdown 흉내).
"""
import json, os, signal, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

VERSION = os.environ.get("VERSION", "v1")
MODE = os.environ.get("MODE", "normal")
active = 0
lock = threading.Lock()


class App(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def reply(self, code, body, ctype="text/plain"):
        data = body.encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        global active
        if MODE == "badapp":
            return self.reply(500, "boom")
        if self.path.startswith("/api/whoami"):
            return self.reply(200, VERSION)
        if self.path.startswith("/api/tasks"):
            return self.reply(401, "unauthorized")
        if self.path.startswith("/api/slow"):
            with lock:
                active += 1
            try:
                self.send_response(200)
                self.send_header("Content-Type", "text/plain")
                self.send_header("Connection", "close")
                self.end_headers()
                for i in range(12):
                    self.wfile.write(f"{VERSION}:{i}\n".encode())
                    self.wfile.flush()
                    time.sleep(1)
            finally:
                with lock:
                    active -= 1
            return
        self.reply(404, "not found")


class Mgmt(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def reply(self, code, obj):
        data = json.dumps(obj, separators=(",", ":")).encode()  # Spring 처럼 공백 없이
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path.startswith("/actuator/health/core"):
            return self.reply(503 if MODE == "badhealth" else 200, {"status": "DOWN" if MODE == "badhealth" else "UP"})
        if self.path.startswith("/actuator/livesessions"):
            live = 1 if os.path.exists("/tmp/live") else 0
            return self.reply(200, {"live": live, "serverVision": 0, "startingSoon": 0, "blocked": bool(live), "withinMinutes": 10})
        self.reply(404, {})


app = ThreadingHTTPServer(("0.0.0.0", 8180), App)
mgmt = ThreadingHTTPServer(("0.0.0.0", 8181), Mgmt)
mgmt.daemon_threads = True


def stop(*_):
    def run():
        app.shutdown()          # 새 연결을 받지 않는다
        app.server_close()      # 하던 요청(스트림)이 끝날 때까지 기다린다
        print("graceful stop", flush=True)
        os._exit(0)
    threading.Thread(target=run, daemon=True).start()


signal.signal(signal.SIGTERM, stop)
threading.Thread(target=mgmt.serve_forever, daemon=True).start()
print(f"fake backend {VERSION} {MODE} up", flush=True)
app.daemon_threads = False
app.serve_forever()
time.sleep(3600)  # shutdown() 뒤 stop() 스레드가 종료를 맡는다
