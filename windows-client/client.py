import json
import os
import queue
import re
import socket
import struct
import subprocess
import sys
import threading
import time
import tkinter as tk
from pathlib import Path
from tkinter import filedialog, messagebox, ttk
from urllib.parse import parse_qs, urlparse

try:
    import ctypes
    from ctypes import wintypes
except Exception:
    ctypes = None
    wintypes = None

try:
    import cv2
except Exception:
    cv2 = None

try:
    import zxingcpp
except Exception:
    zxingcpp = None

try:
    import numpy as np
except Exception:
    np = None

try:
    from PIL import ImageGrab
except Exception:
    ImageGrab = None


APP_TITLE = "Hotspot 传输"
SINGLE_INSTANCE_MUTEX = "Local\\HotspotTransferClient.SingleInstance"
ERROR_ALREADY_EXISTS = 183

BG = "#f5f7fb"
CARD = "#ffffff"
TEXT = "#1e293b"
MUTED = "#64748b"
BORDER = "#e2e8f0"
PRIMARY = "#2563eb"
PRIMARY_DARK = "#1d4ed8"
DANGER = "#dc2626"

FRAME_JSON = 1
FRAME_FILE_BYTES = 2
DISCOVERY_PORT = 5051
DISCOVERY_REQUEST_TYPE = "discover_hotspot_transfer"
DISCOVERY_RESPONSE_TYPE = "discover_hotspot_transfer_response"
DISCOVERY_BROADCAST_INTERVAL_SECONDS = 1.0
SERVER_ROLE = "windows_server"
CLIENT_ROLE = "windows_client"


class FrameSocket:
    def __init__(self, connected_socket: socket.socket):
        self.connected_socket = connected_socket
        self.send_lock = threading.Lock()

    def send_frame(self, frame_type: int, payload: bytes) -> None:
        header = struct.pack(">BI", frame_type, len(payload))
        with self.send_lock:
            self.connected_socket.sendall(header)
            if payload:
                self.connected_socket.sendall(payload)

    def read_exact(self, size: int) -> bytes:
        buffer = b""
        while len(buffer) < size:
            chunk = self.connected_socket.recv(size - len(buffer))
            if not chunk:
                raise ConnectionError("连接已关闭")
            buffer += chunk
        return buffer

    def read_frame(self) -> tuple[int, bytes]:
        header = self.read_exact(5)
        frame_type, payload_size = struct.unpack(">BI", header)
        payload = self.read_exact(payload_size) if payload_size > 0 else b""
        return frame_type, payload


class IncomingFileState:
    def __init__(self, file_name: str, file_size: int, transfer_id: str, output_path: Path):
        self.file_name = file_name
        self.file_size = file_size
        self.transfer_id = transfer_id
        self.output_path = output_path
        self.received_size = 0
        if file_size > 0:
            self.progress_log_interval = max(file_size // 50, 8 * 1024 * 1024)
        else:
            self.progress_log_interval = 8 * 1024 * 1024
        self.next_progress_log = self.progress_log_interval
        self.file_handle = open(output_path, "wb")

    def append_bytes(self, payload: bytes) -> None:
        self.file_handle.write(payload)
        self.received_size += len(payload)

    def should_log_progress(self) -> bool:
        if self.file_size > 0 and self.received_size >= self.file_size:
            return True
        return self.received_size >= self.next_progress_log

    def mark_progress_logged(self) -> None:
        self.next_progress_log = self.received_size + self.progress_log_interval

    def close(self) -> None:
        self.file_handle.close()


class ClientApp:
    def __init__(self, root_window: tk.Tk):
        self.root_window = root_window
        self.root_window.title(f"{APP_TITLE} · Windows 客户端")
        self.root_window.geometry("1020x820")
        self.root_window.minsize(880, 700)
        self.root_window.configure(bg=BG)

        self.icon_images: dict[str, tk.PhotoImage | None] = {}
        self.progress_value = 0.0
        self.last_receive_ui_update = 0.0

        self.connected_socket: socket.socket | None = None
        self.frame_socket: FrameSocket | None = None
        self.receive_thread: threading.Thread | None = None
        self.incoming_file_state: IncomingFileState | None = None
        self.is_connected = False
        self.auto_connect_enabled = True
        self.auto_connect_in_progress = False
        self.auto_connect_lock = threading.Lock()
        self.last_discovered_endpoint: tuple[str, int] | None = None
        self.manual_search_until_connected = False
        self.file_send_in_progress = False
        self.discovery_targets_cache: list[str] = ["255.255.255.255"]
        self.discovery_targets_cache_until = 0.0
        self.discovery_targets_cache_ttl_seconds = 20.0

        self.is_server_running = False
        self.server_socket: socket.socket | None = None
        self.server_thread: threading.Thread | None = None
        self.server_accept_stop = threading.Event()
        self.discovery_responder_thread: threading.Thread | None = None
        self.discovery_responder_stop = threading.Event()
        self.discovery_broadcaster_thread: threading.Thread | None = None
        self.discovery_broadcaster_stop = threading.Event()
        self.server_listening_port = 0

        self.log_queue: queue.Queue[str] = queue.Queue()

        self.config_dir = Path(os.getenv("APPDATA", str(Path.home()))) / "HotspotTransferClient"
        self.config_dir.mkdir(parents=True, exist_ok=True)
        self.config_path = self.config_dir / "client_config.json"

        saved_endpoints = self.read_config()
        self.saved_client_ip = str(saved_endpoints.get("client_ip", "192.168.43.1"))
        self.saved_client_port = str(saved_endpoints.get("client_port", "5050"))
        self.saved_server_port = str(saved_endpoints.get("server_port", "5050"))

        self.auto_connect_enabled = self.load_auto_connect_enabled()
        self.auto_connect_var = tk.BooleanVar(value=self.auto_connect_enabled)

        self.app_mode = self.load_app_mode()
        self.app_mode_var = tk.StringVar(value=self.app_mode)

        self.receive_folder_var = tk.StringVar()
        self.received_folder = self.load_receive_folder()
        self.receive_folder_var.set(str(self.received_folder))

        self.build_ui()
        self.root_window.after(120, self.flush_log_queue)
        self.root_window.after(2200, self.auto_connect_tick)
        self.log(f"接收目录: {self.received_folder}")

    def default_receive_folder(self) -> Path:
        return Path.home() / "Downloads"

    def load_receive_folder(self) -> Path:
        default_folder = self.default_receive_folder()
        folder_from_config: Path | None = None

        try:
            content = self.read_config()
            configured = str(content.get("receive_folder", "")).strip()
            if configured:
                folder_from_config = Path(configured)
        except Exception:
            folder_from_config = None

        resolved = folder_from_config or default_folder
        resolved.mkdir(parents=True, exist_ok=True)
        return resolved

    def save_receive_folder(self) -> None:
        content = self.read_config()
        content["receive_folder"] = str(self.received_folder)
        self.write_config(content)

    def load_auto_connect_enabled(self) -> bool:
        content = self.read_config()
        return bool(content.get("auto_connect_enabled", True))

    def save_auto_connect_enabled(self) -> None:
        content = self.read_config()
        content["auto_connect_enabled"] = bool(self.auto_connect_enabled)
        self.write_config(content)

    def load_app_mode(self) -> str:
        content = self.read_config()
        mode = str(content.get("app_mode", "client")).strip().lower()
        return mode if mode in ("client", "server") else "client"

    def save_app_mode(self) -> None:
        content = self.read_config()
        content["app_mode"] = self.app_mode
        self.write_config(content)

    def read_config(self) -> dict:
        if not self.config_path.exists():
            return {}
        try:
            content = json.loads(self.config_path.read_text(encoding="utf-8"))
            if isinstance(content, dict):
                return content
        except Exception:
            pass
        return {}

    def write_config(self, payload: dict) -> None:
        self.config_path.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")

    def save_endpoints(self) -> None:
        content = self.read_config()
        content["client_ip"] = self.ip_entry.get().strip()
        content["client_port"] = self.port_entry.get().strip()
        content["server_port"] = self.server_port_entry.get().strip()
        self.write_config(content)

    def asset_path(self, *parts: str) -> Path:
        base = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent))
        return base.joinpath(*parts)

    def load_icon_file(self, *parts: str) -> tk.PhotoImage | None:
        key = "/".join(parts)
        if key in self.icon_images:
            return self.icon_images[key]
        image: tk.PhotoImage | None = None
        path = self.asset_path(*parts)
        if path.exists():
            try:
                image = tk.PhotoImage(file=str(path))
            except tk.TclError:
                image = None
        self.icon_images[key] = image
        return image

    def icon(self, name: str) -> tk.PhotoImage | None:
        return self.load_icon_file("assets", "icons", f"{name}.png")

    def apply_window_icon(self) -> None:
        ico_path = self.asset_path("assets", "icon.ico")
        if os.name == "nt" and ico_path.exists():
            try:
                self.root_window.iconbitmap(default=str(ico_path))
                return
            except tk.TclError:
                pass
        icon_image = self.load_icon_file("assets", "icon.png")
        if icon_image is not None:
            try:
                self.root_window.iconphoto(True, icon_image)
            except tk.TclError:
                pass

    def build_styles(self) -> None:
        style = ttk.Style(self.root_window)
        try:
            style.theme_use("clam")
        except tk.TclError:
            pass
        base_font = ("Microsoft YaHei UI", 10)
        style.configure(".", background=BG, foreground=TEXT, font=base_font)
        style.configure("TFrame", background=BG)
        style.configure("TLabel", background=BG, foreground=TEXT, font=base_font)
        style.configure("TRadiobutton", background=CARD, foreground=TEXT, font=base_font)
        style.map("TRadiobutton", foreground=[("selected", PRIMARY)])
        style.configure("TCheckbutton", background=CARD, foreground=TEXT, font=base_font)
        style.map("TCheckbutton", foreground=[("selected", PRIMARY)])
        style.configure(
            "Accent.TButton",
            background=PRIMARY,
            foreground="#ffffff",
            borderwidth=0,
            focusthickness=0,
            padding=(14, 6),
            font=base_font,
        )
        style.map(
            "Accent.TButton",
            background=[("disabled", "#c7d2fe"), ("active", PRIMARY_DARK)],
            foreground=[("disabled", "#ffffff"), ("active", "#ffffff")],
        )
        style.configure(
            "Secondary.TButton",
            background="#eef2ff",
            foreground=PRIMARY,
            borderwidth=0,
            focusthickness=0,
            padding=(12, 6),
            font=base_font,
        )
        style.map(
            "Secondary.TButton",
            background=[("disabled", "#f1f5f9"), ("active", "#dbe4ff")],
            foreground=[("disabled", "#94a3b8"), ("active", PRIMARY_DARK)],
        )
        style.configure(
            "Danger.TButton",
            background="#fee2e2",
            foreground=DANGER,
            borderwidth=0,
            focusthickness=0,
            padding=(12, 6),
            font=base_font,
        )
        style.map(
            "Danger.TButton",
            background=[("disabled", "#f1f5f9"), ("active", "#fecaca")],
            foreground=[("disabled", "#94a3b8"), ("active", "#b91c1c")],
        )
        style.configure(
            "Horizontal.TProgressbar",
            background=PRIMARY,
            troughcolor="#e2e8f0",
            borderwidth=0,
            thickness=8,
        )
        style.configure(
            "Vertical.TScrollbar",
            background="#e2e8f0",
            troughcolor=CARD,
            borderwidth=0,
            arrowsize=12,
        )

    def make_card(self, parent: tk.Widget, title: str | None = None, expand: bool = False) -> tk.Frame:
        outer = tk.Frame(parent, bg=CARD, highlightbackground=BORDER, highlightthickness=1)
        outer.pack(fill=tk.BOTH if expand else tk.X, expand=expand, pady=(0, 10))
        inner = tk.Frame(outer, bg=CARD)
        inner.pack(fill=tk.BOTH if expand else tk.X, expand=expand, padx=16, pady=12)
        if title:
            tk.Label(
                inner,
                text=title,
                bg=CARD,
                fg=MUTED,
                font=("Microsoft YaHei UI", 9, "bold"),
                anchor="w",
            ).pack(fill=tk.X, pady=(0, 8))
        return inner

    def make_button(
        self,
        parent: tk.Widget,
        text: str,
        icon_name: str | None,
        command,
        style: str = "Secondary.TButton",
    ) -> ttk.Button:
        image = self.icon(icon_name) if icon_name else None
        if image is not None:
            button = ttk.Button(parent, text=text, command=command, style=style, image=image, compound=tk.LEFT)
        else:
            button = ttk.Button(parent, text=text, command=command, style=style)
        button.pack(side=tk.LEFT, padx=(0, 8))
        return button

    def make_field(
        self,
        parent: tk.Widget,
        label_text: str,
        default_value: str,
        width: int,
        numeric: bool = False,
    ) -> tk.Entry:
        tk.Label(
            parent,
            text=label_text,
            bg=CARD,
            fg=MUTED,
            font=("Microsoft YaHei UI", 9),
        ).pack(side=tk.LEFT, padx=(0, 6))
        entry = tk.Entry(
            parent,
            width=width,
            relief="flat",
            bg="#f8fafc",
            fg=TEXT,
            highlightthickness=1,
            highlightbackground=BORDER,
            highlightcolor=PRIMARY,
            insertbackground=TEXT,
            font=("Consolas", 10) if numeric else ("Microsoft YaHei UI", 10),
        )
        entry.insert(0, default_value)
        entry.pack(side=tk.LEFT, ipady=4, padx=(0, 14))
        return entry

    def build_header(self) -> None:
        header = tk.Frame(self.root_window, bg=PRIMARY)
        header.pack(fill=tk.X)

        icon_image = self.load_icon_file("assets", "icons", "app.png")
        if icon_image is not None:
            tk.Label(header, image=icon_image, bg=PRIMARY).pack(side=tk.LEFT, padx=(18, 12), pady=14)

        title_box = tk.Frame(header, bg=PRIMARY)
        title_box.pack(side=tk.LEFT, pady=14)
        tk.Label(
            title_box,
            text=APP_TITLE,
            bg=PRIMARY,
            fg="#ffffff",
            font=("Microsoft YaHei UI", 15, "bold"),
        ).pack(anchor="w")
        tk.Label(
            title_box,
            text="手机 ⇄ 电脑 · 局域网直连传输",
            bg=PRIMARY,
            fg="#c7dbfe",
            font=("Microsoft YaHei UI", 9),
        ).pack(anchor="w", pady=(2, 0))

        self.header_status = tk.Label(
            header,
            text="未连接",
            bg="#1e3a8a",
            fg="#dbeafe",
            font=("Microsoft YaHei UI", 9),
            padx=14,
            pady=5,
        )
        self.header_status.pack(side=tk.RIGHT, padx=18)

    def build_ui(self) -> None:
        self.build_styles()
        self.apply_window_icon()
        self.build_header()

        body = tk.Frame(self.root_window, bg=BG)
        body.pack(fill=tk.BOTH, expand=True, padx=16, pady=12)

        mode_card = self.make_card(body)
        mode_row = tk.Frame(mode_card, bg=CARD)
        mode_row.pack(fill=tk.X)
        tk.Label(
            mode_row,
            text="模式",
            bg=CARD,
            fg=MUTED,
            font=("Microsoft YaHei UI", 9, "bold"),
        ).pack(side=tk.LEFT, padx=(0, 12))
        tk.Radiobutton(
            mode_row,
            text="客户端 · 主动连接",
            variable=self.app_mode_var,
            value="client",
            command=self.on_mode_change,
            bg=CARD,
            fg=TEXT,
            activebackground=CARD,
            activeforeground=PRIMARY,
            selectcolor="#ffffff",
            font=("Microsoft YaHei UI", 10),
            bd=0,
            highlightthickness=0,
            cursor="hand2",
        ).pack(side=tk.LEFT, padx=(0, 18))
        tk.Radiobutton(
            mode_row,
            text="服务端 · 等待连接",
            variable=self.app_mode_var,
            value="server",
            command=self.on_mode_change,
            bg=CARD,
            fg=TEXT,
            activebackground=CARD,
            activeforeground=PRIMARY,
            selectcolor="#ffffff",
            font=("Microsoft YaHei UI", 10),
            bd=0,
            highlightthickness=0,
            cursor="hand2",
        ).pack(side=tk.LEFT)

        self.connection_body = self.make_card(body, title="连接")

        self.client_panel = tk.Frame(self.connection_body, bg=CARD)
        client_row_one = tk.Frame(self.client_panel, bg=CARD)
        client_row_one.pack(fill=tk.X)
        self.ip_entry = self.make_field(client_row_one, "IP", self.saved_client_ip, 18, numeric=True)
        self.port_entry = self.make_field(client_row_one, "端口", self.saved_client_port, 8, numeric=True)

        client_row_two = tk.Frame(self.client_panel, bg=CARD)
        client_row_two.pack(fill=tk.X, pady=(10, 0))
        self.connect_button = self.make_button(client_row_two, "连接", "link", self.connect_to_server, "Accent.TButton")
        self.one_click_connect_button = self.make_button(
            client_row_two, "一键连接", "search", self.one_click_connect
        )
        self.auto_connect_checkbutton = tk.Checkbutton(
            client_row_two,
            text="自动连接",
            variable=self.auto_connect_var,
            command=self.on_auto_connect_toggle,
            bg=CARD,
            fg=TEXT,
            activebackground=CARD,
            activeforeground=PRIMARY,
            selectcolor="#ffffff",
            font=("Microsoft YaHei UI", 10),
            bd=0,
            highlightthickness=0,
            cursor="hand2",
        )
        self.auto_connect_checkbutton.pack(side=tk.LEFT, padx=(2, 12))
        self.scan_qr_button = self.make_button(client_row_two, "扫码连接", "qr", self.scan_qr_connect)
        self.disconnect_button = self.make_button(client_row_two, "断开", "unlink", self.disconnect, "Danger.TButton")
        self.disconnect_button.config(state=tk.DISABLED)

        self.server_panel = tk.Frame(self.connection_body, bg=CARD)
        server_row_one = tk.Frame(self.server_panel, bg=CARD)
        server_row_one.pack(fill=tk.X)
        self.server_port_entry = self.make_field(server_row_one, "监听端口", self.saved_server_port, 8, numeric=True)
        self.start_server_button = self.make_button(
            server_row_one, "启动服务", "play", self.start_server, "Accent.TButton"
        )
        self.stop_server_button = self.make_button(
            server_row_one, "停止服务", "stop", self.stop_server, "Danger.TButton"
        )
        self.stop_server_button.config(state=tk.DISABLED)

        server_row_two = tk.Frame(self.server_panel, bg=CARD)
        server_row_two.pack(fill=tk.X, pady=(10, 0))
        tk.Label(
            server_row_two,
            text="本机IP",
            bg=CARD,
            fg=MUTED,
            font=("Microsoft YaHei UI", 9),
        ).pack(side=tk.LEFT, padx=(0, 6))
        self.local_ip_label = tk.Label(server_row_two, text="未获取", bg=CARD, fg=TEXT, font=("Consolas", 10))
        self.local_ip_label.pack(side=tk.LEFT, padx=(0, 18))
        tk.Label(
            server_row_two,
            text="状态",
            bg=CARD,
            fg=MUTED,
            font=("Microsoft YaHei UI", 9),
        ).pack(side=tk.LEFT, padx=(0, 6))
        self.server_status_label = tk.Label(
            server_row_two,
            text="未启动",
            bg=CARD,
            fg=MUTED,
            font=("Microsoft YaHei UI", 9),
        )
        self.server_status_label.pack(side=tk.LEFT)
        self.server_disconnect_button = self.make_button(
            server_row_two, "断开对端", "unlink", self.disconnect, "Danger.TButton"
        )
        self.server_disconnect_button.config(state=tk.DISABLED)

        self.action_frame = self.make_card(body, title="传输")
        action_row = tk.Frame(self.action_frame, bg=CARD)
        action_row.pack(fill=tk.X)
        self.send_file_button = self.make_button(action_row, "发送文件", "file", self.send_file, "Accent.TButton")
        self.send_file_button.config(state=tk.DISABLED)
        self.send_clipboard_button = self.make_button(action_row, "发送剪贴板", "clipboard", self.send_clipboard)
        self.send_clipboard_button.config(state=tk.DISABLED)

        message_row = tk.Frame(self.action_frame, bg=CARD)
        message_row.pack(fill=tk.X, pady=(10, 0))
        self.message_entry = tk.Entry(
            message_row,
            relief="flat",
            bg="#f8fafc",
            fg=TEXT,
            highlightthickness=1,
            highlightbackground=BORDER,
            highlightcolor=PRIMARY,
            insertbackground=TEXT,
            font=("Microsoft YaHei UI", 10),
        )
        self.message_entry.pack(side=tk.LEFT, fill=tk.X, expand=True, ipady=5, padx=(0, 8))
        self.message_entry.bind("<Return>", lambda _event: self.send_message())
        self.send_message_button = self.make_button(
            message_row, "发送消息", "message", self.send_message, "Accent.TButton"
        )
        self.send_message_button.config(state=tk.DISABLED)

        progress_row = tk.Frame(self.action_frame, bg=CARD)
        progress_row.pack(fill=tk.X, pady=(10, 0))
        self.progress_bar = ttk.Progressbar(progress_row, style="Horizontal.TProgressbar", maximum=100, value=0)
        self.progress_bar.pack(side=tk.LEFT, fill=tk.X, expand=True)
        self.progress_label = tk.Label(
            progress_row,
            text="空闲",
            bg=CARD,
            fg=MUTED,
            font=("Microsoft YaHei UI", 9),
            width=22,
            anchor="e",
        )
        self.progress_label.pack(side=tk.LEFT, padx=(10, 0))

        folder_card = self.make_card(body, title="接收目录")
        folder_row = tk.Frame(folder_card, bg=CARD)
        folder_row.pack(fill=tk.X)
        self.receive_folder_entry = tk.Entry(
            folder_row,
            textvariable=self.receive_folder_var,
            relief="flat",
            bg="#f8fafc",
            fg=TEXT,
            highlightthickness=1,
            highlightbackground=BORDER,
            highlightcolor=PRIMARY,
            insertbackground=TEXT,
            font=("Consolas", 9),
        )
        self.receive_folder_entry.pack(side=tk.LEFT, fill=tk.X, expand=True, ipady=5, padx=(0, 10))
        self.choose_folder_button = self.make_button(folder_row, "选择目录", "folder", self.choose_receive_folder)
        self.open_folder_button = self.make_button(folder_row, "打开目录", "open", self.open_receive_folder)

        log_card = self.make_card(body, title="日志", expand=True)
        log_box = tk.Frame(log_card, bg=CARD)
        log_box.pack(fill=tk.BOTH, expand=True)
        self.log_area = tk.Text(
            log_box,
            wrap=tk.WORD,
            bg="#0b1220",
            fg="#cbd5e1",
            insertbackground="#cbd5e1",
            relief="flat",
            font=("Consolas", 9),
            padx=10,
            pady=8,
            height=10,
        )
        log_scroll = ttk.Scrollbar(log_box, orient=tk.VERTICAL, command=self.log_area.yview)
        self.log_area.configure(yscrollcommand=log_scroll.set)
        log_scroll.pack(side=tk.RIGHT, fill=tk.Y)
        self.log_area.pack(side=tk.LEFT, fill=tk.BOTH, expand=True)

        self.apply_mode_ui()
        self.update_status_pill()

    def on_mode_change(self) -> None:
        new_mode = self.app_mode_var.get()
        if new_mode not in ("client", "server"):
            return
        if new_mode == self.app_mode:
            return
        if self.is_connected:
            self.disconnect()
        if new_mode == "server" and self.is_server_running:
            self.stop_server()
        self.app_mode = new_mode
        self.save_app_mode()
        self.apply_mode_ui()
        self.log(f"已切换到{'客户端' if new_mode == 'client' else '服务端'}模式")

    def apply_mode_ui(self) -> None:
        if self.app_mode == "server":
            self.client_panel.pack_forget()
            self.server_panel.pack(fill=tk.X)
            self.local_ip_label.config(text=self.format_local_ip_text())
        else:
            self.server_panel.pack_forget()
            self.client_panel.pack(fill=tk.X)
        self.update_status_pill()

    def update_status_pill(self) -> None:
        if not hasattr(self, "header_status"):
            return
        if self.is_connected:
            text, background, foreground = "已连接", "#15803d", "#dcfce7"
        elif self.is_server_running:
            text, background, foreground = "监听中", "#b45309", "#fef3c7"
        else:
            text, background, foreground = "未连接", "#1e3a8a", "#dbeafe"
        self.header_status.config(text=text, bg=background, fg=foreground)

    def update_progress(self, percent: float, label_text: str = "") -> None:
        clamped = max(0.0, min(100.0, float(percent)))
        self.progress_value = clamped
        self.progress_bar.config(value=clamped)
        self.progress_label.config(text=label_text or f"{clamped:.1f}%")

    def reset_progress(self) -> None:
        self.progress_value = 0.0
        self.progress_bar.config(value=0)
        self.progress_label.config(text="空闲")

    def format_local_ip_text(self) -> str:
        addresses = self.get_local_ip_addresses()
        return ", ".join(addresses) if addresses else "未获取"

    def get_local_ip_addresses(self) -> list[str]:
        addresses: list[str] = []
        try:
            creation_flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
            result = subprocess.run(
                ["ipconfig"],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="ignore",
                shell=False,
                timeout=4,
                creationflags=creation_flags,
            )
            for raw_line in result.stdout.splitlines():
                line = raw_line.strip()
                lower = line.lower()
                if ("ipv4" in lower or "ip address" in lower or "ipv4 地址" in line) and re.findall(
                    r"\b(?:\d{1,3}\.){3}\d{1,3}\b", line
                ):
                    for candidate in re.findall(r"\b(?:\d{1,3}\.){3}\d{1,3}\b", line):
                        if (
                            self.is_ipv4_address(candidate)
                            and not candidate.startswith("127.")
                            and not candidate.startswith("169.254.")
                        ):
                            addresses.append(candidate)
        except Exception:
            pass
        if not addresses:
            try:
                probe_socket = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
                probe_socket.connect(("8.8.8.8", 80))
                addresses.append(probe_socket.getsockname()[0])
                probe_socket.close()
            except OSError:
                pass
        return addresses

    def choose_announce_ip(self, local_ips: list[str], remote_ip: str) -> str:
        if not local_ips:
            return remote_ip or ""
        remote_prefix = remote_ip.split(".")[:3] if remote_ip else []
        for ip in local_ips:
            if remote_prefix and ip.split(".")[:3] == remote_prefix:
                return ip
        return local_ips[0]

    def start_server(self) -> None:
        if self.is_server_running:
            self.log("服务已在运行")
            return

        port_text = self.server_port_entry.get().strip()
        try:
            port_number = int(port_text)
        except ValueError:
            messagebox.showerror("错误", "端口必须是数字")
            return
        if not 1 <= port_number <= 65535:
            messagebox.showerror("错误", "端口范围 1-65535")
            return

        try:
            server_socket = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            server_socket.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            server_socket.bind(("", port_number))
            server_socket.listen(1)
            server_socket.settimeout(0.5)
        except OSError as bind_error:
            messagebox.showerror("启动失败", f"无法监听端口 {port_number}:\n{bind_error}")
            return

        self.server_socket = server_socket
        self.server_listening_port = port_number
        self.is_server_running = True
        self.server_accept_stop.clear()
        self.discovery_responder_stop.clear()
        self.discovery_broadcaster_stop.clear()

        self.server_thread = threading.Thread(target=self.server_accept_loop, daemon=True)
        self.server_thread.start()
        self.discovery_responder_thread = threading.Thread(
            target=self.discovery_responder_loop, args=(port_number,), daemon=True
        )
        self.discovery_responder_thread.start()
        self.discovery_broadcaster_thread = threading.Thread(
            target=self.discovery_broadcaster_loop, args=(port_number,), daemon=True
        )
        self.discovery_broadcaster_thread.start()

        self.start_server_button.config(state=tk.DISABLED)
        self.stop_server_button.config(state=tk.NORMAL)
        self.server_status_label.config(text=f"监听中 :{port_number}", fg="#1a7f37")
        self.local_ip_label.config(text=self.format_local_ip_text())
        self.log(f"服务已启动，监听端口 {port_number}")
        self.log(f"本机IP: {self.format_local_ip_text()}（让对方连接此 IP:{port_number}）")

    def stop_server(self) -> None:
        if not self.is_server_running:
            return
        self.is_server_running = False
        self.server_accept_stop.set()
        self.discovery_responder_stop.set()
        self.discovery_broadcaster_stop.set()
        if self.server_socket:
            try:
                self.server_socket.close()
            except OSError:
                pass
            self.server_socket = None
        if self.is_connected:
            self.disconnect()
        self.start_server_button.config(state=tk.NORMAL)
        self.stop_server_button.config(state=tk.DISABLED)
        self.server_status_label.config(text="未启动", fg="#555555")
        self.log("服务已停止")

    def server_accept_loop(self) -> None:
        while not self.server_accept_stop.is_set():
            try:
                accepted_socket, client_address = self.server_socket.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            accepted_socket.settimeout(None)
            self.root_window.after(
                0,
                lambda sock=accepted_socket, addr=client_address: self.attach_accepted_socket(sock, addr),
            )

    def attach_accepted_socket(self, accepted_socket: socket.socket, client_address: tuple) -> None:
        if self.is_connected:
            self.log("已有连接，先断开旧连接再接入新连接")
            self.disconnect()
        self.connected_socket = accepted_socket
        self.frame_socket = FrameSocket(accepted_socket)
        self.receive_thread = threading.Thread(target=self.receive_loop, daemon=True)
        self.receive_thread.start()
        self.update_ui_for_connection(True)
        self.manual_search_until_connected = False
        self.log(f"已接入连接: {client_address[0]}:{client_address[1]}")
        self.send_json({"type": "hello", "role": SERVER_ROLE})

    def discovery_responder_loop(self, port_number: int) -> None:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as udp_socket:
            udp_socket.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            try:
                udp_socket.bind(("", DISCOVERY_PORT))
            except OSError:
                self.log(f"UDP 响应器无法绑定 {DISCOVERY_PORT}（可能被占用），仅靠主动广播发现对端")
                return
            udp_socket.settimeout(0.5)
            while not self.discovery_responder_stop.is_set():
                try:
                    payload, remote_addr = udp_socket.recvfrom(2048)
                except socket.timeout:
                    continue
                except OSError:
                    break
                try:
                    request = json.loads(payload.decode("utf-8"))
                except Exception:
                    continue
                if request.get("type") != DISCOVERY_REQUEST_TYPE:
                    continue
                local_ips = self.get_local_ip_addresses()
                announce_ip = self.choose_announce_ip(local_ips, remote_addr[0])
                response_bytes = json.dumps(
                    {"type": DISCOVERY_RESPONSE_TYPE, "ip": announce_ip, "port": port_number},
                    ensure_ascii=False,
                ).encode("utf-8")
                try:
                    udp_socket.sendto(response_bytes, remote_addr)
                except OSError:
                    pass

    def discovery_broadcaster_loop(self, port_number: int) -> None:
        while not self.discovery_broadcaster_stop.is_set():
            if not self.is_connected and self.is_server_running:
                local_ips = self.get_local_ip_addresses()
                announce_ip = local_ips[0] if local_ips else ""
                response_bytes = json.dumps(
                    {"type": DISCOVERY_RESPONSE_TYPE, "ip": announce_ip, "port": port_number},
                    ensure_ascii=False,
                ).encode("utf-8")
                targets = self.get_discovery_targets_quiet()
                try:
                    broadcast_socket = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
                    broadcast_socket.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
                    for target in targets:
                        try:
                            broadcast_socket.sendto(response_bytes, (target, DISCOVERY_PORT))
                        except OSError:
                            continue
                    broadcast_socket.close()
                except OSError:
                    pass
            if self.discovery_broadcaster_stop.wait(DISCOVERY_BROADCAST_INTERVAL_SECONDS):
                break

    def choose_receive_folder(self) -> None:
        selected_dir = filedialog.askdirectory(initialdir=str(self.received_folder), title="选择接收文件目录")
        if not selected_dir:
            return

        path = Path(selected_dir)
        path.mkdir(parents=True, exist_ok=True)
        self.received_folder = path
        self.receive_folder_var.set(str(path))
        self.save_receive_folder()
        self.log(f"已切换接收目录: {path}")

    def open_receive_folder(self) -> None:
        self.received_folder.mkdir(parents=True, exist_ok=True)
        os.startfile(self.received_folder)

    def one_click_connect(self) -> None:
        if self.is_connected:
            self.log("当前已连接")
            return
        self.manual_search_until_connected = True
        self.log("正在一键搜索手机服务…")
        self.start_auto_connect_attempt(manual_trigger=True)

    def on_auto_connect_toggle(self) -> None:
        self.auto_connect_enabled = bool(self.auto_connect_var.get())
        if not self.auto_connect_enabled:
            self.manual_search_until_connected = False
        self.save_auto_connect_enabled()
        self.log("自动连接已开启" if self.auto_connect_enabled else "自动连接已关闭")
        if self.auto_connect_enabled and not self.is_connected:
            self.start_auto_connect_attempt(manual_trigger=False)

    def auto_connect_tick(self) -> None:
        if self.app_mode != "server" and (self.auto_connect_enabled or self.manual_search_until_connected) and not self.is_connected:
            self.start_auto_connect_attempt(manual_trigger=False)
        self.root_window.after(2500, self.auto_connect_tick)

    def start_auto_connect_attempt(self, manual_trigger: bool) -> None:
        with self.auto_connect_lock:
            if self.auto_connect_in_progress or self.is_connected:
                return
            self.auto_connect_in_progress = True
        threading.Thread(target=self.auto_connect_worker, args=(manual_trigger,), daemon=True).start()

    def _legacy_auto_connect_worker(self, manual_trigger: bool) -> None:
        try:
            endpoint = self.discover_server(timeout_seconds=2.0)
            if endpoint:
                self.root_window.after(
                    0,
                    lambda ep=endpoint, manual=manual_trigger: self.handle_discovered_endpoint(ep, manual),
                )
            elif manual_trigger:
                self.root_window.after(0, lambda: self.log("未发现已启动的手机服务，请改用扫码或手输 IP:端口"))
        finally:
            with self.auto_connect_lock:
                self.auto_connect_in_progress = False

    def auto_connect_worker(self, manual_trigger: bool) -> None:
        release_in_progress_in_finally = True
        try:
            endpoint = self.discover_server(timeout_seconds=2.0)
            if endpoint:
                release_in_progress_in_finally = False

                def handle_and_release(ep=endpoint, manual=manual_trigger) -> None:
                    try:
                        self.handle_discovered_endpoint(ep, manual)
                    finally:
                        with self.auto_connect_lock:
                            self.auto_connect_in_progress = False

                self.root_window.after(0, handle_and_release)
            elif manual_trigger:
                self.root_window.after(0, lambda: self.log("未发现服务，继续自动搜索中（可改用扫码或IP:端口）"))
        except Exception:
            pass
        finally:
            if release_in_progress_in_finally:
                with self.auto_connect_lock:
                    self.auto_connect_in_progress = False

    def discover_server(self, timeout_seconds: float) -> tuple[str, int] | None:
        request_bytes = json.dumps(
            {"type": DISCOVERY_REQUEST_TYPE, "client": "windows", "ts": int(time.time())},
            ensure_ascii=False,
        ).encode("utf-8")
        discovery_targets = self.get_discovery_targets_quiet()

        deadline = time.time() + timeout_seconds
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as udp_socket:
            udp_socket.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
            udp_socket.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            try:
                udp_socket.bind(("", DISCOVERY_PORT))
            except OSError:
                udp_socket.bind(("", 0))

            while time.time() < deadline:
                for target in discovery_targets:
                    try:
                        udp_socket.sendto(request_bytes, (target, DISCOVERY_PORT))
                    except OSError:
                        continue

                wait_until = min(deadline, time.time() + 0.6)
                while time.time() < wait_until:
                    udp_socket.settimeout(max(0.05, wait_until - time.time()))
                    try:
                        payload, remote_addr = udp_socket.recvfrom(2048)
                    except socket.timeout:
                        break
                    except OSError:
                        return None

                    try:
                        response = json.loads(payload.decode("utf-8"))
                    except Exception:
                        continue

                    if response.get("type") != DISCOVERY_RESPONSE_TYPE:
                        continue

                    ip_address = str(response.get("ip", "")).strip() or remote_addr[0]
                    port_number = int(response.get("port", 0))
                    if ip_address and 1 <= port_number <= 65535:
                        return ip_address, port_number

        return None

    def get_discovery_targets(self) -> list[str]:
        targets = {"255.255.255.255"}

        entry_ip = self.ip_entry.get().strip()
        if self.is_ipv4_address(entry_ip):
            ip_parts = entry_ip.split(".")
            targets.add(f"{ip_parts[0]}.{ip_parts[1]}.{ip_parts[2]}.255")

        try:
            result = subprocess.run(
                ["ipconfig"],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="ignore",
                shell=False,
                timeout=4,
            )
            current_ip = ""
            for raw_line in result.stdout.splitlines():
                line = raw_line.strip()
                lower = line.lower()
                found_ips = re.findall(r"\b(?:\d{1,3}\.){3}\d{1,3}\b", line)

                if ("ipv4" in lower or "ip address" in lower or "ipv4 地址" in line) and found_ips:
                    for candidate_ip in found_ips:
                        if self.is_ipv4_address(candidate_ip):
                            current_ip = candidate_ip
                            break
                    continue

                if current_ip and ("subnet mask" in lower or "子网掩码" in line) and found_ips:
                    mask_ip = ""
                    for candidate_mask in found_ips:
                        if self.is_ipv4_address(candidate_mask):
                            mask_ip = candidate_mask
                            break
                    if mask_ip:
                        broadcast_ip = self.calculate_broadcast_address(current_ip, mask_ip)
                        if broadcast_ip:
                            targets.add(broadcast_ip)
                    current_ip = ""
        except Exception:
            pass

        return list(targets)

    def get_discovery_targets_quiet(self) -> list[str]:
        now = time.time()
        if now < self.discovery_targets_cache_until:
            targets = set(self.discovery_targets_cache)
        else:
            targets = {"255.255.255.255"}

        entry_ip = self.ip_entry.get().strip()
        if self.is_ipv4_address(entry_ip):
            ip_parts = entry_ip.split(".")
            targets.add(f"{ip_parts[0]}.{ip_parts[1]}.{ip_parts[2]}.255")

        if now < self.discovery_targets_cache_until:
            return list(targets)

        try:
            creation_flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
            startup_info = None
            if hasattr(subprocess, "STARTUPINFO") and hasattr(subprocess, "STARTF_USESHOWWINDOW"):
                startup_info = subprocess.STARTUPINFO()
                startup_info.dwFlags |= subprocess.STARTF_USESHOWWINDOW

            result = subprocess.run(
                ["ipconfig"],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="ignore",
                shell=False,
                timeout=4,
                creationflags=creation_flags,
                startupinfo=startup_info,
            )

            current_ip = ""
            for raw_line in result.stdout.splitlines():
                line = raw_line.strip()
                lower = line.lower()
                found_ips = re.findall(r"\b(?:\d{1,3}\.){3}\d{1,3}\b", line)

                if ("ipv4" in lower or "ip address" in lower) and found_ips:
                    for candidate_ip in found_ips:
                        if self.is_ipv4_address(candidate_ip):
                            current_ip = candidate_ip
                            break
                    continue

                if current_ip and ("subnet mask" in lower or "mask" in lower) and found_ips:
                    for candidate_mask in found_ips:
                        if self.is_ipv4_address(candidate_mask):
                            broadcast_ip = self.calculate_broadcast_address(current_ip, candidate_mask)
                            if broadcast_ip:
                                targets.add(broadcast_ip)
                            break
                    current_ip = ""
        except Exception:
            pass

        final_targets = list(targets)
        self.discovery_targets_cache = final_targets
        self.discovery_targets_cache_until = time.time() + self.discovery_targets_cache_ttl_seconds
        return final_targets

    @staticmethod
    def is_ipv4_address(value: str) -> bool:
        parts = value.split(".")
        if len(parts) != 4:
            return False
        try:
            numbers = [int(part) for part in parts]
        except ValueError:
            return False
        return all(0 <= number <= 255 for number in numbers)

    @staticmethod
    def calculate_broadcast_address(ip_address: str, subnet_mask: str) -> str | None:
        try:
            ip_number = struct.unpack("!I", socket.inet_aton(ip_address))[0]
            mask_number = struct.unpack("!I", socket.inet_aton(subnet_mask))[0]
            broadcast_number = ip_number | (~mask_number & 0xFFFFFFFF)
            return socket.inet_ntoa(struct.pack("!I", broadcast_number))
        except OSError:
            return None

    def _legacy_handle_discovered_endpoint(self, endpoint: tuple[str, int], manual_trigger: bool) -> None:
        if self.is_connected:
            return

        ip_address, port_number = endpoint
        if self.last_discovered_endpoint != endpoint:
            self.log(f"已发现手机服务: {ip_address}:{port_number}")
            self.last_discovered_endpoint = endpoint

        self.ip_entry.delete(0, tk.END)
        self.ip_entry.insert(0, ip_address)
        self.port_entry.delete(0, tk.END)
        self.port_entry.insert(0, str(port_number))

        self.connect_to_endpoint(ip_address, port_number, show_error=manual_trigger)

    def handle_discovered_endpoint(self, endpoint: tuple[str, int], manual_trigger: bool) -> None:
        if self.is_connected:
            return

        ip_address, port_number = endpoint
        endpoint_changed = self.last_discovered_endpoint != endpoint

        if endpoint_changed:
            self.log(f"发现手机服务: {ip_address}:{port_number}")
            self.last_discovered_endpoint = endpoint
            self.ip_entry.delete(0, tk.END)
            self.ip_entry.insert(0, ip_address)
            self.port_entry.delete(0, tk.END)
            self.port_entry.insert(0, str(port_number))

        self.connect_to_endpoint(ip_address, port_number, show_error=manual_trigger)

    def scan_qr_connect(self) -> None:
        scan_mode = messagebox.askyesnocancel(
            "扫码方式",
            "选择扫码方式：\n是 = 摄像头扫码\n否 = 屏幕框选扫码\n取消 = 退出",
        )

        if scan_mode is None:
            self.log("已取消扫码连接")
            return

        qr_text = None
        if scan_mode is True:
            qr_text = self.scan_qr_from_camera(timeout_seconds=20)
            if not qr_text:
                self.log("摄像头扫码失败，自动切换屏幕框选扫码")
                qr_text = self.scan_qr_from_screen_box(timeout_seconds=30)
        else:
            qr_text = self.scan_qr_from_screen_box(timeout_seconds=30)

        if not qr_text:
            self.log("扫码连接取消或识别失败")
            return

        parsed = self.parse_qr_payload(qr_text)
        if not parsed:
            messagebox.showerror("二维码无效", f"无法解析二维码内容:\n{qr_text}")
            return

        ip_address, port_number = parsed
        self.ip_entry.delete(0, tk.END)
        self.ip_entry.insert(0, ip_address)
        self.port_entry.delete(0, tk.END)
        self.port_entry.insert(0, str(port_number))
        self.log(f"扫码识别成功: {ip_address}:{port_number}")

        if not self.is_connected:
            self.connect_to_server()

    def decode_qr_text(self, frame) -> str | None:
        if zxingcpp is None:
            return None

        candidates = [frame]
        try:
            gray = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY) if cv2 is not None else frame
            candidates.append(gray)
            if cv2 is not None:
                candidates.append(cv2.resize(gray, None, fx=1.5, fy=1.5, interpolation=cv2.INTER_LINEAR))
                candidates.append(cv2.resize(gray, None, fx=2.0, fy=2.0, interpolation=cv2.INTER_LINEAR))
        except Exception:
            pass

        for candidate in candidates:
            try:
                results = zxingcpp.read_barcodes(candidate)
                for result in results:
                    if getattr(result, "text", ""):
                        return result.text.strip()
            except Exception:
                continue

        return None

    def scan_qr_from_camera(self, timeout_seconds: int) -> str | None:
        if cv2 is None:
            messagebox.showerror("缺少依赖", "未安装 opencv-python，无法使用摄像头")
            return None
        if zxingcpp is None:
            messagebox.showerror("缺少依赖", "未安装 zxing-cpp，无法进行高精度二维码识别")
            return None

        camera = cv2.VideoCapture(0)
        if not camera.isOpened():
            self.log("摄像头不可用")
            return None

        start = time.time()
        qr_data = None
        window_name = "扫码连接 - 按 Q 取消"
        try:
            while time.time() - start < timeout_seconds:
                ok, frame = camera.read()
                if not ok:
                    continue
                cv2.imshow(window_name, frame)

                decoded = self.decode_qr_text(frame)
                if decoded:
                    qr_data = decoded
                    break
                if cv2.waitKey(1) & 0xFF in (ord("q"), ord("Q")):
                    break
        finally:
            camera.release()
            cv2.destroyAllWindows()

        return qr_data



    def scan_qr_from_screen_box(self, timeout_seconds: int) -> str | None:
        if cv2 is None:
            messagebox.showerror("Missing Dependency", "opencv-python is required for QR scanning")
            return None
        if zxingcpp is None:
            messagebox.showerror("Missing Dependency", "zxing-cpp is required for QR decoding")
            return None
        if ImageGrab is None:
            messagebox.showerror("Missing Dependency", "Pillow is required for screen capture")
            return None
        if np is None:
            messagebox.showerror("Missing Dependency", "numpy is required for image processing")
            return None

        transparent_color = "#ff00ff"
        overlay_size = 300
        border_width = 4
        capture_inset = 10

        overlay = tk.Toplevel(self.root_window)
        overlay.title("QR Glass Scanner (Drag to QR, Esc to cancel)")
        overlay.geometry(f"{overlay_size}x{overlay_size}+120+120")
        overlay.configure(bg=transparent_color)
        overlay.attributes("-topmost", True)
        overlay.resizable(False, False)

        try:
            overlay.wm_attributes("-transparentcolor", transparent_color)
        except tk.TclError:
            overlay.destroy()
            messagebox.showerror("Unsupported", "Transparent overlay is not supported on this system")
            return None

        canvas = tk.Canvas(
            overlay,
            bg=transparent_color,
            highlightthickness=0,
            bd=0,
            width=overlay_size,
            height=overlay_size,
        )
        canvas.pack(fill=tk.BOTH, expand=True)
        canvas.create_rectangle(
            border_width,
            border_width,
            overlay_size - border_width,
            overlay_size - border_width,
            outline="#00ff66",
            width=border_width,
        )

        drag_state = {"x": 0, "y": 0}
        is_cancelled = {"value": False}

        def on_drag_start(event) -> None:
            drag_state["x"] = event.x_root
            drag_state["y"] = event.y_root

        def on_drag_move(event) -> None:
            delta_x = event.x_root - drag_state["x"]
            delta_y = event.y_root - drag_state["y"]
            new_x = overlay.winfo_x() + delta_x
            new_y = overlay.winfo_y() + delta_y
            overlay.geometry(f"{overlay_size}x{overlay_size}+{new_x}+{new_y}")
            drag_state["x"] = event.x_root
            drag_state["y"] = event.y_root

        def on_cancel(*_) -> None:
            is_cancelled["value"] = True

        overlay.bind("<ButtonPress-1>", on_drag_start)
        overlay.bind("<B1-Motion>", on_drag_move)
        overlay.bind("<Escape>", on_cancel)
        overlay.protocol("WM_DELETE_WINDOW", on_cancel)

        start = time.time()
        qr_data = None

        try:
            while time.time() - start < timeout_seconds and not is_cancelled["value"]:
                try:
                    overlay.update_idletasks()
                    overlay.update()
                except tk.TclError:
                    break

                left = overlay.winfo_rootx() + capture_inset
                top = overlay.winfo_rooty() + capture_inset
                right = left + overlay_size - (capture_inset * 2)
                bottom = top + overlay_size - (capture_inset * 2)

                if right <= left or bottom <= top:
                    time.sleep(0.03)
                    continue

                roi_image = ImageGrab.grab(bbox=(left, top, right, bottom))
                roi = cv2.cvtColor(np.array(roi_image), cv2.COLOR_RGB2BGR)
                decoded = self.decode_qr_text(roi)
                if decoded:
                    qr_data = decoded
                    break

                time.sleep(0.03)
        finally:
            try:
                overlay.destroy()
            except Exception:
                pass

        return qr_data

    def parse_qr_payload(self, qr_text: str) -> tuple[str, int] | None:
        text = qr_text.strip()

        try:
            payload = json.loads(text)
            ip_address = str(payload.get("ip", "")).strip()
            port_number = int(payload.get("port", 0))
            if ip_address and 1 <= port_number <= 65535:
                return ip_address, port_number
        except Exception:
            pass

        try:
            parsed = urlparse(text)
            query = parse_qs(parsed.query)
            ip_address = (query.get("ip") or [""])[0].strip()
            port_text = (query.get("port") or [""])[0].strip()
            port_number = int(port_text)
            if ip_address and 1 <= port_number <= 65535:
                return ip_address, port_number
        except Exception:
            pass

        if ":" in text:
            try:
                ip_part, port_part = text.rsplit(":", 1)
                port_number = int(port_part)
                if ip_part and 1 <= port_number <= 65535:
                    return ip_part.strip(), port_number
            except Exception:
                pass

        return None

    def log(self, message: str) -> None:
        timestamp = time.strftime("%H:%M:%S")
        self.log_queue.put(f"[{timestamp}] {message}")

    def flush_log_queue(self) -> None:
        try:
            while True:
                message = self.log_queue.get_nowait()
                self.log_area.insert(tk.END, message + "\n")
                self.log_area.see(tk.END)
        except queue.Empty:
            pass
        self.root_window.after(120, self.flush_log_queue)

    def update_ui_for_connection(self, connected: bool) -> None:
        self.is_connected = connected
        self.connect_button.config(state=tk.DISABLED if connected else tk.NORMAL)
        self.one_click_connect_button.config(state=tk.DISABLED if connected else tk.NORMAL)
        self.disconnect_button.config(state=tk.NORMAL if connected else tk.DISABLED)
        self.server_disconnect_button.config(state=tk.NORMAL if connected else tk.DISABLED)

        send_state = tk.NORMAL if connected else tk.DISABLED
        self.send_file_button.config(state=tk.DISABLED if self.file_send_in_progress else send_state)
        self.send_clipboard_button.config(state=send_state)
        self.send_message_button.config(state=send_state)

        self.update_status_pill()
        if not connected:
            self.reset_progress()

    def set_file_send_state(self, in_progress: bool) -> None:
        self.file_send_in_progress = in_progress
        if in_progress:
            self.send_file_button.config(state=tk.DISABLED)
            return

        self.send_file_button.config(state=tk.NORMAL if self.is_connected else tk.DISABLED)

    def connect_to_server(self) -> None:
        if self.is_connected:
            return

        ip_address = self.ip_entry.get().strip()
        port_text = self.port_entry.get().strip()
        if not ip_address or not port_text:
            messagebox.showerror("错误", "请输入 IP 和端口")
            return

        try:
            port_number = int(port_text)
        except ValueError:
            messagebox.showerror("错误", "端口必须是数字")
            return

        self.save_endpoints()
        self.connect_to_endpoint(ip_address, port_number, show_error=True)

    def connect_to_endpoint(self, ip_address: str, port_number: int, show_error: bool) -> bool:
        if self.is_connected:
            return True

        try:
            connected_socket = socket.create_connection((ip_address, port_number), timeout=8)
            connected_socket.settimeout(None)
            self.connected_socket = connected_socket
            self.frame_socket = FrameSocket(connected_socket)
            self.receive_thread = threading.Thread(target=self.receive_loop, daemon=True)
            self.receive_thread.start()
            self.update_ui_for_connection(True)
            self.manual_search_until_connected = False
            self.log(f"已连接 {ip_address}:{port_number}")
            self.send_json({"type": "hello", "role": CLIENT_ROLE})
            return True
        except Exception as connection_error:
            if not show_error:
                return False

            error_text = str(connection_error)
            if "timed out" in error_text.lower():
                hint = (
                    "连接超时。\n\n"
                    "请优先使用手机 App 显示的热点局域网 IP（通常是 192.168.x.x），\n"
                    "不要用蜂窝网 IP。\n\n"
                    "注意：无论扫码还是手输 IP:端口，电脑都需要先手动连上手机热点。\n\n"
                    "请确认：\n"
                    "1) 电脑已连接手机热点\n"
                    "2) 手机端状态是监听中\n"
                    "3) 端口一致（例如 5050）"
                )
                messagebox.showerror("连接失败", hint)
            else:
                messagebox.showerror("连接失败", error_text)
            return False

    def disconnect(self) -> None:
        if self.connected_socket:
            try:
                self.connected_socket.close()
            except OSError:
                pass

        self.connected_socket = None
        self.frame_socket = None
        self.incoming_file_state = None
        self.update_ui_for_connection(False)
        self.log("已断开连接")

    def send_json(self, payload: dict) -> None:
        if not self.frame_socket:
            self.log("未连接")
            return
        encoded = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.frame_socket.send_frame(FRAME_JSON, encoded)

    def send_message(self) -> None:
        message_text = self.message_entry.get().strip()
        if not message_text:
            return
        self.send_json({"type": "text", "text": message_text, "from": "windows"})
        self.log(f"我: {message_text}")
        self.message_entry.delete(0, tk.END)

    def send_clipboard(self) -> None:
        try:
            clipboard_text = self.root_window.clipboard_get().strip()
        except tk.TclError:
            clipboard_text = ""

        if not clipboard_text:
            messagebox.showinfo("提示", "剪贴板为空")
            return

        self.send_json({"type": "clipboard", "text": clipboard_text, "from": "windows"})
        self.log("已发送剪贴板内容")

    def _legacy_send_file(self) -> None:
        file_path = filedialog.askopenfilename()
        if not file_path:
            return

        if not self.frame_socket:
            messagebox.showerror("错误", "未连接")
            return

        path_obj = Path(file_path)
        file_size = path_obj.stat().st_size
        transfer_id = f"win-{int(time.time() * 1000)}"

        try:
            self.send_json(
                {
                    "type": "file_meta",
                    "transferId": transfer_id,
                    "name": path_obj.name,
                    "size": file_size,
                    "from": "windows",
                }
            )

            with open(path_obj, "rb") as file_handle:
                while True:
                    chunk = file_handle.read(64 * 1024)
                    if not chunk:
                        break
                    self.frame_socket.send_frame(FRAME_FILE_BYTES, chunk)

            self.send_json({"type": "file_done", "transferId": transfer_id, "from": "windows"})
            self.log(f"文件发送完成: {path_obj.name} ({file_size} bytes)")
        except Exception as send_error:
            self.log(f"文件发送失败: {send_error}")

    def send_file(self) -> None:
        if self.file_send_in_progress:
            self.log("当前有文件正在发送，请稍候")
            return

        file_path = filedialog.askopenfilename()
        if not file_path:
            return

        if not self.frame_socket:
            messagebox.showerror("错误", "未连接")
            return

        path_obj = Path(file_path)
        self.set_file_send_state(True)
        threading.Thread(target=self.send_file_worker, args=(path_obj,), daemon=True).start()

    def _legacy_send_file_worker(self, path_obj: Path) -> None:
        try:
            file_size = path_obj.stat().st_size
            transfer_id = f"win-{int(time.time() * 1000)}"

            frame_socket = self.frame_socket
            if not frame_socket:
                self.log("未连接，无法发送文件")
                return

            meta_payload = json.dumps(
                {
                    "type": "file_meta",
                    "transferId": transfer_id,
                    "name": path_obj.name,
                    "size": file_size,
                    "from": "windows",
                },
                ensure_ascii=False,
            ).encode("utf-8")
            frame_socket.send_frame(FRAME_JSON, meta_payload)

            sent_bytes = 0
            log_step = 64 * 1024 * 1024
            next_log_threshold = log_step

            with open(path_obj, "rb") as file_handle:
                while True:
                    chunk = file_handle.read(256 * 1024)
                    if not chunk:
                        break
                    frame_socket.send_frame(FRAME_FILE_BYTES, chunk)
                    sent_bytes += len(chunk)

                    if sent_bytes >= next_log_threshold or sent_bytes == file_size:
                        progress = (sent_bytes / file_size * 100.0) if file_size > 0 else 100.0
                        self.log(f"发送中: {path_obj.name} {progress:.1f}% ({sent_bytes}/{file_size})")
                        next_log_threshold += log_step

            done_payload = json.dumps(
                {"type": "file_done", "transferId": transfer_id, "from": "windows"},
                ensure_ascii=False,
            ).encode("utf-8")
            frame_socket.send_frame(FRAME_JSON, done_payload)
            self.log(f"文件发送完成: {path_obj.name} ({file_size} bytes)")
        except Exception as send_error:
            self.log(f"文件发送失败: {send_error}")
        finally:
            self.root_window.after(0, lambda: self.set_file_send_state(False))

    def send_file_worker(self, path_obj: Path) -> None:
        try:
            file_size = path_obj.stat().st_size
            transfer_id = f"win-{int(time.time() * 1000)}"

            frame_socket = self.frame_socket
            if not frame_socket:
                self.log("未连接，无法发送文件")
                return

            meta_payload = json.dumps(
                {
                    "type": "file_meta",
                    "transferId": transfer_id,
                    "name": path_obj.name,
                    "size": file_size,
                    "from": "windows",
                },
                ensure_ascii=False,
            ).encode("utf-8")
            frame_socket.send_frame(FRAME_JSON, meta_payload)

            sent_bytes = 0
            log_step = 64 * 1024 * 1024
            next_log_threshold = log_step
            last_ui_update = 0.0
            self.root_window.after(0, lambda: self.update_progress(0.0, f"{path_obj.name} 0%"))

            with open(path_obj, "rb") as file_handle:
                while True:
                    chunk = file_handle.read(256 * 1024)
                    if not chunk:
                        break
                    frame_socket.send_frame(FRAME_FILE_BYTES, chunk)
                    sent_bytes += len(chunk)

                    progress = (sent_bytes / file_size * 100.0) if file_size > 0 else 100.0
                    sent_text, total_text = self.format_progress_pair(sent_bytes, file_size)
                    now = time.time()
                    if now - last_ui_update >= 0.12 or sent_bytes >= file_size:
                        last_ui_update = now
                        label = f"{sent_text}/{total_text}"
                        self.root_window.after(
                            0,
                            lambda p=progress, t=label: self.update_progress(p, t),
                        )

                    if sent_bytes >= next_log_threshold or sent_bytes == file_size:
                        self.log(f"文件传输进度 {progress:.1f}% ({sent_text}/{total_text})")
                        next_log_threshold += log_step

            done_payload = json.dumps(
                {"type": "file_done", "transferId": transfer_id, "from": "windows"},
                ensure_ascii=False,
            ).encode("utf-8")
            frame_socket.send_frame(FRAME_JSON, done_payload)
            self.log(f"文件发送完成: {path_obj.name} ({self.format_size(file_size)})")
            self.root_window.after(0, lambda: self.update_progress(100.0, "发送完成"))
        except Exception as send_error:
            self.log(f"文件发送失败: {send_error}")
            self.root_window.after(0, lambda: self.reset_progress())
        finally:
            self.root_window.after(0, lambda: self.set_file_send_state(False))

    @staticmethod
    def format_size(size_bytes: int) -> str:
        value = float(max(size_bytes, 0))
        units = ["B", "K", "M", "G", "T"]
        unit_index = 0

        while value >= 1024 and unit_index < len(units) - 1:
            value /= 1024
            unit_index += 1

        if units[unit_index] in {"G", "T"}:
            return f"{value:.1f}{units[unit_index]}"
        if units[unit_index] in {"M", "K"}:
            return f"{value:.0f}{units[unit_index]}"
        return f"{int(value)}B"

    @staticmethod
    def format_progress_pair(done_bytes: int, total_bytes: int) -> tuple[str, str]:
        total = max(total_bytes, 0)
        done = min(max(done_bytes, 0), total) if total > 0 else max(done_bytes, 0)

        done_text = ClientApp.format_size(done)

        if total >= 1024 * 1024 * 1024:
            divisor = float(1024 * 1024 * 1024)
            total_text = f"{total / divisor:.2f}G"
        elif total >= 1024 * 1024:
            divisor = float(1024 * 1024)
            total_text = f"{total / divisor:.1f}M"
        elif total >= 1024:
            divisor = float(1024)
            total_text = f"{total / divisor:.0f}K"
        else:
            total_text = f"{total}B"

        return done_text, total_text

    @staticmethod
    def peer_label(payload: dict) -> str:
        source = str(payload.get("from", "")).strip().lower()
        if source == "android":
            return "手机"
        if source == "windows":
            return "电脑"
        return "对端"

    def handle_json_message(self, payload_bytes: bytes) -> None:
        try:
            payload = json.loads(payload_bytes.decode("utf-8"))
        except Exception as decode_error:
            self.log(f"JSON 解析失败: {decode_error}")
            return

        message_type = payload.get("type", "")
        if message_type == "hello":
            self.log(f"对端握手: {payload}")
            return

        if message_type == "text":
            self.log(f"{self.peer_label(payload)}: {payload.get('text', '')}")
            return

        if message_type == "clipboard":
            text_content = payload.get("text", "")
            self.log(f"{self.peer_label(payload)}剪贴板: {text_content}")
            self.root_window.clipboard_clear()
            self.root_window.clipboard_append(text_content)
            return

        if message_type == "file_meta":
            file_name = payload.get("name", "unknown.bin")
            file_size = int(payload.get("size", 0))
            transfer_id = payload.get("transferId", f"remote-{int(time.time())}")

            output_path = self.make_unique_path(self.received_folder / file_name)
            self.incoming_file_state = IncomingFileState(file_name, file_size, transfer_id, output_path)
            self.log(f"开始接收文件: {file_name} ({self.format_size(file_size)})")
            self.log(f"保存到: {output_path}")
            self.root_window.after(0, lambda: self.update_progress(0.0, f"{file_name} 0%"))
            return

        if message_type == "file_done":
            transfer_id = payload.get("transferId", "")
            if self.incoming_file_state and self.incoming_file_state.transfer_id == transfer_id:
                self.incoming_file_state.close()
                received_text, total_text = self.format_progress_pair(
                    self.incoming_file_state.received_size,
                    self.incoming_file_state.file_size,
                )
                self.log(
                    f"文件接收完成: {self.incoming_file_state.output_path.name} "
                    f"({received_text}/{total_text})"
                )
                self.log(f"接收文件路径: {self.incoming_file_state.output_path}")
                self.root_window.after(0, lambda: self.update_progress(100.0, "接收完成"))
                self.incoming_file_state = None
            return

        if message_type == "error":
            self.log(f"对端错误: {payload.get('message', '')}")

    def handle_file_bytes(self, payload_bytes: bytes) -> None:
        if not self.incoming_file_state:
            self.log("收到文件分片但没有 file_meta")
            return

        self.incoming_file_state.append_bytes(payload_bytes)
        received_size = self.incoming_file_state.received_size
        expected_size = self.incoming_file_state.file_size
        progress = (received_size / expected_size * 100.0) if expected_size > 0 else 100.0
        now = time.time()
        if now - self.last_receive_ui_update >= 0.12 or received_size >= expected_size:
            self.last_receive_ui_update = now
            received_text, total_text = self.format_progress_pair(received_size, expected_size)
            label = f"{received_text}/{total_text}"
            self.root_window.after(0, lambda p=progress, t=label: self.update_progress(p, t))
        if self.incoming_file_state.should_log_progress():
            received_text, total_text = self.format_progress_pair(received_size, expected_size)
            self.log(f"接收进度 {progress:.1f}% ({received_text}/{total_text})")
            self.incoming_file_state.mark_progress_logged()

    def receive_loop(self) -> None:
        try:
            while self.frame_socket:
                frame_type, payload = self.frame_socket.read_frame()
                if frame_type == FRAME_JSON:
                    self.handle_json_message(payload)
                elif frame_type == FRAME_FILE_BYTES:
                    self.handle_file_bytes(payload)
                else:
                    self.log(f"未知帧类型: {frame_type}")
        except Exception as receive_error:
            self.log(f"连接中断: {receive_error}")
        finally:
            self.disconnect()

    @staticmethod
    def make_unique_path(target_path: Path) -> Path:
        if not target_path.exists():
            return target_path

        stem = target_path.stem
        suffix = target_path.suffix
        parent = target_path.parent
        index = 1
        while True:
            candidate = parent / f"{stem}_{index}{suffix}"
            if not candidate.exists():
                return candidate
            index += 1


def acquire_single_instance() -> tuple[bool, object]:
    if os.name != "nt" or ctypes is None:
        return True, None
    try:
        kernel32 = ctypes.windll.kernel32
        kernel32.CreateMutexW.restype = ctypes.c_void_p
        kernel32.CreateMutexW.argtypes = [ctypes.c_void_p, ctypes.c_int, ctypes.c_wchar_p]
        kernel32.CloseHandle.argtypes = [ctypes.c_void_p]
        handle = kernel32.CreateMutexW(None, 0, SINGLE_INSTANCE_MUTEX)
        if not handle:
            return True, None
        if kernel32.GetLastError() == ERROR_ALREADY_EXISTS:
            kernel32.CloseHandle(handle)
            return False, None
        return True, handle
    except Exception:
        return True, None


def show_already_running_notice() -> None:
    notice = tk.Tk()
    notice.withdraw()
    notice.attributes("-topmost", True)
    messagebox.showwarning(
        APP_TITLE,
        "程序已经在运行中，不支持双开。\n\n"
        "请切换到已打开的窗口继续使用，\n"
        "避免“电脑-手机”和“手机-手机”会话混在一起。",
    )
    notice.destroy()


def main() -> None:
    acquired, mutex_handle = acquire_single_instance()
    if not acquired:
        show_already_running_notice()
        return

    root_window = tk.Tk()
    app = ClientApp(root_window)

    def on_close() -> None:
        try:
            app.stop_server()
        except Exception:
            pass
        app.disconnect()
        root_window.destroy()

    root_window.protocol("WM_DELETE_WINDOW", on_close)
    try:
        root_window.mainloop()
    finally:
        if mutex_handle and ctypes is not None:
            try:
                ctypes.windll.kernel32.CloseHandle(mutex_handle)
            except Exception:
                pass


if __name__ == "__main__":
    main()
