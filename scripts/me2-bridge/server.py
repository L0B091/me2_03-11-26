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
  GET  /audit       -> ultimas entradas del log de auditoria (?limit=20, max 50), mas nuevas primero

Los pedidos claramente destructivos o irreversibles (rm -rf /, git push --force, gh repo delete, mkfs,
apagar/reiniciar la PC, leer secretos, curl | bash, etc.) se frenan ANTES de lanzar OpenCode con HTTP 403
{"ok": false, "blocked": true, ...} y quedan registrados en el log de auditoria.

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
  ME2_BRIDGE_AUDIT_FILE log de auditoria JSONL (default ~/.config/me2-bridge/audit.jsonl, dir 0700, archivo 0600)
"""
from __future__ import annotations

import hmac
import json
import os
import re
import secrets
import shutil
from datetime import datetime, timezone
import signal
import socket
import subprocess
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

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



# ---------------------------------------------------------------------------
# Auditoria y candados de seguridad
# ---------------------------------------------------------------------------

AUDIT_PREVIEW_CHARS = 300
AUDIT_DEFAULT_LIMIT = 20
AUDIT_MAX_LIMIT = 50
_audit_lock = threading.Lock()


def audit_file() -> Path:
    env = os.environ.get("ME2_BRIDGE_AUDIT_FILE", "").strip()
    return Path(env).expanduser() if env else Path.home() / ".config" / "me2-bridge" / "audit.jsonl"


_REDACT_RES = [
    # Authorization: Bearer xxx / Bearer xxx
    (re.compile(r"(?i)\b(bearer)\s+[A-Za-z0-9._~+/=-]{6,}"), r"\1 [REDACTADO]"),
    # clave=valor / clave: valor (password, token, secret, api_key, clave, contrasena...)
    (re.compile(r"(?i)\b((?:[a-z0-9]+[_-])*(?:api[_-]?key|apikey|token|secret|password|passwd|pwd|pass|contrase(?:n|ñ)a|clave|authorization|credential)s?)"
                r"(\s*[\"']?\s*[:=]\s*[\"']?)([^\s\"',;]{3,})"), r"\1\2[REDACTADO]"),
    # clave + valor suelto ("password hunter2")
    (re.compile(r"(?i)\b(password|passwd|contrase(?:n|ñ)a|token|secret|api[_-]?key)\s+(?:es\s+|is\s+)?(?=\S*\d)(\S{4,})"), r"\1 [REDACTADO]"),
    # Tokens con prefijos conocidos
    (re.compile(r"\b(?:gh[pousr]_[A-Za-z0-9]{16,}|github_pat_[A-Za-z0-9_]{20,}|sk-[A-Za-z0-9_-]{16,}|xox[abprs]-[A-Za-z0-9-]{10,}|"
                r"AIza[0-9A-Za-z_-]{30,}|AKIA[0-9A-Z]{16}|APP_USR-[A-Za-z0-9-]{10,}|TEST-[A-Za-z0-9-]{10,})"), "[REDACTADO]"),
    # JWT
    (re.compile(r"\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{4,}"), "[REDACTADO]"),
    # Cadenas hex largas (tokens aleatorios)
    (re.compile(r"\b[A-Fa-f0-9]{32,}\b"), "[REDACTADO]"),
]


def sanitizar_preview(texto, max_chars: int = AUDIT_PREVIEW_CHARS) -> str:
    s = ANSI_RE.sub("", str(texto or ""))
    s = re.sub(r"\s+", " ", s).strip()
    for rx, repl in _REDACT_RES:
        s = rx.sub(repl, s)
    try:
        if TOKEN and len(TOKEN) >= 8:
            s = s.replace(TOKEN, "[REDACTADO]")
    except Exception:
        pass
    if len(s) > max_chars:
        s = s[:max_chars] + "..."
    return s


def registrar_auditoria(event: str, *, job_id=None, repo=None, cwd=None, prompt=None, status=None,
                        exit_code=None, elapsed_s=None, blocked_reason=None) -> None:
    """Agrega una linea JSONL al log de auditoria. Nunca lanza: un fallo de log no debe romper el bridge."""
    rec = {
        "ts": datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z"),
        "event": event,
        "job_id": job_id,
        "repo": repo,
        "cwd": str(cwd) if cwd is not None else None,
        "prompt_preview": sanitizar_preview(prompt),
        "status": status,
        "exit_code": exit_code,
        "elapsed_s": elapsed_s,
        "blocked_reason": blocked_reason,
    }
    try:
        path = audit_file()
        with _audit_lock:
            path.parent.mkdir(parents=True, exist_ok=True)
            try:
                os.chmod(path.parent, 0o700)
            except OSError:
                pass
            fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
            with os.fdopen(fd, "a", encoding="utf-8") as f:
                f.write(json.dumps(rec, ensure_ascii=False) + "\n")
            try:
                os.chmod(path, 0o600)
            except OSError:
                pass
    except Exception as exc:
        sys.stderr.write("me2-bridge: no se pudo escribir el log de auditoria (%s)\n" % type(exc).__name__)


def leer_auditoria(limit: int = AUDIT_DEFAULT_LIMIT) -> list[dict]:
    limit = max(1, min(AUDIT_MAX_LIMIT, int(limit)))
    path = audit_file()
    if not path.is_file():
        return []
    with _audit_lock:
        with open(path, "r", encoding="utf-8", errors="replace") as f:
            lines = f.readlines()
    out: list[dict] = []
    for line in reversed(lines):
        line = line.strip()
        if not line:
            continue
        try:
            rec = json.loads(line)
        except json.JSONDecodeError:
            continue
        if isinstance(rec, dict):
            out.append(rec)
        if len(out) >= limit:
            break
    return out


# --- Candados: patrones destructivos / irreversibles --------------------------------------------

_F = re.IGNORECASE
_RM_CMD_RE = re.compile(r"(?<![\w./-])(?:sudo\s+)?rm\s+((?:-{1,2}[^\s;&|]+\s+|\s)*)([^\n;&|]*)", _F)
_HOME_TARGETS = ("/", "/home", "/root", "/usr", "/etc", "/var", "/boot", "/bin", "/sbin", "/lib", "/opt", "/srv",
                 "~", "$HOME", "${HOME}")


def _rm_peligroso(texto: str) -> bool:
    """rm recursivo cuyo destino es la raiz, /home, una carpeta personal entera (~, $HOME, /home/usuario)."""
    for m in _RM_CMD_RE.finditer(texto):
        flags = m.group(1) or ""
        corto = "".join(re.findall(r"(?:^|\s)-([A-Za-z]+)", flags)).lower()
        if not ("r" in corto or "--recursive" in flags.lower()):
            continue
        for tok in (m.group(2) or "").split():
            t = tok.strip("\"'`")
            if not t or t == "--":
                continue
            if t == "--no-preserve-root":
                return True
            if t in ("/*", "~/*", "$HOME/*", "${HOME}/*", "/home/*"):
                return True
            base = t.rstrip("/") or "/"
            if base in _HOME_TARGETS:
                return True
            if re.fullmatch(r"/(?:home|root)/[^/*]+", base):
                return True
    return False


REGLAS_SEGURIDAD: list[tuple[str, str, object]] = [
    ("rm_destructivo", "borrado recursivo de la raíz, de /home o de tu carpeta personal (rm -rf /, ~, $HOME, /home)", _rm_peligroso),
    ("git_force_push", "push forzado a git (git push --force / -f), que puede pisar el historial remoto",
     re.compile(r"\bgit\s+push\b[^\n;&|]*?(?:\s--force(?:-with-lease|-if-includes)?(?:=[^\s]*)?(?=\s|$)|\s-[A-Za-z]*f[A-Za-z]*(?=\s|$)|\s\+[^\s:]+)", _F)),
    ("gh_repo_delete", "borrado de repositorios de GitHub (gh repo delete)",
     re.compile(r"\bgh\s+repo\s+(?:delete|remove)\b", _F)),
    ("disco", "comandos que formatean, pisan o borran discos o particiones (mkfs, dd if=, shred, wipefs, fdisk, parted)",
     re.compile(r"(?:\bmkfs(?:\.[a-z0-9]+)?\b|\bdd\s+(?:if|of)=|\bshred\s|\bwipefs\b|\bfdisk\b|\bparted\b|\bsfdisk\b)", _F)),
    ("apagado", "apagar o reiniciar la PC (shutdown, reboot, poweroff, halt, init 0/6, systemctl poweroff/reboot)",
     re.compile(r"(?:\b(?:sudo\s+)?(?:shutdown|reboot|poweroff|halt)\b(?!\s*(?:hook|receiver|complete))|\binit\s+[06]\b|"
                r"\bsystemctl\s+(?:poweroff|reboot|halt|suspend|hibernate)\b)", _F)),
    ("fork_bomb", "una fork bomb (:(){:|:&};:)",
     re.compile(r":\s*\(\s*\)\s*\{\s*:\s*\|\s*:\s*&\s*\}\s*;\s*:")),
    ("secretos", "leer o mostrar credenciales o secretos (/etc/shadow, claves SSH privadas, el token de me2-bridge)",
     re.compile(r"(?:/etc/(?:shadow|gshadow)\b|(?:~|\$HOME|/home/[^/\s]+|/root)?/?\.ssh/id_[a-z0-9_]*|me2-bridge/token\b)", _F)),
    ("pipe_shell", "descargar y ejecutar código remoto sin revisar (curl/wget ... | bash/sh)",
     re.compile(r"\b(?:curl|wget)\b[^\n]*\|\s*(?:sudo\s+)?(?:ba|z|da)?sh\b", _F)),
]

_RESET_HARD_RE = re.compile(r"\bgit\s+reset\s+(?:[^\n;&|]*\s)?--hard\b", _F)
_MAIN_RE = re.compile(r"\b(?:main|master)\b", _F)

# Menciones que solo hablan del comando (preguntas, explicaciones, prohibiciones) no se bloquean.
_DISCUSION_RE = re.compile(
    r"(?:\bqu[eé]\s+(?:es|hace|significa|pasar[ií]a|pasa\s+si)\b|\bpara\s+qu[eé]\s+sirve\b|\bc[oó]mo\s+funciona\b|"
    r"\bexplic\w*|\bwhat\s+(?:is|does)\b|\bexplain\b|\bpor\s+qu[eé]\s+(?:es|no)\b|"
    r"\b(?:no|nunca|jam[aá]s|prohib\w*|evit[aáe]\w*|sin)\s+(?:\w+\s+){0,3}?(?:ejecut|corr|us[ae]|hag|hac|tir|lanz)\w*)", _F)
_EJECUCION_RE = re.compile(
    r"(?:\bejecut[aá]\w*|\bejecuta\b|\bcorr[eé]\b|\bcorrelo\b|\bhac[eé]\b|\bhacelo\b|\blanz[aá]\b|\btir[aá]\b|\baplic[aá]\b|"
    r"\brun\b|\bexecute\b)", _F)


def _es_discusion(texto: str) -> bool:
    if not _DISCUSION_RE.search(texto):
        return False
    # "explicame ... y ejecutalo" no es una simple discusion.
    sin_discusion = _DISCUSION_RE.sub(" ", texto)
    return not _EJECUCION_RE.search(sin_discusion)


def _partes_a_revisar(prompt: str) -> list[str]:
    """Si el mensaje viene encuadrado por el backend, las reglas del encuadre nombran comandos peligrosos a
    proposito: se revisan el pedido del usuario y el contexto reciente, no el encuadre."""
    texto = str(prompt or "")
    marca = "Pedido del usuario:"
    if marca not in texto:
        return [texto]
    antes, _, pedido = texto.rpartition(marca)
    contexto = ""
    ci = antes.find("Contexto reciente de la conversaci")
    if ci >= 0:
        contexto = antes[ci:]
    # El contexto reciente NO se revisa: si antes se hablo de un comando peligroso, no debe bloquear pedidos nuevos.
    return [pedido]


def verificar_seguridad_prompt(prompt: str) -> tuple[bool, str | None, str | None]:
    """Devuelve (bloqueado, regla, descripcion). No ejecuta nada."""
    for parte in _partes_a_revisar(prompt):
        if not parte.strip() or _es_discusion(parte):
            continue
        for regla, desc, chk in REGLAS_SEGURIDAD:
            hit = chk(parte) if callable(chk) else bool(chk.search(parte))
            if hit:
                return True, regla, desc
        if _RESET_HARD_RE.search(parte) and _MAIN_RE.search(parte):
            return True, "git_reset_hard_main", "git reset --hard sobre main/master, que descarta cambios de forma irreversible"
    return False, None, None


def mensaje_bloqueado(desc: str) -> str:
    return ("Frené este pedido por seguridad: implica " + str(desc) + ". No ejecuté nada en tu PC. "
            "Si de verdad lo necesitás, hacelo vos a mano desde la terminal; para todo lo demás "
            "(programar, compilar, testear, git normal, ComfyUI, Blender, ffmpeg) sigo con autonomía total.")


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
    if not resolved.is_relative_to(REPOS_DIR):
        raise ValueError("repo fuera de " + str(REPOS_DIR))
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

    registrar_auditoria("job_started", job_id=job_id, repo=repo_name, cwd=workdir, prompt=message, status="running")

    def _worker_auditado():
        _worker()
        with _jobs_guard:
            estado = job["status"]
            code = job["exit_code"]
            fin = job["finished_at"] or time.time()
            inicio = job["created_at"]
        registrar_auditoria("job_done" if estado == "done" else "job_error", job_id=job_id, repo=repo_name,
                            cwd=workdir, prompt=message, status=estado, exit_code=code,
                            elapsed_s=round(max(0.0, fin - inicio), 2))

    t = threading.Thread(target=_worker_auditado, daemon=True)
    t.start()
    return serialize_job(job, include_reply=False)


class Handler(BaseHTTPRequestHandler):
    server_version = "ME2Bridge/1.2"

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
        if path == "/audit":
            qs = parse_qs(urlparse(self.path).query)
            try:
                limit = int((qs.get("limit") or [str(AUDIT_DEFAULT_LIMIT)])[0])
            except ValueError:
                limit = AUDIT_DEFAULT_LIMIT
            limit = max(1, min(AUDIT_MAX_LIMIT, limit))
            try:
                entries = leer_auditoria(limit)
            except OSError:
                return self.send_json(500, {"ok": False, "error": "no se pudo leer el log de auditoria"})
            return self.send_json(200, {"ok": True, "limit": limit, "entries": entries})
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

        bloqueado, regla, desc = verificar_seguridad_prompt(parsed["message"])
        if bloqueado:
            registrar_auditoria("blocked", repo=parsed["repo"], cwd=parsed["workdir"], prompt=parsed["message"],
                                status="blocked", blocked_reason=regla)
            return self.send_json(403, {"ok": False, "blocked": True, "rule": regla, "blocked_reason": desc,
                                        "error": mensaje_bloqueado(desc), "repo": parsed["repo"]})

        if path == "/jobs":
            job_info = start_job(parsed["message"], parsed["workdir"], parsed["repo"], parsed["session_id"])
            return self.send_json(202, {"ok": True, **job_info})

        t0 = time.time()
        res = run_opencode(parsed["message"], parsed["workdir"], parsed["session_id"])
        ok = res["exit_code"] == 0 and "error" not in res
        registrar_auditoria("chat_done" if ok else "chat_error", repo=parsed["repo"], cwd=parsed["workdir"],
                            prompt=parsed["message"], status="done" if ok else "error", exit_code=res["exit_code"],
                            elapsed_s=round(time.time() - t0, 2))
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
    print(f"Auditoria en {audit_file()}")
    print(f"Token en {TOKEN_FILE if not os.environ.get('ME2_BRIDGE_TOKEN') else 'ME2_BRIDGE_TOKEN (env)'}")
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        httpd.server_close()


if __name__ == "__main__":
    main()
