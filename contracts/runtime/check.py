"""Run the same wire scenarios for any JSON Lines contract driver: python check.py COMMAND [ARGS...]."""
import json
import os
import select
import subprocess
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit, parse_qs

SESSION = "anthropic kimi zhipu ark bailian catpaw qoder".split()
EXCLUDED = ["openai", "google", "microsoft", "aws"]
OFFICIAL = {
    "anthropic": "api.anthropic.com", "kimi": "api.moonshot.cn", "zhipu": "agent-api.bigmodel.cn",
    "ark": "ark.cn-beijing.volces.com", "bailian": "ws-test.cn-beijing.maas.aliyuncs.com",
    "catpaw": "api.catpaw.meituan.com", "qoder": "api.qoder.com", "openai": "api.openai.com",
    "google": "generativelanguage.googleapis.com",
    "microsoft": "example.services.ai.azure.com/api/projects/test/agents/demo/endpoint/protocols/openai",
    "aws": "bedrock-agentcore.us-west-2.amazonaws.com",
}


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

    def events(self, second=False):
        p, scenario = self.server.case
        reason = {"type": "requires_action", "event_ids": ["call"]} if scenario == "pause" else {"type": "end_turn"}
        content = [{"type": "text", "text": "x" * 1048576 if scenario == "oversize" else ("next" if second else "ok")}]
        if p == "bailian":
            if scenario == "pause":
                reason = {"type": "requires_action", "pending_call_ids": ["call"]}
            events = [{"type": "message", "id": "i", "role": "user", "status": "completed"},
                    {"type": "message", "id": "m", "role": "assistant", "content": content},
                    {"type": "session_status", "id": "stop", "content": [{"data": {"session_status": "idle", "stop_reason": reason}}]}]
        else:
            events = [{"type": "user.message", "id": "i", "processed_at": "2026-11-01T00:00:00Z", "content": content},
                      {"type": "agent.message", "id": "m", "content": content},
                      {"type": "session.status_idle", "id": "stop", "stop_reason": reason}]
        if p == "kimi":
            for e in events:
                if e["type"] == "session.status_idle":
                    e.update(type="session.status", data={"status": "idle", "stop_reason": e.pop("stop_reason")})
                else:
                    e["data"] = {"content": e.pop("content")}
        if second:
            for e in events:
                e["id"] += "2"
        elif scenario == "two_turns" and self.server.writes == 3:
            events.extend(self.events(second=True))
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
        if p in ("anthropic", "catpaw"):
            assert (self.headers["x-api-key"] == "fixture" or
                    p == "anthropic" and self.headers["Authorization"] == "Bearer fixture"), "Agent credential"
            if p == "anthropic":
                assert "managed-agents-2026-04-01" in self.headers["anthropic-beta"]
        else:
            assert self.headers["Authorization"] == "Bearer fixture"
        if scenario in ("ambiguous", "denied", "limited"):
            return self.emit({}, 503 if scenario == "ambiguous" else 429 if scenario == "limited" else 401)
        if scenario == "resources":
            assert not post
            resource, key = path.split("/")[-2:]
            assert (resource, key) in (("agents", "agent"), ("environments", "env"), ("sessions", "s"))
            return self.emit({"id": key, "type": {"agents": "agent", "environments": "environment", "sessions": "session"}[resource], "status": "idle"})
        if post and path.endswith("/sessions"):
            assert body["environment_id"] == "env"
            if p == "bailian":
                assert body["agent"]["id"] == "agent"
            elif p == "kimi":
                assert body["agent_id"] == "agent"
            else:
                assert body["agent"] == "agent"
            return self.emit({"id": "s", "status": "idle", "type": "session"})
        if post:
            assert path.endswith("/sessions/s/events")
            msg = body["input" if p == "bailian" else "events"][0]
            second = scenario == "two_turns" and self.server.writes == 3
            assert msg["type"] == ("message" if p == "bailian" else "user.message")
            if p == "bailian":
                assert msg["role"] == "user"
            assert (msg["data"] if p == "kimi" else msg)["content"][0]["text"] == ("again" if second else "hello")
            if scenario == "input_ambiguous":
                return self.emit({}, 503)
            input_id = "i2" if second else "i"
            return self.emit({"event_id": input_id} if p == "kimi" else {"data": [{**msg, "id": input_id}]})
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


def main():
    server = ThreadingHTTPServer(("127.0.0.1", 0), Fixture)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    env = {k: v for k, v in os.environ.items() if k in {"PATH", "HOME", "TMPDIR", "JAVA_HOME", "LANG", "LC_ALL", "PYTHONPATH", "SYSTEMROOT"}}
    count = 0
    with subprocess.Popen(sys.argv[1:], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, env=env) as driver:
        try:
            for provider in SESSION + EXCLUDED:
                cases = (["binding", "complete", "pause", "denied", "limited", "ambiguous", "resume",
                          "retry", "stream", "input_ambiguous", "resources", "two_turns"] if provider in SESSION
                         else ["reject_official", "reject_gateway", "reject_mislabeled"])
                if provider == "bailian":
                    cases += ["reject_inference"]
                if provider == "qoder":
                    cases += ["binding_cn", "reject_forward"]
                for scenario in cases:
                    server.case, server.writes, server.second_reads, server.error = (provider, scenario), 0, 0, None
                    req = {"provider": provider, "endpoint": "http://127.0.0.1:" + str(server.server_port),
                           "agent": "agent",
                           "resume": scenario == "resume", "stream": scenario == "stream"}
                    if scenario.startswith("reject_"):
                        req.update(reject=True, binding=scenario == "reject_official")
                        if scenario in ("reject_official", "reject_mislabeled"):
                            req["endpoint"] = "https://" + OFFICIAL[provider]
                        if scenario == "reject_mislabeled":
                            req["provider"] = "kimi"
                        if scenario == "reject_inference":
                            req["endpoint"] = "https://dashscope.aliyuncs.com/compatible-mode/v1"
                        if scenario == "reject_forward":
                            req["endpoint"] = "https://api.qoder.com.cn/api/v1/forward"
                    if scenario in ("binding", "binding_cn"):
                        host = "api.qoder.com.cn" if scenario == "binding_cn" else OFFICIAL[provider]
                        req.update(binding=True, endpoint="https://" + host)
                    if scenario in ("resources", "two_turns"):
                        req[scenario] = True
                    driver.stdin.write(json.dumps(req) + "\n")
                    driver.stdin.flush()
                    if not select.select([driver.stdout], [], [], 45)[0]:
                        raise TimeoutError((provider, scenario))
                    line = driver.stdout.readline()
                    assert line, (provider, scenario, "driver ended", server.error)
                    answer = json.loads(line)
                    assert server.error is None, (provider, scenario, server.error)
                    if scenario.startswith("reject_"):
                        assert answer == {"rejected": True} and server.writes == 0, (provider, scenario, answer)
                    elif scenario in ("binding", "binding_cn"):
                        assert answer == {"provider": provider, "history": True, "lookup": True}
                    elif scenario == "two_turns":
                        assert answer == {"texts": ["ok", "next", "ok"]} and server.writes == 3, (provider, answer)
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
                        assert value["text"] == "ok", (provider, value)
                        assert value["blockingEventIds"] == (["call"] if scenario == "pause" else [])
                        assert server.writes == (0 if scenario == "resume" else 2)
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
