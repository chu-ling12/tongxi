"""Portable Windows prerequisite probe. Does not load weights or open a socket."""
import ctypes
import json
import os
from pathlib import Path
import sys

root = Path(__file__).resolve().parents[1]
dll_handles = []


def prepare_native():
    native = root / "runtime" / "native"
    if os.name == "nt" and native.is_dir():
        dll_handles.append(os.add_dll_directory(str(native)))
        for name in ("vcruntime140.dll", "vcruntime140_1.dll", "msvcp140.dll", "vcomp140.dll"):
            dll_handles.append(ctypes.WinDLL(str(native / name)))


def inspect():
    if os.name != "nt" or ctypes.sizeof(ctypes.c_void_p) != 8:
        raise ValueError("This package requires Windows x64.")
    if not ctypes.windll.kernel32.IsProcessorFeaturePresent(40):
        raise ValueError("Local AI requires an AVX2-capable x64 CPU. Cloud API and demo remain available.")
    class MemoryStatus(ctypes.Structure):
        _fields_ = [("length", ctypes.c_ulong), ("load", ctypes.c_ulong)] + [
            (name, ctypes.c_ulonglong) for name in ("total", "available", "page_total", "page_available", "virtual_total", "virtual_available", "extended")]
    status = MemoryStatus()
    status.length = ctypes.sizeof(status)
    if not ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(status)):
        raise ValueError("Cannot inspect system memory.")
    if status.total < 8 * 1024**3 or status.available < 4 * 1024**3:
        raise ValueError("Local AI needs at least 8 GB RAM and 4 GB currently available; close other apps. 16 GB+ recommended.")
    model = root / "models" / "Qwen3-4B-Instruct-2507-Q4_K_M.gguf"
    if not model.is_file() or model.stat().st_size != 2497281120:
        raise ValueError("Local model missing/incomplete. Fully extract the entire ZIP; do not run inside archive preview.")
    prepare_native()
    import llama_cpp
    return {"ok": True, "detail": "Local CPU runtime ready (AVX2).", "version": llama_cpp.__version__,
            "available_memory_gib": round(status.available / 1024**3, 1)}


if __name__ == "__main__":
    try:
        print(json.dumps(inspect(), ensure_ascii=True))
    except Exception as exc:
        print(json.dumps({"ok": False, "detail": str(exc)}, ensure_ascii=True))
        sys.exit(1)
