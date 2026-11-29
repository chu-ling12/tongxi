"""Persistent CPU inference worker. JSONL on stdout, diagnostics on stderr; no HTTP."""
import argparse
import json
import os
import sys
import threading
import time
import re
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from importlib import import_module
import_module("check-local").prepare_native()

sys.stdin.reconfigure(encoding="utf-8")
sys.stdout.reconfigure(encoding="utf-8", line_buffering=True)
sys.stderr.reconfigure(encoding="utf-8")
# Native libraries sometimes write directly to fd 1. Reserve it for the protocol.
protocol = os.fdopen(os.dup(sys.stdout.fileno()), "w", encoding="utf-8", buffering=1)
os.dup2(sys.stderr.fileno(), sys.stdout.fileno())


def send(value):
    protocol.write(json.dumps(value, ensure_ascii=False) + "\n")
    protocol.flush()


def render(messages):
    # Qwen3-Instruct-2507 uses ChatML and is a non-thinking model.
    def safe(text):
        return text.replace("<|", "＜｜").replace("|>", "｜＞")
    return "".join("<|im_start|>" + m["role"] + "\n" + safe(m["content"]) + "<|im_end|>\n" for m in messages) + "<|im_start|>assistant\n"


def budget_prompt(llm, messages, context, reserve):
    messages = [dict(m) for m in messages]
    # Preserve both system messages (role/topic/custom constraints) and the latest turn.
    while True:
        prompt = render(messages)
        tokens = llm.tokenize(prompt.encode("utf-8"), add_bos=False, special=True)
        if len(tokens) + reserve + 32 <= context:
            return tokens
        marked = [i for i, m in enumerate(messages) if m.get("trimmable")]
        # New prompts mark only history; preserve the scene and newest dialogue entry.
        indices = marked[:-1] if marked else [i for i, m in enumerate(messages[:-1])
                  if m["role"] == "user" and not m["content"].startswith("<scene>")]
        if marked:
            if len(marked) < 2:
                raise ValueError("场景与最新发言超过本地上下文容量，请缩短背景或初始条件")
            messages.pop(indices[0])
            continue
        if not indices:
            raise ValueError("场景条件过长，超过本地上下文容量，请缩短背景或初始条件")
        i = indices[0]
        content = messages[i]["content"]
        lines = content.splitlines()
        if len(lines) > 3 and content.startswith("<dialogue>"):
            messages[i]["content"] = "\n".join([lines[0]] + lines[2:])
        else:
            messages.pop(i)


def clean_answer(answer, truncated=False):
    if re.search(r"</?think>|<\|", answer, re.I):
        raise ValueError("模型输出了非对话内容，请重试")
    text = re.sub(r"^(?:\s*[#*]+\s*|\s*[-•]\s*)", "", answer.strip())
    text = re.sub(r"^(?:李昂|周琳|赵敏|陈默)(?:[（(][^）)]{0,12}[）)])?\s*[：:]\s*", "", text)
    text = " ".join(text.split()).strip('“”「」" ')
    if truncated or len(text) > 150:
        boundaries = [m.end() for m in re.finditer(r"[。！？!?](?:[”’」』])?", text[:151])]
        if not boundaries or boundaries[-1] < 30:
            raise ValueError("本地生成达到长度上限但没有完整句子，请重试")
        text = text[:boundaries[-1]]
    if len(text) < 6 or len(text) > 180:
        raise ValueError("本地模型未返回有效的简短发言，请重试")
    return text


def sentence_complete(text):
    text = text.strip()
    if not re.search(r"[。！？!?][”’」』]?$", text):
        return False
    return len(text) >= 90 or (len(text) >= 55 and len(re.findall(r"[。！？!?]", text)) >= 3)


def main():
    # Defense in depth: local inference must never open model/network connections.
    def deny_network(event, args):
        if event in ("socket.connect", "socket.connect_ex", "socket.bind", "socket.getaddrinfo"):
            raise PermissionError("本地推理禁止网络访问")
    sys.addaudithook(deny_network)
    if os.name == "nt":
        # The desktop launcher may terminate Java without running Spring destroy hooks.
        # Wait on the parent process handle so the multi-GB worker cannot become orphaned.
        import ctypes
        kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel.OpenProcess.argtypes = [ctypes.c_ulong, ctypes.c_int, ctypes.c_ulong]
        kernel.OpenProcess.restype = ctypes.c_void_p
        kernel.WaitForSingleObject.argtypes = [ctypes.c_void_p, ctypes.c_ulong]
        kernel.WaitForSingleObject.restype = ctypes.c_ulong
        parent_handle = kernel.OpenProcess(0x00100000, False, os.getppid())
        if parent_handle:
            def watch_parent():
                if kernel.WaitForSingleObject(parent_handle, 0xFFFFFFFF) == 0:
                    os._exit(0)
            threading.Thread(target=watch_parent, daemon=True).start()
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", required=True)
    parser.add_argument("--threads", type=int, default=6)
    parser.add_argument("--context", type=int, default=8192)
    parser.add_argument("--batch", type=int, default=512)
    parser.add_argument("--temperature", type=float, default=0.65)
    args = parser.parse_args()
    from llama_cpp import Llama
    context = max(4096, min(16384, args.context))
    loaded = time.perf_counter()
    llm = Llama(model_path=args.model, n_ctx=context, n_threads=max(1, args.threads),
                n_threads_batch=max(1, args.threads), n_batch=max(64, min(1024, args.batch)), n_gpu_layers=0,
                verbose=False, seed=-1)
    architecture = llm.metadata.get("general.architecture", "")
    if architecture != "qwen3":
        raise ValueError("当前适配器只支持已校验的 Qwen3-Instruct-2507 模型")
    send({"event": "ready", "model": "Qwen3-4B-Instruct-2507", "context": context,
          "load_ms": round((time.perf_counter() - loaded) * 1000)})
    for raw in sys.stdin:
        request_id = None
        try:
            if len(raw) > 160000:
                raise ValueError("本地请求过长")
            req = json.loads(raw)
            request_id = req.get("id")
            if req.get("action") == "shutdown":
                break
            if req.get("action") != "generate":
                raise ValueError("未知操作")
            messages = req["messages"]
            if not isinstance(messages, list) or not 1 <= len(messages) <= 40:
                raise ValueError("消息格式无效")
            for message in messages:
                if message.get("role") not in ("system", "user", "assistant") or not isinstance(message.get("content"), str):
                    raise ValueError("消息格式无效")
            started = time.perf_counter()
            maximum = max(16, min(256, int(req.get("max_tokens", 192))))
            prompt = budget_prompt(llm, messages, context, maximum)
            cached = 0
            for old, new in zip(llm.input_ids[:llm.n_tokens], prompt[:-1]):
                if old != new:
                    break
                cached += 1
            from llama_cpp import StoppingCriteriaList
            def stop_at_sentence(input_ids, logits):
                generated = input_ids[len(prompt):]
                if len(generated) < 35:
                    return False
                text = llm.detokenize(list(generated)).decode("utf-8", errors="ignore")
                return sentence_complete(text)
            result = llm.create_completion(prompt=prompt, max_tokens=maximum, temperature=max(0.1, min(1.2, args.temperature)),
                top_p=0.9, top_k=20, min_p=0.0, repeat_penalty=1.08,
                stopping_criteria=StoppingCriteriaList([stop_at_sentence]),
                stop=["<|im_end|>", "<|im_start|>", "<|endoftext|>"], echo=False)
            choice = result["choices"][0]
            answer = clean_answer(choice["text"], choice.get("finish_reason") == "length")
            usage = result.get("usage", {})
            elapsed = round((time.perf_counter() - started) * 1000)
            usage.update({"cached_prefix_tokens": cached, "elapsed_ms": elapsed})
            print(json.dumps({"event": "generation", **usage}), file=sys.stderr, flush=True)
            send({"id": request_id, "ok": True, "text": answer, "usage": usage})
        except Exception as exc:
            # No prompt, credentials or dialogue are printed into diagnostics.
            print("local generation failed: " + type(exc).__name__, file=sys.stderr)
            send({"id": request_id, "ok": False, "error": str(exc)[:200],
                  "recoverable": isinstance(exc, ValueError)})


if __name__ == "__main__":
    main()
