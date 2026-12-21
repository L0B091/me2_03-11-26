#!/usr/bin/env bash
set -euo pipefail

if [[ "${EUID:-$(id -u)}" -ne 0 ]]; then
  echo "Ejecutá este instalador con sudo: sudo bash scripts/install-ubuntu-services.sh" >&2
  exit 1
fi

TARGET_USER="${SUDO_USER:-ema}"
if ! id "$TARGET_USER" >/dev/null 2>&1; then
  echo "No se encontró el usuario '$TARGET_USER'." >&2
  exit 1
fi

TARGET_HOME="$(getent passwd "$TARGET_USER" | cut -d: -f6)"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
BACKEND_DIR="$REPO_DIR/backend"
BRIDGE_SRC="$REPO_DIR/scripts/me2-bridge/server.py"
BRIDGE_DIR="$TARGET_HOME/me2-bridge"
BRIDGE_DST="$BRIDGE_DIR/server.py"
TOKEN_DIR="$TARGET_HOME/.config/me2-bridge"
TOKEN_FILE="$TOKEN_DIR/token"
OPENCODE_BIN_DIR="$TARGET_HOME/.opencode/bin"
ANDROID_SDK_DIR="$TARGET_HOME/Android/Sdk"

# JDK 17 (el que usan los proyectos Android de Emanuel). Se detecta dinámicamente;
# si todavía no está instalado, se deja la ruta estándar para cuando se instale.
detect_java17_home() {
  local d
  for d in /usr/lib/jvm/java-17-openjdk-amd64 /usr/lib/jvm/java-17-openjdk-*; do
    if [[ -x "$d/bin/java" ]]; then
      echo "$d"
      return 0
    fi
  done
  echo /usr/lib/jvm/java-17-openjdk-amd64
}
JAVA17_HOME="$(detect_java17_home)"
# Las rutas del SDK se agregan siempre: si ~/Android/Sdk todavía no existe, simplemente no se usan.
BRIDGE_PATH="${OPENCODE_BIN_DIR}:${ANDROID_SDK_DIR}/platform-tools:${ANDROID_SDK_DIR}/cmdline-tools/latest/bin:${JAVA17_HOME}/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

if [[ ! -f "$BRIDGE_SRC" ]]; then
  echo "No se encontró $BRIDGE_SRC" >&2
  exit 1
fi
if [[ ! -f "$BACKEND_DIR/server.js" ]]; then
  echo "No se encontró $BACKEND_DIR/server.js" >&2
  exit 1
fi

find_bin() {
  local name="$1"
  local found=""
  found="$(command -v "$name" 2>/dev/null || true)"
  if [[ -z "$found" ]]; then
    found="$(su - "$TARGET_USER" -c "command -v $name" 2>/dev/null || true)"
  fi
  echo "$found"
}

NODE_BIN="$(find_bin node)"
PYTHON_BIN="$(find_bin python3)"
NPM_BIN="$(find_bin npm)"

if [[ -z "$NODE_BIN" ]]; then
  echo "No se encontró node en el sistema. Instalá Node.js primero." >&2
  exit 1
fi
if [[ -z "$PYTHON_BIN" ]]; then
  echo "No se encontró python3 en el sistema." >&2
  exit 1
fi

echo "==> Usuario: $TARGET_USER ($TARGET_HOME)"
echo "==> Repo:    $REPO_DIR"
echo "==> Node:    $NODE_BIN"
echo "==> Python3: $PYTHON_BIN"
echo "==> Android: SDK ${ANDROID_SDK_DIR} | JAVA_HOME ${JAVA17_HOME}"

install -d -m 0755 -o "$TARGET_USER" -g "$TARGET_USER" "$BRIDGE_DIR"
install -m 0755 -o "$TARGET_USER" -g "$TARGET_USER" "$BRIDGE_SRC" "$BRIDGE_DST"

install -d -m 0700 -o "$TARGET_USER" -g "$TARGET_USER" "$TOKEN_DIR"
if [[ ! -s "$TOKEN_FILE" ]]; then
  echo "==> Generando token nuevo para me2-bridge en $TOKEN_FILE"
  "$PYTHON_BIN" -c 'import secrets; print(secrets.token_urlsafe(32))' > "$TOKEN_FILE"
  chown "$TARGET_USER:$TARGET_USER" "$TOKEN_FILE"
  chmod 0600 "$TOKEN_FILE"
else
  echo "==> Preservando token existente en $TOKEN_FILE"
fi

if [[ ! -d "$BACKEND_DIR/node_modules" && -n "$NPM_BIN" ]]; then
  echo "==> Instalando dependencias npm en $BACKEND_DIR..."
  su - "$TARGET_USER" -c "cd '$BACKEND_DIR' && '$NPM_BIN' ci || '$NPM_BIN' install"
fi

ENV_FILE="$BACKEND_DIR/.env"
ensure_env_var() {
  local key="$1"
  local val="$2"
  if ! grep -qE "^[[:space:]]*${key}=" "$ENV_FILE"; then
    printf '%s=%s\n' "$key" "$val" >> "$ENV_FILE"
  fi
}

if [[ ! -f "$ENV_FILE" ]]; then
  echo "==> Creando $ENV_FILE con configuración local de Ollama + me2-bridge"
  cat > "$ENV_FILE" <<'ENVEOF'
HOST=0.0.0.0
PORT=3000
NODE_ENV=development
DOLPHIN_URL=http://localhost:11434/v1
DOLPHIN_MODEL=qwen3-coder:30b
DOLPHIN_TIMEOUT_MS=180000
USE_PERSONALITY_PROMPT=true
ME2_ALLOW_ANONYMOUS=true
ME2_BRIDGE_ENABLED=true
ME2_BRIDGE_URL=http://127.0.0.1:8787
ENVEOF
else
  echo "==> Actualizando $ENV_FILE (solo claves faltantes)"
  ensure_env_var "HOST" "0.0.0.0"
  ensure_env_var "ME2_ALLOW_ANONYMOUS" "true"
  ensure_env_var "ME2_BRIDGE_ENABLED" "true"
  ensure_env_var "ME2_BRIDGE_URL" "http://127.0.0.1:8787"
fi
chown "$TARGET_USER:$TARGET_USER" "$ENV_FILE"
chmod 0600 "$ENV_FILE"

cat > /etc/systemd/system/me2-bridge.service <<EOF
[Unit]
Description=ME2 OpenCode Bridge (local PC)
After=network-online.target ollama.service
Wants=network-online.target ollama.service

[Service]
Type=simple
User=${TARGET_USER}
Group=${TARGET_USER}
WorkingDirectory=${BRIDGE_DIR}
Environment=HOME=${TARGET_HOME}
Environment=PATH=${BRIDGE_PATH}
Environment=ANDROID_HOME=${ANDROID_SDK_DIR}
Environment=ANDROID_SDK_ROOT=${ANDROID_SDK_DIR}
Environment=JAVA_HOME=${JAVA17_HOME}
Environment=ME2_REPOS_DIR=${TARGET_HOME}/proyectos
Environment=ME2_BRIDGE_HOST=0.0.0.0
Environment=ME2_BRIDGE_PORT=8787
Environment=ME2_BRIDGE_AUDIT_FILE=${TARGET_HOME}/.config/me2-bridge/audit.jsonl
ExecStart=${PYTHON_BIN} ${BRIDGE_DST}
Restart=always
RestartSec=5

[Install]
WantedBy=multi-user.target
EOF

cat > /etc/systemd/system/me2-backend.service <<EOF
[Unit]
Description=ME2 Backend (local Ollama + OpenCode Bridge)
After=network-online.target ollama.service me2-bridge.service
Wants=network-online.target ollama.service me2-bridge.service

[Service]
Type=simple
User=${TARGET_USER}
Group=${TARGET_USER}
WorkingDirectory=${BACKEND_DIR}
Environment=HOME=${TARGET_HOME}
Environment=PATH=$(dirname "${NODE_BIN}"):/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
ExecStart=${NODE_BIN} ${BACKEND_DIR}/server.js
Restart=always
RestartSec=5

[Install]
WantedBy=multi-user.target
EOF

echo "==> Deteniendo procesos manuales previos (si existen)..."
systemctl stop me2-backend.service me2-bridge.service 2>/dev/null || true
pkill -f "me2-bridge/server\.py" 2>/dev/null || true
pkill -f "me2_03-11-26/backend/(server|index)\.js" 2>/dev/null || true
sleep 1

echo "==> Habilitando e iniciando me2-bridge.service y me2-backend.service..."
systemctl daemon-reload
systemctl enable --now me2-bridge.service me2-backend.service
sleep 2

TOKEN_VAL="$(cat "$TOKEN_FILE")"
echo ""
echo "==> Verificando http://127.0.0.1:8787/health ..."
curl -fsS -H "Authorization: Bearer ${TOKEN_VAL}" http://127.0.0.1:8787/health
echo ""
echo "==> Verificando http://127.0.0.1:3000/health ..."
curl -fsS http://127.0.0.1:3000/health
echo ""
echo ""
echo "Listo: me2-bridge y me2-backend están activos y configurados para arrancar solos al encender la PC."
