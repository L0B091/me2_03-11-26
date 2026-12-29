// herramientas/opencodeBridge.js
// Capa agéntica local: conecta el backend de ME2 con me2-bridge (OpenCode + Ollama en la PC)
// sin dependencias externas (usa fetch nativo de Node).

import fs from "node:fs";
import os from "node:os";
import path from "node:path";

const DEFAULT_BRIDGE_URL = "http://127.0.0.1:8787";
const DEFAULT_WAIT_MS = 25000;
const POLL_INTERVAL_MS = 1000;
const REPOS_CACHE_TTL_MS = 30000;
const MAX_REPLY_CONTEXT_CHARS = 3500;

const estadoUsuarios = new Map();
let cacheRepos = { expira: 0, lista: [], url: null };

function bridgeUrl() {
  return String(process.env.ME2_BRIDGE_URL || DEFAULT_BRIDGE_URL).trim().replace(/\/+$/, "");
}

function tokenFilePath() {
  const custom = String(process.env.ME2_BRIDGE_TOKEN_FILE || "").trim();
  if (custom) return custom.startsWith("~/") ? path.join(os.homedir(), custom.slice(2)) : custom;
  return path.join(os.homedir(), ".config", "me2-bridge", "token");
}

export function leerToken() {
  const envTok = String(process.env.ME2_BRIDGE_TOKEN || "").trim();
  if (envTok) return envTok;
  try {
    const file = tokenFilePath();
    if (fs.existsSync(file)) {
      const tok = fs.readFileSync(file, "utf8").trim();
      if (tok) return tok;
    }
  } catch {
    // sin permiso o archivo inexistente
  }
  return null;
}

export function estaHabilitado() {
  const flag = String(process.env.ME2_BRIDGE_ENABLED ?? "").trim().toLowerCase();
  if (["false", "0", "off", "no"].includes(flag)) return false;
  const token = leerToken();
  if (["true", "1", "on", "yes"].includes(flag)) return Boolean(token);
  return Boolean(token);
}

export function obtenerDiagnostico() {
  const token = leerToken();
  const flag = String(process.env.ME2_BRIDGE_ENABLED ?? "").trim().toLowerCase();
  const disabled = ["false", "0", "off", "no"].includes(flag);
  return {
    enabled: !disabled && Boolean(token),
    configured: Boolean(token),
    url: bridgeUrl()
  };
}

async function bridgeFetch(ruta, { method = "GET", body = null, timeoutMs = 10000 } = {}) {
  const token = leerToken();
  if (!token) return { ok: false, status: 0, error: "token de me2-bridge no configurado" };
  const headers = { Authorization: "Bearer " + token, Accept: "application/json" };
  const opts = { method, headers, signal: AbortSignal.timeout(timeoutMs) };
  if (body != null) {
    headers["Content-Type"] = "application/json";
    opts.body = JSON.stringify(body);
  }
  try {
    const res = await fetch(bridgeUrl() + ruta, opts);
    const text = await res.text();
    let data = null;
    try { data = text ? JSON.parse(text) : null; } catch { data = null; }
    return {
      ok: res.ok && Boolean(data?.ok !== false),
      status: res.status,
      data,
      error: data?.error || (!res.ok ? "HTTP " + res.status : null)
    };
  } catch (error) {
    return { ok: false, status: 0, error: error?.message || "no se pudo conectar con me2-bridge" };
  }
}

export async function verificarSalud(timeoutMs = 1500) {
  if (!estaHabilitado()) {
    return { ok: false, status: "off", url: bridgeUrl() };
  }
  const res = await bridgeFetch("/health", { timeoutMs });
  if (!res.ok) {
    return { ok: false, status: "unreachable", url: bridgeUrl(), error: res.error };
  }
  return {
    ok: true,
    status: "ok",
    url: bridgeUrl(),
    host: res.data?.host || null,
    model: res.data?.model || null
  };
}

export async function listarRepos({ forzar = false } = {}) {
  const url = bridgeUrl();
  if (!forzar && cacheRepos.url === url && Date.now() < cacheRepos.expira) {
    return { ok: true, repos: cacheRepos.lista, githubNotCloned: [] };
  }
  const res = await bridgeFetch("/repos", { timeoutMs: 8000 });
  if (!res.ok) return { ok: false, repos: [], githubNotCloned: [], error: res.error };
  const repos = Array.isArray(res.data?.repos) ? res.data.repos : [];
  const githubNotCloned = Array.isArray(res.data?.github_not_cloned) ? res.data.github_not_cloned : [];
  cacheRepos = { expira: Date.now() + REPOS_CACHE_TTL_MS, lista: repos, url };
  return { ok: true, repos, githubNotCloned };
}

function obtenerEstadoUsuario(userId) {
  const key = String(userId || "anonimo");
  let st = estadoUsuarios.get(key);
  if (!st) {
    st = { lastJobId: null, lastRepo: null, sessionsByRepo: {}, lastJobPending: false, resultadoSinEntregar: null };
    estadoUsuarios.set(key, st);
  }
  return st;
}

export function limpiarEstadoTests() {
  estadoUsuarios.clear();
  cacheRepos = { expira: 0, lista: [], url: null };
}

const RE_CMD_REPOS = /^\/repos(?:\s|$)/i;
const RE_CMD_ESTADO = /^\/(estado|status|trabajo)(?:\s+([A-Za-z0-9_-]{6,64}))?\s*$/i;
// Auditoría: /auditoria y frases naturales para ver qué hizo OpenCode en la PC.
const RE_CMD_AUDITORIA = /^\/(?:auditoria|auditoría|audit)(?:\s|$)/i;
const RE_PREGUNTA_AUDITORIA = /\b(?:log\s+de\s+auditor[ií]a|auditor[ií]a|qu[eé]\s+comandos\s+(?:corri[oó]|ejecut[oó]|us[oó])|mostr[aá](?:me)?\s+(?:la\s+|el\s+log\s+de\s+)?auditor[ií]a)(?![\p{L}\p{N}_])/iu;
const AUDIT_LIMIT = 15;
const RE_CMD_DEV = /^\/(dev|code|opencode|pc|github|gh)\s+([\s\S]+)$/i;
const RE_CMD_GITHUB = /^\/(github|gh)\s*$/i;

const RE_PREGUNTA_REPOS = /\b(qu[eé]\s+repos|mis\s+repos|lista(?:me)?\s+(?:los\s+)?repos|repositorios?\s+(?:en\s+(?:mi\s+)?pc|locales|en\s+proyectos))\b/i;
// Preguntas de estado y repreguntas naturales ("QUE HICISTE?", "terminaste?", "ya está?", "y?").
// Solo se usan cuando hay un trabajo reciente (tieneJobReciente), así no desvían la charla normal.
const RE_PREGUNTA_ESTADO_JOB = new RegExp([
  "\\b(?:c[oó]mo\\s+va\\s+(?:el\\s+trabajo|la\\s+tarea|el\\s+job|opencode)|estado\\s+del\\s+(?:trabajo|job)|termin[oó]\\s+(?:el\\s+trabajo|la\\s+tarea|opencode))(?![\p{L}\p{N}_])",
  "\\bqu[eé]\\s+(?:hiciste|pas[oó]|encontraste|hizo|dijo|sali[oó]|hay|onda)(?![\p{L}\p{N}_])",
  "\\b(?:ya\\s+)?(?:terminaste|termin[oó]|est[aá]|listo|qued[oó]|pudiste|lo\\s+hiciste)(?![\\p{L}\\p{N}_])",
  "\\bc[oó]mo\\s+(?:va|qued[oó]|sali[oó]|fue|te\\s+fue|ven[ií]s)(?![\p{L}\p{N}_])",
  "\\b(?:avanz[oó]|segu[ií]s|novedades|resultado)(?![\p{L}\p{N}_])",
  // "y?" / "y" solos: anclado para no capturar cualquier frase con la palabra "y".
  "^\\s*[¿¡]?\\s*y\\s*[?!.…]*\\s*$"
].join("|"), "iu");
const GUARD_TIMEOUT_MS = 3000;
const HISTORIAL_TURNOS = 6;
const HISTORIAL_MAX_CHARS = 300;
const RE_ACCION_DEV = /\b(revis[aá]|edit[aá]|arregl[aá]|fix(?:e[aá])?|agreg[aá]|cre[aá]|compil[aá]|build|tests?|git\s+(?:status|pull|push|diff|log|commit|branch)|commit|push|pull|refactor(?:iz[aá])?|debug(?:ge[aá])?|corr[eé]|ejecut[aá]|analiz[aá]|inspeccion[aá]|implement[aá]|modific[aá]|busc[aá]\s+en\s+el\s+c[oó]digo|abr[ií]\s+el\s+repo)\b/i;
const RE_OBJETO_PC = /\b(en\s+mi\s+pc|con\s+opencode|en\s+~\/proyectos|en\s+proyectos|git\s+(?:status|pull|push|diff|commit)|corr[eé]\s+los\s+tests|hac[eé]\s+un\s+commit|repo(?:sitorio)?)\b/i;

// Lenguaje natural sin /dev: GitHub, la PC y tareas de programación.
const RE_GITHUB = /\b(github|gh\s+(?:repo|pr|issue|run|auth|api|release|workflow|browse)|pull\s+requests?|prs?)\b/i;
const RE_PC_TECNICO = /\b(mi\s+pc|la\s+pc|tu\s+pc|mi\s+compu(?:tadora)?|la\s+compu(?:tadora)?|ubuntu|systemd|ollama|tailscale|opencode|terminal|~\/proyectos|disco|espacio\s+en\s+disco|computadora|ordenador|escritorio|descargas|documentos|comfyui|comfy|blender|ffmpeg|gmail|mails?|correos?|servicios?\s+(?:de\s+la\s+pc|del\s+sistema|systemd))\b/i;
const RE_CODIGO = /\b(android[a-z]*|apks?|gradlew?|build\.gradle(?:\.kts)?|adb|sdk|sdks|emulador(?:es)?|kotlin|jdk|java|manifest|c[oó]digo|program(?:ar|aci[oó]n|á)|scripts?|compil(?:ar|á|alo)|tests?|bugs?|debug|refactor\w*|backend|frontend|apk|gradle|npm|node|python|kotlin|programa|instalar|render|3d|commits?|branch(?:es)?|ramas?|push|pull|carpetas?|archivos?|comandos?|servidor|repo(?:sitorio)?s?)\b/i;
const RE_PEDIDO_TECNICO = /(\?|¿|(?<![\p{L}\p{N}_])(revis[\wáéíóúñü]*|edit[\wáéíóúñü]*|arregl[\wáéíóúñü]*|fix[\wáéíóúñü]*|agreg[\wáéíóúñü]*|cre[aá][\wáéíóúñü]*|compil[\wáéíóúñü]*|corr[eé][\wáéíóúñü]*|ejecut[\wáéíóúñü]*|analiz[\wáéíóúñü]*|inspeccion[\wáéíóúñü]*|implement[\wáéíóúñü]*|modific[\wáéíóúñü]*|mostr[aá][\wáéíóúñü]*|mostrame|list[aá][\wáéíóúñü]*|listame|decime|dec[ií]|fijate|mir[aá]|abr[ií]|busc[\wáéíóúñü]*|hac[eé][\wáéíóúñü]*|pod[eé]s|puedes|qu[eé]|cu[aá]les?|cu[aá]ntos?|c[oó]mo|hay|ten[eé]s|tengo|acced[eé][\wáéíóúñü]*|conect[\wáéíóúñü]*|enlaz[\wáéíóúñü]*|estado|gener[aá][\wáéíóúñü]*|convert[\wáéíóúñü]*|renderiz[\wáéíóúñü]*|abr[ií]me|mand[aá][\wáéíóúñü]*|reinici[\wáéíóúñü]*|instal[\wáéíóúñü]*|borr[\wáéíóúñü]*|actualiz[\wáéíóúñü]*|sub[ií]|baj[aá])(?![\p{L}\p{N}_]))/iu;
const RE_EXPLICAR = /(?<![\p{L}\p{N}_])(?:habl[aá](?:me|nos)?|expl[ií]c[aá](?:me|nos)?|cont[aá](?:me|nos)?|describ[ií](?:me)?|resum[ií](?:me)?|detall[aá](?:me)?|le[eé](?:me|lo|la)?|sobre\s+el\s+archivo)(?![\p{L}\p{N}_])/iu;
const RE_OBJETO_CODIGO = /(?<![\p{L}\p{N}_])(?:archivos?|carpetas?|repo(?:sitorio)?s?|c[oó]digo|scripts?|backend|frontend|[\w/-]+\.(?:js|mjs|kt|kts|java|py|sh|json|xml|md|ya?ml))(?![\p{L}\p{N}_])/iu;
// Charla personal que menciona tecnología de pasada: se queda en la conversación normal.
const RE_CHARLA_PERSONAL = /\b(me\s+(?:gusta|gustan|encanta|encantan|aburre|aburren|cansa|frustra)|odio|amo|extraño|estoy\s+(?:cansad[oa]|triste|content[oa]|feliz|estresad[oa])|qu[eé]\s+opin[aá]s|opin[aá]s|mi\s+(?:novia|esposa|mujer|familia|hijo|hija|mam[aá]|pap[aá])|soñ[eé]|dorm[ií]|pel[ií]cula|m[uú]sica)\b/i;

function extraerRepoExplicito(texto, nombresRepos = []) {
  const mBracket = texto.match(/^\[([A-Za-z0-9][A-Za-z0-9._-]{0,99})\]\s+([\s\S]+)$/);
  if (mBracket) return { repo: mBracket[1], prompt: mBracket[2].trim() };

  const mPrefix = texto.match(/^repo:([A-Za-z0-9][A-Za-z0-9._-]{0,99})\s+([\s\S]+)$/i);
  if (mPrefix) return { repo: mPrefix[1], prompt: mPrefix[2].trim() };

  const lower = texto.toLowerCase();
  for (const name of nombresRepos) {
    if (!name) continue;
    const escaped = name.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
    if (new RegExp("(^|[^a-z0-9_-])" + escaped.toLowerCase() + "([^a-z0-9_-]|$)", "i").test(lower)) {
      return { repo: name, prompt: texto.trim() };
    }
  }
  return { repo: null, prompt: texto.trim() };
}

export function detectarSolicitudCodigo(mensaje, { repos = [], tieneJobReciente = false } = {}) {
  const texto = String(mensaje || "").trim();
  if (!texto) return null;
  const nombresRepos = repos.map(r => (typeof r === "string" ? r : r?.name)).filter(Boolean);

  if (RE_CMD_REPOS.test(texto) || RE_CMD_GITHUB.test(texto) || RE_PREGUNTA_REPOS.test(texto)) {
    return { tipo: "listar_repos" };
  }

  if (RE_CMD_AUDITORIA.test(texto) || RE_PREGUNTA_AUDITORIA.test(texto)) {
    return { tipo: "auditoria" };
  }

  const mEstado = texto.match(RE_CMD_ESTADO);
  if (mEstado) {
    return { tipo: "estado_job", jobId: mEstado[2] || null };
  }

  if (tieneJobReciente && RE_PREGUNTA_ESTADO_JOB.test(texto)) {
    return { tipo: "estado_job", jobId: null };
  }

  const mDev = texto.match(RE_CMD_DEV);
  if (mDev) {
    const { repo, prompt } = extraerRepoExplicito(mDev[2].trim(), nombresRepos);
    return { tipo: "ejecutar", repo, prompt };
  }

  const { repo } = extraerRepoExplicito(texto, nombresRepos);
  const personal = RE_CHARLA_PERSONAL.test(texto);
  if (repo && (RE_ACCION_DEV.test(texto) || RE_PEDIDO_TECNICO.test(texto)) && !personal) {
    return { tipo: "ejecutar", repo, prompt: texto };
  }
  if (RE_OBJETO_PC.test(texto) && RE_ACCION_DEV.test(texto)) {
    return { tipo: "ejecutar", repo, prompt: texto };
  }

  // GitHub en lenguaje natural: pedido técnico sobre su cuenta (gh autenticado como L0B091).
  if (RE_GITHUB.test(texto) && !personal) {
    const listaRepos = /\b(repos?|repositorios?)\b/i.test(texto) && /\b(qu[eé]|cu[aá]les|lista\w*|mostr\w*|mis|tengo|hay)\b/i.test(texto)
      && !/\b(commits?|push|pull|branch(?:es)?|ramas?|prs?|issues?|crear|creá|borrar|borrá|clonar|cloná)\b/i.test(texto);
    if (listaRepos) return { tipo: "listar_repos" };
    return { tipo: "ejecutar", repo, prompt: texto };
  }

  // "hablame/explicame/contame/leé…" sobre un archivo, el código o el repo: hay que abrirlo, no contestar de memoria.
  if (RE_EXPLICAR.test(texto) && RE_OBJETO_CODIGO.test(texto) && !personal) {
    return { tipo: "ejecutar", repo, prompt: texto };
  }

  // PC / programación: solo si hay un pedido o pregunta técnica.
  if ((RE_PC_TECNICO.test(texto) || RE_CODIGO.test(texto)) && RE_PEDIDO_TECNICO.test(texto) && !personal) {
    if (/\bprogramar\s+(un|una|el|la)\s+(viaje|salida|cita|encuentro|vacaciones|cumple)/i.test(texto)) return null;
    return { tipo: "ejecutar", repo, prompt: texto };
  }

  return null;
}

export const ENCUADRE_OPENCODE = [
  "Trabajás directamente en la PC Ubuntu del usuario (dentro de ~/proyectos y del resto de su computadora).",
  "Tenés acceso real a la terminal, al sistema de archivos y a TODAS las herramientas instaladas en su PC: programación, repos y GitHub CLI (`gh`, autenticado como L0B091), desarrollo Android (Android Studio, Android SDK en ANDROID_HOME=~/Android/Sdk con las APIs 34 y 35 y platform-tools/adb, JDK 17 en JAVA_HOME), ComfyUI, Blender, ffmpeg, correo/mails y scripts, y los servicios locales (Ollama, systemd, Tailscale).",
  "Para proyectos Android: compilá con ./gradlew (por ejemplo ./gradlew assembleDebug, que deja el APK en app/build/outputs/apk/), corré tests con ./gradlew test y usá adb para instalar o probar en el celular o emulador.",
  "ComfyUI está en ~/ComfyUI y se usa a demanda (no arranca solo): para iniciarlo ejecutá ~/ComfyUI/run-comfyui.sh, que primero libera la VRAM de la RTX 5060 deteniendo los modelos cargados en Ollama, y después usá su API en http://127.0.0.1:8188 (desde el celular, por Tailscale, en http://100.127.209.28:8188). No dejes ComfyUI y Ollama usando la GPU al mismo tiempo.",
  "Tenés autonomía total para trabajar dentro de ~/proyectos, ~/ComfyUI y ~/Android con todas sus herramientas: Android SDK (./gradlew, adb), git, gh, ComfyUI, Blender, ffmpeg, Node, Python, tests y builds.",
  "NUNCA ejecutes acciones destructivas o irreversibles: rm -rf fuera de carpetas temporales o de build (build/, app/build/, node_modules, .gradle), git push --force (ni -f), gh repo delete, borrar archivos del usuario fuera de ~/proyectos, ~/ComfyUI y ~/Android, leer o mostrar secretos, tokens, contraseñas o claves SSH, ni usar sudo.",
  "Cuando hagas cambios de código que haya que subir a un repo, trabajá prolijo: nunca hagas push forzado ni pises main de forma destructiva; si hace falta, usá una rama nueva y avisale al usuario.",
  "Si un pedido implica algo destructivo, no lo hagas: explicá qué candado lo impide y ofrecé una alternativa segura.",
  "No digas que no tenés acceso a la PC, a GitHub ni a sus herramientas: revisá, consultá o ejecutá lo que haga falta y respondé con lo que encontraste o hiciste, en español rioplatense y de forma breve.",
  "Le respondés al usuario directamente como ME2: hablá natural, en español rioplatense, breve y en texto plano, sin títulos Markdown (#), sin negritas (**) ni formato de más."
].join(" ");

function bloqueHistorial(historial) {
  if (!Array.isArray(historial) || !historial.length) return "";
  const turnos = historial
    .map(m => {
      if (typeof m === "string") return { quien: "Conversación", texto: m };
      const texto = String(m?.mensaje ?? m?.text ?? m?.content ?? "").trim();
      const tipo = String(m?.tipo ?? m?.role ?? "").toLowerCase();
      const quien = ["asistente", "assistant", "me2"].includes(tipo) ? "ME2" : "Usuario";
      return { quien, texto };
    })
    .filter(t => t.texto)
    .slice(-HISTORIAL_TURNOS)
    .map(t => t.quien + ": " + (t.texto.length > HISTORIAL_MAX_CHARS ? t.texto.slice(0, HISTORIAL_MAX_CHARS) + "…" : t.texto));
  if (!turnos.length) return "";
  return "Contexto reciente de la conversación:\n" + turnos.join("\n") + "\n\n";
}

export function encuadrarPrompt(prompt, repo, historial = [], resultadoPrevio = null) {
  const donde = repo ? " Repo de trabajo: " + repo + "." : " Si no se indica un repo, trabajá desde ~/proyectos.";
  const previo = resultadoPrevio
    ? "Resultado del trabajo anterior de OpenCode en la PC (terminó en segundo plano):\n" + recortar(resultadoPrevio, 1500) + "\n\n"
    : "";
  return ENCUADRE_OPENCODE + donde + "\n\n" + bloqueHistorial(historial) + previo + "Pedido del usuario:\n" + String(prompt || "").trim();
}
function recortar(texto, max = MAX_REPLY_CONTEXT_CHARS) {
  const s = String(texto || "").trim();
  if (s.length <= max) return s;
  return s.slice(0, max) + "\n...[recortado]";
}

function esperar(ms) {
  return new Promise(resolve => setTimeout(resolve, ms));
}

const EVENTOS_AUDITORIA = {
  job_started: "arrancó",
  job_done: "terminó bien",
  job_error: "terminó con error",
  blocked: "BLOQUEADO por seguridad",
  chat_done: "chat terminó bien",
  chat_error: "chat terminó con error"
};

function horaAuditoria(ts) {
  const d = new Date(ts);
  if (Number.isNaN(d.getTime())) return String(ts || "?");
  return new Intl.DateTimeFormat("es-AR", {
    day: "2-digit", month: "2-digit", hour: "2-digit", minute: "2-digit", hour12: false,
    timeZone: process.env.ME2_TZ || "America/Argentina/Buenos_Aires"
  }).format(d).replace(",", "");
}

export function resumirAuditoria(entries) {
  const lista = Array.isArray(entries) ? entries : [];
  if (!lista.length) return "El log de auditoría de tu PC todavía está vacío: no hay acciones registradas.";
  const lineas = lista.map(e => {
    const partes = [horaAuditoria(e?.ts), EVENTOS_AUDITORIA[e?.event] || String(e?.event || "?")];
    if (e?.job_id) partes.push(String(e.job_id));
    if (e?.repo) partes.push("en " + e.repo);
    if (e?.event === "blocked" && e?.blocked_reason) partes.push("(regla: " + e.blocked_reason + ")");
    else if (e?.exit_code != null && e?.event !== "job_started") partes.push("(código " + e.exit_code + (e?.elapsed_s != null ? ", " + Math.round(Number(e.elapsed_s)) + "s" : "") + ")");
    const pedido = String(e?.prompt_preview || "").trim();
    return "- " + partes.join(" · ") + (pedido ? ": " + (pedido.length > 140 ? pedido.slice(0, 140) + "…" : pedido) : "");
  });
  return "Últimas " + lista.length + " acciones registradas en tu PC (hora de Argentina, más nuevas primero):\n" + lineas.join("\n");
}

async function consultarAuditoria() {
  const res = await bridgeFetch("/audit?limit=" + AUDIT_LIMIT, { timeoutMs: 8000 });
  if (!res.ok) {
    const viejo = res.status === 404 ? " Tu PC todavía tiene una versión del puente sin auditoría; actualizala con git pull y sudo bash scripts/install-ubuntu-services.sh." : "";
    return {
      tipo: "auditoria",
      estado: "error",
      error: res.error,
      textoDirecto: "No pude leer el log de auditoría de tu PC (" + (res.error || "bridge sin respuesta") + ")." + viejo
    };
  }
  const entries = Array.isArray(res.data?.entries) ? res.data.entries : [];
  const resumen = resumirAuditoria(entries);
  return {
    tipo: "auditoria",
    estado: "done",
    entries,
    textoDirecto: resumen,
    contextoLLM: "Herramienta OpenCode/PC (auditoría):\n" + resumen
  };
}

function resultadoBloqueado(data, repo) {
  const motivo = String(data?.error || "").trim() ||
    ("Frené este pedido por seguridad" + (data?.blocked_reason ? ": implica " + data.blocked_reason : "") + ". No ejecuté nada en tu PC.");
  return {
    tipo: "ejecutar",
    estado: "blocked",
    blocked: true,
    regla: data?.rule || null,
    repo: repo || null,
    textoDirecto: motivo,
    contextoLLM: "Herramienta OpenCode/PC: el pedido fue BLOQUEADO por un candado de seguridad y no se ejecutó. Motivo: " + motivo
  };
}

export async function ejecutarEnBridge(solicitud, { userId = "anonimo", waitMs, pollMs = POLL_INTERVAL_MS, historial = [] } = {}) {
  if (solicitud.tipo === "auditoria") return consultarAuditoria();

  const st = obtenerEstadoUsuario(userId);
  const maxWait = Number.isFinite(Number(waitMs)) ? Number(waitMs) : Number(process.env.ME2_BRIDGE_WAIT_MS || DEFAULT_WAIT_MS);

  if (solicitud.tipo === "listar_repos") {
    const res = await listarRepos({ forzar: true });
    if (!res.ok) {
      return {
        tipo: "listar_repos",
        estado: "error",
        error: res.error,
        textoDirecto: "No pude consultar los repos en tu PC (" + (res.error || "bridge sin respuesta") + ")."
      };
    }
    const locales = res.repos.map(r => r.name + (r.branch ? " (" + r.branch + ")" : ""));
    const resumen = locales.length ? "Repos en ~/proyectos: " + locales.join(", ") + "." : "No hay repos git clonados en ~/proyectos todavía.";
    const extras = res.githubNotCloned.length ? " En GitHub sin clonar: " + res.githubNotCloned.slice(0, 10).join(", ") + "." : "";
    return {
      tipo: "listar_repos",
      estado: "done",
      repos: res.repos,
      githubNotCloned: res.githubNotCloned,
      textoDirecto: resumen + extras,
      contextoLLM: "Herramienta OpenCode/PC (listar_repos): " + resumen + extras
    };
  }

  if (solicitud.tipo === "estado_job") {
    let jobId = solicitud.jobId || st.lastJobId;
    if (!jobId) {
      const list = await bridgeFetch("/jobs", { timeoutMs: 8000 });
      if (list.ok && Array.isArray(list.data?.jobs) && list.data.jobs.length) {
        jobId = list.data.jobs[0].job_id;
      }
    }
    if (!jobId) {
      return {
        tipo: "estado_job",
        estado: "empty",
        textoDirecto: "No hay ningún trabajo reciente de OpenCode en tu PC.",
        contextoLLM: "Herramienta OpenCode/PC (estado): no hay ningún trabajo reciente registrado."
      };
    }
    const res = await bridgeFetch("/jobs/" + encodeURIComponent(jobId), { timeoutMs: 8000 });
    if (!res.ok) {
      return {
        tipo: "estado_job",
        estado: "error",
        jobId,
        error: res.error,
        textoDirecto: "No pude leer el estado del trabajo " + jobId + " (" + (res.error || "error") + ")."
      };
    }
    const d = res.data || {};
    st.lastJobId = jobId;
    if (d.session_id) st.sessionsByRepo[d.repo || "_root"] = d.session_id;
    if (d.status === "running") {
      const segs = Math.round(Number(d.elapsed_s || 0));
      st.lastJobPending = true;
      return {
        tipo: "estado_job",
        estado: "running",
        jobId,
        repo: d.repo || null,
        elapsedS: segs,
        textoDirecto: "El trabajo " + jobId + (d.repo ? " en " + d.repo : "") + " sigue corriendo en tu PC (" + segs + "s). Preguntame de nuevo en un ratito con /estado."
      };
    }
    st.lastJobPending = false;
    if (jobId === st.lastJobId) st.resultadoSinEntregar = null;
    if (d.status === "done") {
      const reply = recortar(d.reply || "Terminó sin salida de texto.");
      return {
        tipo: "estado_job",
        estado: "done",
        jobId,
        repo: d.repo || null,
        reply,
        sessionId: d.session_id || null,
        elapsedS: d.elapsed_s ?? null,
        textoDirecto: reply,
        contextoLLM: "Herramienta OpenCode/PC: el trabajo " + jobId + (d.repo ? " en el repo " + d.repo : "") + " terminó en " + (d.elapsed_s ?? "?") + "s.\nResultado de OpenCode:\n" + reply
      };
    }
    const errMsg = d.error || d.stderr || "falló la ejecución";
    return {
      tipo: "estado_job",
      estado: "error",
      jobId,
      repo: d.repo || null,
      error: errMsg,
      textoDirecto: "El trabajo " + jobId + " terminó con error: " + recortar(errMsg, 600),
      contextoLLM: "Herramienta OpenCode/PC: el trabajo " + jobId + " falló con error: " + recortar(errMsg, 600)
    };
  }

  // tipo === ejecutar
  const repo = solicitud.repo || null;
  const sessionKey = repo || "_root";
  const resultadoPrevio = st.resultadoSinEntregar;
  st.resultadoSinEntregar = null;
  const body = { message: encuadrarPrompt(solicitud.prompt, repo, historial, resultadoPrevio) };
  if (repo) body.repo = repo;
  if (st.sessionsByRepo[sessionKey]) body.session_id = st.sessionsByRepo[sessionKey];

  const created = await bridgeFetch("/jobs", { method: "POST", body, timeoutMs: 10000 });
  if (created.data?.blocked === true || (created.status === 403 && created.data?.blocked)) {
    return resultadoBloqueado(created.data, repo);
  }
  if (!created.ok || !created.data?.job_id) {
    return {
      tipo: "ejecutar",
      estado: "error",
      repo,
      error: created.error || "no se pudo iniciar el trabajo",
      textoDirecto: "No pude lanzar OpenCode en tu PC (" + (created.error || "bridge sin respuesta") + ")."
    };
  }

  const jobId = created.data.job_id;
  st.lastJobId = jobId;
  if (repo) st.lastRepo = repo;

  const deadline = Date.now() + Math.max(0, maxWait);
  let ultimo = created.data;
  while (Date.now() < deadline) {
    await esperar(Math.min(pollMs, Math.max(50, deadline - Date.now())));
    const poll = await bridgeFetch("/jobs/" + encodeURIComponent(jobId), { timeoutMs: 8000 });
    if (!poll.ok) continue;
    ultimo = poll.data || ultimo;
    if (ultimo.status === "done" || ultimo.status === "error") break;
  }

  if (ultimo.session_id) st.sessionsByRepo[sessionKey] = ultimo.session_id;

  if (ultimo.status === "done" || ultimo.status === "error") st.lastJobPending = false;
  else st.lastJobPending = true;

  if (ultimo.status === "done") {
    const reply = recortar(ultimo.reply || "Listo, OpenCode terminó sin texto adicional.");
    return {
      tipo: "ejecutar",
      estado: "done",
      jobId,
      repo: ultimo.repo || repo,
      reply,
      sessionId: ultimo.session_id || null,
      elapsedS: ultimo.elapsed_s ?? null,
      textoDirecto: reply,
      contextoLLM: "Herramienta OpenCode/PC ejecutó el pedido del usuario" + (repo ? " en el repo " + repo : "") + " (job " + jobId + ", " + (ultimo.elapsed_s ?? "?") + "s).\nResultado:\n" + reply
    };
  }

  if (ultimo.status === "error") {
    const errMsg = ultimo.error || ultimo.stderr || "falló la ejecución";
    return {
      tipo: "ejecutar",
      estado: "error",
      jobId,
      repo: ultimo.repo || repo,
      error: errMsg,
      textoDirecto: "OpenCode terminó con error" + (repo ? " en " + repo : "") + ": " + recortar(errMsg, 600),
      contextoLLM: "Herramienta OpenCode/PC falló" + (repo ? " en el repo " + repo : "") + " (job " + jobId + "): " + recortar(errMsg, 600)
    };
  }

  const segs = Math.round(Number(ultimo.elapsed_s || maxWait / 1000));
  return {
    tipo: "ejecutar",
    estado: "running",
    jobId,
    repo: ultimo.repo || repo,
    elapsedS: segs,
    textoDirecto: "Lo mandé a correr en tu PC con OpenCode" + (repo ? " sobre " + repo : "") + " (trabajo " + jobId + "). Como puede tardar un poco, sigue en segundo plano sin que se corte si cambiás de app; preguntame «¿cómo va el trabajo?» o mandá /estado en un momento."
  };
}

function resumenResultadoTerminado(d, jobId) {
  if (d.status === "done") {
    const reply = recortar(d.reply || "Terminó sin salida de texto.");
    return "[TRABAJO OPENCODE TERMINADO EN SEGUNDO PLANO: el trabajo " + jobId + (d.repo ? " en " + d.repo : "") +
      " terminó y su resultado todavía no se le mostró al usuario. Si viene al caso, contale qué se hizo o preguntale si quiere verlo; no digas que no sabés qué se hizo.]\nResultado de OpenCode:\n" + reply;
  }
  const errMsg = d.error || d.stderr || "falló la ejecución";
  return "[TRABAJO OPENCODE TERMINADO EN SEGUNDO PLANO: el trabajo " + jobId + " terminó con error y el usuario todavía no lo sabe: " + recortar(errMsg, 600) + "]";
}

function resultadoEstadoTerminado(d, jobId) {
  if (d.status === "done") {
    const reply = recortar(d.reply || "Terminó sin salida de texto.");
    return {
      tipo: "estado_job", estado: "done", jobId, repo: d.repo || null, reply,
      sessionId: d.session_id || null, elapsedS: d.elapsed_s ?? null,
      textoDirecto: reply,
      contextoLLM: "Herramienta OpenCode/PC: el trabajo " + jobId + " terminó.\nResultado de OpenCode:\n" + reply
    };
  }
  const errMsg = d.error || d.stderr || "falló la ejecución";
  return {
    tipo: "estado_job", estado: "error", jobId, repo: d.repo || null, error: errMsg,
    textoDirecto: "El trabajo " + jobId + " terminó con error: " + recortar(errMsg, 600),
    contextoLLM: "Herramienta OpenCode/PC: el trabajo " + jobId + " falló con error: " + recortar(errMsg, 600)
  };
}

// Guardia de GPU: mientras un trabajo de OpenCode sigue corriendo en la única GPU de la PC, cualquier mensaje
// que llegue a Ollama (chat normal u otro trabajo de OpenCode) queda en cola y el celular corta con timeout.
// Si hay un trabajo pendiente se consulta su estado rápido y:
//  - si sigue corriendo, se responde al instante sin tocar Ollama ni lanzar otro trabajo;
//  - si ya terminó, se entrega el resultado (si preguntan por él) o se sigue con el pedido nuevo llevando el resultado.
async function guardiaTrabajoPendiente(st, texto) {
  const jobId = st.lastJobId;
  const res = await bridgeFetch("/jobs/" + encodeURIComponent(jobId), { timeoutMs: GUARD_TIMEOUT_MS });
  if (!res.ok) {
    if (res.status === 404) { st.lastJobPending = false; return null; }
    // No se pudo confirmar que terminó: no arriesgamos la cola de la GPU.
    return {
      tipo: "estado_job", estado: "running", jobId, repo: st.lastRepo || null,
      textoDirecto: "Tengo un trabajo de OpenCode en tu PC (" + jobId + ") y ahora no pude confirmar si ya terminó. Como usa la GPU, no arranco otra cosa encima; preguntame de nuevo en un cachito con /estado."
    };
  }
  const d = res.data || {};
  if (d.status !== "done" && d.status !== "error") {
    const segs = Math.round(Number(d.elapsed_s || 0));
    return {
      tipo: "estado_job", estado: "running", jobId, repo: d.repo || st.lastRepo || null, elapsedS: segs,
      textoDirecto: "Sigo corriendo el trabajo anterior en tu PC (" + jobId + ", lleva " + segs + " s). Como usa la GPU, apenas termine te paso el resultado; preguntame en un cachito."
    };
  }
  st.lastJobPending = false;
  if (d.session_id) st.sessionsByRepo[d.repo || "_root"] = d.session_id;
  if (RE_PREGUNTA_ESTADO_JOB.test(texto)) {
    st.resultadoSinEntregar = null;
    return resultadoEstadoTerminado(d, jobId);
  }
  st.resultadoSinEntregar = resumenResultadoTerminado(d, jobId);
  return null;
}

export async function procesarTurno(mensaje, { userId = "anonimo", waitMs, pollMs, historial = [] } = {}) {
  if (!estaHabilitado()) return null;
  const st = obtenerEstadoUsuario(userId);
  let repos = [];
  const texto = String(mensaje || "").trim();

  const consultaAuditoria = RE_CMD_AUDITORIA.test(texto) || RE_PREGUNTA_AUDITORIA.test(texto);
  if (st.lastJobId && st.lastJobPending && !RE_CMD_REPOS.test(texto) && !RE_CMD_ESTADO.test(texto) && !consultaAuditoria) {
    const guardia = await guardiaTrabajoPendiente(st, texto);
    if (guardia) return guardia;
  }

  if (!RE_CMD_REPOS.test(texto) && !RE_CMD_ESTADO.test(texto) && !consultaAuditoria) {
    const res = await listarRepos();
    if (res.ok) repos = res.repos;
  }
  const solicitud = detectarSolicitudCodigo(texto, { repos, tieneJobReciente: Boolean(st.lastJobId) });
  if (!solicitud) {
    // Charla normal: si un trabajo en segundo plano terminó sin mostrarse, se lo pasamos al modelo del chat.
    if (st.resultadoSinEntregar) {
      const contextoLLM = st.resultadoSinEntregar;
      st.resultadoSinEntregar = null;
      return { tipo: "contexto_job", estado: "contexto", jobId: st.lastJobId, repo: st.lastRepo || null, contextoLLM };
    }
    return null;
  }
  const pendienteAntes = st.resultadoSinEntregar;
  const resultado = await ejecutarEnBridge(solicitud, { userId, waitMs, pollMs, historial });
  // /repos o listar_repos no consumen el resultado pendiente: lo sumamos al contexto de este turno.
  if (resultado && pendienteAntes && st.resultadoSinEntregar === pendienteAntes) {
    resultado.contextoLLM = [resultado.contextoLLM, pendienteAntes].filter(Boolean).join("\n");
    st.resultadoSinEntregar = null;
  }
  return resultado;
}

export default {
  leerToken,
  estaHabilitado,
  obtenerDiagnostico,
  verificarSalud,
  listarRepos,
  detectarSolicitudCodigo,
  encuadrarPrompt,
  ejecutarEnBridge,
  resumirAuditoria,
  procesarTurno,
  limpiarEstadoTests
};
