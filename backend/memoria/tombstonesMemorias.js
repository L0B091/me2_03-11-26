// tombstonesMemorias.js
// Funciones puras para los recuerdos borrados (tombstones): normalización, coincidencia
// y filtrado de memoria/historial/notas del teléfono. Sin acceso a disco (eso vive en gestorMemorias.js).

export const CATEGORIAS_MEMORIA = ["nombre", "ciudad", "gustos", "disgustos", "hechos"];

const SUFIJO_FECHA = /\s*\(dicho el \d{4}-\d{2}-\d{2}\)\s*/gi;

export function normalizarTexto(valor = "") {
  return String(valor)
    .replace(SUFIJO_FECHA, " ")
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, " ")
    .trim();
}

function contieneTexto(textoNorm, valorNorm) {
  if (!textoNorm || !valorNorm) return false;
  if (textoNorm === valorNorm) return true;
  if (valorNorm.length < 3) return false;
  let desde = 0;
  while (true) {
    const i = textoNorm.indexOf(valorNorm, desde);
    if (i === -1) return false;
    const antes = i === 0 ? "" : textoNorm[i - 1];
    const despues = i + valorNorm.length >= textoNorm.length ? "" : textoNorm[i + valorNorm.length];
    if ((!antes || antes === " ") && (!despues || despues === " ")) return true;
    desde = i + 1;
  }
}

export function sanearBorrados(lista) {
  const out = [];
  const vistos = new Set();
  for (const item of Array.isArray(lista) ? lista : []) {
    if (!item || typeof item !== "object") continue;
    if (!CATEGORIAS_MEMORIA.includes(item.categoria)) continue;
    if (typeof item.valor !== "string" || !item.valor.trim()) continue;
    const valor = item.valor.replace(SUFIJO_FECHA, " ").replace(/\s+/g, " ").trim();
    if (!valor) continue;
    const k = `${item.categoria}|${normalizarTexto(valor)}`;
    if (vistos.has(k)) continue;
    vistos.add(k);
    const fecha = Number.isFinite(Date.parse(item.fecha)) ? new Date(item.fecha).toISOString() : new Date().toISOString();
    out.push({ categoria: item.categoria, valor, fecha });
  }
  return out;
}

/** ¿El texto (hecho, nota, mensaje de historial, recuerdo de memoriaPersistente) menciona algo borrado? */
export function coincideTexto(borrados, texto) {
  if (!Array.isArray(borrados) || !borrados.length) return false;
  const t = normalizarTexto(texto);
  if (!t) return false;
  return borrados.some(b => contieneTexto(t, normalizarTexto(b?.valor)));
}

/** ¿Un valor estructurado está borrado? (igualdad normalizada del valor; no importa por qué categoría se guardó) */
export function coincideCategoria(borrados, _categoria, valor) {
  if (!Array.isArray(borrados) || !borrados.length) return false;
  const v = normalizarTexto(valor);
  if (!v) return false;
  return borrados.some(b => normalizarTexto(b?.valor) === v);
}

export function filtrarLista(borrados, categoria, lista) {
  if (!Array.isArray(lista)) return [];
  if (!Array.isArray(borrados) || !borrados.length) return [...lista];
  return lista.filter(v => typeof v === "string" && !coincideCategoria(borrados, categoria, v));
}

/** Devuelve una copia de la memoria (formato memoriaConversacional) sin los recuerdos borrados. */
export function filtrarMemoria(borrados, memoria) {
  if (!memoria || typeof memoria !== "object") return memoria;
  if (!Array.isArray(borrados) || !borrados.length) return memoria;
  const out = { ...memoria };
  for (const cat of ["nombre", "ciudad"]) {
    if (typeof out[cat] === "string" && coincideCategoria(borrados, cat, out[cat])) out[cat] = null;
  }
  for (const cat of ["gustos", "disgustos", "hechos"]) {
    if (Array.isArray(out[cat])) out[cat] = filtrarLista(borrados, cat, out[cat]);
  }
  return out;
}

/** Filtra el delta que se le devuelve al teléfono para que no re-guarde algo borrado. */
export function filtrarDelta(borrados, delta) {
  if (!delta || typeof delta !== "object") return delta;
  if (!Array.isArray(borrados) || !borrados.length) return delta;
  const out = { ...delta };
  for (const cat of ["gustos", "disgustos"]) {
    if (Array.isArray(out[cat])) out[cat] = out[cat].filter(v => typeof v === "string" && !coincideCategoria(borrados, cat, v));
  }
  if (Array.isArray(out.notas)) {
    out.notas = out.notas.filter(n => !coincideTexto(borrados, n?.texto || n));
  }
  return out;
}
