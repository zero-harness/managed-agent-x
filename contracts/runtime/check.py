"""Run the same wire scenarios for any JSON Lines contract driver: python check.py COMMAND [ARGS...]."""
import json
import os
import select
import struct
import subprocess
import sys
import threading
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit, parse_qs

PROVIDERS = "anthropic kimi zhipu ark bailian catpaw qoder openai google microsoft aws".split()
SESSION = PROVIDERS[:7]
OFFICIAL = {
    "anthropic": "api.anthropic.com", "kimi": "api.moonshot.cn", "zhipu": "agent-api.bigmodel.cn",
    "ark": "ark.cn-beijing.volces.com", "bailian": "ws-test.cn-beijing.maas.aliyuncs.com",
    "catpaw": "api.catpaw.meituan.com", "qoder": "api.qoder.com", "openai": "api.openai.com",
    "google": "generativelanguage.googleapis.com",
    "microsoft": "example.services.ai.azure.com/api/projects/test/agents/demo/endpoint/protocols/openai",
    "aws": "bedrock-agentcore.us-west-2.amazonaws.com",
}


def frame(kind, body):
    def header(k, v):
        return bytes([len(k)]) + k.encode() + b"\x07" + struct.pack(">H", len(v)) + v.encode()
    headers = header(":message-type", "event") + header(":event-type", kind) + header(":content-type", "application/json")
    data = json.dumps(body).encode()
    prelude = struct.pack(">II", 16 + len(headers) + len(data), len(headers))
    raw = prelude + struct.pack(">I", zlib.crc32(prelude)) + headers + data
    return raw + struct.pack(">I", zlib.crc32(raw))


class Fixture(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *args):
        pass

    def emit(self, obj, code=200, media="application/json"):
        data = obj if isinstance(obj, bytes) else json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", media)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Connection", "close")
        self.close_connection = True
        self.end_headers()
        self.wfile.write(data)

    def events(self):
        p, scenario = self.server.case
        reason = {"type": "requires_action", "event_ids": ["call"]} if scenario == "pause" else {"type": "end_turn"}
        content = [{"type": "text", "text": "x" * 1048576 if scenario == "oversize" else "ok"}]
        if p == "bailian":
            if scenario == "pause":
                reason = {"type": "requires_action", "pending_call_ids": ["call"]}
            return [{"type": "message", "id": "i", "role": "user", "status": "completed"},
                    {"type": "message", "id": "m", "role": "assistant", "content": content},
                    {"type": "session_status", "id": "stop", "content": [{"data": {"session_status": "idle", "stop_reason": reason}}]}]
        events = [{"type": "user.message", "id": "i", "processed_at": "2026-11-01T00:00:00Z", "content": content},
                  {"type": "agent.message", "id": "m", "content": content},
                  {"type": "session.status_idle", "id": "stop", "stop_reason": reason}]
        if p == "kimi":
            for e in events:
                if e["type"] == "session.status_idle":
                    e.update(type="session.status", data={"status": "idle", "stop_reason": e.pop("stop_reason")})
                else:
                    e["data"] = {"content": e.pop("content")}
        return events

    def do_POST(self):
        try:
            self.route(True)
        except Exception as exc:
            self.server.error = exc
            self.emit({}, 400)

    def do_GET(self):
        try:
            self.route(False)
        except Exception as exc:
            self.server.error = exc
            self.emit({}, 400)

    def route(self, post):
        p, scenario = self.server.case
        u = urlsplit(self.path)
        path, query = u.path, parse_qs(u.query)
        if post:
            body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            self.server.writes += 1
        if p == "aws":
            assert post and path == "/harnesses/invoke" and "harnessArn" in query
            assert self.headers["Authorization"].startswith("AWS4-HMAC-SHA256 Credential=fixture/")
            assert body["messages"][0]["content"] == [{"text": "hello"}]
        elif p in ("anthropic", "catpaw"):
            assert (self.headers["x-api-key"] == "fixture" or
                    p == "anthropic" and self.headers["Authorization"] == "Bearer fixture"), "Agent credential"
            if p == "anthropic":
                assert "managed-agents-2026-04-01" in self.headers["anthropic-beta"]
        elif p == "google":
            assert self.headers["x-goog-api-key"] == "fixture"
        else:
            assert self.headers["Authorization"] == "Bearer fixture"
        if scenario in ("ambiguous", "denied", "limited"):
            return self.emit({}, 503 if scenario == "ambiguous" else 429 if scenario == "limited" else 401)
        if p == "aws":
            packets = frame("messageStart", {"role": "assistant"})
            packets += frame("contentBlockDelta", {"contentBlockIndex": 0, "delta": {"text": "ok"}})
            if scenario == "pause":
                packets += frame("contentBlockStart", {"contentBlockIndex": 1, "start": {"toolUse": {"name": "lookup", "toolUseId": "call"}}})
            packets += frame("messageStop", {"stopReason": "tool_use" if scenario == "pause" else "end_turn"})
            return self.emit(packets, media="application/vnd.amazon.eventstream")
        if p in SESSION:
            if scenario == "resources":
                assert not post
                resource, key = path.split("/")[-2:]
                assert (resource, key) in (("agents", "agent"), ("environments", "env"), ("sessions", "s"))
                return self.emit({"id": key, "type": {"agents": "agent", "environments": "environment", "sessions": "session"}[resource], "status": "idle"})
            if post and path.endswith("/sessions"):
                assert body["environment_id"] == "env"
                agent = body.get("agent", body.get("agent_id"))
                assert (agent.get("id") if isinstance(agent, dict) else agent) == "agent", "Agent reference"
                return self.emit({"id": "s", "status": "idle", "type": "session"})
            if post:
                assert path.endswith("/sessions/s/events")
                msg = (body.get("events") or body.get("input"))[0]
                assert msg.get("data", msg)["content"][0]["text"] == "hello"
                if scenario == "input_ambiguous":
                    return self.emit({}, 503)
                return self.emit({"event_id": "i"} if p == "kimi" else {"data": [{"type": "user.message", "id": "i"}]})
            if path.endswith("/stream"):
                assert scenario in ("stream", "oversize")
                data = json.dumps(self.events()[1]) if scenario == "stream" else "{}"
                return self.emit(("event: agent.message\ndata: " + data + "\n\n").encode(), media="text/event-stream")
            assert path.endswith("/sessions/s/events")
            key, next_key, page_key = ("items", "next_page_token", "page_token") if p == "kimi" else ("data", "next_page", "page")
            if query.get(page_key) == ["tail"]:
                if scenario == "retry" and self.server.second_reads == 0:
                    self.server.second_reads += 1
                    return self.emit({}, 503)
                return self.emit({key: self.events()[1:]})
            return self.emit({key: self.events()[:1], next_key: "tail"})
        if p == "openai":
            if post:
                assert path.endswith("/agents/sessions") and body["agent_id"] == "agent"
                return self.emit({"id": "s"})
            if path.endswith("/turns"):
                status = "waiting" if scenario == "pause" else "completed"
                return self.emit({"data": [{"id": "t", "status": status}]})
            if path.endswith("/sessions/s"):
                return self.emit({"status": "requires_action", "required_actions": [{"call_id": "call"}]})
            assert path.endswith("/turns/t/items")
            return self.emit({"data": [self.output()], "has_more": False})
        base = "/interactions" if p == "google" else "/responses"
        if post:
            assert path.endswith(base) and body["background"] and body["input"] == "hello"
            if p == "google":
                assert body["agent"] == "agent"
            return self.emit({"id": "t", "status": "in_progress"})
        assert path.endswith(base + "/t")
        if p == "google":
            steps = [{"type": "model_output", "content": [{"type": "text", "text": "ok"}]}]
            if scenario == "pause":
                steps.extend([{"type": "function_call", "id": "old"}, {"type": "function_result", "call_id": "old"},
                              {"type": "function_call", "id": "call"}])
            return self.emit({"status": "requires_action" if scenario == "pause" else "completed", "steps": steps})
        items = [self.output()]
        if scenario == "pause":
            items.append({"type": "function_call", "call_id": "call"})
        self.emit({"status": "completed", "output": items})

    @staticmethod
    def output():
        return {"role": "assistant", "type": "message", "content": [{"type": "output_text", "text": "ok"}]}


def main():
    server = ThreadingHTTPServer(("127.0.0.1", 0), Fixture)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    env = {k: v for k, v in os.environ.items() if k in {"PATH", "HOME", "TMPDIR", "JAVA_HOME", "LANG", "LC_ALL", "PYTHONPATH", "SYSTEMROOT"}}
    env.update(AWS_ACCESS_KEY_ID="fixture", AWS_SECRET_ACCESS_KEY="fixture", AWS_EC2_METADATA_DISABLED="true")
    count = 0
    with subprocess.Popen(sys.argv[1:], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, env=env) as driver:
        try:
            for provider in PROVIDERS:
                cases = ["binding", "complete", "pause", "denied", "limited", "ambiguous"]
                if provider != "aws":
                    cases.append("resume")
                if provider in SESSION:
                    cases += ["retry", "stream", "input_ambiguous", "resources"]
                for scenario in cases:
                    server.case, server.writes, server.second_reads, server.error = (provider, scenario), 0, 0, None
                    req = {"provider": provider, "endpoint": "http://127.0.0.1:" + str(server.server_port),
                           "agent": "arn:aws:bedrock-agentcore:us-west-2:123456789012:harness/fixture" if provider == "aws" else "agent",
                           "resume": scenario == "resume", "stream": scenario == "stream"}
                    if scenario == "binding":
                        req.update(binding=True, endpoint="https://" + OFFICIAL[provider])
                    if scenario == "resources":
                        req["resources"] = True
                    driver.stdin.write(json.dumps(req) + "\n")
                    driver.stdin.flush()
                    if not select.select([driver.stdout], [], [], 45)[0]:
                        raise TimeoutError((provider, scenario))
                    line = driver.stdout.readline()
                    assert line, (provider, scenario, "driver ended", server.error)
                    answer = json.loads(line)
                    assert server.error is None, (provider, scenario, server.error)
                    if scenario == "binding":
                        assert answer == {"provider": provider, "history": provider in SESSION, "lookup": provider != "aws"}
                    elif scenario == "resources":
                        assert answer == {"ids": ["agent", "env", "s"]} and server.writes == 0, (provider, answer)
                    elif scenario == "input_ambiguous":
                        assert answer == {"error": "unknown", "status": 503, "session": "s"} and server.writes == 2, (provider, answer)
                    elif scenario in ("ambiguous", "denied", "limited"):
                        assert {k: v for k, v in answer.items() if k != "session"} == {"error": "unknown" if scenario == "ambiguous" else "request",
                                          "status": 503 if scenario == "ambiguous" else 429 if scenario == "limited" else 401}, (provider, scenario, answer)
                        assert server.writes == 1
                    elif scenario == "stream":
                        assert answer["events"] == ["i", "m", "stop"] and server.writes == 0, (provider, answer)
                    else:
                        assert "reply" in answer, (provider, scenario, answer, server.writes)
                        value = answer["reply"]
                        assert value["state"] == ("NEEDS_ACTION" if scenario == "pause" else "COMPLETED"), (provider, scenario, value)
                        assert value["text"] == ("" if provider == "openai" and scenario == "pause" else "ok"), (provider, value)
                        assert value["blockingEventIds"] == (["call"] if scenario == "pause" else [])
                        assert server.writes == (0 if scenario == "resume" else 2 if provider in SESSION else 1)
                        if scenario == "retry":
                            assert server.second_reads == 1
                    count += 1
        except BaseException:
            driver.kill()
            raise
        finally:
            driver.stdin.close()
            server.shutdown()
            server.server_close()
    assert driver.returncode == 0
    print(str(count) + " shared wire scenarios passed")


if __name__ == "__main__":
    main()
