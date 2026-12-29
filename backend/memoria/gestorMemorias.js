// gestorMemorias.js
// Recuerdos del usuario uno por uno (nombre, ciudad, gustos, disgustos, hechos),
// con id estable, fecha, origen ("yo" o "ME2") y escritura atómica.
// Vive sobre memoriaConversacional.js: guarda la lista en `recuerdos` dentro de
// backend/data/memoria_llm/<userId>.json y mantiene espejados los campos
// históricos (nombre, ciudad, gustos, disgustos, hechos) para no romper al resto.
import crypto from "crypto";
import memoriaConversacional from "./memoriaConversacional.js";

export const CATEGORIAS = ["nombre", "ciudad", "gustos", "disgustos", "hechos"];
export const ORIGENES = ["yo", "ME2"];

const MAX_LARGO = { nombre: 80, ciudad: 80, gustos: 80, disgustos: 80, hechos: 240 };
const ORDEN = new Map(CATEGORIAS.map((c, i) => [c, i]));
const SUFIJO_FECHA = /\s*\(dicho el (\d{4}-\d{2}-\d{2})\)\s*$/i;
const ZONA = () => process.env.ME2_TZ || "America/Argentina/Buenos_Aires";

function errorValidacion(mensaje, codigo = "MEMORIA_INVALIDA") {
  const error = new Error(mensaje);
  error.code = codigo;
  return error;
}

function limpiar(valor) {
  return String(valor).replace(/\s+/g, " ").trim();
}

function clave(valor) {
  return limpiar(valor).toLocaleLowerCase("es");
}

function fechaLocal(iso) {
  const d = new Date(iso);
  if (!Number.isFinite(d.getTime())) return new Date().toLocaleDateString("en-CA", { timeZone: ZONA() });
  return d.toLocaleDateString("en-CA", { timeZone: ZONA() });
}

function normalizarValor(categoria, valor) {
  if (typeof valor !== "string") throw errorValidacion("El valor tiene que ser texto");
  let v = limpiar(valor);
  if (categoria === "hechos") v = v.replace(SUFIJO_FECHA, "").trim();
  if (!v) throw errorValidacion("El valor no puede estar vacío");
  if (/[\u0000-\u001f\u007f]/.test(v)) throw errorValidacion("El valor tiene caracteres inválidos");
  const max = MAX_LARGO[categoria] || 200;
  if (v.length > max) throw errorValidacion(`El valor supera los ${max} caracteres`);
  return v;
}

function normalizarCategoria(categoria) {
  if (typeof categoria !== "string" || !CATEGORIAS.includes(categoria)) {
    throw errorValidacion(`Categoría inválida. Válidas: ${CATEGORIAS.join(", ")}`);
  }
  return categoria;
}

function normalizarOrigen(origen, porDefecto = "yo") {
  if (origen === undefined || origen === null || origen === "") return porDefecto;
  if (origen === "ME2" || origen === "me2") return "ME2";
  if (origen === "yo") return "yo";
  throw errorValidacion('Origen inválido. Válidos: "yo" o "ME2"');
}

function nuevoId(prefijo = "rec_") {
  return `${prefijo}${crypto.randomBytes(6).toString("hex")}`;
}

function idMigrado(categoria, valor) {
  const hash = crypto.createHash("sha1").update(`${categoria}|${clave(valor)}`).digest("hex").slice(0, 16);
  return `rec_m_${hash}`;
}

function isoValido(valor, porDefecto) {
  const d = new Date(valor);
  return Number.isFinite(d.getTime()) ? d.toISOString() : porDefecto;
}

function entradaLegacy(categoria, valor, fecha) {
  let v = limpiar(valor);
  let creado = fecha;
  if (categoria === "hechos") {
    const m = v.match(SUFIJO_FECHA);
    if (m) {
      v = v.replace(SUFIJO_FECHA, "").trim();
      if (/^\d{4}-\d{2}-\d{2}$/.test(m[1])) creado = `${m[1]}T12:00:00.000Z`;
    }
  }
  return { categoria, valor: v, fecha: creado };
}

// Sanea lo que haya en disco sin perder datos válidos.
function sanearRecuerdos(lista, porDefecto) {
  const out = [];
  const vistos = new Set();
  for (const item of Array.isArray(lista) ? lista : []) {
    if (!item || typeof item !== "object") continue;
    if (!CATEGORIAS.includes(item.categoria)) continue;
    if (typeof item.valor !== "string") continue;
    let valor;
    try { valor = normalizarValor(item.categoria, item.valor); } catch { continue; }
    const k = `${item.categoria}|${clave(valor)}`;
    if (vistos.has(k)) continue;
    vistos.add(k);
    const fecha = isoValido(item.fecha ?? item.creado, porDefecto);
    const rec = {
      id: typeof item.id === "string" && item.id.trim() ? item.id.trim() : idMigrado(item.categoria, valor),
      categoria: item.categoria,
      valor,
      origen: item.origen === "ME2" || item.origen === "me2" ? "ME2" : "yo",
      fecha,
      actualizado: isoValido(item.actualizado, fecha)
    };
    out.push(rec);
  }
  // ids repetidos: se conserva el primero y se le da id nuevo al duplicado
  const ids = new Set();
  for (const rec of out) {
    if (ids.has(rec.id)) rec.id = nuevoId();
    ids.add(rec.id);
  }
  return out;
}

function ordenar(lista) {
  // stable sort: agrupa por categoría conservando el orden de carga/alta dentro de cada una
  return [...lista].sort((a, b) => ORDEN.get(a.categoria) - ORDEN.get(b.categoria));
}

function fechaDeHecho(rec) {
  return `${rec.valor} (dicho el ${fechaLocal(rec.fecha)})`;
}

function espiarLegacy(recuerdos) {
  const de = (cat) => ordenar(recuerdos).filter(r => r.categoria === cat);
  const nombres = de("nombre");
  const ciudades = de("ciudad");
  const ultimo = (lista) => lista.length ? lista[lista.length - 1].valor : null;
  return {
    nombre: ultimo(nombres),
    ciudad: ultimo(ciudades),
    gustos: de("gustos").map(r => r.valor),
    disgustos: de("disgustos").map(r => r.valor),
    hechos: de("hechos").map(fechaDeHecho)
  };
}

function igualLista(a, b) {
  return JSON.stringify(Array.isArray(a) ? a : []) === JSON.stringify(Array.isArray(b) ? b : []);
}

// Lee, migra/reconcilia con los campos históricos y persiste si cambió algo.
function cargar(userId, { escribir = true } = {}) {
  if (!userId) return { recuerdos: [], memoria: null, cambio: false };
  const actual = memoriaConversacional.obtener(userId);
  const porDefecto = isoValido(actual.actualizado, new Date().toISOString());
  let recuerdos = sanearRecuerdos(actual.recuerdos, porDefecto);
  let cambio = !Array.isArray(actual.recuerdos);

  const agregarMigrado = (categoria, valor, fecha) => {
    const v = limpiar(valor);
    if (!v) return;
    let limpio;
    try { limpio = normalizarValor(categoria, v); } catch { return; }
    recuerdos.push({
      id: idMigrado(categoria, limpio),
      categoria,
      valor: limpio,
      origen: "yo",
      fecha,
      actualizado: fecha
    });
    cambio = true;
  };

  // nombre y ciudad: un único valor espejado en los campos históricos.
  for (const cat of ["nombre", "ciudad"]) {
    const legacy = typeof actual[cat] === "string" ? limpiar(actual[cat]) : "";
    const existentes = recuerdos.filter(r => r.categoria === cat);
    if (!legacy) {
      if (existentes.length) {
        recuerdos = recuerdos.filter(r => r.categoria !== cat);
        cambio = true;
      }
      continue;
    }
    if (!existentes.length) {
      agregarMigrado(cat, legacy, porDefecto);
    } else if (!existentes.some(r => clave(r.valor) === clave(legacy))) {
      // Otro módulo (onboarding, registrar) cambió el nombre/ciudad: se corrige el último.
      const ultimo = existentes[existentes.length - 1];
      ultimo.valor = legacy;
      ultimo.actualizado = new Date().toISOString();
      cambio = true;
    }
  }

  // listas: los campos históricos mandan en pertenencia (altas, bajas y cambios externos).
  for (const cat of ["gustos", "disgustos", "hechos"]) {
    const legacy = Array.isArray(actual[cat]) ? actual[cat].filter(x => typeof x === "string" && limpiar(x)) : [];
    const deseados = new Map();
    for (const raw of legacy) {
      const e = entradaLegacy(cat, raw, porDefecto);
      if (!e.valor) continue;
      let valor;
      try { valor = normalizarValor(cat, e.valor); } catch { continue; }
      const k = clave(valor);
      if (!deseados.has(k)) deseados.set(k, { valor, fecha: e.fecha });
    }
    const actuales = recuerdos.filter(r => r.categoria === cat);
    const actualesPorClave = new Map(actuales.map(r => [clave(r.valor), r]));
    // bajas: estaba en recuerdos y ya no está en el campo histórico
    for (const r of actuales) {
      if (!deseados.has(clave(r.valor))) {
        recuerdos = recuerdos.filter(x => x !== r);
        cambio = true;
      }
    }
    // altas nuevas del campo histórico
    for (const [k, d] of deseados) {
      const existente = actualesPorClave.get(k);
      if (!existente) {
        agregarMigrado(cat, d.valor, d.fecha);
      } else if (existente.valor !== d.valor) {
        // solo difieren mayúsculas/espacios: conserva el valor del gestor
      }
    }
  }

  // Normaliza fechas/orden y detecta cambios de representación.
  recuerdos = ordenar(recuerdos).map(r => ({
    id: r.id, categoria: r.categoria, valor: r.valor, origen: r.origen,
    fecha: isoValido(r.fecha, porDefecto), actualizado: isoValido(r.actualizado, r.fecha)
  }));
  if (!cambio && JSON.stringify(recuerdos) !== JSON.stringify(actual.recuerdos)) cambio = true;

  const legacy = espiarLegacy(recuerdos);
  if (!cambio) {
    for (const campo of ["nombre", "ciudad"]) {
      const a = actual[campo] ?? null;
      if (a !== legacy[campo]) { cambio = true; break; }
    }
    for (const campo of ["gustos", "disgustos", "hechos"]) {
      if (!igualLista(actual[campo], legacy[campo])) { cambio = true; break; }
    }
  }

  let memoria = actual;
  if (cambio && escribir) {
    memoria = memoriaConversacional.actualizarCampos(userId, { recuerdos, ...legacy });
  } else if (cambio) {
    memoria = { ...actual, recuerdos, ...legacy };
  }
  return { recuerdos, memoria, cambio };
}

function porId(recuerdos, id) {
  return recuerdos.find(r => r.id === id) || null;
}

export function listar(userId) {
  if (!userId) return [];
  return cargar(userId).recuerdos.map(r => ({ ...r }));
}

export function obtener(userId, id) {
  if (!userId || !id) return null;
  const r = porId(cargar(userId).recuerdos, String(id));
  return r ? { ...r } : null;
}

export function agregar(userId, datos = {}) {
  if (!userId) return null;
  const categoria = normalizarCategoria(datos.categoria);
  const valor = normalizarValor(categoria, datos.valor);
  const origen = normalizarOrigen(datos.origen, "yo");
  const { recuerdos } = cargar(userId);
  const repetido = recuerdos.find(r => r.categoria === categoria && clave(r.valor) === clave(valor));
  if (repetido) return { ...repetido };
  const ahora = new Date().toISOString();
  const recuerdo = { id: nuevoId(), categoria, valor, origen, fecha: ahora, actualizado: ahora };
  recuerdos.push(recuerdo);
  memoriaConversacional.actualizarCampos(userId, { recuerdos: ordenar(recuerdos), ...espiarLegacy(recuerdos) });
  return { ...recuerdo };
}

export function editar(userId, id, cambios = {}) {
  if (!userId) return null;
  const { recuerdos } = cargar(userId);
  const recuerdo = porId(recuerdos, String(id));
  if (!recuerdo) return null;
  const categoria = cambios.categoria !== undefined ? normalizarCategoria(cambios.categoria) : recuerdo.categoria;
  const valor = cambios.valor !== undefined ? normalizarValor(categoria, cambios.valor) : normalizarValor(categoria, recuerdo.valor);
  const origen = cambios.origen !== undefined ? normalizarOrigen(cambios.origen, recuerdo.origen) : recuerdo.origen;
  const choca = recuerdos.find(r => r !== recuerdo && r.categoria === categoria && clave(r.valor) === clave(valor));
  if (choca) throw errorValidacion("Ya existe un recuerdo igual en esa categoría", "MEMORIA_DUPLICADA");
  const cambio = categoria !== recuerdo.categoria || valor !== recuerdo.valor || origen !== recuerdo.origen;
  if (cambio) {
    recuerdo.categoria = categoria;
    recuerdo.valor = valor;
    recuerdo.origen = origen;
    recuerdo.actualizado = new Date().toISOString();
    memoriaConversacional.actualizarCampos(userId, { recuerdos: ordenar(recuerdos), ...espiarLegacy(recuerdos) });
  }
  return { ...recuerdo };
}

export function borrar(userId, id) {
  if (!userId) return false;
  const { recuerdos } = cargar(userId);
  const recuerdo = porId(recuerdos, String(id));
  if (!recuerdo) return false;
  const restantes = recuerdos.filter(r => r !== recuerdo);
  memoriaConversacional.actualizarCampos(userId, { recuerdos: ordenar(restantes), ...espiarLegacy(restantes) });
  return true;
}

// Migración explícita e idempotente de los datos actuales de un usuario.
export function migrar(userId) {
  if (!userId) return [];
  return cargar(userId).recuerdos.map(r => ({ ...r }));
}

export default { CATEGORIAS, ORIGENES, listar, obtener, agregar, editar, borrar, migrar };
