#!/usr/bin/env bash
# Instala el toolchain de Android (JDK 17 + Android SDK 34/35 + Android Studio) en Ubuntu
# y lo enlaza con me2-bridge para que ME2/OpenCode puedan compilar APKs.
set -euo pipefail

if [[ "${EUID:-$(id -u)}" -ne 0 ]]; then
  echo "Ejecutá este instalador con sudo: sudo bash scripts/install-android-toolchain.sh" >&2
  exit 1
fi

TARGET_USER="${SUDO_USER:-ema}"
if [[ "${TARGET_USER}" == "root" ]] || ! id "${TARGET_USER}" >/dev/null 2>&1; then
  TARGET_USER="ema"
fi
if ! id "${TARGET_USER}" >/dev/null 2>&1; then
  echo "No se encontró el usuario '${TARGET_USER}'." >&2
  exit 1
fi

TARGET_HOME="$(getent passwd "${TARGET_USER}" | cut -d: -f6)"
TARGET_GROUP="$(id -gn "${TARGET_USER}")"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SDK_ROOT="${TARGET_HOME}/Android/Sdk"
CMDLINE_DIR="${SDK_ROOT}/cmdline-tools"
SDKMANAGER="${CMDLINE_DIR}/latest/bin/sdkmanager"
CLT_URL="https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"

as_user() {
  su - "${TARGET_USER}" -c "$1"
}

echo "==> Usuario: ${TARGET_USER} (${TARGET_HOME})"
echo "==> Android SDK: ${SDK_ROOT}"

echo "==> Instalando JDK 17, unzip, wget y curl..."
export DEBIAN_FRONTEND=noninteractive
apt-get update -y
apt-get install -y openjdk-17-jdk unzip wget curl

install -d -m 0755 -o "${TARGET_USER}" -g "${TARGET_GROUP}" "${TARGET_HOME}/Android" "${SDK_ROOT}" "${CMDLINE_DIR}"

if [[ ! -x "${SDKMANAGER}" ]]; then
  echo "==> Descargando Android command-line tools..."
  TMP_DIR="$(mktemp -d)"
  trap 'rm -rf "${TMP_DIR}"' EXIT
  if ! curl -fsSL -o "${TMP_DIR}/cmdline-tools.zip" "${CLT_URL}"; then
    wget -q -O "${TMP_DIR}/cmdline-tools.zip" "${CLT_URL}"
  fi
  unzip -q "${TMP_DIR}/cmdline-tools.zip" -d "${TMP_DIR}/extract"
  rm -rf "${CMDLINE_DIR}/latest"
  mv "${TMP_DIR}/extract/cmdline-tools" "${CMDLINE_DIR}/latest"
  rm -rf "${TMP_DIR}"
  trap - EXIT
else
  echo "==> sdkmanager ya está instalado en ${SDKMANAGER}"
fi
chown -R "${TARGET_USER}:${TARGET_GROUP}" "${TARGET_HOME}/Android"

JAVA17_HOME="/usr/lib/jvm/java-17-openjdk-amd64"
for d in /usr/lib/jvm/java-17-openjdk-amd64 /usr/lib/jvm/java-17-openjdk-*; do
  if [[ -x "${d}/bin/java" ]]; then JAVA17_HOME="${d}"; break; fi
done

SDK_ENV="export JAVA_HOME='${JAVA17_HOME}'; export ANDROID_HOME='${SDK_ROOT}'; export ANDROID_SDK_ROOT='${SDK_ROOT}'; export PATH='${SDK_ROOT}/cmdline-tools/latest/bin:${SDK_ROOT}/platform-tools:${JAVA17_HOME}/bin:$PATH'"

echo "==> Aceptando licencias del Android SDK..."
as_user "${SDK_ENV}; yes | sdkmanager --sdk_root='${SDK_ROOT}' --licenses >/dev/null" || echo "AVISO: no se pudieron aceptar todas las licencias automáticamente."

echo "==> Instalando platform-tools, platforms 34/35 y build-tools 34/35..."
as_user "${SDK_ENV}; sdkmanager --sdk_root='${SDK_ROOT}' 'platform-tools' 'platforms;android-34' 'platforms;android-35' 'build-tools;34.0.0' 'build-tools;35.0.0'"
chown -R "${TARGET_USER}:${TARGET_GROUP}" "${TARGET_HOME}/Android"

STUDIO_STATUS="no instalado"
if command -v snap >/dev/null 2>&1; then
  if snap list android-studio >/dev/null 2>&1; then
    echo "==> Android Studio ya está instalado (snap)"
    STUDIO_STATUS="instalado (snap)"
  else
    echo "==> Instalando Android Studio (snap, classic)..."
    if snap install android-studio --classic; then
      STUDIO_STATUS="instalado (snap)"
    else
      echo "AVISO: no se pudo instalar Android Studio por snap. El SDK igual quedó instalado; podés instalarlo después con: sudo snap install android-studio --classic"
      STUDIO_STATUS="falló la instalación por snap"
    fi
  fi
else
  echo "AVISO: snap no está disponible; se omite Android Studio. El SDK de línea de comandos igual quedó instalado."
  STUDIO_STATUS="omitido (snap no disponible)"
fi

BASHRC="${TARGET_HOME}/.bashrc"
MARK_INI="# >>> me2-android-sdk >>>"
MARK_FIN="# <<< me2-android-sdk <<<"
touch "${BASHRC}"
if ! grep -qF "${MARK_INI}" "${BASHRC}"; then
  echo "==> Agregando ANDROID_HOME / JAVA_HOME / PATH a ${BASHRC}"
  cat >> "${BASHRC}" <<EOF

${MARK_INI}
export ANDROID_HOME="\$HOME/Android/Sdk"
export ANDROID_SDK_ROOT="\$HOME/Android/Sdk"
export JAVA_HOME="${JAVA17_HOME}"
export PATH="\$HOME/Android/Sdk/platform-tools:\$HOME/Android/Sdk/cmdline-tools/latest/bin:\$PATH"
${MARK_FIN}
EOF
else
  echo "==> ${BASHRC} ya tiene el bloque me2-android-sdk"
fi
chown "${TARGET_USER}:${TARGET_GROUP}" "${BASHRC}"

if [[ -f "${SCRIPT_DIR}/install-ubuntu-services.sh" ]]; then
  echo "==> Actualizando servicios me2-bridge y me2-backend con el entorno Android..."
  bash "${SCRIPT_DIR}/install-ubuntu-services.sh"
fi

echo ""
echo "===== Resumen Android ====="
"${JAVA17_HOME}/bin/java" -version 2>&1 || java -version 2>&1 || true
if [[ -x "${SDK_ROOT}/platform-tools/adb" ]]; then
  "${SDK_ROOT}/platform-tools/adb" --version || true
else
  echo "adb: no encontrado"
fi
echo "-- Paquetes SDK instalados --"
as_user "${SDK_ENV}; sdkmanager --sdk_root='${SDK_ROOT}' --list_installed" 2>/dev/null || ls -1 "${SDK_ROOT}" || true
echo "Android Studio: ${STUDIO_STATUS}"
echo "JAVA_HOME=${JAVA17_HOME}"
echo "ANDROID_HOME=${SDK_ROOT}"
echo "Listo: el toolchain Android quedó instalado y me2-bridge lo tiene en su entorno."
