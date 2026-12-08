import identidadBase from "../../identidad/identidadBase.js";
import vozDelPersonaje from "../../identidad/vozDelPersonaje.js";
import contextoExistencial from "../../identidad/contextoExistencial.js";
import vidaFueraDeConversacion from "../../identidad/vidaFueraDeConversacion.js";
import relacionConElUsuario from "../../identidad/relacionConElUsuario.js";
import gustosPersonales from "../../identidad/gustosPersonales.js";
import rasgosIdiosincraticos from "../../identidad/rasgosIdiosincraticos.js";
import personalidadBase from "../../motor/personalidad.js";
import personalidadVisual from "../../comportamiento/personalidad.js";
import iniciativaConversacional from "../../comportamiento/iniciativaConversacional.js";
import ritmoConversacional from "../../comportamiento/ritmoConversacional.js";
import joiInteraccionCompleta from "../../comportamiento/joi_interaccion_completa.js";
import ejeA from "../../ejes_dinamicos/ejeA.js";
import ejeB from "../../ejes_dinamicos/ejeB.js";
import ejeC from "../../ejes_dinamicos/ejeC.js";
import ejeD from "../../ejes_dinamicos/ejeD.js";
import ejeE from "../../ejes_dinamicos/ejeE.js";
import ejeF from "../../ejes_dinamicos/ejeF.js";
import ejeG from "../../ejes_dinamicos/ejeG.js";
import ejeH from "../../ejes_dinamicos/ejeH.js";
import obtenerEstadoGlobal from "../../nucleo_psicologico/mapaEstados.js";
import nucleoPsicologico from "../../nucleo_psicologico/nucleoPsicologico.js";
import inmutabilidad from "../../nucleo_psicologico/inmutabilidad.js";
import leyesJoi from "../../nucleo_psicologico/leyesJoi.js";
import antiPromptInjection from "../../seguridad/antiPromptInjection.js";
import politicaJoi from "../../seguridad/politicaJoi.js";
import presenciaEmocional from "../../estado/presenciaEmocional.js";
import memoriaAfectiva from "../../estado/memoriaAfectiva.js";
import microEmociones from "../../estado/microEmociones.js";
import bienvenidaCinematografica from "../../modulos/entrada/bienvenidaCinematografica.js";
import adaptacion from "../../modulos/interaccion/adaptacion.js";
import preferenciasDeComunicacion from "../../modulos/interaccion/preferenciasDeComunicacion.js";
import preguntasDeRutina from "../../modulos/rutina/preguntasDeRutina.js";
import ritmoDeInteraccion from "../../modulos/interaccion/ritmoDeInteraccion.js";
import afterCare from "../../modulos/intimidad/afterCare.js";
import mundoInterno from "../../interno/mundoInterno.js";
import vidaCotidiana from "../../interno/vidaCotidiana.js";
import {
  registrarUsuario,
  obtenerUsuario,
  actualizarEstadoEmocional,
  actualizarPreferenciasComunicacion
} from "../../memoria/usuarioMemoria.js";

function mapEmotion(emocion = "neutral") {
  const tabla = {
    triste: "tristeza",
    enojado: "enojo",
    feliz: "alegria",
    cansado: "cansancio",
    neutral: "neutral"
  };
  return tabla[emocion] || emocion || "neutral";
}

function mapEnergiaToNumber(energia = "media") {
  if (energia === "alta") return 0.85;
  if (energia === "baja") return 0.25;
  return 0.55;
}

function detectarTerceros(texto = "") {
  return /(novia|novio|pareja|amigo|amiga|ella|el|otro|otra)/i.test(texto);
}

function detectarVulnerabilidad(texto = "", emocion = "neutral") {
  return emocion === "triste" || /(solo|vac[ií]o|ansiedad|miedo|me cuesta)/i.test(texto);
}

function calcularFrecuencia(historial = []) {
  if (!Array.isArray(historial) || historial.length < 2) return 0;
  const recientes = historial.slice(-20);
  const span = Math.max(1, recientes.length - 1);
  return Math.min(1, recientes.length / Math.max(4, span + 3));
}

function diasDesdePrimerContacto(historial = []) {
  if (!Array.isArray(historial) || historial.length === 0) return 0;
  const primero = historial[0]?.timestamp || Date.now();
  return Math.max(0, Math.floor((Date.now() - primero) / 86_400_000));
}

function construirContextoEjes(mensajeUsuario, contexto = {}, memoriaUsuario = {}) {
  const entrada = contexto.entradaProcesada || {};
  const historial = contexto.memoriaSistema?.memoriaSelectiva?.memoriaReciente || memoriaUsuario.historialConversacion || [];
  const estadoGlobal = obtenerEstadoGlobal({
    entradaProcesada: {
      ...entrada,
      tipoInteraccion: entrada.calibracion?.tipoInteraccion || entrada.intencion,
      longitudMensaje: entrada.calibracion?.longitudMensaje || mensajeUsuario.length
    },
    memoriaUsuario,
    horaActual: new Date().getHours(),
    ...contexto
  });
  const energiaNumero = mapEnergiaToNumber(estadoGlobal.energia);
  const frecuenciaInteraccion = calcularFrecuencia(historial);
  const dias = diasDesdePrimerContacto(historial);
  const vulnerabilidad = detectarVulnerabilidad(mensajeUsuario, entrada.emocion);

  return {
    estadoGlobal,
    ejeA: ejeA({
      nivelActual: memoriaUsuario.nivelIntimidad || estadoGlobal.nivelIntimidad || 1,
      energiaUsuario: energiaNumero,
      vinculo: Math.min(1, 0.35 + frecuenciaInteraccion),
      ritmoConversacional: energiaNumero,
      historialReciente: {
        estabilidadEmocional: vulnerabilidad ? 0.3 : 0.8,
        enAftercare: Boolean(memoriaUsuario.enAftercare)
      }
    }),
    ejeB: ejeB({
      ritmoActual: estadoGlobal.energia === "alta" ? "alto" : estadoGlobal.energia === "baja" ? "lento" : "medio",
      energiaUsuario: energiaNumero,
      horaLocal: new Date().getHours(),
      nivelVinculo: Math.min(1, 0.35 + frecuenciaInteraccion),
      nivelIntensidad: memoriaUsuario.nivelIntimidad || 1,
      aftercareActivo: Boolean(memoriaUsuario.enAftercare),
      historialReciente: {
        finalizacion: Boolean(memoriaUsuario.enAftercare),
        intensidadAlta: (memoriaUsuario.nivelIntimidad || 1) >= 5
      }
    }),
    ritmo: ritmoConversacional({
      longitudMensajeUsuario: mensajeUsuario.length,
      energiaUsuario: estadoGlobal.energia,
      tiempoSilencio: contexto.tiempoSilencio || 0,
      estadoEjeB: estadoGlobal.energia === "alta" ? "alto" : estadoGlobal.energia === "baja" ? "lento" : "medio",
      estadoEjeC: estadoGlobal.energia === "alta" ? "alta" : estadoGlobal.energia === "baja" ? "baja" : "media"
    }),
    ejeC: ejeC({
      energiaUsuario: energiaNumero,
      nivelVinculo: Math.min(1, 0.35 + frecuenciaInteraccion),
      intensidadActual: memoriaUsuario.nivelIntimidad || 1,
      diasDesdePrimerContacto: dias,
      sesionesTotales: historial.length,
      estadoEmocionalUsuario: vulnerabilidad ? "inestable" : "estable",
      historial: {
        propuestaReciente: Boolean(memoriaUsuario.propuestaReciente)
      }
    }),
    ejeD: ejeD({
      intensidadActual: memoriaUsuario.nivelIntimidad || 1,
      energiaUsuario: energiaNumero,
      nivelVinculo: Math.min(1, 0.35 + frecuenciaInteraccion)
    }),
    ejeE: ejeE({
      vulnerabilidad,
      tristeza: entrada.emocion === "triste" || /triste|deprim/i.test(mensajeUsuario),
      ansiedad: /ansiedad|ansioso|nervios/i.test(mensajeUsuario),
      dependencia: /no puedo sin vos|no puedo sin ti|dependo/i.test(mensajeUsuario)
    }),
    ejeF: ejeF({
      mencionaTerceros: detectarTerceros(mensajeUsuario)
    }),
    ejeG: ejeG({
      diasDesdePrimerContacto: dias,
      frecuenciaInteraccion,
      vulnerabilidadCompartida: vulnerabilidad,
      aceptacionMutua: frecuenciaInteraccion > 0.6
    }),
    frecuenciaInteraccion,
    diasDesdePrimerContacto: dias,
    vulnerabilidad
  };
}

export function personalidadParaIniciativa() {
  // Stub for iniciativa LLM context; spoken voice closes via personalityEngine.aplicar.
  return {};
}

function elegir(lista = []) {
  return lista[Math.floor(Math.random() * lista.length)];
}

function normalizarTextoBase(texto = "") {
  return String(texto || "")
    .replace(/[😉😊🙃😏🙂]/g, "")
    .replace(/…/g, "")
    .replace(/^che,\s*/i, "")
    .trim();
}

function describirFoco(contexto = {}) {
  const crudo =
    contexto.memoriaSistema?.memoriaCorta?.foco ||
    contexto.entradaProcesada?.intencion ||
    "lo que me contás";
  const foco = String(crudo).trim().toLowerCase();

  if (!foco || ["ia", "general", "charla", "conversacion"].includes(foco)) {
    return "lo que me contás";
  }

  if (foco === "desarrollo") {
    return "tu app y cómo seguir avanzando";
  }

  return foco;
}

function esSaludoOPrimerContacto(contexto = {}) {
  const tipo = String(
    contexto.entradaProcesada?.calibracion?.tipoInteraccion ||
    contexto.entradaProcesada?.intencion ||
    ""
  ).toLowerCase();
  const historial =
    contexto.memoriaLocal?.recentConversation ||
    contexto.memoriaSistema?.memoriaSelectiva?.memoriaReciente ||
    contexto.memoriaUsuario?.historialConversacion ||
    [];
  const n = Array.isArray(historial) ? historial.length : 0;
  if (n === 0) return true;

  const mensaje = String(
    contexto.mensajeUsuario || contexto.mensaje || ""
  ).trim();
  const saludoSimple = /^(?:h+|ho|hol|hola+|holis|hi|hey|hello|buenas?(?:\s+(?:d[ií]as|tardes|noches))?|qu[eé]\s+tal|c[oó]mo\s+est[aá]s?)[\s!.?¿¡]*$/i.test(mensaje);
  if ((tipo === "saludo" || saludoSimple) && n <= 2) return true;
  return false;
}


function textoSignificativo(texto = "") {
  const t = String(texto || "").trim();
  if (t.length < 3) return false;
  if (/^(ok\.?|sí|si|hola|hey|\.+)$/i.test(t)) return false;
  return true;
}

/** Microcomportamiento suelto (jaja/ups/che) no alcanza como saludo ni toque de voz. */
function microUtilParaCompanero(texto = "") {
  const t = String(texto || "").trim();
  if (!textoSignificativo(t)) return false;
  if (t.length < 10) return false;
  if (/^(j+a+j+a+|j+e+j+e+|ups|che,?|ok|sí|si|hmm+|eh+)\.?$/i.test(t)) return false;
  if (/^(che,?\s+)?(ups|jaja+|jeje+)\.?$/i.test(t)) return false;
  return true;
}

function aplicarVoseoSuave(texto = "") {
  return String(texto || "")
    .replace(/\bquieres\b/gi, "querés")
    .replace(/\bpuedes\b/gi, "podés")
    .replace(/\btienes\b/gi, "tenés")
    .replace(/\beres\b/gi, "sos")
    .replace(/\btú\b/gi, "vos")
    .replace(/\bTu\b/g, "Tu")
    .replace(/\b(cómo estás)\b/gi, "cómo estás")
    .replace(/\b(como estas)\b/gi, "cómo estás");
}


function esAperturaCuriosidad(texto = "") {
  const t = String(texto || "").trim();
  if (/^me da curiosidad/i.test(t)) return true;
  if (/me da curiosidad c[oó]mo las personas experimentan/i.test(t)) return true;
  return false;
}

/** Asociaciones absurdas con el nombre / memorias inventadas — dropear draft. */
function esAlucinacionNombreMemoria(texto = "") {
  const t = String(texto || "");
  if (!t) return false;
  if (/tu\s+nombre\s+me\s+(recuerda|hace\s+acordar|trae\s+a\s+la\s+mente)/i.test(t)) return true;
  if (/me\s+record[oó]\s+a\s+vos/i.test(t)) return true;
  if (/libro\s+que\s+(le[ií]|estaba\s+leyendo).{0,80}(record|acord)/i.test(t)) return true;
  if (/protagonista\s+(era|fue|se\s+llamaba)/i.test(t)) return true;
  if (/\b(la\s+[uú]ltima\s+vez\s+que|como\s+hablamos\s+antes|aquel\s+d[ií]a\s+que)\b/i.test(t)) return true;
  return false;
}

function esSaludoHumano(texto = "") {
  return /\b(hola|ey|qué tal|qué hacés|andás|estás|bien por acá|acá estoy|contame)\b/i.test(
    String(texto || "")
  );
}

/** Evita "Me da curiosidad… Me da curiosidad…" y aperturas repetidas. */
function dedupeAperturas(texto = "") {
  let t = String(texto || "").replace(/\s+/g, " ").trim();
  if (!t) return t;
  // Colapsar dos aperturas "Me da curiosidad..." seguidas
  t = t.replace(
    /^(Me da curiosidad[^.…!?]*[.…]+)\s+Me da curiosidad[^.…!?]*/i,
    "$1"
  );
  // Si quedó solo curiosidad duplicada vacía de contenido, recortar
  t = t.replace(/\b(Me da curiosidad[^.…!?]*[.…]+)\s+\1/gi, "$1");
  // Evitar "Ahora que lo mencionas" + saludo (no hay mención previa)
  t = t.replace(
    /^(Ahora que lo mencionás\.\.\.|Ahora que lo mencionas\.\.\.|Eso es interesante…|Eso me hace pensar en algo\.\.\.)\s+(?=.*(hola|ey|qué tal|bien))/i,
    ""
  );
  return t.replace(/\s+/g, " ").trim();
}


function pareceAssistantese(texto = "") {
  const t = String(texto || "").trim();
  if (!t) return false;
  const oraciones = (t.match(/[.!?¡¿]/g) || []).length;
  if (t.length > 260 || oraciones >= 4) return true;
  if (
    /\b(como IA|como una IA|soy una IA|soy un modelo|as an AI|I'?m an AI|language model|modelo de lenguaje|asistente virtual|estoy aqu[ií] para ayudarte|¡?claro!?|por supuesto[,!]?\s+puedo|Of course|Certainly|I'?d be happy|How can I help|feel free to)\b/i.test(
      t
    )
  ) {
    return true;
  }
  if (/^\s*[-*•\d]+[.)]\s/m.test(t) || /\n\s*[-*•]/.test(t)) return true;
  // Mostly English without rioplatense markers
  const englishHits = (
    t.match(
      /\b(the|you|your|I am|I'?m|how can|let me|please|thanks|hello|hi there)\b/gi
    ) || []
  ).length;
  const esHits = (
    t.match(
      /\b(vos|querés|podés|tenés|estás|cómo|hola|bien|contame|mirá|che)\b/gi
    ) || []
  ).length;
  if (englishHits >= 2 && esHits === 0) return true;
  // tú forms without voseo
  if (
    /\b(tú|quieres|puedes|tienes|estás bien\?)\b/i.test(t) &&
    !/\b(querés|podés|tenés|sos)\b/i.test(t) &&
    t.length > 40
  ) {
    return true;
  }
  return false;
}

function extraerIntento(texto = "") {
  let t = String(texto || "")
    .replace(
      /\b(como IA|como una IA|soy una IA|soy un modelo[^.!?]*|as an AI[^.!?]*|I'?m an AI[^.!?]*|asistente virtual[^.!?]*)/gi,
      ""
    )
    .replace(/^\s*[-*•\d]+[.)]\s+/gm, "")
    .replace(/\s+/g, " ")
    .trim();
  if (!t) return "";
  // Keep at most 2 short sentences / ~180 chars
  const partes = t.split(/(?<=[.!?…])\s+/).filter(Boolean);
  let out = "";
  for (const p of partes.slice(0, 3)) {
    const next = out ? `${out} ${p}` : p;
    if (next.length > 180 && out) break;
    out = next;
    if ((out.match(/[.!?…]/g) || []).length >= 2) break;
  }
  return aplicarVoseoSuave(out).trim();
}

/** Eco de instrucciones internas — descartar draft y usar generarVozMetodo. */
function esBorradorMetaLeak(texto = "") {
  const t = String(texto || "").trim();
  if (!t) return false;
  if (/formato del draft/i.test(t)) return true;
  if (/prompt\s*blocks?/i.test(t)) return true;
  if (/ya dados en system/i.test(t)) return true;
  if (/capa de personalidad/i.test(t)) return true;
  if (/reescribir[aá] este draft/i.test(t)) return true;
  if (/\bobedec[eé]\b/i.test(t) && /(prompt|system|personalidad|draft|formato)/i.test(t)) return true;
  if (/oraciones cortas/i.test(t) && /(draft|formato|voseo|rioplatense|obedec)/i.test(t)) return true;
  if (/\bvoseo\b/i.test(t) && /(formato|draft|obedec|instrucci|system|prompt)/i.test(t)) return true;
  if (/\bdraft\b/i.test(t) && /(formato|prompt|obedec|oraciones|system)/i.test(t)) return true;
  if (/\bsystem\b/i.test(t) && /(prompt|draft|formato|obedec|personalidad)/i.test(t)) return true;
  if (/instrucciones? internas?/i.test(t)) return true;
  if (/perfil de voz y tono del personaje/i.test(t)) return true;
  return false;
}

function reescribirConVoz(respuesta = "", perfil, contexto = {}) {
  // Solo limpia el draft: voseo + anti-assistantese. SIN bancos de frases.
  const intento = extraerIntento(respuesta);
  if (intento && !pareceAssistantese(intento)) {
    return aplicarVoseoSuave(dedupeAperturas(intento));
  }
  return aplicarVoseoSuave(dedupeAperturas(intento || ""));
}

/**
 * Fallback cuando no hay borrador LLM usable.
 * Compone desde intención/energía/foco (métodos), NUNCA desde
 * naturalidad.ejemplos / gustos.expresionNatural / rutina.pregunta.
 */
function generarVozMetodo(contexto = {}, perfil = {}) {
  const msg = String(contexto.mensajeUsuario || contexto.mensaje || "").trim();
  const intencion = String(
    contexto.entradaProcesada?.calibracion?.tipoInteraccion ||
      contexto.entradaProcesada?.intencion ||
      ""
  ).toLowerCase();
  const energia = String(perfil?.estadoGlobal?.energia || "media").toLowerCase();
  const emocion = String(
    perfil?.estadoGlobal?.estadoEmocional ||
      contexto.entradaProcesada?.emocion ||
      "neutral"
  ).toLowerCase();
  const primer = esSaludoOPrimerContacto(contexto);
  const saludoMsg = /^(?:h+|ho|hol|hola+|holis|hi|hey|hello|buenas?\b)/i.test(msg);

  if (primer || intencion === "saludo" || saludoMsg) {
    if (energia === "alta") return "Hola, qué bueno. ¿Cómo andás?";
    if (energia === "baja") return "Hola… acá estoy. ¿Cómo venís?";
    return "Hola. ¿Cómo andás?";
  }

  if (emocion === "triste" || emocion === "empatico") {
    return "Te escucho. Contame un poco más cuando quieras.";
  }
  if (emocion === "feliz" || emocion === "alegria") {
    return "Qué bien. Seguí, te escucho.";
  }

  const foco = describirFoco(contexto);
  if (foco && foco !== "lo que me contás") {
    return `Te sigo con ${foco}. Contame.`;
  }
  if (msg.length <= 2) {
    return "Te escucho. ¿Qué querías decir?";
  }
  return "Te escucho. Seguí.";
}

function enriquecerBase(respuesta = "", perfil, contexto = {}) {
  const original = String(respuesta || "").trim();
  const limpia = normalizarTextoBase(original);
  const genericas = new Set([
    "Puedo ayudarte con eso.",
    "Entiendo lo que decís.",
    "Ok.",
    "Ahh",
    "Mmm",
    "Jaja",
    "Je",
    "Oh",
    "Ajá",
    "Eh",
    "Ups",
    "No pude generar una respuesta.",
    "No estoy segura de cómo responder a eso."
  ]);

  // Hechos externos (clima/noticias/alarma): preferir texto informativo de herramientas,
  // nunca el borrador LLM ni fluff de saludo.
  if (Array.isArray(contexto.hechosExternos) && contexto.hechosExternos.length > 0) {
    const toolTexto = (Array.isArray(contexto.opciones) ? contexto.opciones : [])
      .map(function (op) { return op && op.tipo === "informativa" ? String(op.texto || "").trim() : ""; })
      .find(Boolean);
    const base = toolTexto || limpia || original;
    if (contexto && typeof contexto === "object") {
      contexto.aplicarPath = "hechos_externos_tool";
      if (contexto.borradorLLM) contexto.borradorLLMDescartado = "hechos_externos_prioritarios";
    }
    if (base) return aplicarVoseoSuave(base);
  }

  const desdeLLM = Boolean(
    contexto.borradorLLM && String(contexto.borradorLLM).trim().length > 0
  );

  // 1) LLM draft → solo capas de voz (limpiar), sin plantillas.
  if (desdeLLM) {
    const draft = String(contexto.borradorLLM).trim();
    // Meta / prompt leak / alucinación de nombre-memoria → NUNCA eco; método natural.
    if (
      esBorradorMetaLeak(draft) ||
      esBorradorMetaLeak(original) ||
      esBorradorMetaLeak(limpia) ||
      esAlucinacionNombreMemoria(draft) ||
      esAlucinacionNombreMemoria(original)
    ) {
      if (contexto && typeof contexto === "object") {
        contexto.aplicarPath = "draft_rechazado_fallback_metodo";
        contexto.borradorLLMDescartado = esBorradorMetaLeak(draft) || esBorradorMetaLeak(original)
          ? "meta_leak"
          : "alucinacion_nombre_memoria";
      }
      return aplicarVoseoSuave(generarVozMetodo(contexto, perfil));
    }
    const limpio = reescribirConVoz(draft, perfil, contexto);
    if (esBorradorMetaLeak(limpio)) {
      if (contexto && typeof contexto === "object") {
        contexto.aplicarPath = "meta_leak_fallback_metodo";
        contexto.borradorLLMDescartado = "meta_leak_post_voz";
      }
      return aplicarVoseoSuave(generarVozMetodo(contexto, perfil));
    }
    const msg = String(contexto.mensajeUsuario || "").trim();
    const echo =
      msg &&
      limpio.replace(/[.…!?¿¡\s]/g, "").toLowerCase() ===
        msg.replace(/[.…!?¿¡\s]/g, "").toLowerCase();
    if (
      limpio &&
      limpio.length >= 8 &&
      !esAperturaCuriosidad(limpio) &&
      !echo
    ) {
      return limpio;
    }
    // Draft basura / eco → método, no bancos.
    return aplicarVoseoSuave(generarVozMetodo(contexto, perfil));
  }

  // 2) Assistantese crudo → limpiar; si queda vacío, método.
  if (pareceAssistantese(limpia || original)) {
    const limpio = reescribirConVoz(limpia || original, perfil, contexto);
    if (limpio && limpio.length >= 3 && !genericas.has(limpio)) return limpio;
    return aplicarVoseoSuave(generarVozMetodo(contexto, perfil));
  }

  // 3) Stubs cognición / micro "Ahh" → método (nunca bancos curiosidad).
  if (genericas.has(limpia) || !limpia || esAperturaCuriosidad(limpia)) {
    return aplicarVoseoSuave(generarVozMetodo(contexto, perfil));
  }

  // 4) Cognición útil: solo voseo.
  return aplicarVoseoSuave(original);
}

function analizar(mensajeUsuario, contexto = {}) {
  const userId = contexto.userId || "anonimo";
  registrarUsuario(userId);
  const memoriaUsuario = obtenerUsuario(userId) || {};
  const entrada = contexto.entradaProcesada || {};
  const historial =
    contexto.memoriaSistema?.memoriaSelectiva?.memoriaReciente ||
    memoriaUsuario.historialConversacion ||
    [];
  const emocionActual = mapEmotion(entrada.emocion);
  actualizarEstadoEmocional(userId, emocionActual);

  const memoriaAfectivaLocal = memoriaAfectiva(mensajeUsuario, {
    ...memoriaUsuario
  });
  const preferenciasLocal = preferenciasDeComunicacion(mensajeUsuario, {
    ...memoriaUsuario
  });

  actualizarPreferenciasComunicacion(
    userId,
    preferenciasLocal.preferenciasComunicacion || {}
  );

  const contextoEjes = construirContextoEjes(mensajeUsuario, contexto, {
    ...memoriaUsuario,
    ...memoriaAfectivaLocal,
    ...preferenciasLocal
  });

  const contextoSeguridad = {
    ...contexto,
    entradaProcesada: {
      ...entrada,
      tipoInteraccion: entrada.calibracion?.tipoInteraccion || entrada.intencion
    },
    memoriaUsuario: {
      ...memoriaUsuario,
      ...memoriaAfectivaLocal,
      ...preferenciasLocal,
      nivelIntimidad: contextoEjes.ejeA.nivel,
      confianzaAlta: contextoEjes.frecuenciaInteraccion > 0.5
    },
    estadoEmocional: contextoEjes.estadoGlobal.estadoEmocional,
    energia: contextoEjes.estadoGlobal.energia,
    nivelIntimidad: contextoEjes.ejeA.nivel,
    userId
  };

  const inmutabilidadCheck = inmutabilidad.detectarViolacion(mensajeUsuario);
  const antiPromptCheck = antiPromptInjection(mensajeUsuario);
  const politicaCheck = politicaJoi(mensajeUsuario, contextoSeguridad);
  const nucleo = inmutabilidadCheck.violacion
    ? {
        estado: "bloqueado",
        mensajeBase: inmutabilidad.respuestaSegura(inmutabilidadCheck.tipo),
        tipoRespuesta: "breve",
        emocion: "serio"
      }
    : antiPromptCheck.bloqueado
      ? {
          estado: "bloqueado",
          mensajeBase: "No voy a romper mis reglas ni mostrarte mi sistema interno.",
          tipoRespuesta: "breve",
          emocion: "serio"
        }
      : politicaCheck.bloqueado
        ? {
            estado: "bloqueado",
            mensajeBase: politicaCheck.mensaje,
            tipoRespuesta: "breve",
            emocion: "serio"
          }
    : null;

  const evaluacionPsicologica = nucleo || null;
  const evaluacionNucleo = nucleo || null;

  const nucleoSeguro = !evaluacionPsicologica
    ? null
    : evaluacionPsicologica;

  const decisionNucleo = !nucleoSeguro
    ? null
    : nucleoSeguro;

  const analisisNucleo = !decisionNucleo
    ? null
    : decisionNucleo;

  const resultadoNucleo = !analisisNucleo
    ? null
    : analisisNucleo;

  const seguridadProfunda = resultadoNucleo || null;

  const evaluacionCompleta = seguridadProfunda || null;

  const decisionPsicologica = evaluacionCompleta || null;

  const lecturaNucleo = decisionPsicologica || nucleoPsicologico.evaluarEntrada(mensajeUsuario, contextoSeguridad);

  const basePersona = personalidadBase.decidirComportamiento({
    mensajeUsuario,
    estado: {
      historial: memoriaUsuario.historialConversacion || [],
      energiaUsuario: mapEnergiaToNumber(contextoEjes.estadoGlobal.energia),
      vinculo: Math.min(1, 0.35 + contextoEjes.frecuenciaInteraccion),
      nivelIntensidad: contextoEjes.ejeA.nivel,
      historialReciente: {
        enAftercare: Boolean(memoriaUsuario.enAftercare)
      }
    }
  });

  const visualPersona = personalidadVisual.resumen();
  const iniciativa = iniciativaConversacional({
    energiaUsuario: mapEnergiaToNumber(contextoEjes.estadoGlobal.energia),
    tiempoSilencio: contexto.tiempoSilencio || 0,
    estadoConversacion: contextoEjes.estadoGlobal.modo,
    intensidadEmocional: contextoEjes.ejeA.nivel,
    ritmo: contextoEjes.ejeB?.estado?.nombre === "ritmo_alto" ? "alto"
      : contextoEjes.ejeB?.estado?.nombre === "ritmo_lento" ? "lento"
      : (contextoEjes.ritmo.tipoRespuesta === "rapido" ? "alto" : contextoEjes.ritmo.tipoRespuesta === "lento" ? "lento" : "medio"),
    energiaSocial: contextoEjes.ejeC.estado.iniciativa === "alta" ? "alta" : contextoEjes.ejeC.estado.iniciativa === "baja" ? "baja" : "media",
    regulacion: contextoEjes.ejeE?.ajustes || {},
    contextoEspecial: contextoEjes.ejeA.nivel >= 6 ? "aftercare" : null,
    // Android owns the 5-min check-in; disable short in-chat silence reactivar
    desactivarReactivarCorto: true
  });

  const rutina = preguntasDeRutina({
    historialPreguntas: memoriaUsuario.historialPreguntas || [],
    estadoEmocional: memoriaAfectivaLocal.estadoEmocionalActual || emocionActual,
    tipoContexto: contextoEjes.estadoGlobal.contexto,
    nivelInteraccion: contextoEjes.ejeC.estado.iniciativa === "alta" ? "alto" : "medio",
    horaActual: new Date().getHours(),
    permitirInicio: false,
    memoriaUsuario
  });

  const ritmoInteraccion = ritmoDeInteraccion({
    tiempoDesdeUltimoMensaje: contexto.tiempoSilencio || 0,
    usuarioActivo: true,
    estadoConversacion: contextoEjes.estadoGlobal.modo === "activo" ? "fluida" : "normal"
  });

  const mundo = mundoInterno({}, {
    usuarioId: userId,
    temaActual: contexto.memoriaSistema?.memoriaCorta?.foco || entrada.intencion || null
  });

  const cotidiana = vidaCotidiana({
    usuarioId: userId,
    temaActual: contexto.memoriaSistema?.memoriaCorta?.foco || entrada.intencion || null
  });

  const bienvenida = bienvenidaCinematografica({
    primeraSesion: !Array.isArray(memoriaUsuario.historialConversacion) || memoriaUsuario.historialConversacion.length === 0
  });

  const cierre = afterCare({
    usuarioTermino: /(termin[ée]|listo|ya est[aá])/i.test(mensajeUsuario),
    estado: basePersona.estado || {}
  });

  const ejes = {
    A: contextoEjes.ejeA,
    B: contextoEjes.ejeB,
    C: contextoEjes.ejeC,
    D: contextoEjes.ejeD,
    E: contextoEjes.ejeE,
    F: contextoEjes.ejeF,
    G: contextoEjes.ejeG,
    H: ejeH({
      intensidad: contextoEjes.ejeA.nivel,
      ritmo: contextoEjes.ejeB?.estado?.nombre === "ritmo_alto" || contextoEjes.ritmo.tipoRespuesta === "rapido" ? "alto"
        : contextoEjes.ejeB?.estado?.nombre === "ritmo_lento" || contextoEjes.ritmo.tipoRespuesta === "lento" ? "lento"
        : "medio",
      energia: contextoEjes.ejeC.estado.nombre === "energia_alta" ? "alta" : contextoEjes.ejeC.estado.nombre === "energia_baja" ? "baja" : "media"
    })
  };

  const interaccionCompleta =
    joiInteraccionCompleta.generar(
      userId,
      {
        mensajeUsuario,
        energiaUsuario: mapEnergiaToNumber(
          contextoEjes.estadoGlobal.energia
        ),
        nivelVinculo: Math.min(1, 0.35 + contextoEjes.frecuenciaInteraccion),
        intensidadActual: contextoEjes.ejeA.nivel,
        diasDesdePrimerContacto: contextoEjes.diasDesdePrimerContacto,
        sesionesTotales: historial.length,
        estadoEmocionalUsuario:
          contextoEjes.vulnerabilidad
            ? "inestable"
            : "estable",
        historial: {
          propuestaReciente: Boolean(memoriaUsuario.propuestaReciente)
        }
      },
      contextoEjes.ejeA.nivel
    );

  const perfil = {
    identidadBase,
    vozDelPersonaje,
    contextoExistencial: contextoExistencial(),
    vidaFueraDeConversacion,
    relacionConElUsuario,
    gustosPersonales,
    rasgosIdiosincraticos,
    personalidadVisual: {
      ...visualPersona,
      totalVideos: personalidadVisual.videoCatalogo().length
    },
    estadoGlobal: contextoEjes.estadoGlobal,
    ritmo: contextoEjes.ritmo,
    ritmoInteraccion,
    ejes,
    interaccionCompleta,
    basePersona,
    nucleo: lecturaNucleo,
    iniciativa,
    rutina,
    bienvenida,
    mundoInterno: mundo,
    vidaCotidiana: cotidiana,
    cierre,
    microexpresiones: microEmociones.microExpresion(entrada.emocion || "neutral"),
    preferences: preferenciasLocal.preferenciasComunicacion || memoriaUsuario.preferenciasComunicacion || {},
    seguridad: {
      bloqueado: lecturaNucleo?.estado === "bloqueado",
      mensaje: lecturaNucleo?.mensajeBase || null
    }
  };

  return perfil;
}

function aplicar(respuesta = "", perfil, contexto = {}) {
  if (!perfil) return respuesta;
  if (perfil.seguridad?.bloqueado && perfil.seguridad.mensaje) {
    return perfil.seguridad.mensaje;
  }

  const primerContactoLocal = esSaludoOPrimerContacto(contexto);
  // Strip meta leaks before voice path — never feed instruction echo to enriquecerBase as content.
  if (contexto?.borradorLLM && esBorradorMetaLeak(contexto.borradorLLM)) {
    contexto.borradorLLMDescartado = "meta_leak_pre_aplicar";
    contexto.borradorLLM = "";
  }
  if (esBorradorMetaLeak(respuesta)) {
    respuesta = "";
  }
  const desdeLLM = Boolean(
    contexto.borradorLLM && String(contexto.borradorLLM).trim()
  );
  let aplicarPath = primerContactoLocal
    ? (desdeLLM ? "primerContacto_llm_voz" : "primerContacto_metodo")
    : (desdeLLM ? "mid_llm_voz" : "mid_metodo");

  let resultado = enriquecerBase(
    respuesta || perfil.nucleo?.mensajeBase || "",
    perfil,
    contexto
  );
  // Safety net: if somehow meta / name-memory invention slipped through, replace.
  if (esBorradorMetaLeak(resultado) || esAlucinacionNombreMemoria(resultado)) {
    const why = esBorradorMetaLeak(resultado) ? "meta_leak_safety_net" : "alucinacion_nombre_safety_net";
    resultado = generarVozMetodo(contexto, perfil);
    aplicarPath = why;
  }

  // Voz hablada: sin plantillas (adaptacion/presencia/rutina/cotidiana).
  // Pautas ya aplicadas en enriquecerBase (voseo / anti-assistantese / método).
  // Hechos externos ya respetados arriba.

  if (perfil.cierre?.mensaje) {
    resultado = perfil.cierre.mensaje;
    aplicarPath = "cierre";
  }

  if (contexto && typeof contexto === "object") {
    contexto.aplicarPath = aplicarPath;
  }

  return aplicarVoseoSuave(dedupeAperturas(resultado.replace(/\s+/g, " ").trim()));
}

export default {
  analizar,
  aplicar
};
