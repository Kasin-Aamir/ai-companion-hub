#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""服务管家 — 幽幽本地服务图形控制台

替代 start-all.bat 的按键菜单，界面风格与「密码管家」一致（ttkbootstrap flatly）。
依赖: pip install ttkbootstrap（本机已装）；进程/端口检测用系统自带的 netstat + PowerShell。

运行: pythonw svcpanel.pyw
说明: 关闭本窗口不会停止已启动的服务，它们各自在独立控制台窗口里跑。
"""
from __future__ import annotations

import json
import os
import queue
import socket
import subprocess
import sys
import threading
import time
import webbrowser

import tkinter as tk
from tkinter import messagebox, ttk

try:
    import ttkbootstrap as ttkb
    from ttkbootstrap.constants import *
except Exception as exc:  # noqa: BLE001
    messagebox.showerror("缺少依赖", f"需要 ttkbootstrap：pip install ttkbootstrap\n\n{exc}")
    sys.exit(1)

# ---------------- 路径与命令 ----------------
NAPCAT_DIR = r"<LOCAL_DIR>\NapCat\NapCat.52230.Shell"
SOVITS_DIR = r"<LOCAL_PATH>-v5\GPT-SoVITS-v5-20261006"
COMFY_DIR = r"LOCAL_DIR\comfyUI\ComfyUI-v3.2"
PET_DIR = r"LOCAL_DIR\python_projects\Pet"
FRP_DIR = r"<LOCAL_DIR>\frp"
QQBOT_DIR = r"<LOCAL_DIR>\Word\QQbot"

PALETTE = ["#4c8bf5", "#34a775", "#e8a33d", "#8b6ce7", "#3fb9d5", "#d55f9a", "#e0713c"]


def tint(hex_color: str, alpha: float, base: str = "#ffffff") -> str:
    """把颜色按 alpha 混到 base 上（Tk 不支持 #RRGGBBAA）。"""
    def rgb(h: str) -> tuple[int, int, int]:
        h = h.lstrip("#")
        return int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16)
    r1, g1, b1 = rgb(hex_color)
    r2, g2, b2 = rgb(base)
    mix = lambda a, b: int(round(a * alpha + b * (1 - alpha)))  # noqa: E731
    return f"#{mix(r1, r2):02x}{mix(g1, g2):02x}{mix(b1, b2):02x}"


def _rewrap(label: tk.Label, width: int) -> None:
    """按容器宽度设置换行宽度，带阈值防抖（避免 Configure→relayout 循环）。"""
    wrap = max(260, int(width))
    try:
        current = int(float(label.cget("wraplength") or 0))
    except (TypeError, ValueError):
        current = 0
    if abs(current - wrap) > 8:
        label.configure(wraplength=wrap)

SERVICES = [
    {
        "key": "rag",
        "name": "RAG 知识库",
        "emoji": "📚",
        "port": 8100,
        "cat": "core",
        "note": "retrieval :8100 / ingestion :8101，服务器 bot 的问答依赖它",
        "open": "http://127.0.0.1:8100/ui",
        "open_label": "知识库页面",
    },
    {
        "key": "sovits",
        "name": "GPT-SoVITS",
        "emoji": "🎙",
        "port": 9880,
        "cat": "core",
        "note": "语音合成，经 frpc 穿透给服务器 bot",
    },
    {
        "key": "comfy",
        "name": "ComfyUI",
        "emoji": "🎨",
        "port": 9188,
        "cat": "core",
        "note": "实时生图，经 frpc 穿透为服务器 :8188",
        "open": "http://127.0.0.1:9188",
        "open_label": "打开界面",
    },
    {
        "key": "frpc",
        "name": "frpc 内网穿透",
        "emoji": "🔗",
        "port": None,
        "proc": "frpc",
        "cat": "core",
        "note": "把本机 9880 / 9188 挂到服务器 127.0.0.1",
    },
    {
        "key": "pet",
        "name": "桌宠 Pet",
        "emoji": "🐾",
        "port": None,
        "proc": "pet",
        "cat": "core",
        "note": "连服务器 wss://example.com/ws/pet",
    },
    {
        "key": "napcat",
        "name": "NapCat",
        "emoji": "💬",
        "port": 6100,
        "cat": "local",
        "note": "QQ 协议端，仅在本地调试 bot 时需要",
    },
    {
        "key": "bot",
        "name": "幽幽主程序（本地调试）",
        "emoji": "🤖",
        "port": 8080,
        "cat": "local",
        "note": "跑 target\\classes 最新代码，与服务器同号会顶号",
    },
]
SERVICE_BY_KEY = {s["key"]: s for s in SERVICES}

CATEGORIES = [
    ("all", "全部服务", "🗂"),
    ("core", "服务器依赖", "☁"),
    ("local", "本地调试", "🧪"),
]


# ---------------- 系统探测 ----------------
def port_open(port: int, timeout: float = 0.15) -> bool:
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=timeout):
            return True
    except OSError:
        return False


def _run(cmd: list[str], timeout: float = 15) -> subprocess.CompletedProcess:
    return subprocess.run(cmd, capture_output=True, text=True,
                          encoding="gbk", errors="replace", timeout=timeout,
                          creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))


def probe_processes() -> dict[str, bool]:
    """一次性查询 frpc 与桌宠进程（PowerShell 约 0.5s）。"""
    ps = (
        "$pet = Get-Process python -ErrorAction SilentlyContinue | "
        "Where-Object { $_.Path -like 'D:\\dev\\python_projects\\Pet\\.venv*' }; "
        "$frpc = Get-Process frpc -ErrorAction SilentlyContinue; "
        "@{ pet = [bool]$pet; frpc = [bool]$frpc } | ConvertTo-Json -Compress"
    )
    try:
        out = _run(["powershell", "-NoProfile", "-Command", ps], timeout=12).stdout.strip()
        data = json.loads(out) if out else {}
    except Exception:  # noqa: BLE001
        data = {}
    return {"pet": bool(data.get("pet")), "frpc": bool(data.get("frpc"))}


def probe_status() -> dict[str, bool]:
    result = {}
    procs = None
    for svc in SERVICES:
        port = svc.get("port")
        if port:
            result[svc["key"]] = port_open(port)
        else:
            if procs is None:
                procs = probe_processes()
            result[svc["key"]] = bool(procs.get(svc.get("proc", ""), False))
    return result


def pids_on_port(port: int) -> list[str]:
    try:
        out = _run(["netstat", "-ano", "-p", "tcp"], timeout=10).stdout
    except Exception:  # noqa: BLE001
        return []
    pids = []
    needle = f":{port} "
    for line in out.splitlines():
        upper = line.upper()
        if needle in line and "LISTENING" in upper:
            parts = line.split()
            if parts:
                pids.append(parts[-1])
    return sorted(set(pids))


def stop_pid(pid: str) -> None:
    _run(["powershell", "-NoProfile", "-Command",
          f"Stop-Process -Id {pid} -Force -ErrorAction SilentlyContinue"], timeout=10)


def stop_by_name(names: str) -> None:
    _run(["powershell", "-NoProfile", "-Command",
          f"Stop-Process -Name {names} -Force -ErrorAction SilentlyContinue"], timeout=10)


# ---------------- 启动 / 停止 ----------------
def _spawn(cwd: str, inner: str) -> None:
    # start 的第一参数必须是空标题（否则会被当成要执行的命令）
    subprocess.Popen(["cmd", "/c", "start", "", "/D", cwd, "cmd", "/c", inner],
                     cwd=cwd, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))


def start_service(key: str) -> str:
    """返回给界面展示的一句话结果。"""
    svc = SERVICE_BY_KEY[key]
    port = svc.get("port")
    if port and port_open(port):
        return f"{svc['name']} 已在运行（端口 {port}）"

    if key == "rag":
        # 2026-12-03: 线上是 pythonw 无窗口守护（rag/scripts/rag-autostart.pyw），
        # 面板也走它，避免弹控制台窗口；bat 仅作兜底。
        pyw = os.path.join(os.environ.get("LOCALAPPDATA", ""), "Programs", "Python",
                           "Python312", "pythonw.exe")
        shim = os.path.join(QQBOT_DIR, "rag", "scripts", "rag-autostart.pyw")
        if os.path.isfile(pyw) and os.path.isfile(shim):
            subprocess.Popen([pyw, shim], cwd=QQBOT_DIR,
                             creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            return "RAG 正在启动（BGE 加载约 20~40 秒，无窗口）"
        bat = os.path.join(QQBOT_DIR, "rag", "start-home-b.bat")
        if not os.path.isfile(bat):
            return "找不到 rag\\scripts\\rag-autostart.pyw 与 start-home-b.bat"
        _spawn(os.path.join(QQBOT_DIR, "rag"), "start-home-b.bat")
        return "RAG 正在启动（BGE 加载约 20~40 秒）"

    if key == "sovits":
        exe = os.path.join(SOVITS_DIR, "runtime", "python.exe")
        if not os.path.isfile(exe):
            return "找不到 GPT-SoVITS runtime\\python.exe"
        _spawn(SOVITS_DIR,
               "runtime\\python.exe api_v2.py -a 127.0.0.1 -p 9880 "
               "-c GPT_SoVITS/configs/tts_infer.yaml > sovits_api.log 2>&1")
        return "GPT-SoVITS 正在启动（模型加载约 1~2 分钟）"

    if key == "comfy":
        exe = os.path.join(COMFY_DIR, "python", "python.exe")
        if not os.path.isfile(exe):
            return "找不到 ComfyUI python\\python.exe"
        _spawn(os.path.join(COMFY_DIR, "ComfyUI"),
               "..\\python\\python.exe main.py --disable-dynamic-vram --lowvram "
               "--cache-none --port 9188 > comfyui_api.log 2>&1")
        return "ComfyUI 正在启动（模型加载约 1~2 分钟）"

    if key == "frpc":
        exe = os.path.join(FRP_DIR, "frpc.exe")
        if not os.path.isfile(exe):
            return "找不到 frpc.exe（装前先做 Defender 白名单）"
        _spawn(FRP_DIR, "frpc.exe -c frpc.toml > frpc.log 2>&1")
        return "frpc 正在启动"

    if key == "pet":
        exe = os.path.join(PET_DIR, ".venv", "Scripts", "python.exe")
        if not os.path.isfile(exe):
            return "找不到桌宠虚拟环境 python.exe"
        _spawn(PET_DIR, ".venv\\Scripts\\python.exe pet.py")
        return "桌宠正在启动"

    if key == "napcat":
        bat = os.path.join(NAPCAT_DIR, "napcat.bat")
        if not os.path.isfile(bat):
            return "找不到 NapCat\\napcat.bat"
        _spawn(NAPCAT_DIR, "napcat.bat")
        return "NapCat 正在启动（注意：与服务器会话同号会顶号）"

    if key == "bot":
        classes = os.path.join(QQBOT_DIR, "target", "classes", "com", "zh")
        if not os.path.isdir(classes):
            return "找不到 target\\classes，请先 mvn compile"
        _spawn(QQBOT_DIR,
               'java -Dfile.encoding=UTF-8 -Xms256m -Xmx1024m -cp '
               'target\\classes;target\\lib\\* com.zh.SpringBootQQbotApplication')
        return "本地 bot 正在启动（与服务器同号会顶号，调试完记得停）"

    return "未知服务"


def stop_service(key: str) -> str:
    svc = SERVICE_BY_KEY[key]
    if key == "napcat":
        stop_by_name("QQ,NapCatWinBootMain")
        return "已结束 QQ / NapCat"
    if key == "frpc":
        stop_by_name("frpc")
        return "已停止 frpc"
    if key == "pet":
        _run(["powershell", "-NoProfile", "-Command",
              "Get-Process python -ErrorAction SilentlyContinue | "
              "Where-Object { $_.Path -like 'D:\\dev\\python_projects\\Pet\\.venv*' } | "
              "Stop-Process -Force -ErrorAction SilentlyContinue"], timeout=10)
        return "已停止桌宠"
    if key == "rag":
        # 先杀 pythonw 守护，否则它会在 10 秒后把 dev_server 又拉起来（2026-12-03 起）
        _run(["powershell", "-NoProfile", "-Command",
              "Get-CimInstance Win32_Process | "
              "Where-Object { $_.CommandLine -like '*rag-autostart.pyw*' } | "
              "ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }"],
             timeout=10)
    port = svc.get("port")
    pids = pids_on_port(port) if port else []
    if not pids:
        return f"{svc['name']} 本来就没在运行"
    for pid in pids:
        stop_pid(pid)
    return f"已停止 {svc['name']}（PID {', '.join(pids)}）"


# ---------------- 界面 ----------------
class ServicePanel:
    def __init__(self) -> None:
        self.root = ttkb.Window(title="服务管家", themename="flatly",
                                size=(1100, 780), resizable=(True, True))
        self.root.minsize(920, 640)
        self._apply_style()

        self.status: dict[str, bool] = {}
        self.busy: set[str] = set()
        self.filter_cat = "all"
        self.search = ""
        self._note_labels: list[tuple[tk.Frame, tk.Label]] = []
        self._relayout_job = None
        self._wrap_job = None
        self._last_canvas_width = 0
        self._ui_queue: queue.Queue = queue.Queue()
        self._probing = False
        self.current_view = "dashboard"
        self.rows: dict[str, dict] = {}
        self.last_refresh = "—"

        self._build_sidebar()
        self._build_main()
        self._ticker_running = False
        self.root.after(200, self._tick)
        self.root.after(50, self._drain_ui)

    def _post(self, fn) -> None:
        """线程 → 主线程的唯一通道（Tk 非线程安全，不能在 worker 里直接 after）。"""
        self._ui_queue.put(fn)

    def _drain_ui(self) -> None:
        try:
            while True:
                self._ui_queue.get_nowait()()
        except queue.Empty:
            pass
        self.root.after(50, self._drain_ui)

    def _tick(self) -> None:
        """每 5 秒自动刷新一次；手动刷新只触发一次探测，不叠加定时器。"""
        self.refresh_async()
        self.root.after(5000, self._tick)

    # ---- 样式 ----
    def _apply_style(self) -> None:
        style = ttk.Style(self.root)
        style.configure(".", font=("Microsoft YaHei UI", 10))
        self.root.option_add("*Font", ("Microsoft YaHei UI", 10))
        self.root.configure(background="#f5f7fa")

    # ---- 侧栏 ----
    def _build_sidebar(self) -> None:
        side = tk.Frame(self.root, bg="#ffffff", width=240)
        side.pack(side="left", fill="y")
        side.pack_propagate(False)

        head = tk.Frame(side, bg="#ffffff")
        head.pack(fill="x", padx=18, pady=(20, 6))
        tk.Label(head, text="🛠", bg="#ffffff", font=("Segoe UI Emoji", 20)).pack(side="left")
        tk.Label(head, text="服务管家", bg="#ffffff", fg="#212529",
                 font=("Microsoft YaHei UI", 15, "bold")).pack(side="left", padx=(8, 0))

        tk.Label(side, text="幽幽本地服务控制台", bg="#ffffff", fg="#8a94a0",
                 font=("Microsoft YaHei UI", 9)).pack(anchor="w", padx=20, pady=(0, 16))

        self.cat_labels = {}
        for key, label, emoji in CATEGORIES:
            row = tk.Frame(side, bg="#ffffff", cursor="hand2")
            row.pack(fill="x", padx=10, pady=1)
            inner = tk.Frame(row, bg="#ffffff")
            inner.pack(fill="x", padx=8, pady=7)
            tk.Label(inner, text=emoji, bg="#ffffff", fg="#5a6472",
                     font=("Segoe UI Emoji", 11)).pack(side="left")
            tk.Label(inner, text=label, bg="#ffffff", fg="#3c4654",
                     font=("Microsoft YaHei UI", 10)).pack(side="left", padx=(9, 0))
            count = tk.Label(inner, text="", bg="#ffffff", fg="#9aa3ae",
                             font=("Microsoft YaHei UI", 9))
            count.pack(side="right")
            row.bind("<Button-1>", lambda _e, k=key: self.set_category(k))
            for child in inner.winfo_children():
                child.bind("<Button-1>", lambda _e, k=key: self.set_category(k))
            self.cat_labels[key] = (row, inner, count)

        tk.Frame(side, bg="#eef1f4", height=1).pack(fill="x", padx=18, pady=14)

        about = tk.Frame(side, bg="#ffffff", cursor="hand2")
        about.pack(fill="x", padx=10, pady=1)
        about_inner = tk.Frame(about, bg="#ffffff")
        about_inner.pack(fill="x", padx=8, pady=7)
        tk.Label(about_inner, text="ℹ", bg="#ffffff", fg="#5a6472",
                 font=("Segoe UI Emoji", 11)).pack(side="left")
        tk.Label(about_inner, text="关于", bg="#ffffff", fg="#3c4654",
                 font=("Microsoft YaHei UI", 10)).pack(side="left", padx=(9, 0))
        for child in (about, about_inner) + tuple(about_inner.winfo_children()):
            child.bind("<Button-1>", lambda _e: self.show_about())
        self.about_nav = (about, about_inner)

        tk.Label(side, text="v1.0 · 2026-12-01", bg="#ffffff", fg="#c2c9d1",
                 font=("Microsoft YaHei UI", 8)).pack(side="bottom", anchor="w", padx=20, pady=14)

    # ---- 主区 ----
    def _build_main(self) -> None:
        outer = tk.Frame(self.root, bg="#f5f7fa")
        outer.pack(side="left", fill="both", expand=True)

        self.view_dashboard = tk.Frame(outer, bg="#f5f7fa")
        self.view_dashboard.pack(fill="both", expand=True)
        self.view_about = tk.Frame(outer, bg="#f5f7fa")

        main = self.view_dashboard

        header = tk.Frame(main, bg="#f5f7fa")
        header.pack(fill="x", padx=26, pady=(20, 4))
        tk.Label(header, text="本地服务总览", bg="#f5f7fa", fg="#1f2430",
                 font=("Microsoft YaHei UI", 20, "bold")).pack(side="left")
        self.sub_label = tk.Label(header, text="", bg="#f5f7fa", fg="#8a94a0",
                                  font=("Microsoft YaHei UI", 9))
        self.sub_label.pack(side="left", padx=(12, 0), pady=(8, 0))

        actions = tk.Frame(header, bg="#f5f7fa")
        actions.pack(side="right")
        ttkb.Button(actions, text="↻ 刷新", bootstyle="secondary-outline",
                    command=self.refresh_async).pack(side="left", padx=4)
        ttkb.Button(actions, text="⚡ 一键启动算力", bootstyle="primary",
                    command=self.start_core_all).pack(side="left", padx=4)

        # 概览
        tiles = tk.Frame(main, bg="#f5f7fa")
        tiles.pack(fill="x", padx=26, pady=(14, 6))
        self.tile_running = self._tile(tiles, "运行中", "#34a775")
        self.tile_stopped = self._tile(tiles, "已停止", "#8a94a0")
        self.tile_total = self._tile(tiles, "服务总数", "#4c8bf5")

        # 搜索
        search_box = tk.Frame(main, bg="#f5f7fa")
        search_box.pack(fill="x", padx=26, pady=(12, 8))
        self.search_var = tk.StringVar()
        entry = tk.Entry(search_box, textvariable=self.search_var, relief="flat",
                         bg="#ffffff", fg="#212529", insertbackground="#212529",
                         highlightthickness=1, highlightbackground="#dfe4ea",
                         highlightcolor="#4c8bf5", font=("Microsoft YaHei UI", 10))
        entry.pack(fill="x", ipady=7)
        self._placeholder(entry, "搜索服务名称或说明")
        self.search_var.trace_add("write", lambda *_: self.render_rows())

        # 列表
        wrap = tk.Frame(main, bg="#f5f7fa")
        wrap.pack(fill="both", expand=True, padx=26, pady=(0, 6))
        self.canvas = tk.Canvas(wrap, bg="#f5f7fa", highlightthickness=0)
        scroll = ttkb.Scrollbar(wrap, orient="vertical", command=self.canvas.yview,
                                bootstyle="round")
        self.canvas.configure(yscrollcommand=scroll.set)
        scroll.pack(side="right", fill="y")
        self.canvas.pack(side="left", fill="both", expand=True)
        self.list_frame = tk.Frame(self.canvas, bg="#f5f7fa")
        self.window_id = self.canvas.create_window((0, 0), window=self.list_frame, anchor="nw")
        self.list_frame.bind("<Configure>",
                             lambda _e: self.canvas.configure(scrollregion=self.canvas.bbox("all")))
        # 拖拽窗口时只更新宽度，换行宽度用防抖延后计算，避免每像素触发重排（卡顿根因）
        self.canvas.bind("<Configure>", self._on_canvas_resize)
        self.canvas.bind_all("<MouseWheel>", self._on_wheel)

        # 底栏
        bottom = tk.Frame(main, bg="#f5f7fa")
        bottom.pack(fill="x", padx=26, pady=(0, 12))
        self.footer = tk.Label(bottom, text="", bg="#f5f7fa", fg="#8a94a0",
                               font=("Microsoft YaHei UI", 9))
        self.footer.pack(side="left")

        self.build_rows()
        self._build_about_page()

    def _build_about_page(self) -> None:
        """右侧「关于」页：与总览同一片区域，切换显示，不弹新窗口。"""
        page = self.view_about

        header = tk.Frame(page, bg="#f5f7fa")
        header.pack(fill="x", padx=26, pady=(20, 4))
        tk.Label(header, text="关于服务管家", bg="#f5f7fa", fg="#1f2430",
                 font=("Microsoft YaHei UI", 20, "bold")).pack(side="left")
        tk.Label(header, text="v1.0 · 2026-12-01 · 幽幽本地服务控制台", bg="#f5f7fa",
                 fg="#8a94a0", font=("Microsoft YaHei UI", 9)).pack(side="left", padx=(12, 0), pady=(8, 0))
        ttkb.Button(header, text="← 返回总览", bootstyle="secondary-outline",
                    command=self.show_dashboard).pack(side="right", padx=4)

        body = tk.Frame(page, bg="#f5f7fa")
        body.pack(fill="both", expand=True, padx=26, pady=(10, 12))
        canvas = tk.Canvas(body, bg="#f5f7fa", highlightthickness=0)
        sb = ttkb.Scrollbar(body, orient="vertical", command=canvas.yview, bootstyle="round")
        canvas.configure(yscrollcommand=sb.set)
        sb.pack(side="right", fill="y")
        canvas.pack(side="left", fill="both", expand=True)
        inner = tk.Frame(canvas, bg="#f5f7fa")
        item_id = canvas.create_window((0, 0), window=inner, anchor="nw")
        canvas.bind("<Configure>",
                    lambda e: canvas.itemconfigure(item_id, width=max(320, e.width - 4)))
        inner.bind("<Configure>",
                   lambda _e: canvas.configure(scrollregion=canvas.bbox("all")))

        def section(title: str, text: str) -> None:
            card = tk.Frame(inner, bg="#ffffff", highlightthickness=1,
                            highlightbackground="#e6e9ee")
            card.pack(fill="x", pady=(0, 10))
            tk.Label(card, text=title, bg="#ffffff", fg="#212529",
                     font=("Microsoft YaHei UI", 10, "bold")).pack(anchor="w", padx=16, pady=(12, 2))
            note = tk.Label(card, text=text, bg="#ffffff", fg="#5a6472", justify="left",
                            wraplength=560, font=("Microsoft YaHei UI", 9))
            note.pack(anchor="w", padx=16, pady=(0, 12))
            card.bind("<Configure>",
                      lambda e, lbl=note: _rewrap(lbl, e.width - 40))

        section("它是什么",
                "替代 start-all.bat 按键菜单的图形控制台，负责本机 7 个服务的启停与状态查看。\n"
                "风格与「密码管家」一致（Tkinter + ttkbootstrap flatly 主题）。")
        section("关闭窗口会怎样",
                "关闭本窗口不会停止任何服务：每个服务都在自己的控制台窗口里独立运行，\n"
                "要停某个服务请用对应卡片的「停止」按钮。")
        section("服务与依赖",
                "RAG 知识库（:8100/:8101）：服务器 bot 的知识库问答依赖它；关掉后 bot 连续 3 次失败\n"
                "会熔断 60 秒，期间回落普通对话；知识库页面 http://127.0.0.1:8100/ui 也打不开。\n\n"
                "GPT-SoVITS（:9880）与 ComfyUI（:9188）：服务器 bot 的语音/生图回调依赖它们，\n"
                "必须配合 frpc 的穿透通道。\n\n"
                "frpc：把本机 9880/9188 挂到服务器 127.0.0.1；关掉后 bot 的语音与生图会断。\n\n"
                "桌宠 Pet：连服务器 wss://example.com/ws/pet。\n\n"
                "NapCat（:6100）与本地 bot（:8080）：仅本地调试用；与服务器同号会互相顶号。")
        section("状态与操作",
                "状态每 5 秒自动检测：有端口的服务探测端口，frpc 与桌宠查询进程。\n"
                "运行中的服务会禁用「启动」，已停止的禁用「停止」；操作进行中两个按钮都会锁住。\n"
                "「一键启动算力」= frpc + SoVITS + ComfyUI + 桌宠，不包含 RAG 与 bot。\n"
                "停止 bot / RAG / frpc 会二次确认，因为这三种会影响线上功能。")
        section("实现",
                "端口探测：socket 连接 127.0.0.1:<port>。\n"
                "进程查询：PowerShell Get-Process（隐藏窗口）。\n"
                "启停命令与 start-all.bat 保持一致，通过 cmd /c start 打开独立控制台窗口。\n"
                "源码：tools\\service-panel\\svcpanel.pyw")

    def show_about(self) -> None:
        self.view_dashboard.pack_forget()
        self.view_about.pack(fill="both", expand=True)
        self.current_view = "about"
        self._update_cat_counts()

    def show_dashboard(self) -> None:
        self.view_about.pack_forget()
        self.view_dashboard.pack(fill="both", expand=True)
        self.current_view = "dashboard"
        self._update_cat_counts()

    def _tile(self, parent: tk.Frame, label: str, color: str) -> tk.Label:
        card = tk.Frame(parent, bg="#ffffff", highlightthickness=1,
                        highlightbackground="#e6e9ee")
        card.pack(side="left", fill="x", expand=True, padx=(0, 10))
        num = tk.Label(card, text="0", bg="#ffffff", fg=color,
                       font=("Microsoft YaHei UI", 22, "bold"))
        num.pack(anchor="w", padx=16, pady=(10, 0))
        tk.Label(card, text=label, bg="#ffffff", fg="#8a94a0",
                 font=("Microsoft YaHei UI", 9)).pack(anchor="w", padx=16, pady=(0, 10))
        return num

    def _placeholder(self, entry: tk.Entry, text: str) -> None:
        entry.insert(0, text)
        entry.configure(foreground="#aab2bd")

        def on_in(_e):
            if entry.get() == text:
                entry.delete(0, "end")
                entry.configure(foreground="#212529")

        def on_out(_e):
            if not entry.get().strip():
                entry.delete(0, "end")
                entry.insert(0, text)
                entry.configure(foreground="#aab2bd")

        entry.bind("<FocusIn>", on_in)
        entry.bind("<FocusOut>", on_out)

    # ---- 行 ----
    def build_rows(self) -> None:
        for child in self.list_frame.winfo_children():
            child.destroy()
        self.rows.clear()
        self._note_labels.clear()
        for idx, svc in enumerate(SERVICES):
            self.rows[svc["key"]] = self._build_row(svc, PALETTE[idx % len(PALETTE)])
        self.canvas.yview_moveto(0)
        self.render_rows()
        self.root.after_idle(self._schedule_relayout)

    def _build_row(self, svc: dict, color: str) -> dict:
        card = tk.Frame(self.list_frame, bg="#ffffff", highlightthickness=1,
                        highlightbackground="#e6e9ee")
        card.pack(fill="x", pady=5)

        inner = tk.Frame(card, bg="#ffffff")
        inner.pack(fill="x", padx=16, pady=12)

        icon = tk.Canvas(inner, width=44, height=44, bg="#ffffff", highlightthickness=0)
        icon.pack(side="left")
        icon.create_oval(2, 2, 42, 42, fill=tint(color, 0.14), outline="")
        icon.create_text(22, 22, text=svc["emoji"], font=("Segoe UI Emoji", 15))

        # 先放右侧按钮区，保证窄窗口下按钮不被文字挤掉
        right = tk.Frame(inner, bg="#ffffff")
        right.pack(side="right")

        text = tk.Frame(inner, bg="#ffffff")
        text.pack(side="left", fill="x", expand=True, padx=(12, 8))
        name = tk.Label(text, text=svc["name"], bg="#ffffff", fg="#212529",
                        font=("Microsoft YaHei UI", 11, "bold"))
        name.pack(anchor="w")
        meta = svc["note"]
        if svc.get("port"):
            meta = f"端口 {svc['port']} · {meta}"
        note_label = tk.Label(text, text=meta, bg="#ffffff", fg="#8a94a0", anchor="w",
                              justify="left", wraplength=400,
                              font=("Microsoft YaHei UI", 9))
        note_label.pack(anchor="w")
        self._note_labels.append((text, note_label))

        pill = tk.Canvas(right, width=74, height=26, bg="#ffffff", highlightthickness=0)
        pill.pack(side="left", padx=(0, 12))

        btns = tk.Frame(right, bg="#ffffff")
        btns.pack(side="left")

        start = ttkb.Button(btns, text="启动", bootstyle="success-outline", width=6,
                            command=lambda k=svc["key"]: self.do_start(k))
        start.pack(side="left", padx=3)
        stop = ttkb.Button(btns, text="停止", bootstyle="secondary-outline", width=6,
                           command=lambda k=svc["key"]: self.do_stop(k))
        stop.pack(side="left", padx=3)
        openb = None
        if svc.get("open"):
            openb = ttkb.Button(btns, text=svc.get("open_label", "打开"),
                                bootstyle="primary-outline", width=10,
                                command=lambda u=svc["open"]: webbrowser.open(u))
            openb.pack(side="left", padx=3)

        return {"frame": card, "pill": pill, "start": start, "stop": stop,
                "open": openb, "svc": svc}

    def _pill(self, canvas: tk.Canvas, running: bool, busy: bool = False) -> None:
        canvas.delete("all")
        if busy:
            fill, fg, label = "#fff4e0", "#b45309", "操作中"
        elif running:
            fill, fg, label = "#e8f8ef", "#0f7b4f", "运行中"
        else:
            fill, fg, label = "#f1f3f5", "#6b7280", "已停止"
        w, h = 74, 26
        canvas.create_oval(1, 1, 25, h - 1, fill=fill, outline="")
        canvas.create_oval(w - 25, 1, w - 1, h - 1, fill=fill, outline="")
        canvas.create_rectangle(12, 1, w - 12, h - 1, fill=fill, outline="")
        canvas.create_text(w // 2, h // 2, text=label, fill=fg,
                           font=("Microsoft YaHei UI", 9, "bold"))

    def render_rows(self) -> None:
        keyword = self.search_var.get().strip()
        if keyword in ("", "搜索服务名称或说明"):
            keyword = ""
        running = 0
        total = 0
        for key, row in self.rows.items():
            svc = row["svc"]
            visible = self.filter_cat in ("all", svc["cat"])
            if visible and keyword:
                haystack = svc["name"] + svc["note"] + str(svc.get("port", ""))
                visible = keyword.lower() in haystack.lower()
            if visible:
                row["frame"].pack(fill="x", pady=5)
                total += 1
                if self.status.get(key):
                    running += 1
            else:
                row["frame"].pack_forget()
            self._pill(row["pill"], bool(self.status.get(key)), key in self.busy)
            # 运行中不允许再点「启动」，已停止不允许点「停止」；操作中两键都禁用
            busy = key in self.busy
            live = bool(self.status.get(key))
            row["start"].configure(state="disabled" if (busy or live) else "normal")
            row["stop"].configure(state="disabled" if (busy or not live) else "normal")
        self.tile_running.configure(text=str(running))
        self.tile_stopped.configure(text=str(total - running))
        self.tile_total.configure(text=str(total))
        self.sub_label.configure(text=f"{running} 个服务运行中")
        self.footer.configure(
            text=f"最后刷新 {self.last_refresh} · 每 5 秒自动检测端口与进程")
        self._update_cat_counts()

    def _update_cat_counts(self) -> None:
        counts = {"all": 0, "core": 0, "local": 0}
        for svc in SERVICES:
            counts["all"] += 1
            counts[svc["cat"]] += 1
        for key, (_row, inner, count) in self.cat_labels.items():
            selected = key == self.filter_cat and self.current_view == "dashboard"
            bg = "#e7f0fe" if selected else "#ffffff"
            inner.configure(bg=bg)
            for child in inner.winfo_children():
                child.configure(bg=bg)
            count.configure(text=str(counts[key]))
        nav_bg = "#e7f0fe" if self.current_view == "about" else "#ffffff"
        about_row, about_inner = self.about_nav
        about_row.configure(bg=nav_bg)
        about_inner.configure(bg=nav_bg)
        for child in about_inner.winfo_children():
            child.configure(bg=nav_bg)

    def set_category(self, key: str) -> None:
        self.filter_cat = key
        if self.current_view != "dashboard":
            self.show_dashboard()
        for row, _inner, _count in self.cat_labels.values():
            row.configure(bg="#ffffff")
        self._update_cat_counts()
        self.render_rows()

    # ---- 刷新 / 操作 ----
    def refresh_async(self) -> None:
        if self._probing:
            return
        self._probing = True

        def work():
            try:
                status = probe_status()
                self._post(lambda: self._apply_status(status))
            finally:
                self._probing = False
        threading.Thread(target=work, daemon=True).start()

    def _apply_status(self, status: dict[str, bool]) -> None:
        self.status = status
        self.last_refresh = time.strftime("%H:%M:%S")
        self.render_rows()

    def _set_busy(self, key: str, busy: bool) -> None:
        if busy:
            self.busy.add(key)
        else:
            self.busy.discard(key)
        row = self.rows.get(key)
        if row:
            state = "disabled" if busy else "normal"
            row["start"].configure(state=state)
            row["stop"].configure(state=state)
        self.render_rows()

    def do_start(self, key: str) -> None:
        self._set_busy(key, True)
        self.footer.configure(text=f"正在启动 {SERVICE_BY_KEY[key]['name']} …")

        def work():
            try:
                msg = start_service(key)
            except Exception as exc:  # noqa: BLE001
                msg = f"启动失败：{exc}"
            self._post(lambda: self._after_action(key, msg))
        threading.Thread(target=work, daemon=True).start()

    def do_stop(self, key: str) -> None:
        name = SERVICE_BY_KEY[key]["name"]
        if not self._confirm_stop(key):
            return
        self._set_busy(key, True)
        self.footer.configure(text=f"正在停止 {name} …")

        def work():
            try:
                msg = stop_service(key)
            except Exception as exc:  # noqa: BLE001
                msg = f"停止失败：{exc}"
            self._post(lambda: self._after_action(key, msg))
        threading.Thread(target=work, daemon=True).start()

    def _confirm_stop(self, key: str) -> bool:
        svc = SERVICE_BY_KEY[key]
        risky = {
            "bot": "本地 bot 与服务器同号，停止后不影响服务器正式实例。",
            "rag": "停止后知识库页面打不开，bot 的知识库问答会熔断回落普通对话。",
            "frpc": "停止后服务器 bot 的生图/语音回调会断。",
        }
        if key in risky:
            return tk.messagebox.askyesno("确认停止", f"停止 {svc['name']}？\n\n{risky[key]}")
        return True

    def _after_action(self, key: str, msg: str) -> None:
        self.footer.configure(text=msg)
        self._set_busy(key, False)
        self.root.after(1200, self.refresh_async)

    def start_core_all(self) -> None:
        keys = [k for k in ("frpc", "sovits", "comfy", "pet") if not self.status.get(k)]
        if not keys:
            self.footer.configure(text="服务器依赖的算力/桌宠已在运行。")
            return

        def work():
            done = []
            for k in keys:
                try:
                    done.append(start_service(k))
                except Exception as exc:  # noqa: BLE001
                    done.append(f"{k}: {exc}")
                time.sleep(0.4)
            self._post(lambda: self._after_action("all", "；".join(done)))
        self.footer.configure(text="正在一键启动算力（frpc / SoVITS / ComfyUI / 桌宠）…")
        threading.Thread(target=work, daemon=True).start()

    # ---- 布局与关于 ----
    def _on_canvas_resize(self, event) -> None:
        """拖拽窗口时不重排内容（只裁剪显示），停手后再按最终宽度重排，保证拖拽流畅。"""
        if abs(event.width - self._last_canvas_width) < 6:
            return
        self._last_canvas_width = event.width
        if self._relayout_job is not None:
            self.root.after_cancel(self._relayout_job)
        self._relayout_job = self.root.after(70, self._apply_canvas_layout)

    def _apply_canvas_layout(self) -> None:
        self._relayout_job = None
        self.canvas.itemconfigure(self.window_id, width=max(200, self.canvas.winfo_width()))
        if self._wrap_job is not None:
            self.root.after_cancel(self._wrap_job)
        self._wrap_job = self.root.after(70, self._apply_wraplength)

    def _apply_wraplength(self) -> None:
        self._wrap_job = None
        # 每行按钮数量不同，换行宽度必须按各自文字区实际宽度算，不能用统一偏移
        for frame, label in self._note_labels:
            width = frame.winfo_width()
            if width <= 1:
                continue
            _rewrap(label, width - 4)

    def _schedule_relayout(self) -> None:
        if self._relayout_job is not None:
            self.root.after_cancel(self._relayout_job)
        self._relayout_job = self.root.after(30, self._apply_canvas_layout)

    # ---- 杂项 ----
    def _on_wheel(self, event):
        self.canvas.yview_scroll(int(-event.delta / 120), "units")

    def run(self) -> None:
        self.root.mainloop()


if __name__ == "__main__":
    ServicePanel().run()