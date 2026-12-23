from __future__ import annotations

import hashlib
import hmac
import os
import re
import shlex
import shutil
import sqlite3
import subprocess
import tempfile
import time
import uuid
import zipfile
from contextlib import contextmanager
from pathlib import Path, PurePosixPath
from typing import Any

from fastapi import FastAPI, File, Form, Header, HTTPException, Query, Request, UploadFile
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse

DATA_DIR = Path(os.environ.get("DATA_DIR", "/data")).resolve()
PENDING_DIR = DATA_DIR / "pending"
PUBLIC_DIR = DATA_DIR / "public"
PROFILE_DIR = DATA_DIR / "profiles"
DB_PATH = DATA_DIR / "mods.sqlite3"
MAX_UPLOAD_BYTES = int(os.environ.get("MAX_UPLOAD_BYTES", str(2 * 1024**3)))
MAX_EXPANDED_BYTES = int(os.environ.get("MAX_EXPANDED_BYTES", str(4 * 1024**3)))
MAX_ENTRIES = int(os.environ.get("MAX_ZIP_ENTRIES", "50000"))
MAX_SCRIPT_BYTES = int(os.environ.get("MAX_RUN_SCRIPT_BYTES", str(1024 * 1024)))
MAX_PROFILE_BYTES = 5 * 1024 * 1024
RATE_HOURLY = int(os.environ.get("RATE_LIMIT_HOURLY", "3"))
RATE_DAILY = int(os.environ.get("RATE_LIMIT_DAILY", "8"))
MODERATION_REQUIRED = os.environ.get("MODERATION_REQUIRED", "false").lower() not in {"0", "false", "no"}
ADMIN_TOKEN = os.environ.get("ADMIN_TOKEN", "")
TRUST_PROXY = os.environ.get("TRUST_PROXY", "true").lower() in {"1", "true", "yes"}

for folder in (DATA_DIR, PENDING_DIR, PUBLIC_DIR, PROFILE_DIR):
    folder.mkdir(parents=True, exist_ok=True)

app = FastAPI(title="Kernel Launcher Community Mod Catalog", version="1.1.0")
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=False,
    allow_methods=["GET", "POST", "DELETE", "OPTIONS"],
    allow_headers=["Content-Type", "X-Admin-Token"],
    max_age=3600,
)

TITLE_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9 ._()!+-]{2,63}$")
GAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9 ._()!+-]{1,63}$")
GAME_ID_RE = re.compile(r"^[A-Za-z0-9_-]{2,64}$")
SCRIPT_RELEVANT = re.compile(r"\b(am|pm|chmod|cp|mv|mkdir|settings|setprop|kill|exec|sh|busybox|frida|monkey|adb|sqlite3|mount|magisk|ksu|su|tar|unzip|install|patch)\b", re.I)
RISKY_SCRIPT = re.compile(r"(?:curl\s+[^\n|]+\|\s*(?:sh|bash)|wget\s+[^\n|]+\|\s*(?:sh|bash)|rm\s+-rf\s+/(?:\s|$)|mkfs\.|dd\s+if=|base64\s+-d\s*\|\s*(?:sh|bash))", re.I)


@contextmanager
def connect():
    db = sqlite3.connect(DB_PATH, timeout=20)
    db.row_factory = sqlite3.Row
    try:
        db.execute("PRAGMA journal_mode=WAL")
        db.execute("PRAGMA busy_timeout=20000")
        yield db
        db.commit()
    except Exception:
        db.rollback()
        raise
    finally:
        db.close()


def init_db() -> None:
    with connect() as db:
        db.execute("""CREATE TABLE IF NOT EXISTS mods (
          id TEXT PRIMARY KEY, title TEXT NOT NULL, game_id TEXT NOT NULL, game_name TEXT NOT NULL,
          zip_name TEXT NOT NULL, zip_size INTEGER NOT NULL, sha256 TEXT NOT NULL UNIQUE,
          entry TEXT NOT NULL, status TEXT NOT NULL, created_at INTEGER NOT NULL, ip_hash TEXT NOT NULL,
          review_note TEXT NOT NULL DEFAULT '', profile_ext TEXT NOT NULL DEFAULT ''
        )""")
        db.execute("""CREATE TABLE IF NOT EXISTS upload_attempts (
          id INTEGER PRIMARY KEY AUTOINCREMENT, ip_hash TEXT NOT NULL, created_at INTEGER NOT NULL
        )""")
        db.execute("CREATE INDEX IF NOT EXISTS idx_mods_status_created ON mods(status, created_at DESC)")
        db.execute("CREATE INDEX IF NOT EXISTS idx_attempts_ip_created ON upload_attempts(ip_hash, created_at DESC)")


init_db()


def client_ip(request: Request) -> str:
    if TRUST_PROXY:
        forwarded = request.headers.get("x-forwarded-for", "").split(",", 1)[0].strip()
        if forwarded:
            return forwarded[:100]
    return (request.client.host if request.client else "unknown")[:100]


def ip_digest(ip: str) -> str:
    key = os.environ.get("IP_HASH_SECRET", ADMIN_TOKEN or "local-rate-limit-key").encode()
    return hmac.new(key, ip.encode(), hashlib.sha256).hexdigest()


def rate_limit(digest: str) -> None:
    now = int(time.time())
    with connect() as db:
        db.execute("BEGIN IMMEDIATE")
        db.execute("DELETE FROM upload_attempts WHERE created_at < ?", (now - 172800,))
        hour = db.execute("SELECT COUNT(*) FROM upload_attempts WHERE ip_hash=? AND created_at>=?", (digest, now - 3600)).fetchone()[0]
        day = db.execute("SELECT COUNT(*) FROM upload_attempts WHERE ip_hash=? AND created_at>=?", (digest, now - 86400)).fetchone()[0]
        if hour >= RATE_HOURLY or day >= RATE_DAILY:
            raise HTTPException(429, f"Upload limit reached ({RATE_HOURLY}/hour, {RATE_DAILY}/day).")
        db.execute("INSERT INTO upload_attempts(ip_hash, created_at) VALUES(?,?)", (digest, now))


def safe_path(name: str) -> str:
    normalized = name.replace("\\", "/")
    p = PurePosixPath(normalized)
    if not normalized or normalized.startswith("/") or re.match(r"^[A-Za-z]:", normalized):
        raise HTTPException(400, "ZIP contains an absolute path.")
    if any(x in {"..", ""} for x in p.parts) or "\x00" in normalized:
        raise HTTPException(400, "ZIP contains an unsafe path.")
    return p.as_posix()


def inspect_and_extract(archive: Path, out_dir: Path) -> tuple[str, str]:
    if not zipfile.is_zipfile(archive):
        raise HTTPException(400, "The uploaded file is not a valid ZIP archive.")
    try:
        with zipfile.ZipFile(archive, "r", allowZip64=True) as zf:
            entries = zf.infolist()
            if not entries:
                raise HTTPException(400, "The ZIP is empty.")
            if len(entries) > MAX_ENTRIES:
                raise HTTPException(413, f"ZIP has too many files ({len(entries)}).")
            expanded, seen, launchers = 0, set(), []
            for entry in entries:
                name = safe_path(entry.filename)
                if name in seen:
                    raise HTTPException(400, "ZIP contains duplicate paths.")
                seen.add(name)
                mode = (entry.external_attr >> 16) & 0xFFFF
                if (mode & 0o170000) == 0o120000:
                    raise HTTPException(400, "ZIP symlinks are not accepted.")
                if entry.flag_bits & 1:
                    raise HTTPException(400, "Encrypted ZIP files are not supported.")
                expanded += entry.file_size
                if expanded > MAX_EXPANDED_BYTES:
                    raise HTTPException(413, "Expanded ZIP exceeds the server limit.")
                if not entry.is_dir() and PurePosixPath(name).name.lower() == "run.sh":
                    launchers.append(name)
            if len(launchers) != 1:
                raise HTTPException(400, "A mod ZIP must contain exactly one run.sh entry point.")
            entry_name = launchers[0]
            run_info = next(i for i in entries if safe_path(i.filename) == entry_name)
            if run_info.file_size < 40 or run_info.file_size > MAX_SCRIPT_BYTES:
                raise HTTPException(400, "run.sh is missing, too short, or too large.")
            script = zf.read(run_info).decode("utf-8", errors="replace")
            meaningful = [line.strip() for line in script.splitlines() if line.strip() and not line.lstrip().startswith("#")]
            if len(meaningful) < 2 or not SCRIPT_RELEVANT.search("\n".join(meaningful)):
                raise HTTPException(400, "run.sh is a placeholder. Include actual mod setup steps; text like 'hi' is not a mod.")
            review_note = "Flagged for manual review: high-risk download/pipe or destructive command pattern." if RISKY_SCRIPT.search(script) else ""
            root = out_dir.resolve()
            for entry in entries:
                name = safe_path(entry.filename)
                dest = (root / name).resolve()
                if dest != root and root not in dest.parents:
                    raise HTTPException(400, "ZIP path escapes the extraction directory.")
                if entry.is_dir():
                    dest.mkdir(parents=True, exist_ok=True)
                    continue
                dest.parent.mkdir(parents=True, exist_ok=True)
                with zf.open(entry, "r") as src, dest.open("wb") as dst:
                    copied = 0
                    while True:
                        chunk = src.read(1024 * 1024)
                        if not chunk:
                            break
                        copied += len(chunk)
                        if copied > entry.file_size:
                            raise HTTPException(400, "ZIP entry expanded beyond its declared size.")
                        dst.write(chunk)
                    if copied != entry.file_size:
                        raise HTTPException(400, "ZIP entry length does not match its directory record.")
            syntax = subprocess.run(["/bin/sh", "-n", str(root / entry_name)], capture_output=True, text=True, timeout=5)
            if syntax.returncode:
                raise HTTPException(400, "run.sh syntax error: " + (syntax.stderr or "invalid shell syntax")[:300])
            return entry_name, review_note
    except zipfile.BadZipFile:
        raise HTTPException(400, "The uploaded ZIP is malformed.")
    except subprocess.TimeoutExpired:
        raise HTTPException(400, "run.sh syntax check timed out.")


def public_row(row: sqlite3.Row, request: Request | None = None) -> dict[str, Any]:
    base = str(request.base_url).rstrip("/") if request else ""
    return {
        "id": row["id"], "title": row["title"], "game_id": row["game_id"], "game_name": row["game_name"],
        "zip_name": row["zip_name"], "zip_size": row["zip_size"], "sha256": row["sha256"],
        "entry": row["entry"], "version": row["sha256"][:12], "status": row["status"],
        "created_at": row["created_at"], "download_url": f"{base}/api/mods/{row['id']}/download",
        "profile_name": "Community creator",
        "profile_image_url": f"{base}/api/mods/{row['id']}/profile" if row["profile_ext"] else ""
    }


def require_admin(token: str | None) -> None:
    if not ADMIN_TOKEN or not token or not hmac.compare_digest(ADMIN_TOKEN, token):
        raise HTTPException(403, "Admin token missing or invalid.")


@app.get("/api/health")
def health() -> dict[str, Any]:
    return {"ok": True, "service": "kernel-launcher-community-catalog", "moderation_required": MODERATION_REQUIRED,
            "max_upload_bytes": MAX_UPLOAD_BYTES, "max_expanded_bytes": MAX_EXPANDED_BYTES}


@app.get("/api/mods")
def list_mods(request: Request, game_id: str = Query(default="", max_length=64), limit: int = Query(default=100, ge=1, le=200)) -> dict[str, Any]:
    sql, params = "SELECT * FROM mods WHERE status='approved'", []
    if game_id:
        sql += " AND game_id=?"
        params.append(game_id)
    sql += " ORDER BY created_at DESC LIMIT ?"
    params.append(limit)
    with connect() as db:
        rows = db.execute(sql, params).fetchall()
    return {"mods": [public_row(row, request) for row in rows]}


@app.get("/api/mods/{mod_id}")
def get_mod(mod_id: str, request: Request) -> dict[str, Any]:
    with connect() as db:
        row = db.execute("SELECT * FROM mods WHERE id=? AND status='approved'", (mod_id,)).fetchone()
    if not row:
        raise HTTPException(404, "Approved mod not found.")
    return public_row(row, request)


@app.get("/api/mods/{mod_id}/download")
def download_mod(mod_id: str) -> FileResponse:
    with connect() as db:
        row = db.execute("SELECT zip_name,sha256 FROM mods WHERE id=? AND status='approved'", (mod_id,)).fetchone()
    path = PUBLIC_DIR / f"{mod_id}.zip"
    if not row or not path.is_file():
        raise HTTPException(404, "Approved mod not found.")
    return FileResponse(path, media_type="application/zip", filename=row["zip_name"],
                        headers={"X-Content-SHA256": row["sha256"], "Cache-Control": "public, max-age=300"})


@app.get("/api/mods/{mod_id}/profile")
def get_profile(mod_id: str) -> FileResponse:
    with connect() as db:
        row = db.execute("SELECT profile_ext,status FROM mods WHERE id=?", (mod_id,)).fetchone()
    if not row or row["status"] != "approved" or not row["profile_ext"]:
        raise HTTPException(404, "Approved profile image not found.")
    path = PROFILE_DIR / f"{mod_id}{row['profile_ext']}"
    if not path.is_file():
        raise HTTPException(404, "Profile image is missing.")
    media = {".png": "image/png", ".jpg": "image/jpeg", ".webp": "image/webp"}[row["profile_ext"]]
    return FileResponse(path, media_type=media, headers={"X-Content-Type-Options": "nosniff", "Cache-Control": "public, max-age=3600"})


@app.post("/api/mods", status_code=202)
async def upload_mod(
    request: Request,
    title: str = Form(..., min_length=3, max_length=64),
    game_id: str = Form(default="community", min_length=2, max_length=64),
    game_name: str = Form(default="Community Mods", min_length=2, max_length=64),
    zip_file: UploadFile = File(..., alias="zip"),
    profile: UploadFile | None = File(default=None, alias="profile"),
) -> dict[str, Any]:
    title = title.strip()
    game_id = game_id.strip() or "community"
    game_name = game_name.strip() or "Community Mods"
    if not TITLE_RE.fullmatch(title):
        raise HTTPException(400, "Use a 3–64 character mod title. Command text is not accepted.")
    if not GAME_RE.fullmatch(game_name) or not GAME_ID_RE.fullmatch(game_id):
        raise HTTPException(400, "Invalid community catalog label.")
    if not zip_file.filename or not zip_file.filename.lower().endswith(".zip"):
        raise HTTPException(400, "Upload an actual .zip file. Direct URLs are not accepted.")
    digest_ip = ip_digest(client_ip(request))
    rate_limit(digest_ip)
    mod_id = uuid.uuid4().hex
    scratch = Path(tempfile.mkdtemp(prefix="kl-upload-", dir=str(DATA_DIR)))
    zip_path = scratch / "upload.zip"
    extracted = scratch / "extracted"
    extracted.mkdir()
    hasher, total, profile_ext, stored = hashlib.sha256(), 0, "", False
    profile_target: Path | None = None
    try:
        profile_bytes = None
        if profile is not None and profile.filename:
            profile_bytes = await profile.read(MAX_PROFILE_BYTES + 1)
            if len(profile_bytes) > MAX_PROFILE_BYTES:
                raise HTTPException(413, "Profile image limit is 5 MiB.")
            if profile_bytes.startswith(b"\x89PNG\r\n\x1a\n"):
                profile_ext = ".png"
            elif profile_bytes.startswith(b"\xff\xd8\xff"):
                profile_ext = ".jpg"
            elif len(profile_bytes) >= 12 and profile_bytes[:4] == b"RIFF" and profile_bytes[8:12] == b"WEBP":
                profile_ext = ".webp"
            else:
                raise HTTPException(400, "Profile must be a real PNG, JPEG, or WebP image.")
        with zip_path.open("wb") as out:
            while True:
                chunk = await zip_file.read(1024 * 1024)
                if not chunk:
                    break
                total += len(chunk)
                if MAX_UPLOAD_BYTES > 0 and total > MAX_UPLOAD_BYTES:
                    raise HTTPException(413, f"ZIP exceeds the server upload limit of {MAX_UPLOAD_BYTES} bytes.")
                hasher.update(chunk)
                out.write(chunk)
        if total < 22:
            raise HTTPException(400, "ZIP is empty or incomplete.")
        sha = hasher.hexdigest()
        with connect() as db:
            dupe = db.execute("SELECT id,status FROM mods WHERE sha256=?", (sha,)).fetchone()
        if dupe:
            raise HTTPException(409, f"This exact ZIP was already submitted ({dupe['status']}).")
        entry, review_note = inspect_and_extract(zip_path, extracted)
        status = "pending" if MODERATION_REQUIRED or review_note else "approved"
        store_dir = PENDING_DIR if status == "pending" else PUBLIC_DIR
        shutil.copyfile(zip_path, store_dir / f"{mod_id}.zip")
        if profile_bytes is not None:
            profile_target = PROFILE_DIR / f"{mod_id}{profile_ext}"
            profile_target.write_bytes(profile_bytes)
        with connect() as db:
            db.execute("""INSERT INTO mods(id,title,game_id,game_name,zip_name,zip_size,sha256,entry,status,created_at,ip_hash,review_note,profile_ext)
                          VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                       (mod_id, title, game_id, game_name, Path(zip_file.filename.replace("\\", "/")).name[:180],
                        total, sha, entry, status, int(time.time()), digest_ip, review_note, profile_ext))
        stored = True
        message = "Mod published to the shared catalog." if status == "approved" else "ZIP validated and queued for review."
        return {"id": mod_id, "title": title, "game_id": game_id, "game_name": game_name, "zip_size": total,
                "sha256": sha, "entry": entry, "generated_command": "sh " + shlex.quote(entry),
                "status": status, "review_note": review_note, "profile_image": bool(profile_ext),
                "message": message}
    finally:
        await zip_file.close()
        if profile is not None:
            await profile.close()
        if not stored:
            if profile_target is not None:
                profile_target.unlink(missing_ok=True)
            (PENDING_DIR / f"{mod_id}.zip").unlink(missing_ok=True)
            (PUBLIC_DIR / f"{mod_id}.zip").unlink(missing_ok=True)
        shutil.rmtree(scratch, ignore_errors=True)


@app.get("/api/admin/pending")
def admin_pending(request: Request, x_admin_token: str | None = Header(default=None, alias="X-Admin-Token")) -> dict[str, Any]:
    require_admin(x_admin_token)
    with connect() as db:
        rows = db.execute("SELECT * FROM mods WHERE status='pending' ORDER BY created_at ASC LIMIT 200").fetchall()
    return {"mods": [dict(public_row(row, request), review_note=row["review_note"]) for row in rows]}


@app.get("/api/admin/mods/{mod_id}/download")
def admin_download(mod_id: str, x_admin_token: str | None = Header(default=None, alias="X-Admin-Token")) -> FileResponse:
    require_admin(x_admin_token)
    with connect() as db:
        row = db.execute("SELECT zip_name,status FROM mods WHERE id=?", (mod_id,)).fetchone()
    folder = PENDING_DIR if row and row["status"] == "pending" else PUBLIC_DIR
    path = folder / f"{mod_id}.zip"
    if not row or not path.is_file():
        raise HTTPException(404, "Mod not found.")
    return FileResponse(path, media_type="application/zip", filename=row["zip_name"])


@app.post("/api/admin/mods/{mod_id}/approve")
def approve_mod(mod_id: str, x_admin_token: str | None = Header(default=None, alias="X-Admin-Token")) -> dict[str, str]:
    require_admin(x_admin_token)
    source, target = PENDING_DIR / f"{mod_id}.zip", PUBLIC_DIR / f"{mod_id}.zip"
    with connect() as db:
        row = db.execute("SELECT status FROM mods WHERE id=?", (mod_id,)).fetchone()
        if not row:
            raise HTTPException(404, "Mod not found.")
        if row["status"] == "approved":
            return {"ok": "true", "status": "approved"}
        if row["status"] != "pending" or not source.is_file():
            raise HTTPException(409, "Mod is not pending or its ZIP is missing.")
        os.replace(source, target)
        db.execute("UPDATE mods SET status='approved', review_note='' WHERE id=?", (mod_id,))
    return {"ok": "true", "status": "approved"}


@app.delete("/api/admin/mods/{mod_id}")
def reject_mod(mod_id: str, x_admin_token: str | None = Header(default=None, alias="X-Admin-Token")) -> dict[str, str]:
    require_admin(x_admin_token)
    with connect() as db:
        row = db.execute("SELECT status FROM mods WHERE id=?", (mod_id,)).fetchone()
        if not row:
            raise HTTPException(404, "Mod not found.")
        (PENDING_DIR / f"{mod_id}.zip").unlink(missing_ok=True)
        (PUBLIC_DIR / f"{mod_id}.zip").unlink(missing_ok=True)
        for ext in (".png", ".jpg", ".webp"):
            (PROFILE_DIR / f"{mod_id}{ext}").unlink(missing_ok=True)
        db.execute("UPDATE mods SET status='rejected' WHERE id=?", (mod_id,))
    return {"ok": "true", "status": "rejected"}
