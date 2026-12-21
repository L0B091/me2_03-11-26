#!/usr/bin/env python3
"""ME2 Bridge: puente entre la app ME2 (celular, via Tailscale) y OpenCode + Ollama en la PC.

Solo biblioteca estandar de Python 3. Escucha en 0.0.0.0:8787 por defecto.

Endpoints (todos requieren  Authorization: Bearer <TOKEN>):
  GET  /health      -> {"ok": true, "host": ..., "repos_dir": ...}
  GET  /repos       -> {"ok": true, "repos": [...], "github_not_cloned": [...]}
  POST /chat        -> {"message": "...", "repo": "opcional", "session_id": "opcional"}
                       -> {"ok": true, "reply": ..., "repo": ..., "session_id": ..., "exit_code": ...}
  POST /jobs        -> inicia un trabajo asincrono y devuelve 202 {"ok": true, "job_id": ..., "status": "running", ...}
  GET  /jobs        -> lista los trabajos recientes
  GET  /jobs/<id>   -> estado y resultado del trabajo ("running" | "done" | "error")

Variables de entorno:
  ME2_BRIDGE_HOST       (default 0.0.0.0)
  ME2_BRIDGE_PORT       (default 8787)
  ME2_BRIDGE_TOKEN      token fijo (si no, se usa/crea ~/.config/me2-bridge/token)
  ME2_BRIDGE_TOKEN_FILE ruta alternativa del archivo de token
  ME2_REPOS_DIR         (default ~/proyectos)
  ME2_OPENCODE_BIN      (default ~/.opencode/bin/opencode, o "opencode" del PATH)
  ME2_OPENCODE_MODEL    (default ollama/qwen3-coder:30b)
  ME2_BRIDGE_TIMEOUT    segundos maximos por pedido (default 300)
  ME2_BRIDGE_AUTO       "1" (default) pasa --auto para que OpenCode pueda editar/correr sin pedir permiso;
                        "0" para que OpenCode rechace acciones que requieren permiso.
"""
from __future__ import annotations

import hmac
import json
import os
import re
import secrets
import shutil
import signal
import socket
import subprocess
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse

HOST = os.environ.get("ME2_BRIDGE_HOST", "0.0.0.0")
PORT = int(os.environ.get("ME2_BRIDGE_PORT", "8787"))
REPOS_DIR = Path(os.environ.get("ME2_REPOS_DIR", str(Path.home() / "proyectos"))).expanduser().resolve()
MODEL = os.environ.get("ME2_OPENCODE_MODEL", "ollama/qwen3-coder:30b")
TIMEOUT = int(os.environ.get("ME2_BRIDGE_TIMEOUT", "300"))
AUTO = os.environ.get("ME2_BRIDGE_AUTO", "1") == "1"
TOKEN_FILE = Path(os.environ.get("ME2_BRIDGE_TOKEN_FILE", str(Path.home() / ".config" / "me2-bridge" / "token"))).expanduser()
MAX_BODY = 256 * 1024
MAX_JOBS = 50
REPO_NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,99}$")
SESSION_RE = re.compile(r"^[A-Za-z0-9_-]{1,128}$")
JOB_ID_RE = re.compile(r"^[A-Za-z0-9_-]{6,64}$")
ANSI_RE = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]")

_locks_guard = threading.Lock()
_locks: dict[str, threading.Lock] = {}

_jobs_guard = threading.Lock()
_jobs: dict[str, dict] = {}
_job_order: list[str] = []


def opencode_bin() -> str:
    env = os.environ.get("ME2_OPENCODE_BIN")
    if env:
        return env
    local = Path.home() / ".opencode" / "bin" / "opencode"
    if local.is_file() and os.access(local, os.X_OK):
        return str(local)
    return shutil.which("opencode") or "opencode"


def load_token() -> str:
    env = os.environ.get("ME2_BRIDGE_TOKEN", "").strip()
    if env:
        return env
    if TOKEN_FILE.is_file():
        tok = TOKEN_FILE.read_text(encoding="utf-8").strip()
        if tok:
            return tok
    TOKEN_FILE.parent.mkdir(parents=True, exist_ok=True)
    tok = secrets.token_urlsafe(32)
    fd = os.open(TOKEN_FILE, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        f.write(tok + "\n")
    os.chmod(TOKEN_FILE, 0o600)
    return tok


TOKEN = load_token()


def dir_lock(key: str) -> threading.Lock:
    with _locks_guard:
        return _locks.setdefault(key, threading.Lock())


def is_git_dir(p: Path) -> bool:
    return (p / ".git").exists()


def list_repos() -> list[dict]:
    out = []
    if not REPOS_DIR.is_dir():
        return out
    for child in sorted(REPOS_DIR.iterdir(), key=lambda p: p.name.lower()):
        if child.name.startswith(".") or not child.is_dir() or child.is_symlink():
            continue
        if not is_git_dir(child):
            continue
        branch = None
        try:
            r = subprocess.run(["git", "-C", str(child), "rev-parse", "--abbrev-ref", "HEAD"],
                               capture_output=True, text=True, timeout=5)
            branch = r.stdout.strip() or None
        except Exception:
            pass
        out.append({"name": child.name, "branch": branch})
    return out


def gh_repos() -> list[str]:
    if not shutil.which("gh"):
        return []
    try:
        r = subprocess.run(["gh", "repo", "list", "--limit", "200", "--json", "name", "-q", ".[].name"],
                           capture_output=True, text=True, timeout=20)
        return [l.strip() for l in r.stdout.splitlines() if l.strip()] if r.returncode == 0 else []
    except Exception:
        return []


def resolve_repo(repo) -> tuple[Path, str | None]:
    """Devuelve (directorio de trabajo, nombre) o lanza ValueError. Solo hijos directos de REPOS_DIR."""
    if repo is None or (isinstance(repo, str) and repo.strip() == ""):
        REPOS_DIR.mkdir(parents=True, exist_ok=True)
        return REPOS_DIR, None
    if not isinstance(repo, str):
        raise ValueError("repo debe ser texto")
    name = repo.strip()
    if not REPO_NAME_RE.match(name) or name in (".", ".."):
        raise ValueError("nombre de repo invalido")
    target = REPOS_DIR / name
    if target.is_symlink():
        raise ValueError("repo invalido")
    resolved = target.resolve()
    if resolved.parent != REPOS_DIR or not resolved.is_dir():
        raise ValueError("repo no encontrado en " + str(REPOS_DIR))
    return resolved, name


def parse_events(stdout: str) -> tuple[str, str | None, list[str]]:
    texts: list[str] = []
    errors: list[str] = []
    session_id = None
    for line in stdout.splitlines():
        line = line.strip()
        if not line:
            continue
        try:
            ev = json.loads(line)
        except json.JSONDecodeError:
            texts.append(ANSI_RE.sub("", line))
            continue
        if not isinstance(ev, dict):
            continue
        session_id = ev.get("sessionID") or (ev.get("part") or {}).get("sessionID") or session_id
        t = ev.get("type")
        if t == "text":
            part = ev.get("part") or {}
            txt = part.get("text") if isinstance(part, dict) else None
            if txt:
                texts.append(txt)
        elif t == "error":
            err = ev.get("error")
            if isinstance(err, dict):
                msg = (err.get("data") or {}).get("message") if isinstance(err.get("data"), dict) else None
                errors.append(str(msg or err.get("name") or err))
            elif err:
                errors.append(str(err))
    return "\n\n".join(s.strip() for s in texts if s.strip()), session_id, errors


def run_opencode(message: str, workdir: Path, session_id: str | None) -> dict:
    cmd = [opencode_bin(), "run", "--format", "json", "-m", MODEL]
    if AUTO:
        cmd.append("--auto")
    if session_id:
        cmd += ["-s", session_id]
    cmd += ["--", message]
    env = dict(os.environ)
    env.pop("ME2_BRIDGE_TOKEN", None)
    lock = dir_lock(str(workdir))
    if not lock.acquire(timeout=TIMEOUT):
        return {"exit_code": -1, "reply": "", "session_id": session_id,
                "error": "hay otro pedido en curso en este repo; proba de nuevo en un rato", "stderr": ""}
    try:
        proc = subprocess.Popen(cmd, cwd=str(workdir), stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                stderr=subprocess.PIPE, text=True, env=env, start_new_session=True)
        try:
            out, err = proc.communicate(timeout=TIMEOUT)
            code = proc.returncode
        except subprocess.TimeoutExpired:
            try:
                os.killpg(proc.pid, signal.SIGTERM)
                out, err = proc.communicate(timeout=10)
            except Exception:
                try:
                    os.killpg(proc.pid, signal.SIGKILL)
                except Exception:
                    pass
                out, err = proc.communicate()
            reply, sid, _ = parse_events(out or "")
            return {"exit_code": -1, "reply": reply, "session_id": sid or session_id,
                    "error": f"OpenCode tardo mas de {TIMEOUT}s y se cancelo", "stderr": (err or "")[-2000:]}
    except FileNotFoundError:
        return {"exit_code": -1, "reply": "", "session_id": session_id,
                "error": "no se encontro el binario de OpenCode", "stderr": ""}
    finally:
        lock.release()
    reply, sid, errors = parse_events(out or "")
    stderr = ANSI_RE.sub("", err or "")
    result = {"exit_code": code, "reply": reply, "session_id": sid or session_id, "stderr": stderr[-2000:]}
    if code != 0 or errors:
        result["error"] = "; ".join(errors) or (stderr.strip()[-500:] or f"OpenCode termino con codigo {code}")
    return result


def serialize_job(job: dict, include_reply: bool = True) -> dict:
    end = job["finished_at"] if job["finished_at"] is not None else time.time()
    elapsed_s = round(max(0.0, end - job["created_at"]), 2)
    payload = {
        "job_id": job["job_id"],
        "status": job["status"],
        "repo": job["repo"],
        "session_id": job["session_id"],
        "exit_code": job["exit_code"],
        "created_at": job["created_at"],
        "finished_at": job["finished_at"],
        "elapsed_s": elapsed_s,
    }
    if include_reply:
        payload["reply"] = job["reply"]
        if job["error"]:
            payload["error"] = job["error"]
        if not job["reply"] and job["stderr"]:
            payload["stderr"] = job["stderr"]
    else:
        payload["preview"] = (job["message"][:100] + ("..." if len(job["message"]) > 100 else ""))
        if job["error"]:
            payload["error"] = job["error"]
    return payload


def start_job(message: str, workdir: Path, repo_name: str | None, session_id: str | None) -> dict:
    job_id = "job_" + secrets.token_hex(6)
    now = time.time()
    job = {
        "job_id": job_id,
        "status": "running",
        "repo": repo_name,
        "message": message,
        "reply": "",
        "session_id": session_id,
        "exit_code": None,
        "error": None,
        "stderr": "",
        "created_at": now,
        "finished_at": None,
    }
    with _jobs_guard:
        _jobs[job_id] = job
        _job_order.append(job_id)
        while len(_job_order) > MAX_JOBS:
            old_id = _job_order.pop(0)
            old_job = _jobs.get(old_id)
            if old_job and old_job["status"] != "running":
                _jobs.pop(old_id, None)

    def _worker():
        try:
            res = run_opencode(message, workdir, session_id)
            ok = res["exit_code"] == 0 and "error" not in res
            with _jobs_guard:
                job["reply"] = res.get("reply") or ""
                job["session_id"] = res.get("session_id") or session_id
                job["exit_code"] = res.get("exit_code")
                job["stderr"] = res.get("stderr") or ""
                job["error"] = None if ok else res.get("error", "error")
                job["status"] = "done" if ok else "error"
                job["finished_at"] = time.time()
        except Exception as exc:
            with _jobs_guard:
                job["error"] = str(exc)
                job["status"] = "error"
                job["exit_code"] = -1
                job["finished_at"] = time.time()

    t = threading.Thread(target=_worker, daemon=True)
    t.start()
    return serialize_job(job, include_reply=False)


class Handler(BaseHTTPRequestHandler):
    server_version = "ME2Bridge/1.1"

    def log_message(self, fmt, *args):  # nunca loguea headers (ni el token)
        sys.stderr.write("%s - %s\n" % (self.address_string(), fmt % args))

    def send_json(self, status: int, payload: dict):
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def authorized(self) -> bool:
        h = self.headers.get("Authorization", "")
        if not h.startswith("Bearer "):
            return False
        return hmac.compare_digest(h[7:].strip().encode(), TOKEN.encode())

    def parse_task_body(self) -> tuple[dict | None, tuple[int, dict] | None]:
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            length = 0
        if length <= 0 or length > MAX_BODY:
            return None, (400, {"ok": False, "error": "cuerpo vacio o demasiado grande"})
        try:
            data = json.loads(self.rfile.read(length).decode("utf-8"))
        except Exception:
            return None, (400, {"ok": False, "error": "JSON invalido"})
        if not isinstance(data, dict):
            return None, (400, {"ok": False, "error": "JSON invalido"})
        message = data.get("message")
        if not isinstance(message, str) or not message.strip():
            return None, (400, {"ok": False, "error": "falta 'message'"})
        session_id = data.get("session_id") or None
        if session_id is not None and (not isinstance(session_id, str) or not SESSION_RE.match(session_id)):
            return None, (400, {"ok": False, "error": "session_id invalido"})
        try:
            workdir, repo_name = resolve_repo(data.get("repo"))
        except ValueError as e:
            return None, (400, {"ok": False, "error": str(e)})
        return {"message": message.strip(), "workdir": workdir, "repo": repo_name, "session_id": session_id}, None

    def do_GET(self):
        path = urlparse(self.path).path.rstrip("/") or "/"
        if not self.authorized():
            return self.send_json(401, {"ok": False, "error": "no autorizado"})
        if path == "/health":
            return self.send_json(200, {"ok": True, "host": socket.gethostname(), "repos_dir": str(REPOS_DIR),
                                        "model": MODEL, "opencode": opencode_bin()})
        if path == "/repos":
            local = list_repos()
            names = {r["name"] for r in local}
            remote = [n for n in gh_repos() if n not in names]
            return self.send_json(200, {"ok": True, "repos_dir": str(REPOS_DIR), "repos": local,
                                        "github_not_cloned": remote})
        if path == "/jobs":
            with _jobs_guard:
                recent_ids = list(reversed(_job_order[-20:]))
                items = [serialize_job(_jobs[jid], include_reply=False) for jid in recent_ids if jid in _jobs]
            return self.send_json(200, {"ok": True, "jobs": items})
        if path.startswith("/jobs/"):
            job_id = path[len("/jobs/"):]
            if not JOB_ID_RE.match(job_id):
                return self.send_json(400, {"ok": False, "error": "job_id invalido"})
            with _jobs_guard:
                job = _jobs.get(job_id)
                data = serialize_job(job, include_reply=True) if job else None
            if not data:
                return self.send_json(404, {"ok": False, "error": "job no encontrado"})
            return self.send_json(200, {"ok": True, **data})
        return self.send_json(404, {"ok": False, "error": "no existe"})

    def do_POST(self):
        path = urlparse(self.path).path.rstrip("/") or "/"
        if not self.authorized():
            return self.send_json(401, {"ok": False, "error": "no autorizado"})
        if path not in ("/chat", "/jobs"):
            return self.send_json(404, {"ok": False, "error": "no existe"})
        parsed, err = self.parse_task_body()
        if err:
            return self.send_json(err[0], err[1])

        if path == "/jobs":
            job_info = start_job(parsed["message"], parsed["workdir"], parsed["repo"], parsed["session_id"])
            return self.send_json(202, {"ok": True, **job_info})

        res = run_opencode(parsed["message"], parsed["workdir"], parsed["session_id"])
        ok = res["exit_code"] == 0 and "error" not in res
        payload = {"ok": ok, "reply": res["reply"], "repo": parsed["repo"],
                   "session_id": res["session_id"], "exit_code": res["exit_code"]}
        if not ok:
            payload["error"] = res.get("error", "error")
            if not res["reply"] and res.get("stderr"):
                payload["stderr"] = res["stderr"]
        return self.send_json(200 if ok else 502, payload)


def main():
    httpd = ThreadingHTTPServer((HOST, PORT), Handler)
    httpd.daemon_threads = True
    print(f"ME2 Bridge escuchando en {HOST}:{PORT} | repos: {REPOS_DIR} | modelo: {MODEL} | opencode: {opencode_bin()}")
    print(f"Token en {TOKEN_FILE if not os.environ.get('ME2_BRIDGE_TOKEN') else 'ME2_BRIDGE_TOKEN (env)'}")
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        httpd.server_close()


if __name__ == "__main__":
    main()
