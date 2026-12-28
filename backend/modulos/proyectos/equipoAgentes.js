// equipoAgentes.js — Equipo de 4 agentes especializados para la sección «Proyectos» de ME2:
//   1. orquestador: ÚNICO agente con el que habla el usuario. Planifica, delega, supervisa (watchdog anti-bloqueo)
//      y redacta un reporte conciso para el agente principal de ME2.
//   2. backend: lee/escribe GitHub del usuario (solo cambios propuestos o autoCommit opcional), navega/busca en la web,
//      escribe código backend, APIs, esquemas y paquetes de datos. Solo interactúa con el Orquestador.
//   3. frontend: UI/pantallas/código cliente, lee/escribe GitHub, búsqueda web. Solo interactúa con el Orquestador.
//   4. publicidad: copy, campañas, lanzamiento/crecimiento, investigación web. Solo interactúa con el Orquestador.
//
// Todos comparten el mismo modelo local (qwen3-coder:30b) de forma estrictamente SECUENCIAL para no saturar la GPU.
// Nunca se loguean tokens de GitHub.

import crypto from "node:crypto";
import dolphinClient from "../../llm/dolphinClient.js";
import busquedaWeb from "../../herramientas/busquedaWeb.js";
import navegacionWeb from "../../herramientas/navegacionWeb.js";
import proyectosChat from "../premium/proyectosChat.js";
import conectoresApi from "./conectores.js";
import githubActions from "./githubActions.js";
import storage from "../../utils/jsonStorage.js";
import { textoPlano } from "../../utils/textoPlano.js";

export const ROLES_ESPECIALISTAS = Object.freeze(["backend", "frontend", "publicidad"]);
export const TODOS_LOS_ROLES = Object.freeze(["orquestador", "backend", "frontend", "publicidad"]);

export const AGENTES_PROYECTO = Object.freeze({
  orquestador: {
    id: "orquestador",
    nombre: "Agente Orquestador",
    rol: "Planifica, delega, supervisa que nadie se trabe y reporta al agente principal de ME2.",
    hablaConUsuario: true
  },
  backend: {
    id: "backend",
    nombre: "Agente Backend",
    rol: "Lee y escribe GitHub, navega internet, escribe código backend, APIs y paquetes de datos.",
    hablaConUsuario: false
  },
  frontend: {
    id: "frontend",
    nombre: "Agente Frontend",
    rol: "Pantallas, UI/UX, código cliente, lee y escribe GitHub e investiga referencias web.",
    hablaConUsuario: false
  },
  publicidad: {
    id: "publicidad",
    nombre: "Agente Publicidad",
    rol: "Copy, campañas, posicionamiento, lanzamiento e investigación de mercado en internet.",
    hablaConUsuario: false
  }
});

const TIMEOUT_ESPECIALISTA_DEFAULT_MS = Number(process.env.ME2_AGENT_STEP_TIMEOUT_MS || 45000);
const MAX_DELEGACIONES_TURNO = 3;
const MAX_REPORTES_USUARIO = 20;
const JOB_TTL_MS = 15 * 60 * 1000;
const MAX_JOBS = 100;

/**
 * Quita bloques <think>...</think> (típicos de modelos con razonamiento como qwen3) de la respuesta visible
 * y devuelve un resumen corto para mostrar en la traza «Pensando…».
 */
export function extraerPensamiento(texto = "") {
  const raw = String(texto || "");
  const pensamientos = [];
  let limpio = raw.replace(/<think>([\s\S]*?)<\/think>/gi, (_, inner) => {
    const t = String(inner || "").replace(/\s+/g, " ").trim();
    if (t) pensamientos.push(t);
    return "";
  });
  limpio = limpio.replace(/<think>([\s\S]*)$/i, (_, inner) => {
    const t = String(inner || "").replace(/\s+/g, " ").trim();
    if (t) pensamientos.push(t);
    return "";
  });
  const pensamiento = pensamientos.join(" · ").slice(0, 420);
  return { limpio: limpio.trim(), pensamiento };
}

/**
 * Extrae uno o más bloques <<<ME2_ARCHIVO ruta="..." mensaje="...">>> ... <<<FIN_ME2_ARCHIVO>>>.
 * Valida que las rutas sean relativas y seguras (sin .. ni / inicial).
 */
export function extraerCambiosRepo(texto = "", agente = "backend") {
  const cambios = [];
  const re = /<<<ME2_ARCHIVO\s+ruta="([^"]+)"(?:\s+mensaje="([^"]*)")?\s*>>>\r?\n?([\s\S]*?)\r?\n?<<<FIN_ME2_ARCHIVO>>>/g;
  const visible = String(texto || "").replace(re, (_, rutaRaw, mensajeRaw, contenido) => {
    const ruta = String(rutaRaw || "").trim().replace(/^\/+/, "");
    if (!ruta || ruta.includes("..") || ruta.length > 220) return "";
    cambios.push({
      agente,
      ruta,
      mensaje: String(mensajeRaw || "").trim().slice(0, 140) || ("Actualizar " + ruta + " (" + agente + ")"),
      contenido: String(contenido || "")
    });
    return "";
  }).trim();
  return { visible, cambios };
}

function esEspecialistaValido(agente) {
  return ROLES_ESPECIALISTAS.includes(String(agente || "").trim().toLowerCase());
}

/**
 * Parsea el plan del Orquestador: admite bloque <<<DELEGAR>>>{...}<<<FIN_DELEGAR>>> o JSON directo.
 * Si no hay delegaciones válidas, devuelve respuestaDirecta para responder directo al usuario.
 */
export function parsearPlanOrquestador(textoRaw = "") {
  const { limpio, pensamiento } = extraerPensamiento(textoRaw);
  const intentarJson = (s) => {
    try {
      const obj = JSON.parse(s);
      return obj && typeof obj === "object" ? obj : null;
    } catch { return null; }
  };

  let parsed = null;
  const bloque = limpio.match(/<<<DELEGAR>>>([\s\S]*?)<<<FIN_DELEGAR>>>/i);
  if (bloque) parsed = intentarJson(bloque[1].trim());
  if (!parsed) {
    const fence = limpio.match(new RegExp("\x60\x60\x60(?:json)?\\s*([\\s\\S]*?)\x60\x60\x60", "i"));
    if (fence) parsed = intentarJson(fence[1].trim());
  }
  if (!parsed && limpio.trim().startsWith("{")) {
    parsed = intentarJson(limpio.trim());
  }

  if (parsed && Array.isArray(parsed.delegaciones)) {
    const delegaciones = parsed.delegaciones
      .map(d => ({
        agente: String(d?.agente || "").trim().toLowerCase(),
        tarea: String(d?.tarea || "").trim().slice(0, 600),
        buscarWeb: typeof d?.buscarWeb === "string" ? d.buscarWeb.trim().slice(0, 160) : "",
        leerArchivos: Array.isArray(d?.leerArchivos)
          ? d.leerArchivos.map(a => String(a || "").trim().replace(/^\/+/, "")).filter(a => a && !a.includes("..") && a.length <= 200).slice(0, 3)
          : [],
        leerActions: d?.leerActions === true,
        leerConectores: Array.isArray(d?.leerConectores)
          ? d.leerConectores.slice(0, 3).map(c => ({
              tipo: String(c?.tipo || "").trim().toLowerCase(),
              recurso: String(c?.recurso || "dominios").trim().toLowerCase(),
              apiNombre: String(c?.apiNombre || "").trim().slice(0, 60),
              ruta: String(c?.ruta || "").trim().slice(0, 200)
            })).filter(c => ["hostinger", "cloudflare", "meta", "x", "api"].includes(c.tipo))
          : []
      }))
      .filter(d => esEspecialistaValido(d.agente) && d.tarea.length > 0)
      .slice(0, MAX_DELEGACIONES_TURNO);

    const pensamientoPlan = String(parsed.pensamiento || pensamiento || "").trim().slice(0, 420);
    if (delegaciones.length > 0) {
      return { delegaciones, pensamiento: pensamientoPlan, respuestaDirecta: null };
    }
    const directa = String(parsed.respuestaDirecta || parsed.respuesta || "").trim();
    if (directa) return { delegaciones: [], pensamiento: pensamientoPlan, respuestaDirecta: textoPlano(directa) };
  }

  return { delegaciones: [], pensamiento, respuestaDirecta: textoPlano(limpio) };
}

function dominioDeUrl(url = "") {
  try { return new URL(url).hostname.replace(/^www\./, ""); } catch { return ""; }
}

function estadoEquipoInicial() {
  return {
    orquestador: { estado: "inactivo", tarea: "" },
    backend: { estado: "inactivo", tarea: "" },
    frontend: { estado: "inactivo", tarea: "" },
    publicidad: { estado: "inactivo", tarea: "" }
  };
}

// ---------------------------------------------------------------- GitHub API (token nunca se loguea)

function validarRepo(repo) {
  return typeof repo === "string" && /^[\w.-]+\/[\w.-]+$/.test(repo.trim()) ? repo.trim() : "";
}

function validarRutaArchivo(ruta) {
  const r = String(ruta || "").trim().replace(/^\/+/, "");
  if (!r || r.includes("..") || r.length > 220) return "";
  return r;
}

export function validarRama(rama) {
  const r = String(rama || "").trim();
  if (!r) return "";
  if (r.length > 120 || !/^[A-Za-z0-9._\/-]+$/.test(r) || r.includes("..") || r.includes("//") || r.startsWith("/") || r.endsWith("/")) return "";
  return r;
}

export async function leerArchivoGitHub({ repo, ruta, rama, branch, githubToken, fetchImpl = fetch }) {
  const repoOk = validarRepo(repo);
  const rutaOk = validarRutaArchivo(ruta);
  const rawRama = String(rama ?? branch ?? "").trim();
  const ramaOk = validarRama(rawRama);
  if (rawRama && !ramaOk) return { ok: false, motivo: "rama_invalida" };
  if (!repoOk || !rutaOk || !githubToken) return { ok: false, motivo: "parametros_invalidos" };
  const encodedPath = rutaOk.split("/").map(encodeURIComponent).join("/");
  const refQuery = ramaOk ? ("?ref=" + encodeURIComponent(ramaOk)) : "";
  const res = await fetchImpl("https://api.github.com/repos/" + repoOk + "/contents/" + encodedPath + refQuery, {
    headers: {
      Authorization: "Bearer " + githubToken,
      Accept: "application/vnd.github+json",
      "User-Agent": "ME2-Project-Agent"
    },
    signal: AbortSignal.timeout(12000)
  });
  if (!res.ok) return { ok: false, motivo: "github_http_" + res.status };
  const data = await res.json();
  if (Array.isArray(data)) {
    const listado = data.slice(0, 40).map(x => x.name).filter(Boolean).join(", ");
    return { ok: true, ruta: rutaOk, rama: ramaOk || null, esDirectorio: true, contenido: listado, sha: null };
  }
  const contenido = data?.encoding === "base64" && data?.content
    ? Buffer.from(String(data.content).replace(/\n/g, ""), "base64").toString("utf8").slice(0, 8000)
    : "";
  return { ok: true, ruta: rutaOk, rama: ramaOk || null, esDirectorio: false, contenido, sha: data?.sha || null };
}

export async function commitArchivoGitHub({ repo, ruta, contenido, mensaje, rama, branch, githubToken, fetchImpl = fetch }) {
  const repoOk = validarRepo(repo);
  const rutaOk = validarRutaArchivo(ruta);
  const rawRama = String(rama ?? branch ?? "").trim();
  const ramaOk = validarRama(rawRama);
  if (rawRama && !ramaOk) return { ok: false, motivo: "rama_invalida" };
  if (!repoOk || !rutaOk || !githubToken) return { ok: false, motivo: "parametros_invalidos" };
  const encodedPath = rutaOk.split("/").map(encodeURIComponent).join("/");
  const url = "https://api.github.com/repos/" + repoOk + "/contents/" + encodedPath;
  const refUrl = ramaOk ? (url + "?ref=" + encodeURIComponent(ramaOk)) : url;
  const headers = {
    Authorization: "Bearer " + githubToken,
    Accept: "application/vnd.github+json",
    "Content-Type": "application/json",
    "User-Agent": "ME2-Project-Agent"
  };
  let sha = null;
  try {
    const prev = await fetchImpl(refUrl, { headers, signal: AbortSignal.timeout(10000) });
    if (prev.ok) {
      const prevJson = await prev.json();
      if (prevJson && typeof prevJson.sha === "string") sha = prevJson.sha;
    }
  } catch { /* archivo nuevo o sin lectura previa */ }
  const body = {
    message: String(mensaje || ("Actualizar " + rutaOk + " desde ME2")).slice(0, 140),
    content: Buffer.from(String(contenido || ""), "utf8").toString("base64")
  };
  if (sha) body.sha = sha;
  if (ramaOk) body.branch = ramaOk;
  const res = await fetchImpl(url, {
    method: "PUT",
    headers,
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(15000)
  });
  if (!res.ok) return { ok: false, motivo: "github_http_" + res.status };
  const data = await res.json().catch(() => null);
  return { ok: true, ruta: rutaOk, rama: ramaOk || null, commitSha: data?.commit?.sha || null };
}

// ---------------------------------------------------------------- Reportes al agente principal de ME2

export function guardarReporteProyecto(userId, reporte) {
  if (!userId || userId === "anonimo" || !reporte?.resumen) return null;
  const lista = storage.readUserData("reportes_proyectos", userId, []);
  const arr = Array.isArray(lista) ? lista : [];
  const item = {
    id: crypto.randomUUID(),
    proyectoId: String(reporte.proyectoId || ""),
    proyectoNombre: String(reporte.proyectoNombre || "").slice(0, 80),
    resumen: String(reporte.resumen || "").trim().slice(0, 400),
    agentesUsados: Array.isArray(reporte.agentesUsados) ? reporte.agentesUsados.slice(0, 4) : [],
    creadoEn: new Date().toISOString(),
    entregado: false
  };
  arr.push(item);
  storage.writeUserData("reportes_proyectos", userId, arr.slice(-MAX_REPORTES_USUARIO));
  return item;
}

export function obtenerReportesPendientes(userId) {
  if (!userId || userId === "anonimo") return [];
  const lista = storage.readUserData("reportes_proyectos", userId, []);
  if (!Array.isArray(lista)) return [];
  return lista.filter(r => r && !r.entregado && r.resumen).slice(-8);
}

export function marcarReportesEntregados(userId, ids = []) {
  if (!userId || userId === "anonimo") return 0;
  const lista = storage.readUserData("reportes_proyectos", userId, []);
  if (!Array.isArray(lista)) return 0;
  const set = new Set(Array.isArray(ids) ? ids : []);
  let marcados = 0;
  const next = lista.map(r => {
    if (r && !r.entregado && (set.size === 0 || set.has(r.id))) {
      marcados++;
      return { ...r, entregado: true };
    }
    return r;
  });
  storage.writeUserData("reportes_proyectos", userId, next);
  return marcados;
}

// ---------------------------------------------------------------- Prompts por rol

function promptOrquestadorPlan(proyecto, contextoLineas, conectoresActivos = []) {
  return [
    "Sos el AGENTE ORQUESTADOR DE PROYECTOS de ME2 (app enfocada en desarrolladores).",
    "Regla central: sos el ÚNICO agente que habla con el usuario. Los otros 3 agentes (backend, frontend, publicidad) SOLO interactúan con vos y nunca con el usuario.",
    "Tu equipo:",
    "- backend: lee/escribe GitHub, navega internet, arma APIs, esquemas, paquetes de datos y código servidor.",
    "- frontend: diseña pantallas, UI/UX, código cliente Android/web, lee/escribe GitHub e investiga referencias.",
    "- publicidad: copy, campañas, anuncios, lanzamiento y estudio de mercado en internet.",
    "Decidí si podés responder directo (saludos, dudas rápidas, organización) O si conviene delegar a 1, 2 o 3 especialistas.",
    "Si delegás, respondé ÚNICAMENTE con este bloque JSON:",
    "<<<DELEGAR>>>",
    '{"pensamiento":"breve razonamiento de 1 frase","delegaciones":[{"agente":"backend|frontend|publicidad","tarea":"instrucción clara y accionable","buscarWeb":"consulta opcional o vacío","leerArchivos":["ruta/opcional.ext"],"leerActions":false}]}',
    'Si el usuario pide compilar, revisar builds o corregir un fallo de GitHub Actions, poné "leerActions":true en backend o frontend.',
    "<<<FIN_DELEGAR>>>",
    "Si NO necesitás delegar, respondé directamente al usuario en español rioplatense claro, conciso y técnico.",
    "",
    conectoresActivos.length ? ("Conectores activos del usuario (solo nombres, nunca inventes credenciales): " + conectoresActivos.join(", ") + '. Si un especialista necesita leer un conector, agregá "leerConectores":[{"tipo":"hostinger|cloudflare|meta|x|api","recurso":"dominios|sitios","apiNombre":"","ruta":""}] en su delegación.') : "",
    contextoLineas.join("\n")
  ].filter(Boolean).join("\n");
}

function promptEspecialista(agente, proyecto, contextoLineas, conectoresActivos = []) {
  const instruccionesPorRol = {
    backend: "Sos el AGENTE BACKEND del proyecto. Te reportás ÚNICAMENTE al Agente Orquestador (nunca al usuario). Trabajás sobre arquitectura servidor, APIs, bases de datos, paquetes de datos, código backend y repositorio GitHub.",
    frontend: "Sos el AGENTE FRONTEND del proyecto. Te reportás ÚNICAMENTE al Agente Orquestador (nunca al usuario). Trabajás sobre pantallas, layouts, componentes UI/UX, código Android/web y repositorio GitHub.",
    publicidad: "Sos el AGENTE PUBLICIDAD del proyecto. Te reportás ÚNICAMENTE al Agente Orquestador (nunca al usuario). Trabajás sobre posicionamiento, copy para anuncios, estrategia de lanzamiento, crecimiento e investigación de competencia/mercado."
  };
  const etiquetaRama = proyecto.rama ? (" (rama: " + proyecto.rama + ")") : "";
  const reglaRepo = (agente === "backend" || agente === "frontend") && proyecto.repo
    ? [
        "Si necesitás proponer un archivo nuevo o modificado para el repo " + proyecto.repo + etiquetaRama + ", usá EXACTAMENTE:",
        '<<<ME2_ARCHIVO ruta="carpeta/archivo.ext" mensaje="mensaje del commit">>>',
        "(contenido completo del archivo)",
        "<<<FIN_ME2_ARCHIVO>>>",
        "Si el proyecto necesita compilar (Android APK, Node o Python) con GitHub Actions, podés proponer el archivo .github/workflows/me2-build.yml usando el bloque <<<ME2_ARCHIVO>>>.",
        "Nunca afirmes que ya hiciste push salvo que el Orquestador lo confirme."
      ].join("\n")
    : "";
  const reglaWeb = "Si necesitás buscar algo extra en internet, podés pedirlo en tu reporte o usar los resultados web provistos. Nunca inventes URLs ni archivos.";
  const reglaConectores = conectoresActivos.length
    ? [
        "Conectores activos disponibles: " + conectoresActivos.join(", ") + ".",
        "Si necesitás proponer una escritura o publicación externa (p. ej. publicar en Meta/X o modificar DNS/API), NUNCA digas que ya la ejecutaste. Proponela en este formato JSON exacto para que el usuario la confirme:",
        "<<<ME2_ACCION_EXTERNA>>>",
        '{"servicio":"Meta|X|Hostinger|Cloudflare|NombreAPI","tipoAccion":"meta_publicar|x_publicar|hostinger_escribir|cloudflare_escribir|api_escribir","resumen":"descripción breve","metodo":"POST","ruta":"/ruta/opcional","apiNombre":"","payload":{"message":"texto o datos"}}',
        "<<<FIN_ME2_ACCION_EXTERNA>>>"
      ].join("\n")
    : "";
  return [
    instruccionesPorRol[agente],
    "Entregá un reporte técnico concreto, breve y accionable para el Orquestador en español rioplatense.",
    reglaRepo,
    reglaWeb,
    reglaConectores,
    "",
    contextoLineas.join("\n")
  ].filter(Boolean).join("\n");
}

function promptOrquestadorConsolidacion(proyecto, contextoLineas, resultadosEspecialistas, cambiosRepo) {
  const resumenEquipo = resultadosEspecialistas.map(r => {
    const wd = r.watchdogReintentos > 0 ? (" [watchdog reintentos: " + r.watchdogReintentos + "]") : "";
    const tools = r.herramientasUsadas.length ? (" [herramientas: " + r.herramientasUsadas.join(", ") + "]") : "";
    return "- " + r.agente.toUpperCase() + wd + tools + ': tarea="' + r.tarea + '"\n  Reporte: ' + r.resultado;
  }).join("\n");
  const resumenCambios = cambiosRepo.length
    ? "\nCambios propuestos en el repo:\n" + cambiosRepo.map(c => "- " + c.ruta + " (" + c.agente + ", " + (c.autoCommitAplicado ? "commit aplicado" : "pendiente de confirmación") + ")").join("\n")
    : "";
  return [
    "Sos el AGENTE ORQUESTADOR DE PROYECTOS de ME2.",
    "Consolidá los reportes de tu equipo y respondé al usuario de forma clara, ordenada y directa en español rioplatense.",
    "Recordá: el usuario SOLO habla con vos. Explicá qué hizo cada especialista sin inventar nada fuera de sus reportes.",
    "Al final de tu respuesta, agregá en una línea aparte el reporte corto para el agente principal de ME2 exactamente así:",
    "<<<REPORTE_PRINCIPAL>>>Resumen de 1 o 2 frases para que el agente principal de ME2 le cuente al usuario el avance del proyecto<<<FIN_REPORTE_PRINCIPAL>>>",
    "",
    contextoLineas.join("\n"),
    "",
    "[REPORTES DEL EQUIPO]",
    resumenEquipo,
    resumenCambios
  ].join("\n");
}

function extraerReportePrincipal(texto = "", proyectoNombre = "", delegaciones = []) {
  const m = String(texto || "").match(/<<<REPORTE_PRINCIPAL>>>([\s\S]*?)<<<FIN_REPORTE_PRINCIPAL>>>/i);
  if (m) {
    const visible = String(texto || "").replace(m[0], "").trim();
    const rep = m[1].replace(/\s+/g, " ").trim().slice(0, 360);
    return { visible, reporte: rep };
  }
  const agentes = [...new Set(delegaciones.map(d => d.agente))];
  const fallback = agentes.length
    ? ("En " + (proyectoNombre || "el proyecto") + ", el Orquestador coordinó a " + agentes.join(", ") + " y completó las tareas solicitadas.")
    : ("En " + (proyectoNombre || "el proyecto") + ", el Orquestador respondió una consulta del usuario.");
  return { visible: String(texto || "").trim(), reporte: fallback };
}

// ---------------------------------------------------------------- Watchdog + llamada con timeout

async function llamarConTimeout(fn, timeoutMs) {
  let timer;
  try {
    return await Promise.race([
      Promise.resolve().then(fn),
      new Promise((_, reject) => {
        timer = setTimeout(() => reject(new Error("timeout_especialista")), timeoutMs);
      })
    ]);
  } finally {
    clearTimeout(timer);
  }
}

async function ejecutarEspecialistaConWatchdog({
  agente,
  tarea,
  mensajesBase,
  llamarLLM,
  timeoutMs,
  agregarTraza,
  actualizarTraza,
  setEstadoAgente
}) {
  let watchdogReintentos = 0;
  let lastError = null;
  let respuestaRaw = null;
  let pensamiento = "";

  const evaluar = (res) => {
    if (!res || res.used === false || typeof res.respuesta !== "string") return null;
    const { limpio, pensamiento: p } = extraerPensamiento(res.respuesta);
    if (p) pensamiento = p;
    if (limpio.trim().length < 8) return null;
    return limpio.trim();
  };

  try {
    const r1 = await llamarConTimeout(() => llamarLLM(mensajesBase, { maxTokens: 900, timeoutMs }), timeoutMs);
    respuestaRaw = evaluar(r1);
    if (!respuestaRaw) lastError = r1?.reason || "respuesta_vacia_o_estancada";
  } catch (err) {
    lastError = err?.message || "error_especialista";
  }

  if (!respuestaRaw) {
    watchdogReintentos = 1;
    setEstadoAgente(agente, "reintentado", "Watchdog reactivando a " + agente + "…");
    const wdId = agregarTraza({
      agente: "orquestador",
      tipo: "watchdog",
      estado: "en_curso",
      titulo: "Watchdog reactivó a " + AGENTES_PROYECTO[agente].nombre,
      detalle: "Motivo: " + lastError + ". Reintentando para que no se trabe entre tareas.",
      meta: { accion: "reintento", agenteObjetivo: agente }
    });
    const mensajesReintento = [
      ...mensajesBase,
      {
        role: "user",
        content: "[WATCHDOG DEL ORQUESTADOR] Te detuviste sin entregar reporte (" + lastError + "). Respondé ahora de forma concreta y breve con el resultado de tu tarea: " + tarea
      }
    ];
    try {
      setEstadoAgente(agente, "trabajando", tarea.slice(0, 80));
      const r2 = await llamarConTimeout(() => llamarLLM(mensajesReintento, { maxTokens: 700, timeoutMs }), timeoutMs);
      respuestaRaw = evaluar(r2);
      if (respuestaRaw) {
        actualizarTraza(wdId, { estado: "listo", detalle: AGENTES_PROYECTO[agente].nombre + " respondió tras el aviso del Watchdog." });
      } else {
        actualizarTraza(wdId, { estado: "error", detalle: AGENTES_PROYECTO[agente].nombre + " no devolvió salida útil tras el reintento." });
      }
    } catch (err2) {
      actualizarTraza(wdId, { estado: "error", detalle: "Error en reintento: " + (err2?.message || "sin respuesta") + "." });
    }
  }

  if (!respuestaRaw) {
    respuestaRaw = "No pude completar la tarea por un corte temporal (" + (lastError || "sin respuesta") + "). Recomiendo reintentar o acotar el alcance.";
  }
  return { texto: respuestaRaw, pensamiento, watchdogReintentos };
}

// ---------------------------------------------------------------- Ejecución principal del equipo

export async function ejecutarEquipoProyecto({
  userId = "anonimo",
  mensaje,
  proyecto,
  githubToken = "",
  autoCommit = false,
  conectores = null,
  lookup = undefined,
  llamarLLM = (msgs, opts) => dolphinClient.chat(msgs, opts),
  herramientasWeb = null,
  fetchImpl = fetch,
  timeoutEspecialistaMs = TIMEOUT_ESPECIALISTA_DEFAULT_MS,
  onUpdate = null
}) {
  const proyectoNorm = proyectosChat.normalizarProyecto(proyecto);
  if (!proyectoNorm) {
    throw new Error("proyecto_invalido");
  }

  const equipoEstado = estadoEquipoInicial();
  const traza = [];
  let seq = 1;

  const emitir = () => {
    if (typeof onUpdate === "function") {
      try {
        onUpdate({
          equipoEstado: JSON.parse(JSON.stringify(equipoEstado)),
          traza: traza.map(t => ({ ...t, meta: t.meta ? { ...t.meta } : {} }))
        });
      } catch { /* nunca romper por callback */ }
    }
  };

  const setEstadoAgente = (agente, estado, tarea = "") => {
    if (!equipoEstado[agente]) return;
    equipoEstado[agente] = { estado, tarea: String(tarea || "").slice(0, 120) };
    emitir();
  };

  const agregarTraza = (item) => {
    const id = "t" + (seq++);
    traza.push({
      id,
      agente: item.agente || "orquestador",
      tipo: item.tipo || "pensamiento",
      estado: item.estado || "en_curso",
      titulo: String(item.titulo || "").slice(0, 120),
      detalle: String(item.detalle || "").slice(0, 320),
      meta: item.meta && typeof item.meta === "object" ? item.meta : {}
    });
    emitir();
    return id;
  };

  const actualizarTraza = (id, patch) => {
    const idx = traza.findIndex(t => t.id === id);
    if (idx === -1) return;
    traza[idx] = {
      ...traza[idx],
      ...patch,
      titulo: patch.titulo != null ? String(patch.titulo).slice(0, 120) : traza[idx].titulo,
      detalle: patch.detalle != null ? String(patch.detalle).slice(0, 320) : traza[idx].detalle,
      meta: patch.meta ? { ...(traza[idx].meta || {}), ...patch.meta } : traza[idx].meta
    };
    emitir();
  };

  const contextoLineas = proyectosChat.lineasContexto(proyectoNorm, { premiumActivo: true });
  const conectoresNorm = conectoresApi.normalizarConectores(conectores || proyecto?.conectores || null);
  const conectoresActivos = conectoresApi.resumenConectoresActivos(conectoresNorm);
  const historialMsgs = (proyectoNorm.historial || []).slice(-12).map(h => ({
    role: h.tipo === "asistente" ? "assistant" : "user",
    content: h.mensaje
  }));

  // Paso 1: Orquestador analiza y planifica
  setEstadoAgente("orquestador", "trabajando", "Analizando pedido y planificando equipo…");
  const planTrazaId = agregarTraza({
    agente: "orquestador",
    tipo: "pensamiento",
    estado: "en_curso",
    titulo: "Orquestador analizando el proyecto",
    detalle: "Evaluando si responder directo o delegar a Backend, Frontend o Publicidad."
  });

  const planRes = await llamarLLM([
    { role: "system", content: promptOrquestadorPlan(proyectoNorm, contextoLineas, conectoresActivos) },
    ...historialMsgs,
    { role: "user", content: mensaje }
  ], { maxTokens: 700, timeoutMs: timeoutEspecialistaMs });

  if (!planRes || !planRes.used || !planRes.respuesta) {
    actualizarTraza(planTrazaId, { estado: "error", detalle: "El modelo no respondió." });
    setEstadoAgente("orquestador", "inactivo", "");
    return {
      ok: false,
      respuesta: null,
      reason: planRes?.reason || "llm_no_disponible",
      equipoEstado,
      delegaciones: [],
      cambiosRepo: [],
      accionesExternas: [],
      reporteAgentePrincipal: null,
      traza
    };
  }

  const plan = parsearPlanOrquestador(planRes.respuesta);
  actualizarTraza(planTrazaId, {
    estado: "listo",
    titulo: plan.delegaciones.length
      ? ("Orquestador delegó " + plan.delegaciones.length + " tarea(s)")
      : "Orquestador responde directo",
    detalle: plan.pensamiento || (plan.delegaciones.length
      ? ("Equipo asignado: " + plan.delegaciones.map(d => d.agente).join(", "))
      : "No fue necesario activar especialistas.")
  });

  // Caso A: respuesta directa del Orquestador (sin delegaciones)
  if (plan.delegaciones.length === 0) {
    const { visible, cambios } = extraerCambiosRepo(plan.respuestaDirecta || "", "orquestador");
    const { visible: respuestaFinal, reporte } = extraerReportePrincipal(visible, proyectoNorm.nombre, []);
    setEstadoAgente("orquestador", "listo", "Respuesta lista");
    guardarReporteProyecto(userId, {
      proyectoId: proyectoNorm.id,
      proyectoNombre: proyectoNorm.nombre,
      resumen: reporte,
      agentesUsados: ["orquestador"]
    });
    return {
      ok: true,
      respuesta: respuestaFinal || "Listo, decime cómo querés seguir con el proyecto.",
      equipoEstado,
      delegaciones: [],
      cambiosRepo: cambios,
      accionesExternas: [],
      reporteAgentePrincipal: reporte,
      traza
    };
  }

  // Paso 2: Ejecutar especialistas secuencialmente (cuidando la GPU compartida)
  const delegacionesResultados = [];
  const cambiosRepoTotales = [];
  const accionesExternasTotales = [];
  const buscarWebFn = herramientasWeb?.buscarWeb || (async (q) => busquedaWeb.contextoBusquedaWeb(q, { fetchImpl }));
  const abrirUrlFn = herramientasWeb?.abrirUrl || (async (url) => navegacionWeb.abrirUrl(url, { fetchImpl }));

  for (const del of plan.delegaciones) {
    const { agente, tarea, buscarWeb, leerArchivos, leerConectores = [] } = del;
    const herramientasUsadas = [];
    const notasHerramientas = [];

    setEstadoAgente(agente, "trabajando", tarea.slice(0, 80));
    const delTrazaId = agregarTraza({
      agente,
      tipo: "delegacion",
      estado: "en_curso",
      titulo: AGENTES_PROYECTO[agente].nombre + " trabajando",
      detalle: tarea,
      meta: { accion: "delegacion" }
    });

    // Herramienta Web (Backend, Frontend, Publicidad)
    if (buscarWeb) {
      const webTrazaId = agregarTraza({
        agente,
        tipo: "web",
        estado: "en_curso",
        titulo: "Buscando en internet: " + buscarWeb,
        detalle: "Consultando resultados web relevantes…",
        meta: { accion: "buscar", consulta: buscarWeb }
      });
      try {
        const lineas = await buscarWebFn(buscarWeb);
        herramientasUsadas.push("busqueda_web");
        if (Array.isArray(lineas) && lineas.length > 0) {
          notasHerramientas.push("[RESULTADOS WEB para '" + buscarWeb + "']\n" + lineas.join("\n"));
          const urls = lineas.join("\n").match(/https?:\/\/[^\s)\]>]+/g) || [];
          const primeraUrl = urls[0] || "";
          actualizarTraza(webTrazaId, {
            estado: "listo",
            titulo: "Web: " + buscarWeb,
            detalle: primeraUrl ? ("Encontró " + urls.length + " link(s) (" + dominioDeUrl(primeraUrl) + ")") : "Resultados obtenidos.",
            meta: { accion: "buscar", url: primeraUrl, dominio: dominioDeUrl(primeraUrl) }
          });
          if (primeraUrl && herramientasWeb?.abrirUrl) {
            const openId = agregarTraza({
              agente,
              tipo: "web",
              estado: "en_curso",
              titulo: "Abriendo " + (dominioDeUrl(primeraUrl) || "página"),
              detalle: primeraUrl,
              meta: { accion: "abrir", url: primeraUrl, dominio: dominioDeUrl(primeraUrl) }
            });
            try {
              const pag = await abrirUrlFn(primeraUrl);
              if (pag?.ok && pag?.texto) {
                herramientasUsadas.push("abrir_url");
                notasHerramientas.push("[CONTENIDO " + primeraUrl + "]\n" + String(pag.texto).slice(0, 1800));
                actualizarTraza(openId, { estado: "listo", titulo: pag.titulo || dominioDeUrl(primeraUrl), detalle: String(pag.texto).slice(0, 140) });
              } else {
                actualizarTraza(openId, { estado: "error", detalle: "No se pudo leer la página." });
              }
            } catch {
              actualizarTraza(openId, { estado: "error", detalle: "Error al abrir la URL." });
            }
          }
        } else {
          actualizarTraza(webTrazaId, { estado: "listo", detalle: "Sin resultados web relevantes." });
        }
      } catch {
        actualizarTraza(webTrazaId, { estado: "error", detalle: "Error de búsqueda web." });
      }
    }

    // Herramienta GitHub lectura (Backend y Frontend)
    if ((agente === "backend" || agente === "frontend") && proyectoNorm.repo && leerArchivos.length > 0) {
      for (const ruta of leerArchivos) {
        const ghTrazaId = agregarTraza({
          agente,
          tipo: "github",
          estado: "en_curso",
          titulo: "GitHub: leyendo " + ruta,
          detalle: proyectoNorm.repo,
          meta: { repo: proyectoNorm.repo, archivo: ruta, accion: "leer" }
        });
        const localHit = proyectoNorm.github?.contenidos?.find(c => c.ruta === ruta);
        if (localHit) {
          herramientasUsadas.push("github_leer");
          notasHerramientas.push("[GITHUB " + proyectoNorm.repo + " — " + ruta + "]\n" + localHit.contenido);
          actualizarTraza(ghTrazaId, { estado: "listo", detalle: "Leído desde contexto del repo (" + localHit.contenido.length + " chars)" });
        } else if (githubToken) {
          try {
            const leido = await leerArchivoGitHub({ repo: proyectoNorm.repo, ruta, rama: proyectoNorm.rama, githubToken, fetchImpl });
            if (leido.ok) {
              herramientasUsadas.push("github_leer");
              notasHerramientas.push("[GITHUB " + proyectoNorm.repo + " — " + ruta + "]\n" + leido.contenido);
              actualizarTraza(ghTrazaId, { estado: "listo", detalle: "Archivo leído de " + proyectoNorm.repo });
            } else {
              actualizarTraza(ghTrazaId, { estado: "error", detalle: "No se pudo leer (" + leido.motivo + ")" });
            }
          } catch {
            actualizarTraza(ghTrazaId, { estado: "error", detalle: "Error consultando GitHub." });
          }
        } else {
          actualizarTraza(ghTrazaId, { estado: "error", detalle: "Sin token ni contenido adjunto para leer el archivo." });
        }
      }
    }

    // Herramienta GitHub Actions lectura (Backend y Frontend)
    const quiereActions = del.leerActions === true || /\b(actions|workflow|compilar|compilaci[oó]n|build|fall[oó]|apk|ci\/cd)\b/i.test(String(tarea || "") + " " + String(mensaje || ""));
    if ((agente === "backend" || agente === "frontend") && proyectoNorm.repo && githubToken && quiereActions) {
      const actTrazaId = agregarTraza({
        agente,
        tipo: "github",
        estado: "en_curso",
        titulo: "GitHub Actions: consultando builds",
        detalle: proyectoNorm.repo,
        meta: { repo: proyectoNorm.repo, accion: "actions_leer" }
      });
      try {
        const resRuns = await githubActions.listarWorkflowsYRuns({ token: githubToken, repo: proyectoNorm.repo, rama: proyectoNorm.rama, fetchImpl });
        if (resRuns.ok) {
          herramientasUsadas.push("github_actions_leer");
          const lines = [`[GITHUB ACTIONS ${proyectoNorm.repo}] Workflows: ${resRuns.workflows.map(w => w.path || w.name).join(", ") || "ninguno"}`];
          for (const r of (resRuns.runs || []).slice(0, 5)) {
            lines.push(`- Run #${r.id} "${r.name}" [${r.head_branch}]: status=${r.status}, conclusion=${r.conclusion || "en_curso"}`);
          }
          const falloReciente = (resRuns.runs || []).find(r => r.conclusion === "failure");
          if (falloReciente) {
            const det = await githubActions.obtenerDetalleFallo({ token: githubToken, repo: proyectoNorm.repo, runId: falloReciente.id, fetchImpl });
            if (det.ok && det.resumen) lines.push("", det.resumen);
          }
          notasHerramientas.push(lines.join("\n"));
          actualizarTraza(actTrazaId, {
            estado: "listo",
            detalle: `${resRuns.workflows.length} workflow(s), ${resRuns.runs.length} run(s) recientes`
          });
        } else {
          actualizarTraza(actTrazaId, { estado: "error", detalle: resRuns.error || "No se pudo consultar Actions." });
        }
      } catch {
        actualizarTraza(actTrazaId, { estado: "error", detalle: "Error consultando GitHub Actions." });
      }
    }

    // Herramienta Conectores lectura (Backend/Frontend: Hostinger, Cloudflare, APIs; Publicidad: Meta, X)
    for (const lc of leerConectores) {
      const permitido =
        ((agente === "backend" || agente === "frontend") && ["hostinger", "cloudflare", "api"].includes(lc.tipo)) ||
        (agente === "publicidad" && ["meta", "x"].includes(lc.tipo));
      if (!permitido) continue;
      const tipoTraza = lc.tipo === "hostinger" ? "hostinger" : (lc.tipo === "meta" || lc.tipo === "x" ? "redes" : "api");
      const conId = agregarTraza({
        agente,
        tipo: tipoTraza,
        estado: "en_curso",
        titulo: "Consultando " + (lc.apiNombre || lc.tipo.toUpperCase()),
        detalle: lc.ruta || lc.recurso || "Lectura de datos…",
        meta: { accion: "leer", servicio: lc.apiNombre || lc.tipo }
      });
      try {
        let r = { ok: false, detalle: "Conector no configurado.", resumen: "" };
        if (lc.tipo === "hostinger" && conectoresNorm.hostinger) {
          r = await conectoresApi.hostingerLeer({ token: conectoresNorm.hostinger.token, recurso: lc.recurso, fetchImpl, lookup });
        } else if (lc.tipo === "cloudflare" && conectoresNorm.cloudflare) {
          r = await conectoresApi.cloudflareLeer({ token: conectoresNorm.cloudflare.token, fetchImpl, lookup });
        } else if (lc.tipo === "meta" && conectoresNorm.meta) {
          r = await conectoresApi.metaLeer({ token: conectoresNorm.meta.token, pageId: conectoresNorm.meta.pageId, fetchImpl, lookup });
        } else if (lc.tipo === "x" && conectoresNorm.x) {
          r = await conectoresApi.xLeer({ token: conectoresNorm.x.token, fetchImpl, lookup });
        } else if (lc.tipo === "api") {
          const apiCfg = conectoresNorm.customApis.find(a => a.nombre.toLowerCase() === lc.apiNombre.toLowerCase()) || conectoresNorm.customApis[0];
          if (apiCfg) r = await conectoresApi.apiLeer({ api: apiCfg, ruta: lc.ruta, fetchImpl, lookup });
        }
        if (r.ok) {
          herramientasUsadas.push(lc.tipo + "_leer");
          notasHerramientas.push("[CONECTOR " + (lc.apiNombre || lc.tipo).toUpperCase() + "]\n" + (r.resumen || "OK"));
          actualizarTraza(conId, { estado: "listo", detalle: String(r.resumen || "Datos obtenidos").slice(0, 160) });
        } else {
          actualizarTraza(conId, { estado: "error", detalle: r.detalle || "Sin conexión con el conector." });
        }
      } catch {
        actualizarTraza(conId, { estado: "error", detalle: "Error consultando el conector." });
      }
    }

        const mensajesEspecialista = [
      { role: "system", content: promptEspecialista(agente, proyectoNorm, contextoLineas, conectoresActivos) },
      {
        role: "user",
        content: [
          "[TAREA DEL ORQUESTADOR] " + tarea,
          "[PEDIDO ORIGINAL DEL USUARIO] " + mensaje,
          ...notasHerramientas
        ].join("\n\n")
      }
    ];

    const espRes = await ejecutarEspecialistaConWatchdog({
      agente,
      tarea,
      mensajesBase: mensajesEspecialista,
      llamarLLM,
      timeoutMs: timeoutEspecialistaMs,
      agregarTraza,
      actualizarTraza,
      setEstadoAgente
    });

    if (espRes.pensamiento) {
      agregarTraza({
        agente,
        tipo: "pensamiento",
        estado: "listo",
        titulo: "Razonamiento de " + AGENTES_PROYECTO[agente].nombre,
        detalle: espRes.pensamiento
      });
    }

    const { visible: sinAccionesExt, acciones: accionesExt } = conectoresApi.extraerAccionesExternas(espRes.texto, agente);
    for (const acc of accionesExt) {
      accionesExternasTotales.push(acc);
      herramientasUsadas.push(acc.tipoAccion + "_propuesta");
      const tTipo = acc.tipoAccion.startsWith("hostinger") ? "hostinger" : ((acc.tipoAccion.startsWith("meta") || acc.tipoAccion.startsWith("x_")) ? "redes" : "api");
      agregarTraza({
        agente,
        tipo: tTipo,
        estado: "listo",
        titulo: acc.servicio + ": acción propuesta",
        detalle: acc.resumen + " (requiere tu confirmación)",
        meta: { accion: "proponer", servicio: acc.servicio }
      });
    }
    const { visible: reporteLimpio, cambios } = extraerCambiosRepo(sinAccionesExt, agente);
    for (const cambio of cambios) {
      if ((agente === "backend" || agente === "frontend") && proyectoNorm.repo) {
        herramientasUsadas.push(autoCommit && githubToken ? "github_commit" : "github_proponer");
        let autoCommitAplicado = false;
        const ghWriteId = agregarTraza({
          agente,
          tipo: "github",
          estado: "en_curso",
          titulo: "GitHub: " + cambio.ruta,
          detalle: autoCommit && githubToken ? "Aplicando commit automático…" : "Cambio propuesto para confirmar",
          meta: { repo: proyectoNorm.repo, rama: proyectoNorm.rama || null, archivo: cambio.ruta, accion: autoCommit && githubToken ? "commit" : "proponer" }
        });
        if (autoCommit && githubToken) {
          try {
            const cRes = await commitArchivoGitHub({
              repo: proyectoNorm.repo,
              ruta: cambio.ruta,
              contenido: cambio.contenido,
              mensaje: cambio.mensaje,
              rama: proyectoNorm.rama,
              githubToken,
              fetchImpl
            });
            autoCommitAplicado = Boolean(cRes.ok);
            actualizarTraza(ghWriteId, {
              estado: autoCommitAplicado ? "listo" : "error",
              detalle: autoCommitAplicado ? ("Commit aplicado en " + proyectoNorm.repo) : ("No se pudo commitear (" + cRes.motivo + ")")
            });
          } catch {
            actualizarTraza(ghWriteId, { estado: "error", detalle: "Error al commitear en GitHub." });
          }
        } else {
          actualizarTraza(ghWriteId, { estado: "listo", detalle: "Propuesta lista: " + cambio.mensaje });
        }
        cambiosRepoTotales.push({ ...cambio, rama: proyectoNorm.rama || null, autoCommitAplicado });
      }
    }

    const resumenCorto = textoPlano(reporteLimpio || (cambios.length ? ("Propuso cambios en " + cambios.map(c => c.ruta).join(", ") + ".") : "Tarea completada."));
    delegacionesResultados.push({
      agente,
      tarea,
      resultado: resumenCorto.slice(0, 1400),
      watchdogReintentos: espRes.watchdogReintentos,
      herramientasUsadas: [...new Set(herramientasUsadas)]
    });
    actualizarTraza(delTrazaId, {
      estado: "listo",
      titulo: AGENTES_PROYECTO[agente].nombre + " listo",
      detalle: resumenCorto.slice(0, 180)
    });
    setEstadoAgente(agente, "listo", resumenCorto.slice(0, 80));
  }

  // Paso 3: Orquestador consolida y arma el reporte para el agente principal de ME2
  setEstadoAgente("orquestador", "trabajando", "Consolidando resultados del equipo…");
  const consTrazaId = agregarTraza({
    agente: "orquestador",
    tipo: "pensamiento",
    estado: "en_curso",
    titulo: "Orquestador consolidando entregas",
    detalle: "Preparando respuesta final y reporte para el agente principal de ME2."
  });

  const consRes = await llamarLLM([
    { role: "system", content: promptOrquestadorConsolidacion(proyectoNorm, contextoLineas, delegacionesResultados, cambiosRepoTotales) },
    { role: "user", content: mensaje }
  ], { maxTokens: 900, timeoutMs: timeoutEspecialistaMs });

  let respuestaVisible = "";
  let reportePrincipal = "";
  if (consRes && consRes.used && consRes.respuesta) {
    const { limpio, pensamiento: consThink } = extraerPensamiento(consRes.respuesta);
    actualizarTraza(consTrazaId, {
      estado: "listo",
      detalle: consThink || "Respuesta consolidada y reporte generado."
    });
    const extr = extraerReportePrincipal(limpio, proyectoNorm.nombre, delegacionesResultados);
    respuestaVisible = textoPlano(extr.visible);
    reportePrincipal = extr.reporte;
  } else {
    actualizarTraza(consTrazaId, { estado: "listo", detalle: "Consolidación automática de respaldo." });
    respuestaVisible = delegacionesResultados.map(d => AGENTES_PROYECTO[d.agente].nombre + ": " + d.resultado).join("\n\n");
    reportePrincipal = "En " + proyectoNorm.nombre + ", el equipo (" + delegacionesResultados.map(d => d.agente).join(", ") + ") completó las tareas solicitadas.";
  }

  setEstadoAgente("orquestador", "listo", "Reporte enviado a ME2 principal");

  guardarReporteProyecto(userId, {
    proyectoId: proyectoNorm.id,
    proyectoNombre: proyectoNorm.nombre,
    resumen: reportePrincipal,
    agentesUsados: ["orquestador", ...delegacionesResultados.map(d => d.agente)]
  });

  return {
    ok: true,
    respuesta: respuestaVisible,
    equipoEstado,
    delegaciones: delegacionesResultados,
    cambiosRepo: cambiosRepoTotales,
    accionesExternas: accionesExternasTotales,
    reporteAgentePrincipal: reportePrincipal,
    traza
  };
}

// ---------------------------------------------------------------- Trabajos asíncronos (polling en vivo)

const trabajos = new Map();

function limpiarTrabajosViejos() {
  const ahora = Date.now();
  for (const [id, job] of trabajos.entries()) {
    if (ahora - job.actualizadoEn > JOB_TTL_MS) trabajos.delete(id);
  }
  while (trabajos.size > MAX_JOBS) {
    const primero = trabajos.keys().next().value;
    if (primero) trabajos.delete(primero);
    else break;
  }
}

export function iniciarTrabajoEquipo({
  userId = "anonimo",
  mensaje,
  proyecto,
  githubToken = "",
  autoCommit = false,
  conectores = null,
  llamarLLM,
  herramientasWeb,
  fetchImpl,
  timeoutEspecialistaMs
}) {
  limpiarTrabajosViejos();
  const jobId = crypto.randomUUID();
  const job = {
    jobId,
    userId,
    estado: "en_curso",
    equipoEstado: estadoEquipoInicial(),
    traza: [],
    resultado: null,
    error: null,
    creadoEn: Date.now(),
    actualizadoEn: Date.now()
  };
  job.equipoEstado.orquestador = { estado: "trabajando", tarea: "Iniciando equipo de proyecto…" };
  trabajos.set(jobId, job);

  Promise.resolve().then(async () => {
    try {
      const res = await ejecutarEquipoProyecto({
        userId,
        mensaje,
        proyecto,
        githubToken,
        autoCommit,
        conectores,
        ...(llamarLLM ? { llamarLLM } : {}),
        ...(herramientasWeb ? { herramientasWeb } : {}),
        ...(fetchImpl ? { fetchImpl } : {}),
        ...(timeoutEspecialistaMs ? { timeoutEspecialistaMs } : {}),
        onUpdate: (snap) => {
          job.equipoEstado = snap.equipoEstado;
          job.traza = snap.traza;
          job.actualizadoEn = Date.now();
        }
      });
      job.equipoEstado = res.equipoEstado;
      job.traza = res.traza;
      job.actualizadoEn = Date.now();
      if (res.ok && res.respuesta) {
        job.estado = "listo";
        job.resultado = {
          respuesta: res.respuesta,
          equipoEstado: res.equipoEstado,
          delegaciones: res.delegaciones,
          cambiosRepo: res.cambiosRepo,
          accionesExternas: res.accionesExternas || [],
          reporteAgentePrincipal: res.reporteAgentePrincipal,
          traza: res.traza
        };
      } else {
        job.estado = "error";
        job.error = res.reason || "llm_no_disponible";
      }
    } catch (err) {
      job.estado = "error";
      job.error = err?.message || "error_equipo_proyecto";
      job.actualizadoEn = Date.now();
    }
  });

  return {
    jobId,
    estado: job.estado,
    equipoEstado: job.equipoEstado,
    traza: job.traza
  };
}

export function obtenerEstadoTrabajoEquipo(userId, jobId) {
  limpiarTrabajosViejos();
  const job = trabajos.get(String(jobId || ""));
  if (!job || job.userId !== userId) return null;
  return {
    jobId: job.jobId,
    estado: job.estado,
    equipoEstado: job.equipoEstado,
    traza: job.traza,
    resultado: job.resultado,
    error: job.error
  };
}

export default {
  AGENTES_PROYECTO,
  ROLES_ESPECIALISTAS,
  TODOS_LOS_ROLES,
  extraerPensamiento,
  extraerCambiosRepo,
  parsearPlanOrquestador,
  validarRama,
  leerArchivoGitHub,
  commitArchivoGitHub,
  guardarReporteProyecto,
  obtenerReportesPendientes,
  marcarReportesEntregados,
  ejecutarEquipoProyecto,
  iniciarTrabajoEquipo,
  obtenerEstadoTrabajoEquipo
};
