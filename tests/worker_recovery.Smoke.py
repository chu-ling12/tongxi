"""Real model protocol recovery / second-topic smoke, no network dependencies."""
import json
import pathlib
import queue
import subprocess
import sys
import threading

root = pathlib.Path(__file__).resolve().parents[1]
output = root / "target" / "local-qa"
output.mkdir(parents=True, exist_ok=True)
answers = queue.Queue()
with (output / "recovery-worker.log").open("w", encoding="utf-8") as log:
    proc = subprocess.Popen([sys.executable, "-u", str(root / "scripts/local_worker.py"),
        "--model", str(root / "models/Qwen3-4B-Instruct-2507-Q4_K_M.gguf"), "--threads", "6"],
        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=log, text=True, encoding="utf-8")
    def read_lines():
        for raw in proc.stdout:
            answers.put(json.loads(raw))
    threading.Thread(target=read_lines, daemon=True).start()
    try:
        assert answers.get(timeout=60)["event"] == "ready"
        def call(request):
            proc.stdin.write(json.dumps(request, ensure_ascii=False) + "\n")
            proc.stdin.flush()
            result = answers.get(timeout=180)
            assert result["id"] == request["id"]
            return result
        # Fixed scene overflow must be reported, not silently discarded.
        oversized = call({"id": "oversized", "action": "generate", "messages": [
            {"role": "system", "content": "只输出角色发言"},
            {"role": "user", "content": "<scene>" + "预算不能改变。" * 3000 + "</scene>"},
            {"role": "user", "content": "回答"}]})
        assert not oversized["ok"] and oversized["recoverable"]
        assert proc.poll() is None
        malformed = call({"id": "malformed", "action": "generate", "messages": [{"role": "tool", "content": "x"}]})
        assert not malformed["ok"] and malformed["recoverable"]
        reply = call({"id": "new-topic", "action": "generate", "messages": [
            {"role": "system", "content": "你是小组讨论参与者，输出一段60至120字中文，不列清单，不编造未给定数据。"},
            {"role": "user", "content": "讨论场景：校园是否开设AI辅助教学试点？学校没有提供预算或人数。请先提出一个隐私风险和可操作的改进方案，不提共享书屋。"}], "max_tokens": 160})
        assert reply["ok"] and "书屋" not in reply["text"]
        assert "隐私" in reply["text"] or "数据" in reply["text"]
        assert reply["text"].endswith(("。", "！", "？"))
        assert 6 <= len(reply["text"]) <= 180
        result = {"ok": True, "overflow_recoverable": True, "malformed_recoverable": True,
                  "same_process_recovered": True, "second_topic": reply}
        (output / "recovery-results.json").write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
        proc.stdin.write('{"action":"shutdown"}\n')
        proc.stdin.flush()
        proc.wait(timeout=15)
        assert proc.returncode == 0
        print("WORKER RECOVERY SMOKE PASS")
    finally:
        if proc.poll() is None:
            proc.kill()
            proc.wait(timeout=10)
