// backend/memoria/registrarActividad.js
// Registro de actividad del usuario (PERSISTENTE)

import memoriaPersistente from "./memoriaPersistente.js";

const MAX_HORAS = 12;
const MAX_GAP_MIN = 15;     // tope por hueco entre turnos
const SESION_GAP_MIN = 30;  // pausa mayor => nueva sesión
const BASE_TURNO_MIN = 1;   // base del primer turno de una sesión
const CLAVE_ACTIVIDAD = "__actividad_usuario__";
const CLAVE_ACTIVIDAD_LEGACY = "_actividad_usuario_";

/**
 * Estructura base de actividad
 */
function estructuraBase() {
  return {
    horasActivas: [],
    ultimaInteraccion: null,
    minutosInteraccion: 0,
    primeraInteraccion: null
  };
}

/**
 * Normaliza la estructura de actividad.
 */
function normalizarActividad(actividad) {
  if (!actividad || typeof actividad !== "object") {
    return estructuraBase();
  }

  const horas = Array.isArray(actividad.horasActivas)
    ? actividad.horasActivas
        .filter(h => Number.isInteger(h) && h >= 0 && h <= 23)
    : [];

  return {
    horasActivas: [...new Set(horas)]
      .sort((a, b) => a - b)
      .slice(-MAX_HORAS),

    ultimaInteraccion:
      Number.isFinite(actividad.ultimaInteraccion)
        ? actividad.ultimaInteraccion
        : null,

    minutosInteraccion:
      Number.isFinite(actividad.minutosInteraccion) && actividad.minutosInteraccion >= 0
        ? actividad.minutosInteraccion
        : 0,

    primeraInteraccion:
      Number.isFinite(actividad.primeraInteraccion)
        ? actividad.primeraInteraccion
        : null
  };
}

/**
 * Busca el registro especial de actividad.
 */
function obtenerRegistroActividad(memoria) {
  if (!Array.isArray(memoria)) {
    return null;
  }

  return memoria.find(
    item => item && (item.clave === CLAVE_ACTIVIDAD || item.clave === CLAVE_ACTIVIDAD_LEGACY)
  ) || null;
}

/**
 * Obtener actividad del usuario.
 */
function obtenerActividad(usuarioId) {
  if (!usuarioId) {
    return estructuraBase();
  }

  const memoria = memoriaPersistente.obtener(usuarioId);
  const registro = obtenerRegistroActividad(memoria);

  return normalizarActividad(registro?.actividad);
}

/**
 * Registrar actividad del usuario.
 *
 * La persistencia se actualiza mediante la operación
 * específica de actividad que implementaremos en
 * memoriaPersistente.js.
 */
function registrarActividad(usuarioId, fecha = new Date()) {
  if (!usuarioId || !(fecha instanceof Date) || Number.isNaN(fecha.getTime())) {
    return null;
  }

  const actividad = obtenerActividad(usuarioId);

  // Tiempo real de interacción acumulado: se suma el tiempo entre turnos consecutivos, con tope de
  // MAX_GAP_MIN por hueco (los días sin uso no cuentan). El primer turno de cada sesión (sin turno previo
  // o con más de SESION_GAP_MIN de pausa) suma una base de BASE_TURNO_MIN.
  const ahora = fecha.getTime();
  const previa = actividad.ultimaInteraccion;
  if (actividad.primeraInteraccion == null) actividad.primeraInteraccion = ahora;
  if (!Number.isFinite(previa) || ahora - previa > SESION_GAP_MIN * 60000 || ahora < previa) {
    actividad.minutosInteraccion += BASE_TURNO_MIN;
  } else {
    actividad.minutosInteraccion += Math.min((ahora - previa) / 60000, MAX_GAP_MIN);
  }
  actividad.minutosInteraccion = Math.round(actividad.minutosInteraccion * 1000) / 1000;

  const hora = fecha.getHours();

  if (!actividad.horasActivas.includes(hora)) {
    actividad.horasActivas.push(hora);
  }

  actividad.horasActivas = [...new Set(actividad.horasActivas)]
    .sort((a, b) => a - b)
    .slice(-MAX_HORAS);

  actividad.ultimaInteraccion = fecha.getTime();

  memoriaPersistente.actualizarActividad(
    usuarioId,
    actividad
  );

  return actividad;
}

/**
 * Calcula distancia circular entre dos horas.
 *
 * Ejemplo:
 * 23 → 00 = 1 hora
 */
function distanciaEntreHoras(a, b) {
  const diferencia = Math.abs(a - b);
  return Math.min(diferencia, 24 - diferencia);
}

/**
 * Verifica si el usuario está en horario activo.
 */
function esHorarioActivo(usuarioId, margen = 1) {
  if (!usuarioId || !Number.isFinite(margen) || margen < 0) {
    return false;
  }

  const actividad = obtenerActividad(usuarioId);

  if (!actividad.horasActivas.length) {
    return false;
  }

  const horaActual = new Date().getHours();

  return actividad.horasActivas.some(
    hora => distanciaEntreHoras(hora, horaActual) <= margen
  );
}

/**
 * Obtener última interacción.
 */
function obtenerUltimaInteraccion(usuarioId) {
  return obtenerActividad(usuarioId).ultimaInteraccion;
}

/**
 * Enlace psicológico determinístico a partir de las horas de interacción acumuladas.
 * 0–2 h exploratoria (0–25%), 2–10 h familiaridad (25–55%), 10–30 h recuerdos (55–80%),
 * 30 h+ confianza (80–100%, saturando suavemente hacia ~60 h).
 */
const TRAMOS_ENLACE = [
  { desde: 0, hasta: 2, p0: 0, p1: 25, etapa: "exploratoria" },
  { desde: 2, hasta: 10, p0: 25, p1: 55, etapa: "familiaridad" },
  { desde: 10, hasta: 30, p0: 55, p1: 80, etapa: "recuerdos" }
];
function calcularEnlace(horasInteraccion = 0) {
  const h = Number.isFinite(Number(horasInteraccion)) ? Math.max(0, Number(horasInteraccion)) : 0;
  for (const t of TRAMOS_ENLACE) {
    if (h < t.hasta) {
      const p = t.p0 + (t.p1 - t.p0) * ((h - t.desde) / (t.hasta - t.desde));
      return { porcentajeEnlace: Math.round(p), etapa: t.etapa };
    }
  }
  // 30 h => 80%; se acerca a 100% de forma asintótica (≈95% a las 60 h).
  const p = 100 - 20 * Math.exp(-(h - 30) / 20);
  return { porcentajeEnlace: Math.min(100, Math.round(p)), etapa: "confianza" };
}

/** Estado del vínculo para el turno: horas, porcentaje, etapa, días desde la primera interacción. */
function obtenerEstadoEnlace(usuarioId, ahora = Date.now()) {
  const a = usuarioId ? obtenerActividad(usuarioId) : estructuraBase();
  const horasInteraccion = Math.round((a.minutosInteraccion / 60) * 1000) / 1000;
  const { porcentajeEnlace, etapa } = calcularEnlace(horasInteraccion);
  const dias = a.primeraInteraccion ? Math.max(0, Math.floor((ahora - a.primeraInteraccion) / 86400000)) : 0;
  const intensidad = Math.max(1, Math.min(7, 1 + Math.round((porcentajeEnlace / 100) * 6)));
  return { horasInteraccion, porcentajeEnlace, etapa, dias, intensidad };
}

export default {
  registrarActividad,
  obtenerActividad,
  esHorarioActivo,
  obtenerUltimaInteraccion,
  calcularEnlace,
  obtenerEstadoEnlace
};