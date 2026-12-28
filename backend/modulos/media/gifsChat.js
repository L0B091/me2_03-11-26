// gifsChat.js — Catálogo de GIFs para el chat principal gestionados por el mismo orquestador del avatar.
// Categorías separadas: "general" y "adulto" (estrictamente restringida a modoAdulto === true).
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import storage from "../../utils/jsonStorage.js";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
export const CHAT_GIFS_DIR_DEFAULT = path.resolve(__dirname, "../../media/chat-gifs");
const CATEGORIAS_VALIDAS = new Set(["general", "adulto"]);
const NAMESPACE_HIST = "chat_gifs_hist";
const SIN_REPETIR = 5;

function normalizar(texto = "") {
  return String(texto || "").toLowerCase().normalize("NFD").replace(/[\u0300-\u036f]/g, "");
}

export function cargarCatalogoGifs(catalogDir = process.env.ME2_CHAT_GIFS_DIR || CHAT_GIFS_DIR_DEFAULT) {
  const rutaCatalogo = path.join(catalogDir, "catalog.json");
  try {
    const raw = fs.readFileSync(rutaCatalogo, "utf8");
    const parsed = JSON.parse(raw);
    const items = Array.isArray(parsed?.items) ? parsed.items : [];
    return items.filter(it =>
      it &&
      typeof it.id === "string" && it.id.trim() &&
      typeof it.archivo === "string" && /^[a-zA-Z0-9_-]{1,120}\.(gif|webp)$/i.test(it.archivo) &&
      CATEGORIAS_VALIDAS.has(it.categoria)
    ).map(it => ({
      id: it.id.trim(),
      archivo: it.archivo.trim(),
      categoria: it.categoria,
      tags: Array.isArray(it.tags) ? it.tags.map(String).filter(Boolean) : [],
      emociones: Array.isArray(it.emociones) ? it.emociones.map(String).filter(Boolean) : []
    }));
  } catch {
    return [];
  }
}

/**
 * Selecciona un GIF del catálogo para acompañar una respuesta del chat principal.
 * REGLA ESTRICTA: los GIFs con categoria === "adulto" SOLO son elegibles si modoAdulto === true.
 */
export function seleccionarGifChat({
  mensaje = "",
  respuesta = "",
  emocion = null,
  modoAdulto = false,
  userId = null,
  catalogDir = process.env.ME2_CHAT_GIFS_DIR || CHAT_GIFS_DIR_DEFAULT,
  persistir = true,
  verificarArchivo = true
} = {}) {
  const items = cargarCatalogoGifs(catalogDir);
  if (!items.length) return null;

  // Gating estricto de modo adulto
  const elegibles = items.filter(it => {
    if (it.categoria === "adulto" && modoAdulto !== true) return false;
    if (verificarArchivo) {
      const resuelto = resolverArchivoGifChat(it.categoria, it.archivo, catalogDir);
      if (!resuelto) return false;
    }
    return true;
  });
  if (!elegibles.length) return null;

  const recientes = userId
    ? (storage.readUserData(NAMESPACE_HIST, userId, { ultimos: [] }).ultimos || []).slice(-SIN_REPETIR)
    : [];
  const texto = normalizar(`${mensaje} ${respuesta}`);
  const emoNorm = normalizar(emocion || "");

  let mejor = null;
  let mejorScore = 0;

  for (const item of elegibles) {
    if (recientes.includes(item.id) && elegibles.length > 1) continue;
    let score = 0;
    for (const tag of item.tags) {
      const t = normalizar(tag);
      if (t && texto.includes(t)) score += 3;
    }
    for (const emo of item.emociones) {
      const e = normalizar(emo);
      if (e && emoNorm && (emoNorm === e || emoNorm.includes(e))) score += 2;
    }
    // En modo adulto, priorizar ligeramente los GIFs de categoría adulto si coinciden
    if (modoAdulto === true && item.categoria === "adulto" && score > 0) score += 1;

    if (score > mejorScore) {
      mejorScore = score;
      mejor = item;
    }
  }

  if (!mejor || mejorScore <= 0) return null;

  if (userId && persistir) {
    const prev = storage.readUserData(NAMESPACE_HIST, userId, { ultimos: [] }).ultimos || [];
    storage.writeUserData(NAMESPACE_HIST, userId, { ultimos: [...prev, mejor.id].slice(-20) });
  }

  return {
    id: mejor.id,
    categoria: mejor.categoria,
    archivo: mejor.archivo,
    url: `/media/chat-gifs/${mejor.categoria}/${mejor.archivo}`,
    tags: mejor.tags,
    emociones: mejor.emociones
  };
}

/** Resuelve de forma segura un GIF en backend/media/chat-gifs/<categoria>/<archivo> (anti path traversal). */
export function resolverArchivoGifChat(categoria, filename, catalogDir = process.env.ME2_CHAT_GIFS_DIR || CHAT_GIFS_DIR_DEFAULT) {
  const cat = String(categoria || "");
  const nombre = String(filename || "");
  if (!CATEGORIAS_VALIDAS.has(cat)) return null;
  if (!/^[a-zA-Z0-9_-]{1,120}\.(gif|webp)$/i.test(nombre)) return null;
  if (path.basename(nombre) !== nombre || /[\\/\0]|\.\./.test(nombre)) return null;
  const base = path.resolve(catalogDir, cat);
  const ruta = path.resolve(base, nombre);
  if (!ruta.startsWith(base + path.sep)) return null;
  if (!fs.existsSync(ruta) || !fs.statSync(ruta).isFile()) return null;
  const mimeType = nombre.toLowerCase().endsWith(".webp") ? "image/webp" : "image/gif";
  return { ruta, categoria: cat, mimeType, filename: nombre };
}

export default {
  CHAT_GIFS_DIR_DEFAULT,
  cargarCatalogoGifs,
  seleccionarGifChat,
  resolverArchivoGifChat
};
