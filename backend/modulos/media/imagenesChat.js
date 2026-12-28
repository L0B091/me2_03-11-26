// imagenesChat.js — Visión (Ollama qwen3-vl / OpenAI multimodal) y generación de imágenes (ComfyUI / API) para el chat principal.
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import comfyui from "./comfyui.js";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
export const GENERATED_DIR_DEFAULT = path.resolve(__dirname, "../../media/generated");

export const MIME_PERMITIDOS = new Set(["image/jpeg", "image/png", "image/webp", "image/gif"]);
export const MAX_IMAGENES_POR_TURNO = 4;
export const MAX_BASE64_CHARS = 2_400_000; // ~1.8 MB en binario
const RE_DATA_URI = /^data:(image\/[a-z0-9.+-]+);base64,(.+)$/is;
const RE_BASE64 = /^[A-Za-z0-9+/=\r\n]+$/;

// Conteo simple en memoria por usuario/día si se configura ME2_IMAGE_GEN_DAILY_LIMIT (> 0). Por defecto 0 = sin límite.
const usoDiario = new Map();

function claveDia(userId) {
  const hoy = new Date().toISOString().slice(0, 10);
  return `${userId || "anonimo"}:${hoy}`;
}

export function verificarLimiteGeneracion(userId) {
  const limite = Math.max(0, Number(process.env.ME2_IMAGE_GEN_DAILY_LIMIT || 0));
  if (!limite) return { permitido: true, limite: 0, usados: 0 };
  const usados = usoDiario.get(claveDia(userId)) || 0;
  return { permitido: usados < limite, limite, usados };
}

function registrarUsoGeneracion(userId) {
  const k = claveDia(userId);
  usoDiario.set(k, (usoDiario.get(k) || 0) + 1);
}

/**
 * Valida y normaliza una o varias imágenes enviadas en /chat (imagenBase64 o imagenes[]).
 * Nunca incluye el base64 en mensajes de error.
 */
export function normalizarImagenesEntrada(body = {}) {
  const crudas = [];
  if (typeof body.imagenBase64 === "string" && body.imagenBase64.trim()) {
    crudas.push({ base64: body.imagenBase64, mimeType: body.imagenMimeType || "image/jpeg" });
  }
  if (Array.isArray(body.imagenes)) {
    for (const item of body.imagenes) {
      if (typeof item === "string" && item.trim()) {
        crudas.push({ base64: item, mimeType: "image/jpeg" });
      } else if (item && typeof item === "object" && typeof item.base64 === "string" && item.base64.trim()) {
        crudas.push({ base64: item.base64, mimeType: item.mimeType || "image/jpeg" });
      }
    }
  }
  if (!crudas.length) return { imagenes: [] };
  if (crudas.length > MAX_IMAGENES_POR_TURNO) {
    return { error: `Máximo ${MAX_IMAGENES_POR_TURNO} imágenes por mensaje`, status: 400 };
  }
  const imagenes = [];
  for (const raw of crudas) {
    let b64 = String(raw.base64 || "").trim();
    let mime = String(raw.mimeType || "image/jpeg").trim().toLowerCase();
    const m = b64.match(RE_DATA_URI);
    if (m) {
      mime = m[1].toLowerCase();
      b64 = m[2].trim();
    }
    if (mime === "image/jpg") mime = "image/jpeg";
    if (!MIME_PERMITIDOS.has(mime)) {
      return { error: "Formato de imagen no soportado (usá JPG, PNG, WebP o GIF)", status: 400 };
    }
    b64 = b64.replace(/\s+/g, "");
    if (!b64 || b64.length > MAX_BASE64_CHARS) {
      return { error: "Imagen demasiado grande", status: 413 };
    }
    if (!RE_BASE64.test(b64)) {
      return { error: "Imagen base64 inválida", status: 400 };
    }
    imagenes.push({ base64: b64, mimeType: mime });
  }
  return { imagenes };
}

export function configVision() {
  const model = String(process.env.ME2_VISION_MODEL || "qwen3-vl").trim();
  const explicitUrl = String(process.env.ME2_VISION_URL || "").trim().replace(/\/+$/, "");
  const ollamaUrl = String(process.env.OLLAMA_URL || "").trim().replace(/\/+$/, "");
  const dolphinUrl = String(process.env.DOLPHIN_URL || "").trim().replace(/\/+$/, "");
  const base = explicitUrl || ollamaUrl || dolphinUrl || "http://127.0.0.1:11434";
  const apiKey = String(process.env.ME2_VISION_API_KEY || process.env.DOLPHIN_API_KEY || "").trim();
  const timeoutMs = Math.max(5000, Number(process.env.ME2_VISION_TIMEOUT_MS || 90000));
  const protoEnv = String(process.env.ME2_VISION_PROTOCOL || "").trim().toLowerCase();
  const isOpenAI = protoEnv === "openai" || (protoEnv !== "ollama" && /(\/v\d+(beta\d*)?|\/openai|\/chat\/completions)$/.test(base));
  return { model, base, apiKey, timeoutMs, isOpenAI };
}

/**
 * Envía el turno con imágenes al modelo de visión (Ollama /api/chat con qwen3-vl o endpoint OpenAI-compatible).
 */
export async function consultarVision(mensajes = [], imagenes = [], opciones = {}) {
  const cfg = configVision();
  const model = opciones.model || cfg.model;
  const fetchImpl = opciones.fetchImpl || fetch;
  const headers = { "Content-Type": "application/json" };
  if (cfg.apiKey) headers.Authorization = `Bearer ${cfg.apiKey}`;

  const textoFinal = mensajes.length ? String(mensajes[mensajes.length - 1]?.content || "") : "Describí esta imagen.";
  const previos = mensajes.slice(0, -1).map(m => ({ role: m.role, content: String(m.content || "") }));

  try {
    let url;
    let body;
    if (cfg.isOpenAI) {
      url = /\/chat\/completions$/.test(cfg.base) ? cfg.base : `${cfg.base}/chat/completions`;
      const parts = [{ type: "text", text: textoFinal || "Describí esta imagen." }];
      for (const img of imagenes) {
        parts.push({ type: "image_url", image_url: { url: `data:${img.mimeType};base64,${img.base64}` } });
      }
      body = {
        model,
        messages: [...previos, { role: "user", content: parts }],
        max_tokens: Number(opciones.maxTokens || process.env.ME2_VISION_MAX_TOKENS || 700),
        stream: false
      };
    } else {
      const ollamaBase = cfg.base.replace(/\/api\/chat$/, "");
      url = `${ollamaBase}/api/chat`;
      body = {
        model,
        stream: false,
        messages: [
          ...previos,
          { role: "user", content: textoFinal || "Describí esta imagen.", images: imagenes.map(i => i.base64) }
        ]
      };
    }

    const res = await fetchImpl(url, {
      method: "POST",
      headers,
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(opciones.timeoutMs || cfg.timeoutMs)
    });
    const raw = await res.text();
    let data = null;
    try { data = raw ? JSON.parse(raw) : null; } catch { data = null; }

    if (!res.ok) {
      return {
        used: false,
        model,
        reason: `http_${res.status}`,
        respuesta: `Recibí tu imagen, pero el modelo de visión (${model}) devolvió un error (HTTP ${res.status}). Probá de nuevo cuando Ollama esté listo en la PC.`
      };
    }

    const respuesta = cfg.isOpenAI
      ? String(data?.choices?.[0]?.message?.content || "").trim()
      : String(data?.message?.content || data?.response || "").trim();

    if (!respuesta) {
      return {
        used: false,
        model,
        reason: "respuesta_vacia",
        respuesta: `Recibí tu imagen, pero ${model} no devolvió descripción. Probá mandármela de nuevo con una pregunta corta.`
      };
    }
    return { used: true, model, respuesta };
  } catch (err) {
    return {
      used: false,
      model,
      reason: err?.name || "error_red",
      respuesta: `Recibí tu imagen, pero ahora mismo no pude conectar con el modelo de visión (${model}) en tu PC. Verificá que Ollama esté corriendo y volvé a intentarlo.`
    };
  }
}

// ---------------------------------------------------------------- generación de imágenes
const RE_PEDIDO_IMAGEN = /(?:^|\b)(?:crea(?:me)?|creá(?:me)?|genera(?:me)?|generá(?:me)?|dibuja(?:me)?|dibujá(?:me)?|hace(?:me)?|hacé(?:me)?|ilustra(?:me)?|ilustrá(?:me)?|pinta(?:me)?|pintá(?:me)?|armame|armá(?:me)?|generate|draw|create)\s+(?:una?|un|otra|otro)?\s*(?:imagen|foto|ilustraci[oó]n|dibujo|retrato|arte|poster|p[oó]ster|logo|variaci[oó]n\s+de\s+(?:esta\s+)?imagen|picture|image)(?:\s+(?:de|del|de\s+la|con|sobre|estilo|:))?\s*(.+)?$/i;
const RE_SOLO_CODIGO = /\b(?:archivo|c[oó]digo|funci[oó]n|clase|script|endpoint|html|kotlin|javascript|android)\b/i;

export function detectarPedidoGeneracionImagen(mensaje = "") {
  const texto = String(mensaje || "").trim();
  if (!texto || texto.length < 6) return null;
  if (RE_SOLO_CODIGO.test(texto) && !/\b(?:imagen|foto|dibujo|ilustraci[oó]n|variaci[oó]n)\b/i.test(texto)) return null;
  const m = texto.match(RE_PEDIDO_IMAGEN);
  if (!m) return null;
  const prompt = String(m[1] || texto).replace(/^[:\s-]+/, "").trim();
  return { prompt: prompt || texto };
}

function extDesdeMime(mime = "image/png") {
  if (mime === "image/jpeg") return "jpg";
  if (mime === "image/webp") return "webp";
  return "png";
}

function guardarImagenGenerada(buffer, mimeType, outputDir = GENERATED_DIR_DEFAULT) {
  fs.mkdirSync(outputDir, { recursive: true });
  const id = `gen_${Date.now()}_${crypto.randomBytes(4).toString("hex")}`;
  const filename = `${id}.${extDesdeMime(mimeType)}`;
  const fullPath = path.join(outputDir, filename);
  fs.writeFileSync(fullPath, buffer);
  return { filename, fullPath, imagenUrl: `/media/generated/${filename}` };
}

async function intentarApiImagenes(prompt, { fetchImpl, outputDir, timeoutMs }) {
  const apiUrl = String(process.env.ME2_IMAGE_API_URL || "").trim().replace(/\/+$/, "");
  if (!apiUrl) return null;
  const apiKey = String(process.env.ME2_IMAGE_API_KEY || "").trim();
  const model = String(process.env.ME2_IMAGE_API_MODEL || "gpt-image-1").trim();
  const headers = { "Content-Type": "application/json" };
  if (apiKey) headers.Authorization = `Bearer ${apiKey}`;
  const url = /\/images\/generations$/.test(apiUrl) ? apiUrl : `${apiUrl}/images/generations`;
  const res = await fetchImpl(url, {
    method: "POST",
    headers,
    body: JSON.stringify({ model, prompt, n: 1, size: "1024x1024", response_format: "b64_json" }),
    signal: AbortSignal.timeout(timeoutMs)
  });
  if (!res.ok) throw new Error(`image_api_http_${res.status}`);
  const data = await res.json();
  const b64 = data?.data?.[0]?.b64_json;
  if (!b64) throw new Error("image_api_sin_b64");
  const buffer = Buffer.from(b64, "base64");
  const mimeType = "image/png";
  const saved = guardarImagenGenerada(buffer, mimeType, outputDir);
  return { ok: true, provider: "image_api", mediaTipo: "image", ...saved, imagenBase64: b64, mimeType, prompt };
}

function resultadoImagenComfy(out, prompt, outputDir) {
  const saved = comfyui.guardarMedioGenerado(out.buffer, out.mimeType, out.origen, outputDir);
  return {
    ok: true,
    provider: "comfyui",
    mediaTipo: "image",
    filename: saved.filename,
    fullPath: saved.fullPath,
    imagenUrl: saved.url,
    imagenBase64: out.buffer.toString("base64"),
    mimeType: out.mimeType,
    prompt
  };
}

/**
 * Genera una imagen para el chat.
 * 1) ComfyUI local (modelo de la PC) si responde: es el generador principal.
 * 2) Si ComfyUI está apagado o falla y hay ME2_IMAGE_API_URL, usa esa API.
 * 3) Si nada está activo, aviso claro en español, sin romper el chat.
 */
export async function generarImagen(prompt, opciones = {}) {
  const userId = opciones.userId || "anonimo";
  const limite = verificarLimiteGeneracion(userId);
  if (!limite.permitido) {
    return {
      ok: false,
      limiteAlcanzado: true,
      prompt,
      mensaje: `Alcanzaste el límite diario de ${limite.limite} imágenes generadas por hoy.`
    };
  }
  const fetchImpl = opciones.fetchImpl || fetch;
  const outputDir = opciones.outputDir || process.env.ME2_GENERATED_MEDIA_DIR || GENERATED_DIR_DEFAULT;
  const pollIntervalMs = opciones.pollIntervalMs ?? 800;
  const timeoutImagen = Number(opciones.timeoutMs) > 0 ? Number(opciones.timeoutMs) : undefined;

  const rc = await comfyui.generateImageWithComfyUI(prompt, {
    fetchImpl,
    comfyUrl: opciones.comfyUrl,
    pollIntervalMs,
    timeoutMs: timeoutImagen,
    intentarSinSondeo: true
  });
  if (rc.ok && rc.mediaTipo === "image") {
    registrarUsoGeneracion(userId);
    return resultadoImagenComfy(rc, prompt, outputDir);
  }
  if (rc.ok && rc.mediaTipo === "video") {
    // Un workflow de imagen personalizado devolvió una animación: se entrega como video.
    registrarUsoGeneracion(userId);
    return resultadoVideoComfy(rc, prompt, outputDir);
  }

  if (process.env.ME2_IMAGE_API_URL) {
    try {
      const timeoutMs = timeoutImagen || Number(process.env.ME2_IMAGE_GEN_TIMEOUT_MS || 45000);
      const r = await intentarApiImagenes(prompt, { fetchImpl, outputDir, timeoutMs });
      if (r?.ok) {
        registrarUsoGeneracion(userId);
        return r;
      }
    } catch { /* sin API disponible */ }
  }

  if (rc.offline) {
    return {
      ok: false,
      unavailable: true,
      prompt,
      mensaje: "La generación de imágenes ya está lista en ME2, pero el generador local de tu PC no está activo ahora. Prendelo en la PC y volvé a pedirme la imagen acá en el chat."
    };
  }
  return {
    ok: false,
    unavailable: true,
    prompt,
    reason: rc.reason,
    mensaje: "El generador de imágenes de tu PC respondió, pero no pudo terminar esta imagen. Probá de nuevo en un momento o con otra descripción."
  };
}

function resultadoVideoComfy(out, prompt, outputDir) {
  const saved = comfyui.guardarMedioGenerado(out.buffer, out.mimeType, out.origen, outputDir);
  const animadoInline = out.mimeType === "image/gif" || out.mimeType === "image/webp";
  return {
    ok: true,
    provider: "comfyui",
    mediaTipo: "video",
    filename: saved.filename,
    fullPath: saved.fullPath,
    mediaUrl: saved.url,
    videoUrl: saved.url,
    // GIF / WebP animado: la app actual ya lo reproduce como burbuja GIF.
    gifUrl: animadoInline ? saved.url : null,
    mimeType: out.mimeType,
    prompt
  };
}

/**
 * Genera un video (txt2vid, o img2vid si llega una imagen adjunta) con el workflow
 * indicado en COMFYUI_VIDEO_WORKFLOW_PATH.
 */
export async function generarVideo(prompt, opciones = {}) {
  const userId = opciones.userId || "anonimo";
  const limite = verificarLimiteGeneracion(userId);
  if (!limite.permitido) {
    return { ok: false, limiteAlcanzado: true, prompt, mensaje: `Alcanzaste el límite diario de ${limite.limite} generaciones por hoy.` };
  }
  const outputDir = opciones.outputDir || process.env.ME2_GENERATED_MEDIA_DIR || GENERATED_DIR_DEFAULT;
  let inputImage = null;
  if (opciones.inputImage?.base64) {
    inputImage = { buffer: Buffer.from(opciones.inputImage.base64, "base64"), mimeType: opciones.inputImage.mimeType || "image/png" };
  } else if (opciones.inputImage?.buffer) {
    inputImage = opciones.inputImage;
  }
  const rv = await comfyui.generateVideoWithComfyUI(prompt, {
    fetchImpl: opciones.fetchImpl || fetch,
    comfyUrl: opciones.comfyUrl,
    pollIntervalMs: opciones.pollIntervalMs,
    videoTimeoutMs: opciones.videoTimeoutMs,
    inputImage,
    intentarSinSondeo: true
  });
  if (rv.ok) {
    registrarUsoGeneracion(userId);
    if (rv.mediaTipo === "image") {
      const img = resultadoImagenComfy(rv, prompt, outputDir);
      return img;
    }
    return resultadoVideoComfy(rv, prompt, outputDir);
  }
  if (rv.deshabilitado) {
    return { ok: false, deshabilitado: true, prompt, mensaje: "La generación de video no está disponible por ahora." };
  }
  if (rv.sinWorkflow) {
    return {
      ok: false,
      unavailable: true,
      prompt,
      reason: rv.reason,
      mensaje: "Puedo generar videos desde el chat, pero todavía falta indicarle a ME2 qué flujo de video usar en tu PC: exportá tu workflow de video en formato API y apuntá la variable COMFYUI_VIDEO_WORKFLOW_PATH del backend a ese archivo .json. Después volvé a pedirme el video."
    };
  }
  if (rv.faltaImagen) {
    return {
      ok: false,
      faltaImagen: true,
      prompt,
      mensaje: "Tu flujo de video anima una imagen. Adjuntá la imagen del personaje en el chat y pedime el video de nuevo."
    };
  }
  if (rv.offline) {
    return {
      ok: false,
      unavailable: true,
      prompt,
      mensaje: "El generador de video de tu PC no está activo ahora. Prendelo en la PC y volvé a pedirme el video acá en el chat."
    };
  }
  return {
    ok: false,
    unavailable: true,
    prompt,
    reason: rv.reason,
    mensaje: "El generador de video de tu PC respondió, pero no pudo terminar este video. Probá de nuevo en un momento o con otra descripción."
  };
}

/** Resuelve de forma segura un archivo generado en backend/media/generated/ (anti path traversal). */
export function resolverArchivoGenerado(filename, outputDir = process.env.ME2_GENERATED_MEDIA_DIR || GENERATED_DIR_DEFAULT) {
  const nombre = String(filename || "");
  if (!/^[a-zA-Z0-9_-]{4,120}\.(png|jpe?g|webp|gif|mp4|webm|mov)$/i.test(nombre)) return null;
  if (path.basename(nombre) !== nombre || /[\\/\0]|\.\./.test(nombre)) return null;
  const base = path.resolve(outputDir);
  const ruta = path.resolve(base, nombre);
  if (!ruta.startsWith(base + path.sep)) return null;
  if (!fs.existsSync(ruta) || !fs.statSync(ruta).isFile()) return null;
  const ext = path.extname(nombre).toLowerCase();
  const mimes = { ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".webp": "image/webp", ".gif": "image/gif", ".mp4": "video/mp4", ".webm": "video/webm", ".mov": "video/quicktime" };
  const mimeType = mimes[ext] || "image/png";
  return { ruta, mimeType, filename: nombre };
}

export default {
  GENERATED_DIR_DEFAULT,
  normalizarImagenesEntrada,
  configVision,
  consultarVision,
  detectarPedidoGeneracionImagen,
  generarImagen,
  generarVideo,
  detectarPedidoVideo: comfyui.detectarPedidoVideo,
  videoComfyHabilitado: comfyui.videoComfyHabilitado,
  resolverArchivoGenerado,
  verificarLimiteGeneracion
};
