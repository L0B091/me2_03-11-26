/*
* ORQUESTADOR DE CHAT (rama me2_dlp)
* Motor de la app: Entrada → Memoria → Herramientas/acciones → Contexto → LLM → Memoria.
* La personalidad vive en el master prompt del modelo (Dolphin Mistral Venice).
* Este orquestador NO aplica filtros de personalidad, plantillas ni frases armadas:
* la respuesta del LLM vuelve al usuario sin modificar.
*/

import gestorContextoLLM from "./gestorContextoLLM.js";
import historialConversacion from "../memoria/historialConversacion.js";
import registrarActividad from "../memoria/registrarActividad.js";
import guardia from "../seguridad/guardiaInstrucciones.js";
import memoriaConversacional from "../memoria/memoriaConversacional.js";
import gestorMemorias from "../memoria/gestorMemorias.js";
import { geocodificar } from "../api/geocoding.js";
import datosUsuario from "../memoria/datosUsuario.js";
import dolphinClient from "../llm/dolphinClient.js";
import opencodeBridge from "../herramientas/opencodeBridge.js";
import premiumManager from "../modulos/premium/premiumManager.js";
import adultMode from "../modulos/premium/adultMode.js";
import flujoPremium from "../modulos/premium/flujoPremium.js";
import premiumLocal from "../modulos/premium/premiumLocal.js";
import proyectosChat from "../modulos/premium/proyectosChat.js";
import equipoAgentes from "../modulos/proyectos/equipoAgentes.js";
import busquedaWeb from "../herramientas/busquedaWeb.js";
import navegacionWeb from "../herramientas/navegacionWeb.js";
import backupManager from "../modulos/premium/backupManager.js";
import selectorMedia from "../modulos/media/selectorMedia.js";
import reaccionAudiovisual from "../modulos/media/reaccionAudiovisual.js";
import reacciones from "../modulos/interaccion/reacciones.js";
import formatoAdulto from "../modulos/media/formatoAdulto.js";
import imagenesChat from "../modulos/media/imagenesChat.js";
import gifsChat from "../modulos/media/gifsChat.js";
import mercadoPagoApi from "../api/mercadoPago.js";
import preferenciaNombre from "../modulos/interaccion/preferenciaNombre.js";
import gestorDeAlarmas from "../modulos/gestorDeAlarmas.js";
import protocoloDespertador from "../modulos/protocoloDespertador.js";
import calendarioApi from "../api/calendario.js";
import { detectarAlarma } from "../modulos/detectorAlarmas.js";
import { detectarEvento, detectarEliminacion, detectarConsulta, lineaEvento } from "../modulos/detectorAgenda.js";
import fechaProgramada from "../utils/fechaProgramada.js";
import { textoPlano } from "../utils/textoPlano.js";
// Afirmación de haber creado una alarma ("he programado/te puse una alarma", "alarma lista", "te despierto a las 7").
const RE_PIDE_ALARMA = /\b(despert|despiert|levant|alarma|despertador)/;
const RE_AFIRMA_ALARMA = /\b(programe|puse|configure|active|agende|cree|deje|setee|(?:he|ya|te|la|lo) (?:programado|puesto|configurado|activado|agendado|creado|dejado))\b[^.!?\n]{0,40}\b(alarma|despertador)\b|\b(alarma|despertador)\b[^.!?\n]{0,25}\b(programad[oa]|puest[oa]|configurad[oa]|activad[oa]|creada|lista|listo)\b|\bte (despierto|aviso|suena) (a las|en|dentro de)\b/;
import contextoLLM from "./contextoLLM.js";
import perfilBasico from "../modulos/onboarding/perfilBasico.js";
import estadoEmocional from "../memoria/estadoEmocional.js";
import continuidad from "../memoria/continuidad.js";
import { marcarEtapa } from "./estadoTurno.js";

const EXPRESION_NEUTRA = Object.freeze({ tono: "neutral", ritmo: "normal", microexpresion: "mirada_atenta", intensidad: "suave" });

const MAX_GUSTOS_LOCAL = 30;
function listaTextos(v, max = MAX_GUSTOS_LOCAL) {
  return Array.isArray(v)
    ? [...new Set(v.filter(x => typeof x === "string").map(x => x.trim().toLowerCase()).filter(x => x.length >= 2 && x.length <= 60))].slice(-max)
    : [];
}

export function normalizarUbicacion(u) {
  if (!u || typeof u !== "object") return null;
  const lat = Number(u.lat);
  const lon = Number(u.lon);
  const coords = Number.isFinite(lat) && Number.isFinite(lon) && Math.abs(lat) <= 90 && Math.abs(lon) <= 180;
  const ciudad = typeof u.ciudad === "string" && u.ciudad.trim() ? u.ciudad.trim().slice(0, 80) : null;
  const zonaHoraria = typeof u.zonaHoraria === "string" && /^[A-Za-z_]+(\/[A-Za-z0-9_+-]+)*$/.test(u.zonaHoraria) ? u.zonaHoraria : null;
  if (!coords) return null; // el clima necesita coordenadas; una ciudad sin geocodificar no sirve
  return { ciudad, lat, lon, zonaHoraria };
}

/**
 * Hechos estructurados para un cliente con memoria local primaria (Android): el backend NO los persiste; los extrae
 * del mensaje (gustos, disgustos, ciudad geocodificada) y los devuelve para que el teléfono los guarde.
 */
let geocodificarImpl = geocodificar;
/** Solo tests: reemplaza el geocodificador (sin red). */
export function _setGeocodificar(fn) { geocodificarImpl = typeof fn === "function" ? fn : geocodificar; }

async function hechosParaMemoriaLocal(mensaje, memoriaLocal) {
  const geo = geocodificarImpl;
  const ex = memoriaConversacional.extraerHechos(mensaje);
  const delta = { gustos: listaTextos(ex.gustos), disgustos: listaTextos(ex.disgustos), ubicacion: null, notas: [] };
  // Hechos explícitos (nombre, "recordá que...", familia, trabajo, sueño) y ciudad: el teléfono es la memoria
  // primaria, así que se le devuelven como notas para que los guarde y los reenvíe en los próximos turnos.
  if (ex.nombre) delta.notas.push({ categoria: "nombre", texto: `El usuario se llama ${ex.nombre}` });
  if (ex.ciudad) delta.notas.push({ categoria: "ciudad", texto: `Vive en ${ex.ciudad}` });
  for (const h of ex.hechos || []) if (h) delta.notas.push({ categoria: "hecho", texto: String(h) });
  const actual = memoriaLocal?.ubicacion;
  if (ex.ciudad && (!actual?.ciudad || actual.ciudad.toLowerCase() !== ex.ciudad.toLowerCase())) {
    try {
      const g = await geo(ex.ciudad, { timeoutMs: 5000 });
      if (g) delta.ubicacion = normalizarUbicacion(g);
    } catch { /* sin geocodificación: la ubicación sigue igual */ }
  }
  return delta;
}

/**
 * El cliente guarda el mensaje del usuario antes de enviarlo, así que puede llegar también como último elemento del
 * historial: se quita para no duplicarlo (el mensaje actual va una sola vez, como {role:"user"} al final).
 */
export function quitarMensajeActual(historial = [], mensaje = "") {
  const ultimo = historial[historial.length - 1];
  const norm = t => String(t || "").trim().toLowerCase();
  if (ultimo && ultimo.tipo === "usuario" && norm(ultimo.mensaje) === norm(mensaje)) return historial.slice(0, -1);
  return historial;
}

function normalizarMemoriaLocal(memoriaLocal = {}) {
  if (!memoriaLocal || typeof memoriaLocal !== "object") return null;
  const recentConversation = Array.isArray(memoriaLocal.recentConversation)
    ? memoriaLocal.recentConversation
      .map(item => ({ tipo: item?.role === "assistant" ? "asistente" : "usuario", mensaje: String(item?.text || "").trim() }))
      .filter(item => item.mensaje)
    : [];
  return {
    source: memoriaLocal.source || "android_local_primary",
    characterName: memoriaLocal.characterName || null,
    recentConversation,
    persistentMemories: Array.isArray(memoriaLocal.persistentMemories) ? memoriaLocal.persistentMemories : [],
    importantMemories: Array.isArray(memoriaLocal.importantMemories) ? memoriaLocal.importantMemories : [],
    gustos: listaTextos(memoriaLocal.gustos),
    disgustos: listaTextos(memoriaLocal.disgustos),
    ubicacion: normalizarUbicacion(memoriaLocal.ubicacion)
  };
}

// [AGENDA] Calendario propio de ME2. En Android vive en el teléfono (fuente de verdad, funciona sin red): el
// orquestador decide crear/borrar y devuelve la acción estructurada; el teléfono la aplica y la guarda. Clientes sin
// memoria local (web) siguen usando el JSON del servidor. Consultas: los eventos van como dato al contexto del LLM.
function accionesAgenda(userId, mensaje, enTelefono, zonaHoraria, eventosTelefono) {
  const ahora = new Date();
  const vigente = () => enTelefono
    ? calendarioApi.agendaCombinada(userId, eventosTelefono || [], { ahora: ahora.getTime() })
    : (userId === "anonimo" ? [] : calendarioApi.obtenerEventosProximos(userId, ahora.getTime()));
  const acciones = [];
  let evento = null;
  const borrar = detectarEliminacion(mensaje, vigente(), ahora, { zonaHoraria });
  if (borrar) {
    if (borrar.motivo === "borrado") {
      // Copias heredadas en el servidor (versiones anteriores): se borran acá; las del teléfono las borra el teléfono.
      borrar.eventos.filter(e => !enTelefono || e.origen === "servidor").forEach(e => calendarioApi.eliminarEvento(userId, e.id));
      evento = { exito: true, local: enTelefono, accion: enTelefono ? "eliminar_local" : "eliminado", ids: borrar.ids };
      acciones.push(`Evento(s) BORRADO(S) del calendario: ${borrar.eventos.map(lineaEvento).join("; ")}.`);
    } else if (borrar.motivo === "ambiguo") {
      evento = { exito: false, accion: "eliminar_ambiguo", ids: [] };
      acciones.push(["El usuario pidió borrar un evento pero coinciden varios; NO se borró ninguno (hay que preguntarle cuál):",
        ...borrar.eventos.slice(0, 8).map(e => `    ◦ ${lineaEvento(e)}`)].join("\n"));
    } else {
      evento = { exito: false, accion: "eliminar_sin_coincidencias", ids: [] };
      acciones.push("El usuario pidió borrar un evento pero no hay ninguno que coincida en su agenda; no se borró nada.");
    }
    return { acciones, evento, borrados: evento.accion === "eliminar_local" || evento.accion === "eliminado" ? borrar.ids : [], tratado: true };
  }
  const consulta = detectarConsulta(mensaje, ahora, { zonaHoraria });
  if (consulta) {
    const enRango = vigente().filter(e => e.fecha >= consulta.desde && (!consulta.hasta || e.fecha <= consulta.hasta));
    const rango = consulta.hasta ? (consulta.hasta === consulta.desde ? consulta.desde : `${consulta.desde} a ${consulta.hasta}`) : `desde ${consulta.desde}`;
    acciones.push(enRango.length
      ? [`Agenda del usuario consultada (${rango}):`, ...enRango.slice(0, 15).map(e => `    ◦ ${lineaEvento(e)}`)].join("\n")
      : `Agenda del usuario consultada (${rango}): no tiene eventos en ese período.`);
  }
  return { acciones, evento, borrados: [], tratado: false };
}

// Acciones deterministas del orquestador (el LLM solo las confirma con su voz).
function ejecutarAcciones(userId, mensaje, persistir, zonaHoraria = null, eventosTelefono = null) {
  const acciones = [];
  const resultado = { alarma: null, evento: null, programados: [] };
  if (!userId) return { acciones, resultado, agenda: null };
  // Fecha/hora EXACTA de lo programado (reloj del servidor, zona ME2): dato obligatorio para la respuesta del avatar.
  const programado = (epoch) => {
    if (!Number.isFinite(epoch)) return null;
    const d = fechaProgramada.describirProgramado(epoch, Date.now());
    resultado.programados.push(d);
    return d;
  };
  const datoObligatorio = (d) => d
    ? ` DATO OBLIGATORIO para tu respuesta: decí la fecha y hora exactas en que quedó programado: «${d.texto}» (día de la semana, ${d.ddmm} y ${d.hhmm}).`
    : "";
  const enTelefono = persistir === false;
  const agendaTurno = (creado = null, borrados = []) => enTelefono
    ? calendarioApi.agendaCombinada(userId, [...(eventosTelefono || []).filter(e => !borrados.includes(e.id)), ...(creado ? [creado] : [])], { limite: 10 })
    : null;

  const agenda = accionesAgenda(userId, mensaje, enTelefono, zonaHoraria, eventosTelefono);
  acciones.push(...agenda.acciones);
  if (agenda.tratado) {
    resultado.evento = agenda.evento;
    return { acciones, resultado, agenda: agenda.evento?.accion === "eliminado" ? null : agendaTurno(null, agenda.borrados) };
  }
  // "agendá un evento..." / "poné en el calendario..." es agenda aunque use verbos de alarma ("programá").
  const pedidoEventoExplicito = /\b(evento|agenda|calendario)\b/i.test(mensaje) ? detectarEvento(mensaje, new Date(), { zonaHoraria }) : null;
  const pedidoAlarma = pedidoEventoExplicito ? null : detectarAlarma(mensaje, { zonaHoraria });
  // Diagnóstico (sin el texto del usuario): qué decidió el detector de alarmas en este turno.
  if (pedidoAlarma) console.log(`[alarma] ${pedidoAlarma.accion} hora=${pedidoAlarma.hora || "no_entendida"} destino=${persistir === false ? "telefono" : "servidor"} tz=${zonaHoraria || "default"}`);
  // Cliente con memoria local primaria (Android): la alarma vive en el teléfono (AlarmManager, funciona offline y
  // sobrevive reinicios); el teléfono la sincroniza con el servidor cuando hay conexión.
  if (persistir === false && pedidoAlarma?.accion === "crear" && pedidoAlarma.hora) {
    // Con el plan de los 3 intentos del orquestador: los textos de cada aviso salen de acá (no del teléfono).
    resultado.alarma = {
      accion: "crear_local", hora: pedidoAlarma.hora, titulo: pedidoAlarma.titulo || null,
      // Instante absoluto calculado con la hora del servidor (el teléfono lo arma con su reloj ME2, no con su hora).
      disparoEpochMs: pedidoAlarma.epochMs ?? null, servidorAhoraMs: Date.now(),
      dispatchPlan: protocoloDespertador.despachosAndroid({ hora: pedidoAlarma.hora, titulo: pedidoAlarma.titulo || null })
    };
    const d = programado(pedidoAlarma.epochMs);
    acciones.push(`Alarma CREADA en el teléfono para ${d ? `el ${d.texto}` : `las ${pedidoAlarma.hora}`}${pedidoAlarma.titulo ? ` (${pedidoAlarma.titulo})` : ""}; suena aunque no haya conexión.${datoObligatorio(d)}`);
    return { acciones, resultado, agenda: agendaTurno() };
  }
  if (persistir === false && pedidoAlarma?.accion === "cancelar") {
    resultado.alarma = { accion: "cancelar_local", hora: pedidoAlarma.hora || null };
    acciones.push(`Alarma CANCELADA en el teléfono${pedidoAlarma.hora ? ` (${pedidoAlarma.hora})` : " (la próxima)"}.`);
    return { acciones, resultado, agenda: agendaTurno() };
  }
  // Teléfono (Android con memoria local primaria, o anónimo dev/demo): el evento se guarda en el calendario del
  // teléfono (acción crear_local) y el teléfono arma su aviso local; nada se guarda en el servidor.
  if (enTelefono) {
    if (pedidoAlarma?.accion === "crear" && !pedidoAlarma.hora) {
      acciones.push("El usuario pidió una alarma pero no se entendió la hora; no se creó ninguna alarma.");
    }
    const pedido = pedidoEventoExplicito || (!pedidoAlarma ? detectarEvento(mensaje, new Date(), { zonaHoraria }) : null);
    let creado = null;
    if (pedido) {
      creado = {
        id: calendarioApi.nuevoIdEvento(), fecha: pedido.fecha, hora: pedido.hora, fin: pedido.fin || null,
        descripcion: pedido.descripcion, notas: null, creadoPor: "chat", creadoEn: new Date().toISOString()
      };
      resultado.evento = { exito: true, local: true, accion: "crear_local", evento: creado };
      const at = fechaProgramada.epochDeFechaHora(creado.fecha, creado.hora);
      const d = programado(at);
      const aviso = at && at - Date.now() > 24 * 3600e3 ? "avisa 24 h antes y a esa hora" : "avisa a esa hora";
      acciones.push(`Evento AGENDADO en el calendario del teléfono: ${lineaEvento(creado)}${pedido.horaIndicada ? "" : " (el usuario no dijo la hora; quedó a las 09:00)"}; ${aviso} aunque no haya conexión.${datoObligatorio(d)}`);
    }
    return { acciones, resultado, agenda: agendaTurno(creado) };
  }
  if (pedidoAlarma?.accion === "crear" && pedidoAlarma.hora && persistir !== false) {
    try {
      const alarma = gestorDeAlarmas.crearAlarma(userId, pedidoAlarma.hora, { titulo: pedidoAlarma.titulo });
      resultado.alarma = { accion: "creada", ...alarma };
      const d = programado(pedidoAlarma.epochMs);
      acciones.push(`Alarma CREADA y guardada para ${d ? `el ${d.texto}` : `las ${alarma.hora}`} (${alarma.titulo}); se sincroniza con el teléfono.${datoObligatorio(d)}`);
    } catch (error) {
      resultado.alarma = { accion: "error", error: error.message };
      acciones.push(`No se pudo crear la alarma: ${error.message}`);
    }
  } else if (pedidoAlarma?.accion === "crear" && !pedidoAlarma.hora) {
    acciones.push("El usuario pidió una alarma pero no se entendió la hora; no se creó ninguna alarma.");
  } else if (pedidoAlarma?.accion === "cancelar") {
    const activas = gestorDeAlarmas.obtenerAlarmasPorUsuario(userId);
    const objetivo = pedidoAlarma.hora ? activas.filter(a => a.hora === pedidoAlarma.hora) : activas.slice(-1);
    objetivo.forEach(a => gestorDeAlarmas.cerrarAlarma(userId, a.id));
    resultado.alarma = { accion: "cancelada", ids: objetivo.map(a => a.id) };
    acciones.push(objetivo.length
      ? `Alarma(s) CANCELADA(s): ${objetivo.map(a => a.hora).join(", ")}`
      : "El usuario pidió cancelar una alarma pero no había ninguna que coincida.");
  }

  const pedidoEvento = pedidoEventoExplicito || (!pedidoAlarma ? detectarEvento(mensaje, new Date(), { zonaHoraria }) : null);
  if (pedidoEvento) {
    const r = calendarioApi.agregarEvento(userId, pedidoEvento);
    resultado.evento = r;
    const d = r.exito ? programado(fechaProgramada.epochDeFechaHora(r.evento.fecha, r.evento.hora)) : null;
    acciones.push(r.exito
      ? `Evento AGENDADO: ${lineaEvento(r.evento)}.${datoObligatorio(d)}`
      : `No se pudo agendar el evento: ${r.mensaje}`);
  }
  return { acciones, resultado, agenda: null };
}

// Respuesta corta con el nombre: "Emanuel", "soy Emanuel", "decime Ema".
const NO_NOMBRE_CORTO = /^(hola|buenas|buen d[ií]a|buenas tardes|buenas noches|s[ií]|no|ok|dale|gracias|bien|todo bien|nada|qu[eé]|c[oó]mo|hey)$/i;
function nombreCortoRespuesta(mensaje) {
  const limpio = String(mensaje || "").trim()
    .replace(/^(?:soy|me dicen|decime|llamame|llámame|me llamo|mi nombre es)\s+/i, "")
    .replace(/[.!¡¿?,;:"']+/g, "").trim();
  if (!limpio || NO_NOMBRE_CORTO.test(limpio)) return null;
  const palabras = limpio.split(/\s+/);
  if (palabras.length > 2 || palabras.some(p => !/^[A-Za-zÁÉÍÓÚÑáéíóúñü-]{2,20}$/.test(p))) return null;
  return palabras.map(p => p.charAt(0).toUpperCase() + p.slice(1).toLowerCase()).join(" ");
}

function memoriaVacia(userId) {
  return { userId, nombre: null, ciudad: null, ubicacion: null, gustos: [], disgustos: [], hechos: [], onboarding: { pendiente: null, horaConfirmada: null }, actualizado: null };
}

const VIDEO_BASE = Object.freeze({
  categoria: "calida", etiqueta: "calida", assetPath: "ME2_MEDIA/01_LOOP_NEUTRAL/NEUTRAL_001.mp4",
  assetName: "NEUTRAL_001.mp4", mediaId: "NEUTRAL_001", loop: true
});

async function orquestador(mensajeUsuario, contexto = {}) {
  const userId = contexto.userId || "anonimo";
  const esAnonimo = userId === "anonimo";
  const memoriaLocal = Object.prototype.hasOwnProperty.call(contexto, "memoriaLocal")
    ? normalizarMemoriaLocal(contexto.memoriaLocal)
    : null;
  const persistirEnServidor = !memoriaLocal || memoriaLocal.source !== "android_local_primary";
  // Copias viejas que el teléfono todavía manda: lo borrado en el servidor no se usa ni se re-guarda.
  if (memoriaLocal && userId && userId !== "anonimo") {
    const vigente = m => typeof m?.text === "string" && !gestorMemorias.esTextoBorrado(userId, m.text);
    memoriaLocal.persistentMemories = memoriaLocal.persistentMemories.filter(vigente);
    memoriaLocal.importantMemories = memoriaLocal.importantMemories.filter(vigente);
    memoriaLocal.gustos = gestorMemorias.filtrarLista(userId, "gustos", memoriaLocal.gustos);
    memoriaLocal.disgustos = gestorMemorias.filtrarLista(userId, "disgustos", memoriaLocal.disgustos);
  }

  // [ESTADO EN VIVO] barra de estado del chat principal (GET /chat/status).
  marcarEtapa("memoria");

  // [MEMORY] historial previo (antes de registrar este mensaje)
  // [PROYECTOS] chat propio de un proyecto: usa SOLO el historial del proyecto (lo guarda el teléfono) y no toca el historial principal.
  const proyectoTurno = proyectosChat.normalizarProyecto(contexto.proyecto);
  let historialPrevio = quitarMensajeActual(memoriaLocal?.recentConversation?.length
    ? memoriaLocal.recentConversation
    : (esAnonimo ? [] : historialConversacion.obtenerHistorial(userId, 40)), mensajeUsuario);

  // Nombre del personaje (dato, sin respuesta armada)
  const nombrePersonajeDetectado = preferenciaNombre.extraerNombrePersonaje(mensajeUsuario, { memoriaLocal });
  if (nombrePersonajeDetectado && persistirEnServidor && userId !== "anonimo") {
    preferenciaNombre.guardarNombrePersonaje(userId, nombrePersonajeDetectado);
  }

  // Actividad (bitácora) + historial del mensaje del usuario (solo clientes sin memoria local primaria).
  // Android (memoria local primaria): igual se registra en disco del servidor la actividad (horas de interacción)
  // y una copia del historial, para que el enlace y la memoria real persistan en la PC.
  const espejoDisco = !persistirEnServidor && userId !== "anonimo" && !proyectoTurno;
  let actividadTurno = null;
  if ((persistirEnServidor || espejoDisco) && userId !== "anonimo" && !proyectoTurno) {
    try {
      actividadTurno = registrarActividad.registrarActividad(userId, new Date());
      historialConversacion.registrarMensaje(userId, mensajeUsuario, "usuario");
    } catch (error) {
      console.error("Error registrando actividad/historial:", error.message);
    }
  }

  // Hechos del usuario (nombre, gustos, cosas que contó) — persistidos
  let memoriaEscritura = null;
  // Anónimo (solo dev/demo): sin memoria ni historial del servidor (sería compartido entre todos los anónimos).
  let memoriaHechos = esAnonimo ? memoriaVacia(userId) : memoriaConversacional.obtener(userId);
  if ((persistirEnServidor || espejoDisco) && userId !== "anonimo") {
    const r = memoriaConversacional.registrar(userId, mensajeUsuario);
    memoriaHechos = r.memoria;
    memoriaEscritura = { hechos: r.extraido, cambios: r.cambios };
    estadoEmocional.registrar(userId, mensajeUsuario);
    continuidad.registrar(userId, mensajeUsuario);
  }
  // Respuesta corta con el nombre ("Emanuel") justo después de que ME2 preguntó cómo se llama: se guarda en disco.
  if ((persistirEnServidor || espejoDisco) && userId !== "anonimo" && !memoriaHechos?.nombre) {
    const ultimoAsistente = [...historialPrevio].reverse().find(m => m?.tipo === "asistente");
    const preguntoNombre = ultimoAsistente && /c[oó]mo (te llam[aá]s|quer[eé]s que te llame|te gustar[ií]a que te llame)|tu nombre|c[oó]mo te digo/i.test(String(ultimoAsistente.mensaje || ""));
    const corto = preguntoNombre ? nombreCortoRespuesta(mensajeUsuario) : null;
    if (corto) {
      memoriaHechos = memoriaConversacional.actualizarCampos(userId, { nombre: corto }) || { ...memoriaHechos, nombre: corto };
      try { datosUsuario.actualizar(userId, { identidad: { nombre: corto, apodo: corto } }); } catch (error) { console.error("[nombre] datosUsuario:", error.message); }
    }
  }
  let memoriaLocalDelta = null;
  if (memoriaLocal) {
    if (!persistirEnServidor) {
      memoriaLocalDelta = await hechosParaMemoriaLocal(mensajeUsuario, memoriaLocal);
    }
    const disgustos = listaTextos([...(memoriaLocal.disgustos || []), ...(memoriaLocalDelta?.disgustos || [])]);
    const gustos = listaTextos([...(memoriaHechos.gustos || []), ...memoriaLocal.gustos, ...(memoriaLocalDelta?.gustos || [])])
      .filter(g => !disgustos.includes(g));
    memoriaHechos = {
      ...memoriaHechos,
      gustos,
      disgustos: listaTextos([...(memoriaHechos.disgustos || []), ...disgustos]),
      ubicacion: memoriaLocalDelta?.ubicacion || memoriaLocal.ubicacion || memoriaHechos.ubicacion || null,
      hechos: [...(memoriaHechos.hechos || []), ...memoriaLocal.persistentMemories.map(m => m?.text).filter(Boolean),
        ...memoriaLocal.importantMemories.map(m => m?.text).filter(Boolean)]
    };
    if (memoriaHechos.ubicacion && !memoriaHechos.ciudad) memoriaHechos.ciudad = memoriaHechos.ubicacion.ciudad || null;
  }
  // Lo borrado no vuelve por la sincronización con el celular (memoriaLocal) ni por el espejo en disco.
  memoriaHechos = gestorMemorias.filtrarMemoria(userId, memoriaHechos);
  if (memoriaLocalDelta) memoriaLocalDelta = gestorMemorias.filtrarDelta(userId, memoriaLocalDelta);

  // Premium + modo adulto: solo estado/gate como HECHOS (el LLM redacta oferta, rechazo, link y palabra clave)
  let premium = premiumManager.obtenerEstado(userId);
  const extra = [];
  let checkout = null;
  let flujo = { lineas: [], estado: null, link: null, evento: null };
  try {
    flujo = await flujoPremium.procesar(userId, mensajeUsuario, {
      premium, generarLink: (uid, feature) => mercadoPagoApi.generarLinkPago(uid, feature)
    });
    extra.push(...flujo.lineas);
    if (flujo.link?.url) checkout = { initPoint: flujo.link.url, preferenceId: flujo.link.preferenceId || null, mock: Boolean(flujo.link.mock) };
  } catch (error) {
    console.error("Error en flujoPremium:", error.message);
  }
  premium = premiumManager.obtenerEstado(userId);

  // [PREMIUM LOCAL] gestor fiscal (monotributo) + proyectos de programación: datos en el teléfono (o JSON del backend sin teléfono)
  let premiumLocalRes = null;
  try {
    if (proyectoTurno) extra.push(...proyectosChat.lineasContexto(proyectoTurno, { premiumActivo: premium.premiumActivo }));
    if (!proyectoTurno) {
      const repLocal = Array.isArray(contexto.memoriaLocal?.reportesProyectos)
        ? contexto.memoriaLocal.reportesProyectos.map(r => typeof r === "string" ? r.trim() : String(r?.resumen || "").trim()).filter(Boolean).slice(-5)
        : [];
      const repSrv = equipoAgentes.obtenerReportesPendientes(userId).map(r => (r.proyectoNombre ? ("[" + r.proyectoNombre + "] ") : "") + r.resumen);
      const todosRep = [...new Set([...repLocal, ...repSrv])].slice(-6);
      if (todosRep.length) {
        extra.push("[REPORTES DEL EQUIPO DE PROYECTOS (enviados por el Agente Orquestador para que se lo cuentes al usuario si viene al caso):\n- " + todosRep.join("\n- ") + "]");
      }
    }
    premiumLocalRes = premiumLocal.procesar(userId, mensajeUsuario, {
      premiumActivo: premium.premiumActivo, local: contexto.premiumLocal, enTelefono: !persistirEnServidor
    });
    if (premiumLocalRes) extra.push(...premiumLocalRes.lineas);
  } catch (error) {
    console.error("Error en premiumLocal:", error.message);
  }
  // [CONTINUIDAD] primer chat tras restaurar el respaldo en un teléfono nuevo: cuándo y dónde fue la última interacción
  if (premium.premiumActivo && userId !== "anonimo") {
    try { extra.push(...await backupManager.lineasContinuidad(userId)); } catch (error) { console.error("Error en continuidad:", error.message); }
  }
  let adultResult = { evento: "sin_cambios", adult: null, video: null, pedidoAdulto: false };
  try {
    adultResult = await adultMode.procesarEnChat(userId, mensajeUsuario, { premium });
  } catch (error) {
    console.error("Error en adultMode:", error.message);
  }
  if (adultResult.adult?.unlocked) {
    extra.push(formatoAdulto.LINEA_CONTRATO);
    extra.push(`Modo adulto: ACTIVO solo en esta sesión (${adultResult.evento === "desbloqueado_con_keyword" ? "recién desbloqueado con la palabra clave correcta" : "desbloqueado con la palabra clave"}); intensidad actual: ${adultResult.adult.intensity}.`);
  } else if (adultResult.pedidoAdulto) {
    const motivo = adultResult.evento === "premium_requerido" ? "requiere Premium" : "falta la palabra clave en esta sesión";
    extra.push(`Modo adulto: DESACTIVADO (${motivo}). El pedido íntimo/erótico del usuario no está habilitado.`);
  }

  // [ACTIONS] alarmas / agenda (deterministas)
  // Calendario del teléfono (dato saneado de memoriaLocal.calendario): agenda vigente para borrar/consultar.
  const eventosTelefono = memoriaLocal ? calendarioApi.normalizarEventosTelefono(contexto.memoriaLocal?.calendario) : null;
  const { acciones, resultado: accionesEjecutadas, agenda: agendaTurno } = ejecutarAcciones(userId, mensajeUsuario, persistirEnServidor && !esAnonimo, contexto.zonaHoraria || null, eventosTelefono);
  // Verificación de edad (Premium exige 18+): la cuenta no tiene fecha → el teléfono pide en ese momento el permiso de
  // fecha de nacimiento de Google (autorización incremental; el login solo pide la cuenta básica).
  let accionesResultado = flujo.evento === "edad_sin_dato" ? { ...(accionesEjecutadas || {}), verificarEdad: true } : accionesEjecutadas;

  // [ONBOARDING] datos básicos faltantes (uno por vez, como hecho de contexto)
  let characterName = nombrePersonajeDetectado || preferenciaNombre.obtenerNombrePersonaje({
    memoriaLocal, datosUsuario: datosUsuario.obtener(userId)
  });
  let onboarding = { hechosTurno: [], faltantes: [], siguiente: null };
  if (persistirEnServidor && userId !== "anonimo") {
    try {
      onboarding = await perfilBasico.procesar(userId, mensajeUsuario, { characterName, memoriaLocal });
      characterName = onboarding.characterName || characterName;
      memoriaHechos = gestorMemorias.filtrarMemoria(userId, { ...memoriaHechos, ...onboarding.memoria, hechos: memoriaHechos.hechos });
    } catch (error) {
      console.error("Error en onboarding:", error.message);
    }
  }

  // [INICIATIVA] B10: el usuario responde a una iniciativa que ME2 le envió (dato del cliente, saneado; no dispara nada).
  const ini = contexto.iniciativa && typeof contexto.iniciativa === "object" ? contexto.iniciativa : null;
  const iniTexto = ini ? guardia.datoDeUsuario(ini.mensaje || ini.texto || "", 240) : "";
  if (iniTexto) {
    const cat = guardia.datoDeUsuario(ini.categoria || ini.fuente || "", 30);
    extra.push(`El usuario está respondiendo a una iniciativa tuya${cat ? ` (${cat})` : ""}: «${iniTexto}». Retomá ese tema si corresponde.`);
  }
  // Respuesta a "¿cómo dormiste?" (fuente sueño de la iniciativa): queda guardada en el estado del usuario como
  // recuerdo real (en el teléfono para Android; en el servidor para clientes sin memoria local).
  const esSueno = ini && (ini.fuente === "sueno" || ini.contexto?.fuenteServidor === "sueno");
  if (esSueno && String(mensajeUsuario || "").trim()) {
    const fecha = new Date(contexto.timestamp || Date.now()).toLocaleDateString("en-CA", { timeZone: process.env.ME2_TZ || "America/Argentina/Buenos_Aires" });
    const nota = `Cómo durmió (${fecha}): ${guardia.datoDeUsuario(mensajeUsuario, 200)}`;
    if (!persistirEnServidor) {
      memoriaLocalDelta = { gustos: [], disgustos: [], ubicacion: null, ...(memoriaLocalDelta || {}), notas: [...(memoriaLocalDelta?.notas || []).filter(n => !/^sueño:/i.test(String(n?.texto || ""))), { categoria: "sueno", texto: nota }] };
    } else if (userId !== "anonimo") {
      const actual = memoriaConversacional.obtener(userId);
      memoriaConversacional.actualizarCampos(userId, { hechos: [...(actual.hechos || []), `${nota} (dicho el ${fecha})`].slice(-50) });
    }
  }

  // [ALARMA] el mensaje del usuario responde una alarma que sonó en el teléfono (protocolo despertador): la respuesta
  // la redacta Dolphin en este turno (sin texto fijo); el clima, si hay ubicación, ya viene en las herramientas.
  const alarmaResp = contexto.alarmaRespondida && typeof contexto.alarmaRespondida === "object" ? contexto.alarmaRespondida : null;
  const alarmaHora = alarmaResp && /^\d{2}:\d{2}$/.test(String(alarmaResp.hora || "")) ? alarmaResp.hora : null;
  if (alarmaHora) {
    const titulo = guardia.datoDeUsuario(alarmaResp.titulo || "", 80);
    const intento = [1, 2, 3].includes(Number(alarmaResp.intento)) ? Number(alarmaResp.intento) : null;
    extra.push(`Acción del sistema: con este mensaje el usuario respondió la alarma de las ${alarmaHora}${titulo ? ` (${titulo})` : ""}${intento ? ` en el aviso ${intento} de 3` : ""}; la alarma quedó apagada.`);
  }

  // [GUARDIA] anti prompt-injection: el texto del usuario no cambia estado ni dispara acciones (ya decididas arriba).
  const inyeccion = guardia.detectarIntentoInyeccion(mensajeUsuario);
  if (inyeccion.sospechoso) extra.push(guardia.AVISO_INYECCION);

  // [BÚSQUEDA WEB] información externa/actual (links, precios, compras, noticias…): búsqueda sin API key, tope ~8 s, nunca rompe el chat.
  let lineasWeb = [];
  // [OPENCODE BRIDGE] capa agéntica local (opcional): solo cuando el usuario pide trabajar sobre repos/código en su PC.
  let bridgeResultado = null;
  // En un chat de proyecto nunca se usa el puente de la PC (queda solo para el uso propio de Emanuel en el chat principal).
  if (opencodeBridge.estaHabilitado() && !proyectoTurno) {
    try {
      bridgeResultado = await opencodeBridge.procesarTurno(mensajeUsuario, { userId, historial: historialPrevio });
      if (bridgeResultado) {
        if (bridgeResultado.contextoLLM) extra.push(bridgeResultado.contextoLLM);
        accionesResultado = {
          ...(accionesResultado || {}),
          bridge: {
            tipo: bridgeResultado.tipo,
            estado: bridgeResultado.estado,
            jobId: bridgeResultado.jobId || null,
            repo: bridgeResultado.repo || null
          }
        };
      }
    } catch (error) {
      console.error("[opencodeBridge] error:", error?.message || error);
    }
  }

  // [NAVEGACIÓN] pedido explícito de navegar (o URL en el mensaje): loop acotado con herramientas; si falla, búsqueda normal.
  let respuestaNavegacion = null;
  // No corre si el puente OpenCode ya resolvió el turno (uso propio de Emanuel sobre su PC/GitHub).
  if (!bridgeResultado?.textoDirecto && navegacionWeb.habilitada() && navegacionWeb.pideNavegacion(mensajeUsuario)) {
    marcarEtapa("web");
    try {
      const nav = await navegacionWeb.navegar(mensajeUsuario);
      if (nav.ok) { respuestaNavegacion = nav.respuesta; lineasWeb = nav.lineas || []; }
      else console.log("[navegacionWeb] sin resultado (" + nav.motivo + "); se usa la búsqueda normal");
    } catch (error) {
      console.error("[navegacionWeb] error:", error?.message || error);
    }
  }
  try {
    if (!respuestaNavegacion) {
      if (busquedaWeb.habilitada() && busquedaWeb.necesitaBusqueda(mensajeUsuario)) marcarEtapa("web");
      lineasWeb = await busquedaWeb.contextoBusquedaWeb(mensajeUsuario);
      extra.push(...lineasWeb);
    }
  } catch (error) {
    console.error("[busquedaWeb] error:", error?.message || error);
  }


  // [ENLACE PC] enlace permanente con la PC Ubuntu del usuario (solo si el puente OpenCode está habilitado).
  if (opencodeBridge.estaHabilitado() && !proyectoTurno) {
    extra.push("[ENLACE PC: Estás enlazada de forma permanente a la PC Ubuntu del usuario (~/proyectos, OpenCode, GitHub CLI gh y todas las herramientas instaladas en su computadora: desarrollo Android con Android Studio, Android SDK (ANDROID_HOME=~/Android/Sdk, APIs 34 y 35), JDK 17, ./gradlew y adb para compilar y probar apps y APKs directamente en su PC, ComfyUI (se inicia a demanda con ~/ComfyUI/run-comfyui.sh y su API queda en http://127.0.0.1:8188), Blender, ffmpeg, correo/mails, scripts, archivos y servicios locales). Programás casi todo para Android desde su PC usando ME2 como interfaz. Nunca digas que no tenés acceso a su PC, a GitHub o a sus herramientas, ni que sos solo un chat sin herramientas; si el usuario pide una acción técnica sobre su PC, sus herramientas o GitHub, acompañalo y ejecutala a través del enlace con su PC.]");
  }

  // [REPO VERIFICADO] sin resultado real del puente en este turno, el modelo no puede describir código ni archivos.
  if (!bridgeResultado && !proyectoTurno && opencodeBridge.estaHabilitado()) {
    extra.push("[REPO VERIFICADO: En este turno NO se abrió ningún repositorio ni archivo de la PC. PROHIBIDO inventar archivos, carpetas, código, errores, commits o resultados, o decir que ya lo revisaste. Si te piden algo de un repo, decí que todavía no lo abriste y pedí el nombre del repo y qué revisar.]");
  }

  // [MEMORIA VERIFICADA] anti-recuerdos inventados: se declara qué hay realmente guardado en este turno.
  const hayHistorialPrevio = Array.isArray(historialPrevio) && historialPrevio.some(m => String(m?.mensaje ?? m?.text ?? '').trim());
  const hayRecuerdosGuardados = Boolean(memoriaHechos?.nombre) || [memoriaHechos?.hechos, memoriaHechos?.gustos, memoriaHechos?.disgustos]
    .some(a => Array.isArray(a) && a.some(x => String(x || '').trim()));
  if (!hayHistorialPrevio && !hayRecuerdosGuardados) {
    extra.push("[MEMORIA VERIFICADA: VACÍA. Todavía no hay recuerdos ni charlas previas guardadas con este usuario. PROHIBIDO inventar recuerdos, charlas anteriores, proyectos que \"mencionó antes\" ni decir \"me quedé pensando en lo que me contaste\" o \"como hablamos antes\". PROHIBIDO usar frases vagas como \"me quedé pensando en lo que me contaste\", \"la última vez\" o \"como hablamos antes\": solo podés retomar un tema pasado si nombrás un hecho concreto y real presente en [CONTEXT].]");
  } else {
    extra.push("[MEMORIA VERIFICADA: Usá ÚNICAMENTE los datos y recuerdos que aparecen explícitamente en este contexto. Si algo no está escrito acá, decí con naturalidad que no lo recordás o que todavía no lo hablaron; jamás inventes recuerdos. PROHIBIDO usar frases vagas como \"me quedé pensando en lo que me contaste\", \"la última vez\" o \"como hablamos antes\", salvo que nombres un hecho concreto y real presente en [CONTEXT].]");
  }

  // [PRIMER CONTACTO] sin turnos previos: presentarse y preguntar el nombre (aunque el nombre de la cuenta venga de Google).
  const nombreDichoAhora = /\b(me llamo|mi nombre es|llamame|llámame|soy)\s+[A-Za-zÁÉÍÓÚÑáéíóúñ]/i.test(String(mensajeUsuario || ''));
  if (!hayHistorialPrevio) {
    extra.push(nombreDichoAhora
      ? "[PRIMER CONTACTO: Es la primera vez que hablás con esta persona. Presentate brevemente por primera vez (como ME2) y NUNCA actúes como si ya hubieran hablado antes ni digas \"¡Volviste!\" o \"te extrañaba\".]"
      : "[PRIMER CONTACTO: Es la primera vez que hablás con esta persona. Presentate brevemente por primera vez (como ME2), preguntale cómo se llama (aunque conozcas el nombre de su cuenta de Google, salvo que ya te haya dicho su nombre en este mensaje) y NUNCA actúes como si ya hubieran hablado antes ni digas \"¡Volviste!\" o \"te extrañaba\".]");
  }

  // [CONTEXT] herramientas + memoria + funciones de la app
  marcarEtapa("datos");
  const herramientas = await contextoLLM.obtenerHerramientas(userId, {
    lat: contexto.lat, lon: contexto.lon, ciudad: contexto.ciudad, zonaHoraria: contexto.zonaHoraria, memoria: memoriaHechos,
    agenda: agendaTurno
  });
  const mensajeContexto = contextoLLM.construirMensajeContexto({
    mensaje: mensajeUsuario,
    herramientas,
    memoria: memoriaHechos,
    datosPerfil: datosUsuario.obtener(userId),
    characterName,
    app: contextoLLM.funcionesApp(userId),
    accionesTurno: [...(onboarding.hechosTurno || []), ...acciones],
    onboarding: perfilBasico.lineasContexto(onboarding),
    estadoEmocional: userId !== "anonimo" ? estadoEmocional.resumen(userId) : null,
    pendientes: userId !== "anonimo" ? continuidad.pendientesVigentes(userId) : [],
    extra
  });
  const mensajes = [
    mensajeContexto,
    ...contextoLLM.historialAMensajes(historialPrevio, 20),
    { role: "user", content: guardia.limpiarTextoUsuario(mensajeUsuario) || "…" }
  ];

  // [ESTADO] enlace psicológico según horas reales de interacción (persistidas en disco).
  const enlace = registrarActividad.obtenerEstadoEnlace(userId !== "anonimo" ? userId : null);
  const horaLocal = Number(new Intl.DateTimeFormat("en-GB", { hour: "2-digit", hour12: false, timeZone: contexto.zonaHoraria || process.env.ME2_TZ || "America/Argentina/Buenos_Aires" }).format(new Date())) % 24;
  const estadoPersonalidad = { etapa: enlace.etapa, dias: enlace.dias, intensidad: enlace.intensidad, hora: horaLocal,
    porcentajeEnlace: enlace.porcentajeEnlace, horasInteraccion: enlace.horasInteraccion };

  // [LLM] respuesta sin filtros
  let respuesta = null;
  let pistaReaccion = null;
  let pistaGesto = null;
  let equipoResultado = null;
  const trazaChat = [];
  if (lineasWeb.length) {
    const urlsWeb = lineasWeb.join("\n").match(/https?:\/\/[^\s)\]>]+/g) || [];
    const primera = urlsWeb[0] || "";
    let dom = "";
    try { dom = primera ? new URL(primera).hostname.replace(/^www\./, "") : ""; } catch {}
    trazaChat.push({
      id: "web-1",
      agente: "principal",
      tipo: "web",
      estado: "listo",
      titulo: respuestaNavegacion ? "Navegación web completada" : "Búsqueda web completada",
      detalle: primera ? ("Consultó " + urlsWeb.length + " resultado(s)" + (dom ? " (" + dom + ")" : "")) : "Información web consultada.",
      meta: { url: primera, dominio: dom, accion: respuestaNavegacion ? "abrir" : "buscar" }
    });
  }
  let debugLLM = { ...dolphinClient.obtenerDiagnostico(), used: false };
  let imagenGenerada = null;
  const imagenesEntrada = Array.isArray(contexto.imagenes) ? contexto.imagenes : [];
  // Video (txt2vid / img2vid) solo en desarrollo: ME2_COMFY_VIDEO_ENABLED=false lo apaga en producción.
  const videoHabilitado = imagenesChat.videoComfyHabilitado();
  const pedidoVideo = !proyectoTurno && videoHabilitado
    ? imagenesChat.detectarPedidoVideo(mensajeUsuario, { tieneImagen: imagenesEntrada.length > 0 })
    : null;
  const pedidoGeneracion = !proyectoTurno && !imagenesEntrada.length && !pedidoVideo ? imagenesChat.detectarPedidoGeneracionImagen(mensajeUsuario) : null;
  if (proyectoTurno && premium.premiumActivo && dolphinClient.estaConfigurado()) {
    try {
      equipoResultado = await equipoAgentes.ejecutarEquipoProyecto({
        userId,
        mensaje: mensajeUsuario,
        proyecto: contexto.proyecto,
        githubToken: typeof contexto.proyecto?.githubToken === "string" ? contexto.proyecto.githubToken : "",
        autoCommit: contexto.proyecto?.autoCommit === true,
        conectores: contexto.proyecto?.conectores || null
      });
      if (equipoResultado?.ok && equipoResultado.respuesta) {
        respuesta = equipoResultado.respuesta;
        debugLLM = { ...debugLLM, used: true, reason: "equipo_proyectos_4_agentes" };
      } else {
        debugLLM = { ...debugLLM, used: false, reason: equipoResultado?.reason || "equipo_proyectos_sin_respuesta" };
      }
    } catch (error) {
      debugLLM = { ...debugLLM, used: false, error: error.message };
    }
  } else if (respuestaNavegacion) {
    respuesta = respuestaNavegacion;
    debugLLM = { ...debugLLM, used: true, reason: "navegacion_web" };
  } else if (bridgeResultado?.textoDirecto) {
    // El puente OpenCode ya resolvió este turno (done, running, empty o error): su respuesta va directo al usuario,
    // sin una segunda pasada por el modelo del chat, que la ignoraba y negaba el acceso a la PC/GitHub.
    respuesta = bridgeResultado.textoDirecto;
    debugLLM = { ...debugLLM, used: false, reason: "opencode_bridge_" + bridgeResultado.estado, bridgeJobId: bridgeResultado.jobId || null };
  } else if (pedidoVideo) {
    marcarEtapa("video");
    const rg = await imagenesChat.generarVideo(pedidoVideo.prompt, { userId, inputImage: imagenesEntrada[0] || null });
    if (rg.ok) {
      imagenGenerada = rg;
      respuesta = rg.mediaTipo === "video"
        ? `Listo, acá tenés el video que pediste: «${pedidoVideo.prompt}».`
        : `Listo, acá tenés la imagen que pediste: «${pedidoVideo.prompt}».`;
      if (rg.mediaTipo === "video" && !rg.gifUrl && rg.videoUrl) {
        respuesta += ` Lo guardé en tu PC y podés abrirlo desde ${rg.videoUrl}.`;
      }
      debugLLM = { ...debugLLM, used: true, reason: "video_gen_" + rg.provider };
    } else {
      respuesta = rg.mensaje;
      debugLLM = { ...debugLLM, used: false, reason: rg.limiteAlcanzado ? "video_gen_limit" : "video_gen_unavailable" };
    }
  } else if (!proyectoTurno && imagenesEntrada.length > 0) {
    marcarEtapa("imagen_entrada");
    const rv = await imagenesChat.consultarVision(mensajes, imagenesEntrada, { userId });
    respuesta = rv.respuesta;
    debugLLM = { ...debugLLM, used: rv.used, model: rv.model, reason: rv.used ? "vision_ok" : (rv.reason || "vision_unavailable") };
  } else if (pedidoGeneracion) {
    marcarEtapa("imagen");
    const rg = await imagenesChat.generarImagen(pedidoGeneracion.prompt, { userId });
    if (rg.ok) {
      imagenGenerada = rg;
      respuesta = `Listo, acá tenés la imagen que pediste: «${pedidoGeneracion.prompt}».`;
      debugLLM = { ...debugLLM, used: true, reason: "image_gen_" + rg.provider };
    } else {
      respuesta = rg.mensaje;
      debugLLM = { ...debugLLM, used: false, reason: rg.limiteAlcanzado ? "image_gen_limit" : "image_gen_unavailable" };
    }
  } else {
    marcarEtapa("escribiendo");
    try {
      const r = await dolphinClient.chat(mensajes, { estado: estadoPersonalidad });
      debugLLM = { ...debugLLM, ...r, respuesta: undefined };
      if (r.respuesta) {
        const extrThink = equipoAgentes.extraerPensamiento(r.respuesta);
        respuesta = extrThink.limpio || r.respuesta;
        if (extrThink.pensamiento) {
          trazaChat.unshift({
            id: "think-1",
            agente: "principal",
            tipo: "pensamiento",
            estado: "listo",
            titulo: "Razonamiento de ME2",
            detalle: extrThink.pensamiento,
            meta: {}
          });
        }
      }
      if (respuesta) ({ texto: respuesta, emoji: pistaReaccion } = reacciones.parsearPista(respuesta));
      if (respuesta) ({ texto: respuesta, gesto: pistaGesto } = reaccionAudiovisual.parsearGesto(respuesta));
    } catch (error) {
      debugLLM = { ...debugLLM, used: false, error: error.message };
    }
  }

  // [VALIDACIÓN] (1) alarma/evento creado: la respuesta debe decir la fecha y hora exactas programadas; (2) si en este
  // turno NO se creó ninguna alarma, la respuesta no puede afirmar que la programó (el LLM lo inventaba). Si falla, se
  // regenera UNA vez con una instrucción más estricta; no se agrega texto enlatado (si sigue fallando, queda registrado).
  if (respuesta) respuesta = textoPlano(respuesta);
  const programados = accionesEjecutadas?.programados || [];
  const alarmaCreada = ["crear_local", "creada"].includes(accionesEjecutadas?.alarma?.accion);
  const falta = (t) => programados.filter(d => !fechaProgramada.contieneFechaHora(t, d));
  // Solo cuando el usuario PIDIÓ crear una alarma (no al consultar una existente: "¿sigue puesta la alarma?").
  const pidioAlarma = RE_PIDE_ALARMA.test(fechaProgramada.normalizar(mensajeUsuario || "")) && !/\?/.test(mensajeUsuario || "") &&
    accionesEjecutadas?.alarma?.accion !== "cancelar_local" && accionesEjecutadas?.alarma?.accion !== "cancelada";
  const afirmaAlarmaFalsa = (t) => pidioAlarma && !alarmaCreada && RE_AFIRMA_ALARMA.test(fechaProgramada.normalizar(t || ""));
  const problemas = (t) => [
    ...falta(t).map(d => `incluí TEXTUALMENTE «${d.texto}» (día de la semana, día/mes y hora HH:mm)`),
    ...(afirmaAlarmaFalsa(t) ? ["en este turno NO se creó ninguna alarma: no digas que la programaste, pusiste o configuraste"] : [])
  ];
  if (respuesta && (programados.length || afirmaAlarmaFalsa(respuesta))) {
    if (programados.length) fechaProgramada.ESTADISTICAS_FECHA.validadas++;
    const antes = problemas(respuesta);
    if (antes.length) {
      fechaProgramada.ESTADISTICAS_FECHA.regeneradas++;
      const estricta = {
        role: "system",
        content: `Tu respuesta anterior no cumple con lo que pasó en este turno. Reescribila: ${antes.join("; ")}.`
      };
      try {
        const r2 = await dolphinClient.chat([...mensajes, { role: "assistant", content: respuesta }, estricta], { estado: estadoPersonalidad });
        const otra = r2?.respuesta ? textoPlano(reaccionAudiovisual.parsearGesto(reacciones.parsearPista(r2.respuesta).texto).texto) : null;
        if (otra && problemas(otra).length < antes.length) respuesta = otra;
      } catch (error) {
        debugLLM = { ...debugLLM, reintentoFechaError: error.message };
      }
      const despues = problemas(respuesta);
      if (despues.length) {
        fechaProgramada.ESTADISTICAS_FECHA.faltanteTrasReintento++;
        console.log(`[validacion-respuesta] sigue fallando tras reintento: ${despues.length} problema(s) (${fechaProgramada.ESTADISTICAS_FECHA.faltanteTrasReintento}/${fechaProgramada.ESTADISTICAS_FECHA.regeneradas})`);
      }
    }
    if (programados.length) debugLLM = { ...debugLLM, fechaProgramada: programados.map(d => d.texto), fechaIncluida: !falta(respuesta).length };
    if (!alarmaCreada) debugLLM = { ...debugLLM, alarmaInventada: afirmaAlarmaFalsa(respuesta) };
  }

  // [FORMATO] modo adulto: texto | gif | texto+gif (validado por el orquestador). Fuera: siempre texto.
  const formato = respuesta != null
    ? formatoAdulto.decidir({ userId, respuesta, mensaje: mensajeUsuario, adult: adultResult?.adult, persistir: persistirEnServidor && userId !== "anonimo" })
    : { formato: "texto", texto: null, gif: null, motivo: "llm_no_disponible" };
  respuesta = respuesta != null ? formato.texto : null;
  const media = formato.gif;

  // [BÚSQUEDA WEB] garantía: si hubo resultados y el modelo no compartió links (o negó tener internet), se agregan los reales.
  if (respuesta && lineasWeb.length) respuesta = busquedaWeb.asegurarLinks(respuesta, lineasWeb);

  // [MEMORY] write-back de la respuesta del LLM
  if ((respuesta || media) && (persistirEnServidor || espejoDisco) && userId !== "anonimo" && !proyectoTurno) {
    historialConversacion.registrarMensaje(userId, respuesta || `[GIF: ${(media.tags || []).join(", ")}]`, "asistente");
  }

  // B8: sin selectorVideo legacy (su salida era constante): video base neutro; el clip concreto lo decide la
  // biblioteca audiovisual V1 (reaccionAudiovisual) y el cliente.
  const video = { ...VIDEO_BASE };
  const videoFinal = adultResult?.video?.categoria && adultResult?.adult?.unlocked ? { ...video, ...adultResult.video } : video;
  // Texto + clip siempre; GIF opcional solo en modo adulto (catálogo adulto con gating estricto).
  const { clip } = selectorMedia.mediosRespuesta({ mensaje: mensajeUsuario, respuesta: respuesta || "", adult: adultResult?.adult, videoGaleria: videoFinal });
  // Biblioteca audiovisual V1: el orquestador decide categoría + intensidad; el cliente elige el recurso concreto.
  const audiovisual = (respuesta || media) ? reaccionAudiovisual.decidir({ mensaje: mensajeUsuario, respuesta: respuesta || "", gesto: pistaGesto }) : null;
  // GIFs del chat principal gestionados por el mismo orquestador (generales + modo adulto con gating estricto).
  const modoAdultoActivo = Boolean(adultResult?.adult?.premiumActivo && adultResult?.adult?.unlocked);
  const gifChat = (!proyectoTurno && !media && respuesta)
    ? gifsChat.seleccionarGifChat({
        mensaje: mensajeUsuario,
        respuesta: respuesta || "",
        emocion: audiovisual?.subcategoria || null,
        modoAdulto: modoAdultoActivo,
        userId,
        persistir: persistirEnServidor && userId !== "anonimo"
      })
    : null;
  const gifUrl = media?.url || gifChat?.url || null;
  const gifCategoria = media ? "adulto" : (gifChat?.categoria || null);
  // Conversación: variante de tipeo por largo de respuesta; ESPERANDO/PENSANDO/neutral al azar.
  const conversacion = (respuesta || media) ? reaccionAudiovisual.conversacion({ respuesta: respuesta || "" }) : null;
  // Clima actual (ya obtenido para el contexto) → widget del cliente (hora + clima en el anillo inferior).
  const climaH = herramientas?.clima;
  const clima = climaH && climaH.disponible !== false && Number.isFinite(Number(climaH.temperatura))
    ? { temperatura: Number(climaH.temperatura), descripcion: climaH.descripcion || null }
    : null;
  // Reacción ocasional (emoji) sobre la burbuja del usuario, persistida en el historial.
  let reaccion = null;
  if ((respuesta || media) && userId !== "anonimo") {
    reaccion = reacciones.decidir(userId, mensajeUsuario, { gustosNuevos: memoriaEscritura?.hechos?.gustos || [], pistaLLM: pistaReaccion });
    if (reaccion && persistirEnServidor) historialConversacion.anotarReaccion(userId, reaccion.emoji);
  }

  // Gestor de contexto selectivo (portado de codex/revision-seguridad): solo diagnóstico en desarrollo,
  // no cambia lo que se envía al LLM. En producción no se ejecuta.
  let contextoLLMDebug = null;
  if (process.env.NODE_ENV === "development") {
    try {
      contextoLLMDebug = await gestorContextoLLM.construirContextoLLM({ userId: contexto.userId, mensajeUsuario, estado: contexto.estado || null });
    } catch (error) {
      console.error("Error en gestorContextoLLM:", error?.message);
    }
  }

  if (memoriaLocalDelta) memoriaLocalDelta = gestorMemorias.filtrarDelta(userId, memoriaLocalDelta);
  return {
    respuesta,
    memoriasBorradas: userId && userId !== "anonimo" ? gestorMemorias.leerBorrados(userId) : [],
    llmDisponible: Boolean(respuesta || media || imagenGenerada || gifUrl),
    formato: formato.formato,
    expresion: EXPRESION_NEUTRA,
    video: videoFinal,
    clip,
    audiovisual,
    conversacion,
    clima,
    media,
    imagenUrl: imagenGenerada?.imagenUrl || null,
    imagenBase64: imagenGenerada?.imagenBase64 || null,
    imagenMimeType: imagenGenerada?.mimeType || null,
    imagenPrompt: imagenGenerada?.prompt || null,
    gifUrl: imagenGenerada?.gifUrl || gifUrl,
    gifCategoria: imagenGenerada?.gifUrl ? "general" : gifCategoria,
    mediaUrl: imagenGenerada ? (imagenGenerada.mediaUrl || imagenGenerada.imagenUrl || null) : null,
    mediaTipo: imagenGenerada ? (imagenGenerada.mediaTipo || "image") : null,
    videoUrl: imagenGenerada?.videoUrl || null,
    reaccion: reaccion ? { emoji: reaccion.emoji } : null,
    flujoPremium: { estado: flujo.estado, evento: flujo.evento },
    premium,
    adultMode: adultResult?.adult || null,
    checkout,
    equipoEstado: equipoResultado?.equipoEstado || null,
    delegaciones: equipoResultado?.delegaciones || null,
    cambiosRepo: equipoResultado?.cambiosRepo || null,
    accionesExternas: equipoResultado?.accionesExternas || null,
    reporteAgentePrincipal: equipoResultado?.reporteAgentePrincipal || null,
    traza: equipoResultado?.traza || (trazaChat.length ? trazaChat : null),
    memoriaLocalDelta: memoriaLocalDelta && (memoriaLocalDelta.gustos.length || memoriaLocalDelta.disgustos.length || memoriaLocalDelta.ubicacion || memoriaLocalDelta.notas?.length)
      ? memoriaLocalDelta : null,
    acciones: premiumLocalRes
      ? { ...accionesResultado, premium: { modulo: premiumLocalRes.modulo, operacion: premiumLocalRes.resultado?.op, ok: premiumLocalRes.resultado?.ok !== false, persistidoEn: premiumLocalRes.persistidoEn, estado: premiumLocalRes.persistidoEn === "telefono" ? premiumLocalRes.estado : undefined } }
      : accionesResultado,
    debug: {
      ...(contextoLLMDebug ? { contextoLLM: contextoLLMDebug } : {}),
      llm: debugLLM,
      contexto: mensajeContexto.content,
      onboarding: { siguiente: onboarding.siguiente, faltantes: onboarding.faltantes, hechosTurno: onboarding.hechosTurno },
      historialEnviado: mensajes.length - 2,
      inyeccion: inyeccion.motivos,
      memoriaEscritura,
      memoriaHechos
    }
  };
}

export default orquestador;
