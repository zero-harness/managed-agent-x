"""Exercise all three native worker and downstream SSE examples against an isolated Redis."""
import argparse
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import threading
import time
from urllib.request import Request, urlopen
from uuid import uuid4

from redis import Redis
from managed_agent_relay import RedisRunRelay
from check import Fixture, ThreadingHTTPServer

JAVA = Path(__file__).resolve().parents[2]
PYTHON = JAVA.parent / "managed-agent-python"
NODE = JAVA.parent / "managed-agent-x-nodejs"
LANGUAGES = ("python", "node", "java")


def command(language, action, run_id, *args):
    if language == "java":
        return ["mvn", "-o", "-q", "-pl", "examples", "exec:java",
                "-Dexec.mainClass=io.zeroharness.managedagents.examples.RedisRelayDemo",
                "-Dexec.args=" + " ".join((action, run_id, *args))]
    script = "relay" if action == "serve" else "worker"
    if language == "python":
        return [sys.executable, str(PYTHON / "examples" / (script + ".py")), action, run_id, *args]
    return ["node", str(NODE / "examples" / (script + ".js")), action, run_id, *args]


def check_reader(language, run_id, cursor, env):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = str(sock.getsockname()[1])
    args = ("--port", port) if language == "python" else (port,)
    # Downstream processes only know Redis. They never contact the provider.
    reader_env = {k: v for k, v in env.items() if not k.startswith("MA_")}
    proc = subprocess.Popen(command(language, "serve", run_id, *args), cwd=JAVA, env=reader_env)
    try:
        req = Request("http://127.0.0.1:" + port + "/events", headers={"Last-Event-ID": cursor})
        for _ in range(180):
            try:
                with urlopen(req, timeout=2) as response:
                    stream = response.read().decode()
                break
            except OSError:
                if proc.poll() is not None:
                    raise
                time.sleep(.1)
        else:
            raise TimeoutError("Reader did not start")
        assert "event: reply" in stream and "event: message" not in stream, language
    finally:
        proc.terminate()
        proc.wait(20)


class CrashFixture(Fixture):
    def do_GET(self):
        if self.server.case[1] == "hold_stream" and self.path.endswith("/stream"):
            self.server.stream_open.set()
            self.server.worker_stopped.wait(45)
            self.close_connection = True
            return
        super().do_GET()


def check_process_loss(upstream, db, env, run):
    # Die while the upstream SSE is open. Redis must expire the original worker's lease.
    run_id = str(uuid4())
    upstream.case, upstream.writes, upstream.error = ("catpaw", "hold_stream"), 0, None
    upstream.stream_open, upstream.worker_stopped = threading.Event(), threading.Event()
    proc = subprocess.Popen(command("python", "start", run_id, "hello"), cwd=JAVA, env=env)
    try:
        assert upstream.stream_open.wait(20), "Producer never opened provider SSE"
        assert upstream.writes == 2
    finally:
        proc.kill()
        proc.wait(15)
        upstream.worker_stopped.set()
    upstream.case = ("catpaw", "stream")
    relay = RedisRunRelay(db, "example", run_id)
    deadline = time.monotonic() + 28
    while time.monotonic() < deadline:
        run("node", "recover", run_id)
        page = relay.read()
        if page.closed:
            break
        time.sleep(.5)
    assert page.closed and [e.type for e in page.entries] == ["message", "reply"]
    assert json.loads(page.entries[-1].data)["state"] == "COMPLETED"
    assert upstream.writes == 2 and upstream.error is None, "Takeover repeated upstream input"
    print("Killed Python producer; Node recovered after lease expiry without resubmission", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--redis-port", type=int, required=True, help="Port of a disposable loopback Redis")
    port = parser.parse_args().redis_port
    env = {k: v for k, v in os.environ.items() if k in {"PATH", "HOME", "JAVA_HOME", "TMPDIR", "LANG"}}
    with Redis(host="127.0.0.1", port=port, decode_responses=True) as db, ThreadingHTTPServer(("127.0.0.1", 0), CrashFixture) as upstream:
        threading.Thread(target=upstream.serve_forever, daemon=True).start()
        env.update(REDIS_URL=f"redis://127.0.0.1:{port}", PYTHONPATH=str(PYTHON),
                   MA_PROVIDER="CATPAW", MA_BINDING="fixture-deploy",
                   MA_CATPAW_ENDPOINT=f"http://127.0.0.1:{upstream.server_port}/v1",
                   MA_CATPAW_API_KEY="fixture", MA_CATPAW_AGENT_ID="agent", MA_CATPAW_ENVIRONMENT_ID="env")

        def run(language, action, run_id, *args):
            subprocess.run(command(language, action, run_id, *args), cwd=JAVA, env=env, timeout=60, check=True)

        try:
            for index, language in enumerate(LANGUAGES):
                upstream.case, upstream.writes, upstream.error = ("catpaw", "stream"), 0, None
                run_id = str(uuid4())
                relay = RedisRunRelay(db, "example", run_id)
                run(language, "start", run_id, "hello")
                page = relay.read()
                assert page.closed and [e.type for e in page.entries] == ["message", "reply"], language
                assert json.loads(page.entries[-1].data)["text"] == "ok"
                run(LANGUAGES[(index + 1) % len(LANGUAGES)], "start", run_id, "hello")
                assert upstream.writes == 2, "Expected one session creation and one input"

                # The original worker persisted its receipt and one message before stopping.
                run_id = str(uuid4())
                relay = RedisRunRelay(db, "example", run_id)
                writer = relay.claim("catpaw/fixture-deploy", "fingerprint").writer
                writer.bind('{"sessionId":"s","inputId":"i"}')
                cursor = writer.publish("message:m", "message", '{"text":"ok"}')
                writer.release()
                run(language, "recover", run_id)
                page = relay.read(cursor)
                assert page.closed and len(page.entries) == 1
                assert json.loads(page.entries[0].data)["state"] == "COMPLETED"
                assert upstream.writes == 2 and upstream.error is None
                check_reader(language, run_id, cursor, env)

                upstream.case = ("catpaw", "oversize")
                run_id = str(uuid4())
                run(language, "start", run_id, "hello")
                page = RedisRunRelay(db, "example", run_id).read()
                assert page.closed and json.loads(page.entries[-1].data)["stopReason"] == "relay_capacity_exceeded", language
                assert upstream.writes == 4 and upstream.error is None
                print(language, "worker, takeover, capacity and SSE contracts passed", flush=True)
            check_process_loss(upstream, db, env, run)
        finally:
            upstream.shutdown()


if __name__ == "__main__":
    main()
