#!/usr/bin/env bash
# Instala ComfyUI en ~/ComfyUI (usuario normal) con PyTorch CUDA 12.8 (RTX 5060, Blackwell sm_120)
# y deja un lanzador a demanda ~/ComfyUI/run-comfyui.sh. NO lo arranca al inicio del sistema,
# para que no compita por la VRAM con Ollama.
# Uso: bash scripts/install-comfyui.sh   (también funciona con sudo: trabaja como SUDO_USER/ema)
set -euo pipefail

if [[ "${EUID:-$(id -u)}" -eq 0 ]]; then
  TARGET_USER="${SUDO_USER:-ema}"
  [[ "${TARGET_USER}" == "root" ]] && TARGET_USER="ema"
else
  TARGET_USER="$(id -un)"
fi
if ! id "${TARGET_USER}" >/dev/null 2>&1; then
  echo "No se encontró el usuario '${TARGET_USER}'." >&2
  exit 1
fi
TARGET_HOME="$(getent passwd "${TARGET_USER}" | cut -d: -f6)"
TARGET_GROUP="$(id -gn "${TARGET_USER}")"
COMFY_DIR="${TARGET_HOME}/ComfyUI"
COMFY_REPO="https://github.com/comfyanonymous/ComfyUI.git"
TORCH_INDEX="https://download.pytorch.org/whl/cu128"

as_user() {
  if [[ "$(id -un)" == "${TARGET_USER}" ]]; then
    bash -c "$1"
  else
    su - "${TARGET_USER}" -c "$1"
  fi
}
as_root() {
  if [[ "${EUID:-$(id -u)}" -eq 0 ]]; then
    "$@"
  elif command -v sudo >/dev/null 2>&1; then
    sudo "$@"
  else
    echo "Falta sudo para instalar paquetes del sistema: $*" >&2
    return 1
  fi
}

echo "==> Usuario: ${TARGET_USER} (${TARGET_HOME})"
echo "==> ComfyUI: ${COMFY_DIR}"

NEED_PKGS=()
command -v git >/dev/null 2>&1 || NEED_PKGS+=(git)
python3 -m venv --help >/dev/null 2>&1 || NEED_PKGS+=(python3-venv)
if ! python3 -c 'import ensurepip' >/dev/null 2>&1; then
  PYV="$(python3 -c 'import sys; print(f"{sys.version_info[0]}.{sys.version_info[1]}")')"
  NEED_PKGS+=("python${PYV}-venv" python3-venv)
fi
if [[ "${#NEED_PKGS[@]}" -gt 0 ]]; then
  echo "==> Instalando paquetes del sistema: ${NEED_PKGS[*]}"
  export DEBIAN_FRONTEND=noninteractive
  as_root apt-get update -y
  as_root apt-get install -y "${NEED_PKGS[@]}"
else
  echo "==> git y python3-venv ya están instalados"
fi

if [[ -d "${COMFY_DIR}/.git" ]]; then
  echo "==> ComfyUI ya está clonado; actualizando con git pull (si falla, se sigue con la versión local)"
  as_user "git -C '${COMFY_DIR}' pull --ff-only" || echo "AVISO: no se pudo actualizar ComfyUI; se usa la versión local."
elif [[ -e "${COMFY_DIR}" ]]; then
  echo "${COMFY_DIR} existe pero no es un repo git de ComfyUI. Revisalo a mano antes de reinstalar." >&2
  exit 1
else
  echo "==> Clonando ComfyUI..."
  as_user "git clone '${COMFY_REPO}' '${COMFY_DIR}'"
fi

if [[ ! -x "${COMFY_DIR}/.venv/bin/python" ]]; then
  echo "==> Creando entorno virtual ${COMFY_DIR}/.venv"
  as_user "python3 -m venv '${COMFY_DIR}/.venv'"
else
  echo "==> El entorno virtual ya existe"
fi

echo "==> Instalando PyTorch (CUDA 12.8) para la RTX 5060..."
as_user "'${COMFY_DIR}/.venv/bin/python' -m pip install --upgrade pip"
as_user "'${COMFY_DIR}/.venv/bin/python' -m pip install torch torchvision torchaudio --index-url '${TORCH_INDEX}'"
echo "==> Instalando dependencias de ComfyUI..."
as_user "'${COMFY_DIR}/.venv/bin/python' -m pip install -r '${COMFY_DIR}/requirements.txt'"

echo "==> Creando lanzador ${COMFY_DIR}/run-comfyui.sh"
cat > "${COMFY_DIR}/run-comfyui.sh" <<'EOF'
#!/usr/bin/env bash
# Lanza ComfyUI a demanda en 0.0.0.0:8188 (accesible desde el celular por Tailscale
# en http://100.127.209.28:8188 y localmente en http://127.0.0.1:8188).
# Antes libera la VRAM de la RTX 5060 deteniendo los modelos cargados en Ollama.
set -uo pipefail
COMFY_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "${COMFY_DIR}"

if command -v ollama >/dev/null 2>&1; then
  echo "==> Liberando VRAM: deteniendo modelos cargados en Ollama..."
  ollama ps 2>/dev/null | awk 'NR>1 && NF {print $1}' | while read -r modelo; do
    [[ -n "${modelo}" ]] && ollama stop "${modelo}" >/dev/null 2>&1 || true
  done
fi

if curl -fsS -m 2 http://127.0.0.1:8188/system_stats >/dev/null 2>&1; then
  echo "ComfyUI ya está corriendo en http://127.0.0.1:8188"
  exit 0
fi

echo "==> Iniciando ComfyUI en http://0.0.0.0:8188 ..."
exec "${COMFY_DIR}/.venv/bin/python" main.py --listen 0.0.0.0 --port 8188 "$@"
EOF
chmod +x "${COMFY_DIR}/run-comfyui.sh"

if [[ "${EUID:-$(id -u)}" -eq 0 ]]; then
  chown -R "${TARGET_USER}:${TARGET_GROUP}" "${COMFY_DIR}"
fi

echo ""
echo "===== Resumen ComfyUI ====="
as_user "'${COMFY_DIR}/.venv/bin/python' -c 'import torch; print("torch", torch.__version__, "| CUDA disponible:", torch.cuda.is_available(), "|", torch.cuda.get_device_name(0) if torch.cuda.is_available() else "sin GPU")'" || echo "AVISO: no se pudo verificar PyTorch."
echo "Lanzador: ${COMFY_DIR}/run-comfyui.sh (a demanda; no arranca solo al encender la PC)"
echo "Desde el celular (Tailscale): http://100.127.209.28:8188"
echo "Listo."
