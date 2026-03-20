import json
import os
import queue
import socket
import struct
import threading
import time
import tkinter as tk
from pathlib import Path
from tkinter import filedialog, messagebox, scrolledtext

FRAME_JSON = 1
FRAME_FILE_BYTES = 2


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
        self.file_handle = open(output_path, "wb")

    def append_bytes(self, payload: bytes) -> None:
        self.file_handle.write(payload)
        self.received_size += len(payload)

    def close(self) -> None:
        self.file_handle.close()


class ClientApp:
    def __init__(self, root_window: tk.Tk):
        self.root_window = root_window
        self.root_window.title("Hotspot Transfer Client")
        self.root_window.geometry("960x700")

        self.connected_socket: socket.socket | None = None
        self.frame_socket: FrameSocket | None = None
        self.receive_thread: threading.Thread | None = None
        self.incoming_file_state: IncomingFileState | None = None
        self.is_connected = False

        self.log_queue: queue.Queue[str] = queue.Queue()

        self.config_dir = Path(os.getenv("APPDATA", str(Path.home()))) / "HotspotTransferClient"
        self.config_dir.mkdir(parents=True, exist_ok=True)
        self.config_path = self.config_dir / "client_config.json"

        self.receive_folder_var = tk.StringVar()
        self.received_folder = self.load_receive_folder()
        self.receive_folder_var.set(str(self.received_folder))

        self.build_ui()
        self.root_window.after(120, self.flush_log_queue)
        self.log(f"接收目录: {self.received_folder}")

    def default_receive_folder(self) -> Path:
        return Path.home() / "Downloads"

    def load_receive_folder(self) -> Path:
        default_folder = self.default_receive_folder()
        folder_from_config: Path | None = None

        if self.config_path.exists():
            try:
                content = json.loads(self.config_path.read_text(encoding="utf-8"))
                configured = str(content.get("receive_folder", "")).strip()
                if configured:
                    folder_from_config = Path(configured)
            except Exception:
                folder_from_config = None

        resolved = folder_from_config or default_folder
        resolved.mkdir(parents=True, exist_ok=True)
        return resolved

    def save_receive_folder(self) -> None:
        payload = {"receive_folder": str(self.received_folder)}
        self.config_path.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")

    def build_ui(self) -> None:
        connection_frame = tk.Frame(self.root_window)
        connection_frame.pack(fill=tk.X, padx=12, pady=10)

        tk.Label(connection_frame, text="IP").pack(side=tk.LEFT)
        self.ip_entry = tk.Entry(connection_frame, width=18)
        self.ip_entry.insert(0, "192.168.43.1")
        self.ip_entry.pack(side=tk.LEFT, padx=(6, 10))

        tk.Label(connection_frame, text="端口").pack(side=tk.LEFT)
        self.port_entry = tk.Entry(connection_frame, width=8)
        self.port_entry.insert(0, "5050")
        self.port_entry.pack(side=tk.LEFT, padx=(6, 10))

        self.connect_button = tk.Button(connection_frame, text="连接", command=self.connect_to_server)
        self.connect_button.pack(side=tk.LEFT, padx=(0, 8))

        self.disconnect_button = tk.Button(connection_frame, text="断开", command=self.disconnect, state=tk.DISABLED)
        self.disconnect_button.pack(side=tk.LEFT)

        action_frame = tk.Frame(self.root_window)
        action_frame.pack(fill=tk.X, padx=12, pady=6)

        self.send_file_button = tk.Button(action_frame, text="发送文件", command=self.send_file, state=tk.DISABLED)
        self.send_file_button.pack(side=tk.LEFT)

        self.send_clipboard_button = tk.Button(
            action_frame,
            text="发送剪贴板",
            command=self.send_clipboard,
            state=tk.DISABLED,
        )
        self.send_clipboard_button.pack(side=tk.LEFT, padx=(8, 0))

        folder_frame = tk.Frame(self.root_window)
        folder_frame.pack(fill=tk.X, padx=12, pady=6)

        tk.Label(folder_frame, text="接收目录").pack(side=tk.LEFT)
        self.receive_folder_entry = tk.Entry(folder_frame, textvariable=self.receive_folder_var)
        self.receive_folder_entry.pack(side=tk.LEFT, fill=tk.X, expand=True, padx=(8, 8))

        self.choose_folder_button = tk.Button(folder_frame, text="选择目录", command=self.choose_receive_folder)
        self.choose_folder_button.pack(side=tk.LEFT)

        self.open_folder_button = tk.Button(folder_frame, text="打开目录", command=self.open_receive_folder)
        self.open_folder_button.pack(side=tk.LEFT, padx=(8, 0))

        self.open_download_button = tk.Button(folder_frame, text="打开下载", command=self.open_download_folder)
        self.open_download_button.pack(side=tk.LEFT, padx=(8, 0))

        message_frame = tk.Frame(self.root_window)
        message_frame.pack(fill=tk.X, padx=12, pady=6)

        self.message_entry = tk.Entry(message_frame)
        self.message_entry.pack(side=tk.LEFT, fill=tk.X, expand=True)

        self.send_message_button = tk.Button(message_frame, text="发送消息", command=self.send_message, state=tk.DISABLED)
        self.send_message_button.pack(side=tk.LEFT, padx=(8, 0))

        log_frame = tk.Frame(self.root_window)
        log_frame.pack(fill=tk.BOTH, expand=True, padx=12, pady=8)

        self.log_area = scrolledtext.ScrolledText(log_frame, wrap=tk.WORD)
        self.log_area.pack(fill=tk.BOTH, expand=True)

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

    def open_download_folder(self) -> None:
        download_folder = self.default_receive_folder()
        download_folder.mkdir(parents=True, exist_ok=True)
        os.startfile(download_folder)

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
        self.disconnect_button.config(state=tk.NORMAL if connected else tk.DISABLED)

        send_state = tk.NORMAL if connected else tk.DISABLED
        self.send_file_button.config(state=send_state)
        self.send_clipboard_button.config(state=send_state)
        self.send_message_button.config(state=send_state)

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

        try:
            connected_socket = socket.create_connection((ip_address, port_number), timeout=8)
            connected_socket.settimeout(None)
            self.connected_socket = connected_socket
            self.frame_socket = FrameSocket(connected_socket)
            self.receive_thread = threading.Thread(target=self.receive_loop, daemon=True)
            self.receive_thread.start()
            self.update_ui_for_connection(True)
            self.log(f"已连接 {ip_address}:{port_number}")
            self.send_json({"type": "hello", "role": "windows_client"})
        except Exception as connection_error:
            error_text = str(connection_error)
            if "timed out" in error_text.lower():
                hint = (
                    "连接超时。\n\n"
                    "请优先使用手机 App 显示的热点局域网 IP（通常是 192.168.x.x），\n"
                    "不要用蜂窝网 IP。\n\n"
                    "注意：仅输入 IP:端口 不能让电脑自动加入热点。\n"
                    "请先在 Windows 系统里手动连上手机热点。\n\n"
                    "请确认：\n"
                    "1) 电脑已连接手机热点\n"
                    "2) 手机端状态是“监听中”\n"
                    "3) 端口一致（例如 5050）"
                )
                messagebox.showerror("连接失败", hint)
            else:
                messagebox.showerror("连接失败", error_text)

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

    def send_file(self) -> None:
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
            self.log(f"手机: {payload.get('text', '')}")
            return

        if message_type == "clipboard":
            text_content = payload.get("text", "")
            self.log(f"手机剪贴板: {text_content}")
            self.root_window.clipboard_clear()
            self.root_window.clipboard_append(text_content)
            return

        if message_type == "file_meta":
            file_name = payload.get("name", "unknown.bin")
            file_size = int(payload.get("size", 0))
            transfer_id = payload.get("transferId", f"remote-{int(time.time())}")

            output_path = self.make_unique_path(self.received_folder / file_name)
            self.incoming_file_state = IncomingFileState(file_name, file_size, transfer_id, output_path)
            self.log(f"开始接收文件: {file_name} ({file_size} bytes)")
            self.log(f"保存到: {output_path}")
            return

        if message_type == "file_done":
            transfer_id = payload.get("transferId", "")
            if self.incoming_file_state and self.incoming_file_state.transfer_id == transfer_id:
                self.incoming_file_state.close()
                self.log(
                    f"文件接收完成: {self.incoming_file_state.output_path.name} "
                    f"({self.incoming_file_state.received_size} bytes)"
                )
                self.log(f"接收文件路径: {self.incoming_file_state.output_path}")
                self.incoming_file_state = None
            return

        if message_type == "error":
            self.log(f"对端错误: {payload.get('message', '')}")

    def handle_file_bytes(self, payload_bytes: bytes) -> None:
        if not self.incoming_file_state:
            self.log("收到文件分片但没有 file_meta")
            return
        self.incoming_file_state.append_bytes(payload_bytes)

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


def main() -> None:
    root_window = tk.Tk()
    app = ClientApp(root_window)

    def on_close() -> None:
        app.disconnect()
        root_window.destroy()

    root_window.protocol("WM_DELETE_WINDOW", on_close)
    root_window.mainloop()


if __name__ == "__main__":
    main()
