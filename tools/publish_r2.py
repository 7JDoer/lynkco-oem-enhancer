#!/usr/bin/env python3
"""上传 LynkScape OEM 增强版安装包与更新清单到 Cloudflare R2（独立路径 oem-enhancer/）。

用法：
    export R2_AK=<Access Key ID>
    export R2_SK=<Secret Access Key>
    python3 tools/publish_r2.py --bucket file --channel preview \
        --apk dist/LynkScape-OEM-4391-preview.apk \
        --manifest dist/oem-enhancer-latest-preview.json
"""
import argparse
import datetime
import glob
import hashlib
import hmac
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request
from urllib.parse import quote

REGION = "auto"
SERVICE = "s3"
ALGORITHM = "AWS4-HMAC-SHA256"


def _sign(key, msg):
    return hmac.new(key, msg.encode(), hashlib.sha256).digest()


class R2:
    def __init__(self, account_id, access_key, secret_key, host=None):
        self.ak = access_key
        self.sk = secret_key
        self.host = host or f"{account_id}.r2.cloudflarestorage.com"

    def _sign(self, method, path, query, payload, headers):
        t = datetime.datetime.now(datetime.timezone.utc)
        amzdate = t.strftime("%Y%m%dT%H%M%SZ")
        datestamp = t.strftime("%Y%m%d")
        ph = hashlib.sha256(payload).hexdigest()
        signed = {"host": self.host, "x-amz-content-sha256": ph, "x-amz-date": amzdate}
        for k, v in headers.items():
            signed[k.lower()] = v
        names = sorted(signed.keys())
        canonical_headers = "".join(f"{n}:{signed[n].strip()}\n" for n in names)
        signed_headers = ";".join(names)
        canonical_request = "\n".join([method, path, query, canonical_headers, signed_headers, ph])
        scope = f"{datestamp}/{REGION}/{SERVICE}/aws4_request"
        to_sign = "\n".join([
            ALGORITHM, amzdate, scope, hashlib.sha256(canonical_request.encode()).hexdigest(),
        ])
        k = _sign(("AWS4" + self.sk).encode(), datestamp)
        k = _sign(k, REGION)
        k = _sign(k, SERVICE)
        k = _sign(k, "aws4_request")
        sig = hmac.new(k, to_sign.encode(), hashlib.sha256).hexdigest()
        auth = f"{ALGORITHM} Credential={self.ak}/{scope}, SignedHeaders={signed_headers}, Signature={sig}"
        return auth, amzdate, ph

    def request(self, method, path, query="", payload=b"", headers=None, retries=4):
        headers = headers or {}
        url = f"https://{self.host}{path}" + (f"?{query}" if query else "")
        last = ""
        for attempt in range(retries):
            auth, amzdate, ph = self._sign(method, path, query, payload, headers)
            req = urllib.request.Request(url, data=payload if payload else None, method=method)
            req.add_header("Authorization", auth)
            req.add_header("x-amz-date", amzdate)
            req.add_header("x-amz-content-sha256", ph)
            for hk, hv in headers.items():
                req.add_header(hk, hv)
            try:
                with urllib.request.urlopen(req, timeout=120) as r:
                    return r.status, r.read()
            except urllib.error.HTTPError as e:
                body = e.read()
                if e.code in (500, 503) and attempt < retries - 1:
                    time.sleep(2)
                    continue
                return e.code, body
            except Exception as e:
                last = str(e)
                time.sleep(2)
        return 0, f"transport-error: {last}".encode()

    def _curl_signed(self, method, path, query, payload, headers, timeout=300, want_headers=False):
        """用 curl 发一个已签名的请求，返回 (http_code, body, headers_text)。"""
        curl = shutil.which("curl")
        if not curl:
            return 0, b"", ""
        auth, amzdate, ph = self._sign(method, path, query, payload, headers)
        url = f"https://{self.host}{path}" + (f"?{query}" if query else "")
        cmd = [
            curl, "-sS", "--retry", "3", "--connect-timeout", "60", "--max-time", str(timeout),
            "-X", method,
            "-H", f"Authorization: {auth}",
            "-H", f"x-amz-date: {amzdate}",
            "-H", f"x-amz-content-sha256: {ph}",
            "-w", "\n%{http_code}",
        ]
        for hk, hv in headers.items():
            cmd += ["-H", f"{hk}: {hv}"]
        if payload:
            cmd += ["--data-binary", "@-"]
        if want_headers:
            cmd += ["-D", "-"]
        cmd.append(url)
        res = subprocess.run(cmd, input=payload if payload else None, capture_output=True)
        if res.returncode != 0:
            err = res.stderr.decode("utf-8", "replace").strip()
            return 0, f"curl rc={res.returncode}: {err}".encode(), ""
        out = res.stdout.decode("utf-8", "replace")
        lines = out.rsplit("\n", 1)
        http_code = int(lines[-1].strip()) if len(lines) > 1 and lines[-1].strip().isdigit() else 0
        return http_code, lines[0].encode("utf-8"), lines[0]

    def put_file_multipart(self, bucket, key, path, content_type, part_size=5 * 1024 * 1024):
        """分块上传。长连接在本机网络上撑不过几 MB，单连接 PUT 会被对端 reset。

        分块不能小于 5MiB（R2 对除最后一块外的每块有硬性下限，Complete 会报 EntityTooSmall）。
        """
        path_q = f"/{bucket}/{quote(key)}"
        with open(path, "rb") as f:
            data = f.read()

        code, body, _ = self._curl_signed("POST", path_q, "uploads=", b"", {"Content-Type": content_type})
        m = re.search(rb"<UploadId>([^<]+)</UploadId>", body)
        if code not in (200, 201) or not m:
            return code, body
        upload_id = m.group(1).decode()

        def abort():
            self._curl_signed("DELETE", path_q, f"uploadId={quote(upload_id)}", b"", {})

        parts = []
        total = (len(data) + part_size - 1) // part_size
        for idx in range(total):
            chunk = data[idx * part_size:(idx + 1) * part_size]
            query = f"partNumber={idx + 1}&uploadId={quote(upload_id)}"
            etag = None
            for attempt in range(3):
                code, body, raw = self._curl_signed(
                    "PUT", path_q, query, chunk, {"Content-Type": content_type},
                    want_headers=True, timeout=900,
                )
                m = re.search(r"(?im)^etag:\s*\"?([^\"\r\n]+)\"?\s*$", raw)
                if code in (200, 201) and m:
                    etag = m.group(1)
                    break
                print(f"    分块 {idx + 1}/{total} 第 {attempt + 1} 次失败：HTTP {code} {body[:200]!r}")
            if etag is None:
                abort()
                return code, body or b"part upload failed"
            parts.append((idx + 1, etag))
            print(f"    分块 {idx + 1}/{total} OK")

        xml = "<CompleteMultipartUpload>" + "".join(
            f"<Part><PartNumber>{n}</PartNumber><ETag>\"{etag}\"</ETag></Part>" for n, etag in parts
        ) + "</CompleteMultipartUpload>"
        code, body, _ = self._curl_signed(
            "POST", path_q, f"uploadId={quote(upload_id)}", xml.encode(), {"Content-Type": "application/xml"}
        )
        if code not in (200, 201) or b"<Error>" in body:
            abort()
            return code, body
        return code, body

    def put_file(self, bucket, key, path, content_type):
        with open(path, "rb") as f:
            data = f.read()
        if len(data) > 2 * 1024 * 1024:
            return self.put_file_multipart(bucket, key, path, content_type)
        curl = shutil.which("curl")
        if curl:
            url = f"https://{self.host}/{bucket}/{quote(key)}"
            auth, amzdate, ph = self._sign("PUT", f"/{bucket}/{quote(key)}", "", data, {"Content-Type": content_type})
            cmd = [
                curl, "-sS", "--retry", "3", "--connect-timeout", "60", "--max-time", "1800",
                "-X", "PUT",
                "-H", f"Authorization: {auth}",
                "-H", f"x-amz-date: {amzdate}",
                "-H", f"x-amz-content-sha256: {ph}",
                "-H", f"Content-Type: {content_type}",
                "--upload-file", path,
                "-w", "\n%{http_code}",
                url,
            ]
            res = subprocess.run(cmd, capture_output=True, text=True)
            lines = res.stdout.strip().splitlines()
            http_code = int(lines[-1]) if lines and lines[-1].isdigit() else 0
            if http_code in (200, 201):
                return http_code, res.stdout.encode()
        return self.request("PUT", f"/{bucket}/{quote(key)}", payload=data, headers={"Content-Type": content_type})

    def get_bytes(self, bucket, key):
        curl = shutil.which("curl")
        if curl:
            # 优先走公开 CDN 回读（同时验证公网可达性与 SHA-256，且比 S3 管理端点快得多）
            cdn_url = f"https://file.chuxi.bid/{quote(key)}?t={int(time.time())}"
            res = subprocess.run(
                [curl, "-fsSL", "--retry", "2", "--connect-timeout", "15", "--max-time", "120", cdn_url],
                capture_output=True,
            )
            if res.returncode == 0 and res.stdout:
                return 200, res.stdout
            url = f"https://{self.host}/{bucket}/{quote(key)}"
            auth, amzdate, ph = self._sign("GET", f"/{bucket}/{quote(key)}", "", b"", {})
            cmd = [
                curl, "-fsS", "--retry", "2", "--connect-timeout", "20", "--max-time", "120",
                "-H", f"Authorization: {auth}",
                "-H", f"x-amz-date: {amzdate}",
                "-H", f"x-amz-content-sha256: {ph}",
                url,
            ]
            res = subprocess.run(cmd, capture_output=True)
            if res.returncode == 0 and res.stdout:
                return 200, res.stdout
        return self.request("GET", f"/{bucket}/{quote(key)}")


def sha256_of(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def find_aapt2():
    root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    hits = sorted(glob.glob(os.path.join(root, "toolchain", "sdk", "build-tools", "*", "aapt2")), reverse=True)
    if hits:
        return hits[0]
    return shutil.which("aapt2")


def read_apk_oem_target(apk_path):
    aapt2 = find_aapt2()
    if not aapt2:
        return None
    res = subprocess.run(
        [aapt2, "dump", "xmltree", apk_path, "--file", "AndroidManifest.xml"],
        capture_output=True, text=True,
    )
    if res.returncode != 0:
        return None
    lines = res.stdout.splitlines()
    for i, line in enumerate(lines):
        if "com.cardesk.oem.target" in line:
            for j in range(i + 1, min(i + 5, len(lines))):
                m = re.search(r'android:value\([^)]*\)=\"([^\"]+)\"', lines[j])
                if m:
                    return m.group(1).strip().lower()
    return ""


def load_target_prefix(target):
    env_path = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "targets", f"{target}.env")
    if not os.path.isfile(env_path):
        sys.exit(f"未找到车机目标配置：{env_path}")
    with open(env_path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line.startswith("OEM_UPDATE_PREFIX="):
                return line.split("=", 1)[1].strip().strip('"').strip("'").strip("/")
    return "oem-enhancer"


def main():
    ap = argparse.ArgumentParser(description="上传 LynkScape OEM 增强版 APK 与清单到 Cloudflare R2")
    ap.add_argument("--target", default="e03", help="车机目标（对应 targets/<target>.env，默认 e03）")
    ap.add_argument("--account-id", default="889bd2a63b8928674c13e38148873176")
    ap.add_argument("--bucket", default="file")
    ap.add_argument("--apk", required=True, help="要上传的 APK")
    ap.add_argument("--manifest", required=True, help="要上传的更新清单 JSON")
    ap.add_argument("--channel", default="preview", choices=["stable", "preview"])
    ap.add_argument("--key-prefix", default="")
    ap.add_argument("--manifest-key", default="")
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    target = args.target.strip().lower()
    with open(args.manifest, "r", encoding="utf-8") as f:
        manifest_obj = json.load(f)
    m_target = str(manifest_obj.get("target", "")).strip().lower()
    if m_target != target:
        sys.exit(f"防混装拦截：清单 target={m_target or '<missing>'}，与 --target {target} 不一致")
    m_sha = str((manifest_obj.get("apk") or {}).get("sha256", "")).strip().lower()
    actual_sha = sha256_of(args.apk)
    if m_sha and m_sha != actual_sha:
        sys.exit(f"防混装拦截：APK SHA-256 与清单不一致（apk={actual_sha[:12]} manifest={m_sha[:12]}）")
    apk_target = read_apk_oem_target(args.apk)
    if apk_target is not None and apk_target != target:
        sys.exit(f"防混装拦截：APK 机型为 {apk_target or '<missing>'}，与 --target {target} 不一致")

    base_prefix = load_target_prefix(target)
    if args.channel == "preview":
        args.key_prefix = args.key_prefix or f"{base_prefix}/preview"
        args.manifest_key = args.manifest_key or f"{base_prefix}/preview/latest.json"
    else:
        args.key_prefix = args.key_prefix or base_prefix
        args.manifest_key = args.manifest_key or f"{base_prefix}/latest.json"

    jobs = [
        (f"{args.key_prefix}/{os.path.basename(args.apk)}", args.apk, "application/vnd.android.package-archive"),
        (args.manifest_key, args.manifest, "application/json"),
    ]

    if args.dry_run:
        for key, path, ctype in jobs:
            print(f"[DRY-RUN] PUT {args.bucket}/{key} <- {path} ({ctype}, {os.path.getsize(path)} bytes)")
        return

    ak = os.environ.get("R2_AK", "")
    sk = os.environ.get("R2_SK", "")
    if not ak or not sk:
        sys.exit("缺少凭据：请先设置环境变量 R2_AK 和 R2_SK")

    r2 = R2(args.account_id, ak, sk)
    for key, path, ctype in jobs:
        print(f"==> 上传 {key} ({os.path.getsize(path)} 字节)...")
        code, body = r2.put_file(args.bucket, key, path, ctype)
        if code not in (200, 201):
            sys.exit(f"上传失败 {key}: HTTP {code} {body[:200]}")
        # 回读校验
        rc, rbody = r2.get_bytes(args.bucket, key)
        if rc != 200 or hashlib.sha256(rbody).hexdigest() != sha256_of(path):
            sys.exit(f"回读校验失败 {key}: HTTP {rc}")
        print(f"    OK: https://file.chuxi.bid/{key}")


if __name__ == "__main__":
    main()
