#!/usr/bin/env python3
"""
Neon Cloud · Parking Sentinel Server (领克 03 E03 云端驻车哨兵轻量网关)
- 纯 Python 3 标准库实现（零第三方依赖，常驻内存 < 18 MB），由 Caddy 反代 /api/v1/sentinel/*
- 安全机制：
  1) 车机写入采用 HMAC-SHA256 + ±300s 时间戳防重放签名校验；
  2) iPhone 桌面小组件查询采用独立只读 Bearer readToken；
  3) Bark / Webhook 绑定采用独立 Bearer configToken，内置 HTTPS 强制校验与私网地址 SSRF 拦截；
  4) 支持 DELETE /api/v1/sentinel/vehicle 物理擦除单车全部云端文件。
"""

import hashlib
import hmac
import ipaddress
import json
import os
import re
import socket
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

LISTEN_HOST = os.environ.get("NEON_CLOUD_BIND", "127.0.0.1")
LISTEN_PORT = int(os.environ.get("NEON_CLOUD_PORT", "18082"))
DATA_DIR = Path(os.environ.get("NEON_CLOUD_DATA_DIR", "/srv/neon-cloud/vehicles"))
PUBLIC_BASE_URL = os.environ.get("NEON_CLOUD_PUBLIC_BASE", "https://ota.jdoer.com")

VID_REGEX = re.compile(r"^e03[a-z0-9]{8,16}$")
HEX_TOKEN_REGEX = re.compile(r"^[0-9a-f]{20,96}$")
BARK_KEY_ONLY_REGEX = re.compile(r"^[A-Za-z0-9]{18,42}$")

MAX_BODY_BYTES = 32 * 1024
TIMESTAMP_SKEW_SEC = 300
STALE_REPLAY_ALERT_SEC = 1200  # 离线超过 20 分钟补传仅更新状态，绝不补发过期强提醒
BATTERY_ALERT_COOLDOWN_SEC = 24 * 3600

_file_locks = {}
_global_lock = threading.Lock()


def _lock_for(vid: str) -> threading.Lock:
    with _global_lock:
        lk = _file_locks.get(vid)
        if lk is None:
            lk = threading.Lock()
            _file_locks[vid] = lk
        return lk


def _sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _constant_time_eq(a: str, b: str) -> bool:
    return hmac.compare_digest(a.encode("utf-8"), b.encode("utf-8"))


def _vehicle_path(vid: str) -> Path:
    return DATA_DIR / f"{vid}.json"


def _load_vehicle(vid: str):
    p = _vehicle_path(vid)
    if not p.exists():
        return None
    try:
        return json.loads(p.read_text(encoding="utf-8"))
    except Exception:
        return None


def _save_vehicle(vid: str, record: dict):
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    target = _vehicle_path(vid)
    tmp = DATA_DIR / f"{vid}.json.tmp.{threading.get_ident()}"
    payload = json.dumps(record, ensure_ascii=False, separators=(",", ":"))
    tmp.write_text(payload, encoding="utf-8")
    os.chmod(tmp, 0o600)
    os.replace(tmp, target)


def _delete_vehicle(vid: str) -> bool:
    target = _vehicle_path(vid)
    if target.exists():
        target.unlink()
        return True
    return False


def _verify_car_hmac(write_secret: str, vid: str, ts_str: str, sig_hex: str, method: str, path: str, body: bytes) -> bool:
    if not write_secret or not ts_str or not sig_hex:
        return False
    try:
        ts = int(ts_str)
    except ValueError:
        return False
    now = int(time.time())
    if abs(now - ts) > TIMESTAMP_SKEW_SEC:
        return False
    body_hash = _sha256_hex(body)
    canonical = f"{vid}.{ts}.{method.upper()}.{path}.{body_hash}".encode("utf-8")
    expected = hmac.new(write_secret.encode("utf-8"), canonical, hashlib.sha256).hexdigest()
    return _constant_time_eq(expected, sig_hex.lower())


def _is_safe_public_https_url(raw_url: str) -> bool:
    try:
        parsed = urllib.parse.urlparse(raw_url)
        if parsed.scheme.lower() != "https" or not parsed.hostname:
            return False
        host = parsed.hostname.lower()
        if host in ("localhost", "ip6-localhost") or host.endswith(".local") or host.endswith(".internal"):
            return False
        infos = socket.getaddrinfo(host, parsed.port or 443, proto=socket.IPPROTO_TCP)
        for info in infos:
            ip_str = info[4][0]
            ip_obj = ipaddress.ip_address(ip_str)
            if (
                ip_obj.is_private
                or ip_obj.is_loopback
                or ip_obj.is_link_local
                or ip_obj.is_multicast
                or ip_obj.is_reserved
                or ip_obj.is_unspecified
            ):
                return False
        return True
    except Exception:
        return False


def _normalize_bark_endpoint(raw: str) -> str:
    s = (raw or "").strip()
    if not s:
        return ""
    if BARK_KEY_ONLY_REGEX.match(s):
        return f"https://api.day.app/{s}"
    if s.startswith("http://"):
        s = "https://" + s[len("http://"):]
    parsed = urllib.parse.urlparse(s)
    if parsed.scheme.lower() != "https" or not parsed.netloc:
        return ""
    segs = [seg for seg in parsed.path.split("/") if seg]
    if not segs:
        return ""
    # Bark 设备 URL 第一段即为 device_key（兼容后面带测试文本的链接）
    key_seg = segs[0]
    if not re.match(r"^[A-Za-z0-9_-]{14,64}$", key_seg):
        return ""
    return f"https://{parsed.netloc}/{key_seg}"


def _send_push(record: dict, title: str, body: str, level: str = "timeSensitive") -> tuple:
    push_cfg = record.get("push") or {}
    bark_url = (push_cfg.get("barkEndpoint") or "").strip()
    webhook_url = (push_cfg.get("webhookUrl") or "").strip()
    if not bark_url and not webhook_url:
        return False, "尚未绑定 Bark 或 Webhook 推送地址"

    vid = record.get("vid", "")
    jump_url = f"{PUBLIC_BASE_URL}/car/#v={vid}"
    sent_any = False
    last_err = ""

    if bark_url:
        payload = json.dumps(
            {
                "title": title,
                "body": body,
                "group": "LynkCo03",
                "level": level,
                "sound": "minuet",
                "isArchive": 1,
                "url": jump_url,
            },
            ensure_ascii=False,
        ).encode("utf-8")
        req = urllib.request.Request(
            bark_url,
            data=payload,
            method="POST",
            headers={
                "Content-Type": "application/json; charset=utf-8",
                "User-Agent": "NeonCloud-Sentinel/1.0",
            },
        )
        try:
            with urllib.request.urlopen(req, timeout=4.5) as resp:
                if 200 <= resp.status < 300:
                    sent_any = True
                else:
                    last_err = f"Bark HTTP {resp.status}"
        except Exception as exc:
            last_err = f"Bark 推送异常: {exc}"

    if webhook_url:
        wh_payload = json.dumps(
            {
                "msg_type": "text",
                "msgtype": "text",
                "title": title,
                "body": body,
                "level": level,
                "url": jump_url,
                "content": {"text": f"{title}\n{body}\n{jump_url}"},
                "text": {"content": f"{title}\n{body}\n{jump_url}"},
            },
            ensure_ascii=False,
        ).encode("utf-8")
        req = urllib.request.Request(
            webhook_url,
            data=wh_payload,
            method="POST",
            headers={
                "Content-Type": "application/json; charset=utf-8",
                "User-Agent": "NeonCloud-Sentinel/1.0",
            },
        )
        try:
            with urllib.request.urlopen(req, timeout=4.5) as resp:
                if 200 <= resp.status < 300:
                    sent_any = True
                else:
                    last_err = f"Webhook HTTP {resp.status}"
        except Exception as exc:
            last_err = f"Webhook 推送异常: {exc}"

    return (True, "推送成功") if sent_any else (False, last_err or "推送失败")


def _process_snapshot_alerts(record: dict, snap: dict):
    push_cfg = record.get("push") or {}
    if not push_cfg.get("barkEndpoint") and not push_cfg.get("webhookUrl"):
        return

    now_sec = int(time.time())
    captured_at = int(snap.get("capturedAt") or now_sec)
    replayed = bool(snap.get("replayed", False))
    if replayed or (now_sec - captured_at > STALE_REPLAY_ALERT_SEC):
        return

    trip_id = str(snap.get("tripId") or "")
    alert_state = record.setdefault("alertState", {})
    if alert_state.get("tripId") != trip_id:
        alert_state["tripId"] = trip_id
        alert_state["sentSignatures"] = []
        alert_state["hadClosureAlert"] = False
        alert_state["recoverySent"] = False

    sent_sigs = set(alert_state.get("sentSignatures") or [])
    anomalies = snap.get("anomalies") or []
    last_batt_at = int(alert_state.get("lastBatteryAlertAt") or 0)

    for item in anomalies:
        if not isinstance(item, dict):
            continue
        code = str(item.get("code") or "")
        title = str(item.get("title") or "领克 03 驻车提醒")
        body = str(item.get("body") or "")
        level = str(item.get("level") or "timeSensitive")
        if not code or not body:
            continue
        sig = f"{code}:{title}"
        if sig in sent_sigs:
            continue
        if code == "BATTERY_LOW" and (now_sec - last_batt_at < BATTERY_ALERT_COOLDOWN_SEC):
            continue
        ok, _ = _send_push(record, title=f"⚠️ {title}", body=body, level=level)
        if ok:
            sent_sigs.add(sig)
            if code in ("WINDOW_OPEN", "DOOR_OR_LID_OPEN", "UNLOCKED_3MIN"):
                alert_state["hadClosureAlert"] = True
                alert_state["recoverySent"] = False
            if code == "BATTERY_LOW":
                alert_state["lastBatteryAlertAt"] = now_sec

    # 车主折返关窗/锁车后的安心消警回执（同一行程仅推一次）
    open_items = snap.get("openItems") or []
    locked = snap.get("locked")
    if (
        alert_state.get("hadClosureAlert")
        and not alert_state.get("recoverySent")
        and locked is True
        and len(open_items) == 0
    ):
        ok, _ = _send_push(
            record,
            title="✅ 领克 03 已安全锁止",
            body="全车门窗与天窗均已关闭并完成上锁，请放心离开。",
            level="active",
        )
        if ok:
            alert_state["recoverySent"] = True

    alert_state["sentSignatures"] = sorted(sent_sigs)


def _public_snapshot_view(record: dict) -> dict:
    snap = record.get("latestSnapshot")
    push_cfg = record.get("push") or {}
    has_push = bool(push_cfg.get("barkEndpoint") or push_cfg.get("webhookUrl"))
    return {
        "ok": True,
        "vid": record.get("vid", ""),
        "pushConfigured": has_push,
        "pushChannel": "Bark" if push_cfg.get("barkEndpoint") else ("Webhook" if push_cfg.get("webhookUrl") else ""),
        "snapshot": snap,
    }


class SentinelHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        # 不记录任何查询串或敏感头
        pass

    def _send_json(self, status: int, data: dict, extra_headers: dict = None):
        raw = json.dumps(data, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Access-Control-Allow-Origin", PUBLIC_BASE_URL)
        self.send_header("Access-Control-Allow-Headers", "Authorization, Content-Type, If-None-Match")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS")
        self.send_header("Content-Length", str(len(raw)))
        if extra_headers:
            for k, v in extra_headers.items():
                self.send_header(k, v)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(raw)

    def _read_body(self) -> bytes:
        length = int(self.headers.get("Content-Length") or "0")
        if length <= 0:
            return b""
        if length > MAX_BODY_BYTES:
            raise ValueError("Payload too large")
        return self.rfile.read(length)

    def _bearer_token(self) -> str:
        auth = (self.headers.get("Authorization") or "").strip()
        if auth.lower().startswith("bearer "):
            return auth[7:].strip()
        return ""

    def do_OPTIONS(self):
        self._send_json(200, {"ok": True})

    def do_GET(self):
        parsed = urllib.parse.urlparse(self.path)
        path = parsed.path
        qs = urllib.parse.parse_qs(parsed.query)

        if path == "/api/v1/sentinel/health":
            self._send_json(200, {"ok": True, "service": "neon-cloud-sentinel"})
            return

        if path == "/api/v1/sentinel/latest":
            vid = (qs.get("vid", [""])[0] or self.headers.get("X-Neon-Vid") or "").strip()
            if not VID_REGEX.match(vid):
                self._send_json(400, {"ok": False, "message": "无效的车辆标识"})
                return
            token = self._bearer_token()
            if not token:
                self._send_json(401, {"ok": False, "message": "缺少访问令牌"})
                return
            with _lock_for(vid):
                rec = _load_vehicle(vid)
                if not rec:
                    self._send_json(404, {"ok": False, "message": "车辆尚未同步数据"})
                    return
                token_hash = _sha256_hex(token.encode("utf-8"))
                valid_read = _constant_time_eq(token_hash, rec.get("readTokenHash", ""))
                valid_cfg = _constant_time_eq(token_hash, rec.get("configTokenHash", ""))
                if not (valid_read or valid_cfg):
                    self._send_json(403, {"ok": False, "message": "访问令牌无效或已重置"})
                    return
                etag = f"\"{rec.get('etag', '0')}\""
                inm = (self.headers.get("If-None-Match") or "").strip()
                if inm and inm == etag:
                    self.send_response(304)
                    self.send_header("ETag", etag)
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                view = _public_snapshot_view(rec)
                if valid_cfg:
                    push_cfg = rec.get("push") or {}
                    bark_ep = push_cfg.get("barkEndpoint") or ""
                    view["maskedBark"] = (bark_ep[:24] + "…") if len(bark_ep) > 24 else bark_ep
                    view["hasWebhook"] = bool(push_cfg.get("webhookUrl"))
                self._send_json(200, view, extra_headers={"ETag": etag})
            return

        if path == "/api/v1/sentinel/status":
            vid = (self.headers.get("X-Neon-Vid") or qs.get("vid", [""])[0] or "").strip()
            if not VID_REGEX.match(vid):
                self._send_json(400, {"ok": False, "message": "无效的车辆标识"})
                return
            with _lock_for(vid):
                rec = _load_vehicle(vid)
                if not rec:
                    self._send_json(404, {"ok": False, "paired": False})
                    return
                ts_str = self.headers.get("X-Neon-Ts") or ""
                sig_hex = self.headers.get("X-Neon-Sig") or ""
                bearer = self._bearer_token()
                authed = False
                if sig_hex and _verify_car_hmac(rec.get("writeSecret", ""), vid, ts_str, sig_hex, "GET", path, b""):
                    authed = True
                elif bearer and _constant_time_eq(_sha256_hex(bearer.encode("utf-8")), rec.get("configTokenHash", "")):
                    authed = True
                if not authed:
                    self._send_json(403, {"ok": False, "message": "鉴权失败"})
                    return
                push_cfg = rec.get("push") or {}
                has_push = bool(push_cfg.get("barkEndpoint") or push_cfg.get("webhookUrl"))
                channel = "Bark" if push_cfg.get("barkEndpoint") else ("Webhook" if push_cfg.get("webhookUrl") else "")
                snap = rec.get("latestSnapshot") or {}
                self._send_json(
                    200,
                    {
                        "ok": True,
                        "paired": True,
                        "pushConfigured": has_push,
                        "pushChannel": channel,
                        "lastCapturedAt": int(snap.get("capturedAt") or 0),
                    },
                )
            return

        self._send_json(404, {"ok": False, "message": "Not Found"})

    def do_POST(self):
        parsed = urllib.parse.urlparse(self.path)
        path = parsed.path
        try:
            body = self._read_body()
        except ValueError:
            self._send_json(413, {"ok": False, "message": "请求体过大"})
            return

        if path == "/api/v1/sentinel/pair":
            try:
                obj = json.loads(body.decode("utf-8"))
            except Exception:
                self._send_json(400, {"ok": False, "message": "JSON 格式错误"})
                return
            vid = str(obj.get("vid") or "").strip()
            ws = str(obj.get("writeSecret") or "").strip().lower()
            rt = str(obj.get("readToken") or "").strip().lower()
            ct = str(obj.get("configToken") or "").strip().lower()
            if not (VID_REGEX.match(vid) and HEX_TOKEN_REGEX.match(ws) and HEX_TOKEN_REGEX.match(rt) and HEX_TOKEN_REGEX.match(ct)):
                self._send_json(400, {"ok": False, "message": "凭据格式不合法"})
                return
            ts_str = self.headers.get("X-Neon-Ts") or ""
            sig_hex = self.headers.get("X-Neon-Sig") or ""
            with _lock_for(vid):
                existing = _load_vehicle(vid)
                verify_secret = existing.get("writeSecret", ws) if existing else ws
                if not _verify_car_hmac(verify_secret, vid, ts_str, sig_hex, "POST", path, body):
                    self._send_json(403, {"ok": False, "message": "签名校验未通过"})
                    return
                rec = existing or {"vid": vid, "createdAt": int(time.time())}
                rec["writeSecret"] = ws
                rec["readTokenHash"] = _sha256_hex(rt.encode("utf-8"))
                rec["configTokenHash"] = _sha256_hex(ct.encode("utf-8"))
                rec["updatedAt"] = int(time.time())
                rec["etag"] = _sha256_hex(f"{vid}:{rec['updatedAt']}".encode("utf-8"))[:16]
                _save_vehicle(vid, rec)
                push_cfg = rec.get("push") or {}
                self._send_json(
                    200,
                    {
                        "ok": True,
                        "paired": True,
                        "pushConfigured": bool(push_cfg.get("barkEndpoint") or push_cfg.get("webhookUrl")),
                    },
                )
            return

        if path == "/api/v1/sentinel/snapshot":
            vid = (self.headers.get("X-Neon-Vid") or "").strip()
            if not VID_REGEX.match(vid):
                self._send_json(400, {"ok": False, "message": "无效的车辆标识"})
                return
            ts_str = self.headers.get("X-Neon-Ts") or ""
            sig_hex = self.headers.get("X-Neon-Sig") or ""
            with _lock_for(vid):
                rec = _load_vehicle(vid)
                if not rec:
                    self._send_json(404, {"ok": False, "message": "车辆尚未配对注册"})
                    return
                if not _verify_car_hmac(rec.get("writeSecret", ""), vid, ts_str, sig_hex, "POST", path, body):
                    self._send_json(403, {"ok": False, "message": "签名校验未通过"})
                    return
                try:
                    snap = json.loads(body.decode("utf-8"))
                except Exception:
                    self._send_json(400, {"ok": False, "message": "快照 JSON 解析失败"})
                    return
                snap["receivedAt"] = int(time.time())
                rec["latestSnapshot"] = snap
                rec["updatedAt"] = int(time.time())
                rec["etag"] = _sha256_hex(body + str(rec["updatedAt"]).encode("utf-8"))[:16]
                _process_snapshot_alerts(rec, snap)
                _save_vehicle(vid, rec)
                push_cfg = rec.get("push") or {}
                self._send_json(
                    200,
                    {
                        "ok": True,
                        "pushConfigured": bool(push_cfg.get("barkEndpoint") or push_cfg.get("webhookUrl")),
                    },
                )
            return

        if path == "/api/v1/sentinel/config-push":
            try:
                obj = json.loads(body.decode("utf-8"))
            except Exception:
                self._send_json(400, {"ok": False, "message": "JSON 格式错误"})
                return
            vid = str(obj.get("vid") or self.headers.get("X-Neon-Vid") or "").strip()
            if not VID_REGEX.match(vid):
                self._send_json(400, {"ok": False, "message": "无效的车辆标识"})
                return
            bearer = self._bearer_token()
            if not bearer:
                self._send_json(401, {"ok": False, "message": "请重新扫描车机上的配对二维码以获取配置权限"})
                return
            raw_bark = str(obj.get("barkUrl") or "").strip()
            raw_wh = str(obj.get("webhookUrl") or "").strip()
            bark_ep = _normalize_bark_endpoint(raw_bark) if raw_bark else ""
            if raw_bark and not bark_ep:
                self._send_json(400, {"ok": False, "message": "Bark 格式不正确，请粘贴 Bark Key 或 https://api.day.app/你的Key"})
                return
            if bark_ep and not _is_safe_public_https_url(bark_ep):
                self._send_json(400, {"ok": False, "message": "Bark 服务器地址必须为公网可达的 HTTPS 地址"})
                return
            if raw_wh and not _is_safe_public_https_url(raw_wh):
                self._send_json(400, {"ok": False, "message": "Webhook 地址必须为公网可达的 HTTPS 地址"})
                return

            with _lock_for(vid):
                rec = _load_vehicle(vid)
                if not rec:
                    self._send_json(404, {"ok": False, "message": "请先在车机设置中打开云端驻车哨兵开关"})
                    return
                if not _constant_time_eq(_sha256_hex(bearer.encode("utf-8")), rec.get("configTokenHash", "")):
                    self._send_json(403, {"ok": False, "message": "配置令牌已失效，请重新扫描车机二维码"})
                    return
                rec["push"] = {
                    "barkEndpoint": bark_ep,
                    "webhookUrl": raw_wh,
                    "updatedAt": int(time.time()),
                }
                rec["etag"] = _sha256_hex(f"{vid}:{time.time()}".encode("utf-8"))[:16]
                _save_vehicle(vid, rec)

                if obj.get("sendTest", True) and (bark_ep or raw_wh):
                    ok, msg = _send_push(
                        rec,
                        title="🟢 领克 03 云端驻车哨兵已绑定",
                        body="未关窗、门盖未关严、离车 3 分钟未锁门、胎压异常及 12V 电瓶 <11.8V 将第一时间向你推送强提醒。",
                        level="timeSensitive",
                    )
                    self._send_json(
                        200,
                        {
                            "ok": ok,
                            "pushConfigured": True,
                            "message": "Bark 绑定成功，测试通知已送达 iPhone！" if ok else f"地址已保存，但测试推送未成功：{msg}",
                        },
                    )
                else:
                    self._send_json(200, {"ok": True, "pushConfigured": bool(bark_ep or raw_wh), "message": "推送配置已更新"})
            return

        if path == "/api/v1/sentinel/test-push":
            try:
                obj = json.loads(body.decode("utf-8")) if body else {}
            except Exception:
                obj = {}
            vid = str(self.headers.get("X-Neon-Vid") or obj.get("vid") or "").strip()
            if not VID_REGEX.match(vid):
                self._send_json(400, {"ok": False, "message": "无效的车辆标识"})
                return
            with _lock_for(vid):
                rec = _load_vehicle(vid)
                if not rec:
                    self._send_json(404, {"ok": False, "message": "车辆尚未配对"})
                    return
                ts_str = self.headers.get("X-Neon-Ts") or ""
                sig_hex = self.headers.get("X-Neon-Sig") or ""
                bearer = self._bearer_token()
                authed = False
                if sig_hex and _verify_car_hmac(rec.get("writeSecret", ""), vid, ts_str, sig_hex, "POST", path, body):
                    authed = True
                elif bearer and _constant_time_eq(_sha256_hex(bearer.encode("utf-8")), rec.get("configTokenHash", "")):
                    authed = True
                if not authed:
                    self._send_json(403, {"ok": False, "message": "鉴权未通过"})
                    return
                snap = rec.get("latestSnapshot") or {}
                batt = snap.get("batteryV")
                fuel = snap.get("fuelLiters")
                rng = snap.get("rangeKm")
                summary_parts = []
                if fuel is not None:
                    summary_parts.append(f"剩余油量 {fuel}L")
                if rng is not None:
                    summary_parts.append(f"续航 {rng}km")
                if batt is not None:
                    summary_parts.append(f"蓄电池 {batt}V")
                extra = ("当前车况：" + " · ".join(summary_parts)) if summary_parts else "车机与 iPhone 强提醒链路已实时贯通。"
                ok, msg = _send_push(
                    rec,
                    title="🟢 领克 03 驻车哨兵实况测试",
                    body=extra,
                    level="timeSensitive",
                )
                self._send_json(200, {"ok": ok, "message": "测试强提醒已发送至 iPhone" if ok else msg})
            return

        self._send_json(404, {"ok": False, "message": "Not Found"})

    def do_DELETE(self):
        parsed = urllib.parse.urlparse(self.path)
        path = parsed.path
        try:
            body = self._read_body()
        except ValueError:
            self._send_json(413, {"ok": False})
            return

        if path == "/api/v1/sentinel/vehicle":
            vid = (self.headers.get("X-Neon-Vid") or "").strip()
            if not VID_REGEX.match(vid):
                self._send_json(400, {"ok": False, "message": "无效的车辆标识"})
                return
            with _lock_for(vid):
                rec = _load_vehicle(vid)
                if not rec:
                    self._send_json(200, {"ok": True, "deleted": False})
                    return
                ts_str = self.headers.get("X-Neon-Ts") or ""
                sig_hex = self.headers.get("X-Neon-Sig") or ""
                bearer = self._bearer_token()
                authed = False
                if sig_hex and _verify_car_hmac(rec.get("writeSecret", ""), vid, ts_str, sig_hex, "DELETE", path, body):
                    authed = True
                elif bearer and _constant_time_eq(_sha256_hex(bearer.encode("utf-8")), rec.get("configTokenHash", "")):
                    authed = True
                if not authed:
                    self._send_json(403, {"ok": False, "message": "鉴权未通过"})
                    return
                deleted = _delete_vehicle(vid)
                self._send_json(200, {"ok": True, "deleted": deleted})
            return

        self._send_json(404, {"ok": False, "message": "Not Found"})


def main():
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    server = ThreadingHTTPServer((LISTEN_HOST, LISTEN_PORT), SentinelHandler)
    print(f"Neon Cloud Sentinel listening on {LISTEN_HOST}:{LISTEN_PORT}, data={DATA_DIR}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
