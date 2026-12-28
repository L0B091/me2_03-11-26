/*
 * ESTADO EN VIVO DEL TURNO DE /chat (barra de estado del chat principal de Android).
 * Guarda en memoria, por usuario + requestId, qué está haciendo ME2 en este momento
 * ("Pensando…", "Buscando en internet…", "Generando imagen…", …). El teléfono lo consulta
 * con GET /chat/status mientras espera la respuesta. Liviano: nunca rompe el chat.
 */
import { AsyncLocalStorage } from "node:async_hooks";

export const TTL_MS = 2 * 60 * 1000;
const MAX_ENTRADAS = 2000;

export const ETAPAS = Object.freeze({
  pensando: "Pensando…",
  memoria: "Revisando memoria…",
  web: "Buscando en internet…",
  datos: "Consultando datos…",
  imagen_entrada: "Analizando imagen…",
  imagen: "Generando imagen…",
  video: "Generando video…",
  escribiendo: "Escribiendo respuesta…"
});

const als = new AsyncLocalStorage();
/** clave "usuario\u0000requestId" → entrada */
const turnos = new Map();
/** usuario → última entrada iniciada (consulta sin requestId) */
const ultimoPorUsuario = new Map();

const RE_REQUEST_ID = /^[A-Za-z0-9._:-]{1,80}$/;

export function normalizarRequestId(raw) {
  const s = String(raw ?? "").trim();
  return RE_REQUEST_ID.test(s) ? s : null;
}

const clave = (userId, requestId) => String(userId || "anonimo") + "\u0000" + (requestId || "");

export function limpiarVencidos(ahora = Date.now()) {
  for (const [k, e] of turnos) if (e.expiraEn <= ahora) turnos.delete(k);
  for (const [u, e] of ultimoPorUsuario) if (e.expiraEn <= ahora) ultimoPorUsuario.delete(u);
  // Tope de seguridad ante abuso: se descartan las más viejas.
  while (turnos.size > MAX_ENTRADAS) turnos.delete(turnos.keys().next().value);
}

function nuevaEntrada(userId, requestId, ahora) {
  return {
    userId: String(userId || "anonimo"),
    requestId: requestId || null,
    active: true,
    stage: "pensando",
    label: ETAPAS.pensando,
    updatedAt: ahora,
    expiraEn: ahora + TTL_MS
  };
}

/** Arranca (o reinicia) el seguimiento de un turno. Devuelve la entrada. */
export function iniciarTurno(userId, requestId, ahora = Date.now()) {
  limpiarVencidos(ahora);
  const id = normalizarRequestId(requestId);
  const entrada = nuevaEntrada(userId, id, ahora);
  if (id) turnos.set(clave(userId, id), entrada);
  ultimoPorUsuario.set(String(userId || "anonimo"), entrada);
  return entrada;
}

/** Ejecuta fn con la entrada como turno actual (las etapas del orquestador la actualizan). */
export function correrConTurno(entrada, fn) {
  return als.run(entrada || null, fn);
}

/** Cambia la etapa del turno actual (si hay uno). etapa = clave de ETAPAS. */
export function marcarEtapa(etapa, ahora = Date.now()) {
  const entrada = als.getStore();
  if (!entrada || !entrada.active || !ETAPAS[etapa]) return false;
  entrada.stage = etapa;
  entrada.label = ETAPAS[etapa];
  entrada.updatedAt = ahora;
  entrada.expiraEn = ahora + TTL_MS;
  return true;
}

/** Marca el turno como terminado (respuesta enviada o error). */
export function terminarTurno(entrada, ahora = Date.now()) {
  if (!entrada) return;
  entrada.active = false;
  entrada.updatedAt = ahora;
  entrada.expiraEn = ahora + TTL_MS;
}

/**
 * Estado para GET /chat/status. Solo turnos del mismo usuario (nunca de otro).
 * Con requestId: ese turno. Sin requestId: el último turno del usuario.
 */
export function consultarEstado(userId, requestId, ahora = Date.now()) {
  limpiarVencidos(ahora);
  const id = normalizarRequestId(requestId);
  const entrada = id ? turnos.get(clave(userId, id)) : ultimoPorUsuario.get(String(userId || "anonimo"));
  if (!entrada || entrada.expiraEn <= ahora) return { active: false, label: "", stage: "", updatedAt: 0 };
  return { active: Boolean(entrada.active), label: entrada.label, stage: entrada.stage, updatedAt: entrada.updatedAt };
}

export function _tamano() { return turnos.size; }
export function _reset() { turnos.clear(); ultimoPorUsuario.clear(); }


/** Allowlist de reaccionUsuario (reacción de ME2 sobre la burbuja del usuario). */
export const REACCIONES_USUARIO = Object.freeze(["❤️", "👍", "😂", "😮", "🔥", "😢"]);
export function reaccionUsuarioPermitida(emoji) {
  const t = String(emoji ?? "").trim();
  if (!t) return null;
  const sinVs = t.replace(/\uFE0F/g, "");
  return REACCIONES_USUARIO.find(e => e === t || e.replace(/\uFE0F/g, "") === sinVs) || null;
}

export default { reaccionUsuarioPermitida, REACCIONES_USUARIO, _reset, _tamano, TTL_MS, ETAPAS, normalizarRequestId, iniciarTurno, correrConTurno, marcarEtapa, terminarTurno, consultarEstado, limpiarVencidos };
