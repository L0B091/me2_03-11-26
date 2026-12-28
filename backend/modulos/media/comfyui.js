// comfyui.js — Cliente ComfyUI local para el chat de ME2: imágenes (txt2img) y videos (txt2vid / img2vid).
// Configuración solo por variables de entorno (ver .env.example). Nunca registra secretos.
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
export const GENERATED_DIR_DEFAULT = path.resolve(__dirname, "../media/generated");

export const DEFAULT_COMFYUI_URL = "http://127.0.0.1:8188";
export const DEFAULT_NEGATIVE_PROMPT =
  "lowres, blurry, bad anatomy, bad hands, deformed, disfigured, extra fingers, missing fingers, jpeg artifacts, watermark, signature, text, logo, worst quality, low quality";
const LEGACY_CHECKPOINT = "v1-5-pruned-emaonly.safetensors";
const CHECKPOINT_CACHE_TTL_MS = 60_000;

const checkpointCache = new Map(); // url -> { nombre, at }

function envStr(...names) {
  for (const n of names) {
    const v = process.env[n];
    if (typeof v === "string" && v.trim()) return v.trim();
  }
  return "";
}

function envNum(def, ...names) {
  for (const n of names) {
    const v = Number(process.env[n]);
    if (process.env[n] != null && String(process.env[n]).trim() !== "" && Number.isFinite(v) && v > 0) return v;
  }
  return def;
}

export function comfyUrl(override) {
  return String(override || envStr("COMFYUI_URL", "ME2_COMFYUI_URL") || DEFAULT_COMFYUI_URL).trim().replace(/\/+$/, "");
}

export function configComfyUI(opciones = {}) {
  return {
    url: comfyUrl(opciones.comfyUrl),
    checkpoint: String(opciones.checkpoint || envStr("COMFYUI_CHECKPOINT", "ME2_COMFYUI_CHECKPOINT") || "").trim(),
    workflowPath: envStr("COMFYUI_WORKFLOW_PATH"),
    videoWorkflowPath: envStr("COMFYUI_VIDEO_WORKFLOW_PATH"),
    steps: Math.round(envNum(24, "COMFYUI_STEPS")),
    cfg: envNum(6.5, "COMFYUI_CFG"),
    width: Math.round(opciones.width || envNum(1024, "COMFYUI_WIDTH")),
    height: Math.round(opciones.height || envNum(1024, "COMFYUI_HEIGHT")),
    timeoutMs: Number(opciones.timeoutMs) > 0 ? Number(opciones.timeoutMs) : envNum(180000, "COMFYUI_TIMEOUT_MS"),
    videoTimeoutMs: Number(opciones.videoTimeoutMs) > 0 ? Number(opciones.videoTimeoutMs) : envNum(600000, "COMFYUI_VIDEO_TIMEOUT_MS"),
    negativePrompt: opciones.negativePrompt ?? (envStr("COMFYUI_NEGATIVE_PROMPT") || DEFAULT_NEGATIVE_PROMPT),
    frames: Math.round(opciones.frames || envNum(16, "COMFYUI_VIDEO_FRAMES")),
    fps: envNum(8, "COMFYUI_VIDEO_FPS"),
    sampler: envStr("COMFYUI_SAMPLER") || "euler",
    scheduler: envStr("COMFYUI_SCHEDULER") || "normal",
    probeTimeoutMs: Number(opciones.probeTimeoutMs) > 0 ? Number(opciones.probeTimeoutMs) : 2000
  };
}

/** Estado liviano para /health: solo lee configuración, nunca hace red. */
export function estadoComfyUI() {
  const cfg = configComfyUI();
  let url = cfg.url;
  try {
    const u = new URL(cfg.url);
    u.username = "";
    u.password = "";
    url = u.toString().replace(/\/+$/, "");
  } catch { /* deja el valor tal cual */ }
  return {
    configured: Boolean(cfg.url),
    url,
    checkpointAuto: !cfg.checkpoint,
    customWorkflow: Boolean(cfg.workflowPath),
    videoWorkflow: Boolean(cfg.videoWorkflowPath),
    videoEnabled: videoComfyHabilitado()
  };
}

export function limpiarCacheCheckpoints() {
  checkpointCache.clear();
}

function randomSeed() {
  return crypto.randomInt(0, 2 ** 32 - 1);
}

async function fetchConTimeout(fetchImpl, url, init, timeoutMs) {
  return fetchImpl(url, { ...init, signal: AbortSignal.timeout(Math.max(1, Math.round(timeoutMs))) });
}

/**
 * Disponibilidad: GET /system_stats (~2 s). Devuelve true si responde (aunque sea 404),
 * false si la conexión falla.
 */
export async function comfyDisponible(opciones = {}) {
  const cfg = configComfyUI(opciones);
  const fetchImpl = opciones.fetchImpl || fetch;
  try {
    const res = await fetchConTimeout(fetchImpl, `${cfg.url}/system_stats`, { method: "GET" }, cfg.probeTimeoutMs);
    return Boolean(res && (res.ok || (res.status >= 400 && res.status < 500)));
  } catch {
    return false;
  }
}

function extraerCheckpoints(data) {
  const nodo = data?.CheckpointLoaderSimple || data;
  const campo = nodo?.input?.required?.ckpt_name;
  if (Array.isArray(campo)) {
    if (Array.isArray(campo[0])) return campo[0].filter(x => typeof x === "string");
    return campo.filter(x => typeof x === "string");
  }
  const opts = campo?.options;
  if (Array.isArray(opts)) return opts.filter(x => typeof x === "string");
  return [];
}

/**
 * Checkpoint: COMFYUI_CHECKPOINT si está definido; si no, el primero disponible en ComfyUI
 * (GET /object_info/CheckpointLoaderSimple), cacheado 60 s para reflejar cambios de modelo.
 */
export async function resolverCheckpoint(opciones = {}) {
  const cfg = configComfyUI(opciones);
  if (cfg.checkpoint) return { checkpoint: cfg.checkpoint, origen: "env" };
  const cached = checkpointCache.get(cfg.url);
  if (cached && Date.now() - cached.at < CHECKPOINT_CACHE_TTL_MS) return { checkpoint: cached.nombre, origen: "cache" };
  const fetchImpl = opciones.fetchImpl || fetch;
  try {
    const res = await fetchConTimeout(fetchImpl, `${cfg.url}/object_info/CheckpointLoaderSimple`, { method: "GET" }, Math.min(cfg.timeoutMs, 8000));
    if (res?.ok) {
      const lista = extraerCheckpoints(await res.json());
      if (lista.length) {
        checkpointCache.set(cfg.url, { nombre: lista[0], at: Date.now() });
        return { checkpoint: lista[0], origen: "auto" };
      }
    }
  } catch { /* sin descubrimiento */ }
  return { checkpoint: LEGACY_CHECKPOINT, origen: "fallback" };
}

/** Workflow txt2img estándar en formato API de ComfyUI. */
export function workflowTxt2Img({ prompt, negativePrompt, seed, width, height, checkpoint, steps, cfg, sampler, scheduler }) {
  return {
    "3": {
      class_type: "KSampler",
      inputs: {
        seed, steps, cfg, sampler_name: sampler || "euler", scheduler: scheduler || "normal", denoise: 1,
        model: ["4", 0], positive: ["6", 0], negative: ["7", 0], latent_image: ["5", 0]
      }
    },
    "4": { class_type: "CheckpointLoaderSimple", inputs: { ckpt_name: checkpoint } },
    "5": { class_type: "EmptyLatentImage", inputs: { width, height, batch_size: 1 } },
    "6": { class_type: "CLIPTextEncode", inputs: { text: prompt, clip: ["4", 1] } },
    "7": { class_type: "CLIPTextEncode", inputs: { text: negativePrompt, clip: ["4", 1] } },
    "8": { class_type: "VAEDecode", inputs: { samples: ["3", 0], vae: ["4", 2] } },
    "9": { class_type: "SaveImage", inputs: { filename_prefix: "me2_gen", images: ["8", 0] } }
  };
}

const NUMERICOS = new Set(["SEED", "WIDTH", "HEIGHT", "FRAMES", "FPS"]);

function escaparJson(valor) {
  return JSON.stringify(String(valor ?? "")).slice(1, -1);
}

/**
 * Sustituye {{PROMPT}}, {{NEGATIVE_PROMPT}}, {{SEED}}, {{WIDTH}}, {{HEIGHT}}, {{FRAMES}}, {{FPS}},
 * {{INPUT_IMAGE}}, {{CHECKPOINT}} en un workflow JSON formato API.
 * Si un valor numérico ocupa todo el string ("{{SEED}}"), queda como número.
 */
export function aplicarPlaceholders(textoWorkflow, valores = {}) {
  let texto = String(textoWorkflow);
  for (const clave of NUMERICOS) {
    if (valores[clave] == null) continue;
    const n = Number(valores[clave]);
    const literal = Number.isFinite(n) ? String(n) : "0";
    texto = texto.replace(new RegExp(`"\\{\\{${clave}\\}\\}"`, "g"), literal);
  }
  for (const [clave, valor] of Object.entries(valores)) {
    if (valor == null) continue;
    const reemplazo = NUMERICOS.has(clave) && Number.isFinite(Number(valor)) ? String(Number(valor)) : escaparJson(valor);
    texto = texto.split(`{{${clave}}}`).join(reemplazo);
  }
  const parsed = JSON.parse(texto);
  if (parsed && typeof parsed === "object" && parsed.prompt && typeof parsed.prompt === "object" && !parsed.class_type) {
    return parsed.prompt;
  }
  return parsed;
}

export function workflowUsaPlaceholder(textoWorkflow, clave) {
  return String(textoWorkflow || "").includes(`{{${clave}}}`);
}

function leerWorkflow(ruta) {
  const abs = path.isAbsolute(ruta) ? ruta : path.resolve(process.cwd(), ruta);
  return fs.readFileSync(abs, "utf8");
}

function extDesdeMime(mime = "") {
  const m = String(mime).toLowerCase();
  if (m.includes("jpeg") || m.includes("jpg")) return "jpg";
  if (m.includes("webp")) return "webp";
  if (m.includes("gif")) return "gif";
  return "png";
}

/** Sube una imagen a ComfyUI (POST /upload/image, multipart). Devuelve el nombre usable en LoadImage. */
export async function uploadImageToComfyUI(buffer, filename, opciones = {}) {
  const cfg = configComfyUI(opciones);
  const fetchImpl = opciones.fetchImpl || fetch;
  const buf = Buffer.isBuffer(buffer) ? buffer : Buffer.from(buffer);
  const nombreSeguro = String(filename || "me2_input.png").replace(/[^a-zA-Z0-9._-]/g, "_").slice(-100) || "me2_input.png";
  const form = new FormData();
  form.append("image", new Blob([buf]), nombreSeguro);
  form.append("overwrite", "true");
  form.append("type", "input");
  const res = await fetchConTimeout(fetchImpl, `${cfg.url}/upload/image`, { method: "POST", body: form }, Math.min(cfg.timeoutMs, 60000));
  if (!res?.ok) throw new Error(`comfyui_upload_http_${res?.status ?? "sin_respuesta"}`);
  const data = await res.json();
  if (!data?.name) throw new Error("comfyui_upload_sin_nombre");
  const sub = String(data.subfolder || "").replace(/^\/+|\/+$/g, "");
  return { name: data.name, subfolder: sub, type: data.type || "input", inputImage: sub ? `${sub}/${data.name}` : data.name };
}

const EXT_VIDEO = new Set([".mp4", ".webm", ".gif", ".mov", ".mkv", ".avi"]);

function clasificarSalida(item, clave) {
  const nombre = String(item?.filename || "");
  const ext = path.extname(nombre).toLowerCase();
  const formato = String(item?.format || "").toLowerCase();
  if (clave === "gifs" || clave === "videos" || clave === "animated") return "video";
  if (EXT_VIDEO.has(ext)) return "video";
  if (formato.startsWith("video/")) return "video";
  if (ext === ".webp" && /anim/.test(formato)) return "video";
  return "image";
}

/** Extrae salidas de /history: imágenes (images) y videos/animaciones (gifs, videos). */
export function extraerSalidas(entry) {
  const salidas = [];
  const outputs = entry?.outputs || {};
  for (const nodeOut of Object.values(outputs)) {
    if (!nodeOut || typeof nodeOut !== "object") continue;
    for (const clave of ["videos", "gifs", "animated", "images"]) {
      const lista = nodeOut[clave];
      if (!Array.isArray(lista)) continue;
      for (const item of lista) {
        if (!item?.filename) continue;
        if (item.type === "temp" && clave === "images") continue;
        salidas.push({
          filename: item.filename,
          subfolder: item.subfolder || "",
          type: item.type || "output",
          format: item.format || "",
          mediaTipo: clasificarSalida(item, clave)
        });
      }
    }
  }
  return salidas;
}

function mimeDesdeNombre(filename, contentType, mediaTipo) {
  const ext = path.extname(String(filename)).toLowerCase();
  const mapa = {
    ".png": "image/png", ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".webp": "image/webp",
    ".gif": "image/gif", ".mp4": "video/mp4", ".webm": "video/webm", ".mov": "video/quicktime",
    ".mkv": "video/x-matroska", ".avi": "video/x-msvideo"
  };
  if (mapa[ext]) return mapa[ext];
  const ct = String(contentType || "").split(";")[0].trim().toLowerCase();
  if (ct) return ct;
  return mediaTipo === "video" ? "video/mp4" : "image/png";
}

function extGuardado(mime, filename) {
  const ext = path.extname(String(filename)).toLowerCase().replace(".", "");
  if (["png", "jpg", "jpeg", "webp", "gif", "mp4", "webm", "mov"].includes(ext)) return ext === "jpeg" ? "jpg" : ext;
  if (mime === "video/mp4") return "mp4";
  if (mime === "video/webm") return "webm";
  if (mime === "image/gif") return "gif";
  return extDesdeMime(mime);
}

export function guardarMedioGenerado(buffer, mimeType, filenameOriginal, outputDir = process.env.ME2_GENERATED_MEDIA_DIR || GENERATED_DIR_DEFAULT) {
  fs.mkdirSync(outputDir, { recursive: true });
  const id = `gen_${Date.now()}_${crypto.randomBytes(4).toString("hex")}`;
  const filename = `${id}.${extGuardado(mimeType, filenameOriginal)}`;
  const fullPath = path.join(outputDir, filename);
  fs.writeFileSync(fullPath, buffer);
  return { filename, fullPath, url: `/media/generated/${filename}` };
}

function errorDeHistoria(entry) {
  const st = entry?.status;
  if (!st) return null;
  if (st.status_str === "error") {
    const msgs = Array.isArray(st.messages) ? st.messages : [];
    const detalle = msgs.map(m => (Array.isArray(m) ? m[0] : "")).filter(Boolean).join(",");
    return detalle || "error";
  }
  return null;
}

async function encolarYEsperar({ cfg, fetchImpl, workflow, timeoutMs, pollIntervalMs, preferir }) {
  const inicio = Date.now();
  const resPrompt = await fetchConTimeout(fetchImpl, `${cfg.url}/prompt`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ prompt: workflow, client_id: "me2-backend" })
  }, Math.min(timeoutMs, 15000));
  if (!resPrompt?.ok) {
    let detalle = "";
    try { detalle = JSON.stringify(await resPrompt.json()).slice(0, 300); } catch { /* sin detalle */ }
    const err = new Error(`comfyui_prompt_http_${resPrompt?.status ?? "sin_respuesta"}`);
    err.detalle = detalle;
    throw err;
  }
  const queued = await resPrompt.json();
  const promptId = queued?.prompt_id;
  if (!promptId) throw new Error("comfyui_sin_prompt_id");

  let salidas = [];
  while (Date.now() - inicio < timeoutMs) {
    let entry = null;
    try {
      const resHist = await fetchConTimeout(fetchImpl, `${cfg.url}/history/${encodeURIComponent(promptId)}`, { method: "GET" }, Math.min(timeoutMs, 10000));
      if (resHist?.ok) {
        const hist = await resHist.json();
        entry = hist?.[promptId] || null;
      }
    } catch { /* reintenta hasta timeout */ }
    if (entry) {
      const errHist = errorDeHistoria(entry);
      if (errHist) {
        const e = new Error("comfyui_ejecucion_error");
        e.detalle = errHist;
        throw e;
      }
      salidas = extraerSalidas(entry);
      if (salidas.length) break;
      if (entry?.status?.completed && !salidas.length) throw new Error("comfyui_sin_salida");
    }
    await new Promise(r => setTimeout(r, pollIntervalMs));
  }
  if (!salidas.length) throw new Error("comfyui_timeout");
  const elegida = salidas.find(s => s.mediaTipo === preferir) || salidas[0];

  const qs = new URLSearchParams({ filename: elegida.filename, subfolder: elegida.subfolder || "", type: elegida.type || "output" });
  const restante = Math.max(5000, timeoutMs - (Date.now() - inicio));
  const resView = await fetchConTimeout(fetchImpl, `${cfg.url}/view?${qs.toString()}`, { method: "GET" }, restante);
  if (!resView?.ok) throw new Error(`comfyui_view_http_${resView?.status ?? "sin_respuesta"}`);
  const buffer = Buffer.from(await resView.arrayBuffer());
  if (!buffer.length) throw new Error("comfyui_view_vacio");
  const mimeType = mimeDesdeNombre(elegida.filename, resView.headers?.get?.("content-type"), elegida.mediaTipo);
  let mediaTipo = elegida.mediaTipo;
  if (mimeType.startsWith("video/")) mediaTipo = "video";
  return { buffer, mimeType, mediaTipo, origen: elegida.filename, promptId };
}

function esErrorDeRed(err) {
  const texto = [err?.message, err?.code, err?.cause?.code, err?.cause?.message, err?.name].filter(Boolean).join(" ");
  return /ECONNREFUSED|ENOTFOUND|ECONNRESET|EHOSTUNREACH|EAI_AGAIN|fetch failed|network|TimeoutError|AbortError|UND_ERR/i.test(texto);
}

/** Video por ComfyUI: activo salvo ME2_COMFY_VIDEO_ENABLED=false/0 (apagado para producción). */
export function videoComfyHabilitado() {
  const v = String(process.env.ME2_COMFY_VIDEO_ENABLED ?? "").trim().toLowerCase();
  return !(v === "false" || v === "0" || v === "off" || v === "no");
}

async function prepararCheckpoint(cfg, opciones, fetchImpl) {
  const r = await resolverCheckpoint({ ...opciones, comfyUrl: cfg.url, fetchImpl });
  return r.checkpoint;
}

/**
 * Genera una imagen (txt2img) con ComfyUI.
 * Resultado: { ok, buffer, mimeType, mediaTipo: "image", ... } o { ok: false, offline|error, reason }.
 */
export async function generateImageWithComfyUI(prompt, opciones = {}) {
  const cfg = configComfyUI(opciones);
  const fetchImpl = opciones.fetchImpl || fetch;
  const disponible = await comfyDisponible({ ...opciones, comfyUrl: cfg.url, fetchImpl });
  if (!disponible) {
    // El sondeo puede fallar si /system_stats no existe en un proxy: se intenta igual POST /prompt más abajo
    // solo cuando el llamador lo pide; por defecto se considera offline.
    if (!opciones.intentarSinSondeo) return { ok: false, offline: true, reason: "comfyui_offline" };
  }
  try {
    const checkpoint = await prepararCheckpoint(cfg, opciones, fetchImpl);
    const seed = Number.isInteger(opciones.seed) ? opciones.seed : randomSeed();
    let workflow;
    if (cfg.workflowPath) {
      workflow = aplicarPlaceholders(leerWorkflow(cfg.workflowPath), {
        PROMPT: prompt,
        NEGATIVE_PROMPT: cfg.negativePrompt,
        SEED: seed,
        WIDTH: cfg.width,
        HEIGHT: cfg.height,
        CHECKPOINT: checkpoint
      });
    } else {
      workflow = workflowTxt2Img({
        prompt: String(prompt), negativePrompt: cfg.negativePrompt, seed,
        width: cfg.width, height: cfg.height, checkpoint,
        steps: cfg.steps, cfg: cfg.cfg, sampler: cfg.sampler, scheduler: cfg.scheduler
      });
    }
    const out = await encolarYEsperar({
      cfg, fetchImpl, workflow,
      timeoutMs: cfg.timeoutMs,
      pollIntervalMs: opciones.pollIntervalMs ?? 800,
      preferir: "image"
    });
    return { ok: true, provider: "comfyui", checkpoint, seed, ...out };
  } catch (err) {
    if (!disponible && esErrorDeRed(err)) return { ok: false, offline: true, reason: "comfyui_offline" };
    return { ok: false, error: true, reason: err?.message || "comfyui_error", detalle: err?.detalle };
  }
}

/**
 * Genera un video con ComfyUI usando el workflow de COMFYUI_VIDEO_WORKFLOW_PATH.
 * Si inputImage = { buffer, mimeType } se sube y se reemplaza {{INPUT_IMAGE}} (img2vid).
 */
export async function generateVideoWithComfyUI(prompt, opciones = {}) {
  if (!videoComfyHabilitado()) return { ok: false, deshabilitado: true, reason: "video_deshabilitado" };
  const cfg = configComfyUI(opciones);
  const fetchImpl = opciones.fetchImpl || fetch;
  if (!cfg.videoWorkflowPath) {
    return { ok: false, sinWorkflow: true, reason: "video_workflow_no_configurado" };
  }
  let textoWorkflow;
  try {
    textoWorkflow = leerWorkflow(cfg.videoWorkflowPath);
  } catch {
    return { ok: false, sinWorkflow: true, reason: "video_workflow_no_legible" };
  }
  const disponible = await comfyDisponible({ ...opciones, comfyUrl: cfg.url, fetchImpl });
  if (!disponible && !opciones.intentarSinSondeo) return { ok: false, offline: true, reason: "comfyui_offline" };

  const necesitaImagen = workflowUsaPlaceholder(textoWorkflow, "INPUT_IMAGE");
  const entrada = opciones.inputImage;
  if (necesitaImagen && !entrada?.buffer) {
    return { ok: false, faltaImagen: true, reason: "video_requiere_imagen" };
  }
  try {
    let inputImage = "";
    if (entrada?.buffer) {
      const nombre = `me2_input_${Date.now()}_${crypto.randomBytes(3).toString("hex")}.${extDesdeMime(entrada.mimeType)}`;
      const up = await uploadImageToComfyUI(entrada.buffer, nombre, { ...opciones, comfyUrl: cfg.url, fetchImpl });
      inputImage = up.inputImage;
    }
    const checkpoint = workflowUsaPlaceholder(textoWorkflow, "CHECKPOINT")
      ? await prepararCheckpoint(cfg, opciones, fetchImpl)
      : (cfg.checkpoint || "");
    const seed = Number.isInteger(opciones.seed) ? opciones.seed : randomSeed();
    const workflow = aplicarPlaceholders(textoWorkflow, {
      PROMPT: prompt,
      NEGATIVE_PROMPT: cfg.negativePrompt,
      SEED: seed,
      WIDTH: cfg.width,
      HEIGHT: cfg.height,
      FRAMES: cfg.frames,
      FPS: cfg.fps,
      INPUT_IMAGE: inputImage,
      CHECKPOINT: checkpoint
    });
    const out = await encolarYEsperar({
      cfg, fetchImpl, workflow,
      timeoutMs: cfg.videoTimeoutMs,
      pollIntervalMs: opciones.pollIntervalMs ?? 1500,
      preferir: "video"
    });
    return { ok: true, provider: "comfyui", checkpoint, seed, inputImage: inputImage || null, ...out };
  } catch (err) {
    if (!disponible && esErrorDeRed(err)) return { ok: false, offline: true, reason: "comfyui_offline" };
    return { ok: false, error: true, reason: err?.message || "comfyui_error", detalle: err?.detalle };
  }
}

// ---------------------------------------------------------------- intención de video en el chat
const FIN_PALABRA = "(?![\p{L}\p{N}_])";
const RE_VERBO_VIDEO = new RegExp("(?:^|\\b)(?:crea(?:me)?|creá(?:me)?|genera(?:me)?|generá(?:me)?|hace(?:me)?|hacé(?:me)?|arma(?:me)?|armá(?:me)?|anima(?:me)?|animá(?:me)?|animar|animate|convert[ií](?:me)?|convertir|pas[aá](?:me)?|transforma(?:me)?|transformá(?:me)?|make|generate|create)" + FIN_PALABRA, "iu");
const RE_SUST_VIDEO = new RegExp("\\b(?:videos?|v[ií]deos?|clips?|animaci[oó]n|animaciones|corto animado|pel[ií]cula corta)" + FIN_PALABRA, "iu");
const RE_ANIMAR_IMAGEN = new RegExp(
  "\\b(?:anima(?:me|la|lo)?|animá(?:me|la|lo)?|animar|animate|dale movimiento|pon[eé](?:le)? en movimiento|hac[eé](?:la|lo)? mover)" + FIN_PALABRA + "[\\s\\S]*\\b(?:imagen|foto|esta|esto|personaje|retrato|dibujo|ilustraci[oó]n)" + FIN_PALABRA +
  "|\\b(?:imagen|foto|personaje|retrato)\\b[\\s\\S]*\\b(?:en movimiento|animad[oa]|a video)" + FIN_PALABRA,
  "iu"
);
const RE_SOLO_CODIGO_VIDEO = /\b(?:archivo|c[oó]digo|funci[oó]n|clase|script|endpoint|html|kotlin|javascript|android|reproductor|player|layout|app)\b/i;
const RE_PREFIJO_VIDEO = new RegExp("^(?:crea(?:me)?|creá(?:me)?|genera(?:me)?|generá(?:me)?|hace(?:me)?|hacé(?:me)?|arma(?:me)?|armá(?:me)?|make|generate|create)" + FIN_PALABRA + "\\s+(?:un|una)?\\s*(?:videos?|v[ií]deos?|clips?|animaci[oó]n)" + FIN_PALABRA + "\\s*(?:de|del|de la|con|sobre|:)?\\s*", "iu");

export function detectarPedidoVideo(mensaje = "", { tieneImagen = false } = {}) {
  const texto = String(mensaje || "").trim();
  if (!texto || texto.length < 4) return null;
  if (RE_SOLO_CODIGO_VIDEO.test(texto)) return null;
  const pideAnimar = RE_ANIMAR_IMAGEN.test(texto);
  const pideVideo = RE_SUST_VIDEO.test(texto) && RE_VERBO_VIDEO.test(texto);
  if (!pideAnimar && !pideVideo) return null;
  let prompt = texto
    .replace(/^(?:por favor[,\s]*|me2[,\s]*)/i, "")
    .replace(RE_PREFIJO_VIDEO, "")
    .trim();
  if (!prompt) prompt = texto;
  return { prompt, img2vid: Boolean(tieneImagen) };
}

export default {
  configComfyUI,
  estadoComfyUI,
  comfyDisponible,
  resolverCheckpoint,
  limpiarCacheCheckpoints,
  workflowTxt2Img,
  aplicarPlaceholders,
  uploadImageToComfyUI,
  extraerSalidas,
  guardarMedioGenerado,
  generateImageWithComfyUI,
  generateVideoWithComfyUI,
  videoComfyHabilitado,
  detectarPedidoVideo,
  GENERATED_DIR_DEFAULT
};
