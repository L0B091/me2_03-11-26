/*
* ORQUESTADOR.JS
* Punto único de entrada del sistema
* Conecta: Entrada → Memoria → Cognición → Personalidad → Estilo
*/

// =============================
//  ETIQUETAS DEL SISTEMA
// =============================
// [ENTRY]      → Entrada del usuario
// [MEMORY]     → Gestión de memoria
// [CONTEXT]    → Contexto unificado
// [COGNITION]  → Motor de decisión
// [PERSONA]    → Personalidad
// [STYLE]      → Estilo expresivo
// [OUTPUT]     → Respuesta final

import procesadorEntrada from "../motor/procesadorEntrada.js";
import cognicion from "../motor/cognicion.js";
import personalidad from "../motor/personalidad.js";
import estiloExpresivo from "../motor/estiloExpresivo.js";

import { obtenerUsuario } from "../memoria/usuarioMemoria.js";
import historialConversacion from "../memoria/historialConversacion.js";
import writeBackEngine from "../memoria/writebackengine.js";
import codigoMemoria from "../memoria/codigoMemoria.js";
import documentosFiscales from "../memoria/documentosFiscales.js";

//  NUEVO: MEMORIA ORQUESTADOR
import memoriaOrquestador from "../memoria/memoriaOrquestador.js";
import veniceClient from "../llm/veniceClient.js";
import premiumManager from "../modulos/premium/premiumManager.js";
import adultMode from "../modulos/premium/adultMode.js";
import mercadoPagoApi from "../api/mercadoPago.js";
import expresionFinal from "../modulos/expresion/expresionFinal.js";
import selectorVideo from "../modulos/video/selectorVideo.js";
import personalityEngine from "../modulos/personalidad/personalityEngine.js";
import preferenciaNombre from "../modulos/interaccion/preferenciaNombre.js";
import datosUsuario from "../memoria/datosUsuario.js";
import { enriquecerConHerramientas } from "../modulos/herramientasChat.js";

function normalizarMemoriaLocal(memoriaLocal = {}) {
  if (!memoriaLocal || typeof memoriaLocal !== "object") {
    return null;
  }

  const recentConversation = Array.isArray(memoriaLocal.recentConversation)
    ? memoriaLocal.recentConversation
      .map(item => ({
        tipo: item?.role === "assistant" ? "joi" : "user",
        mensaje: String(item?.text || "").trim()
      }))
      .filter(item => item.mensaje)
    : [];

  return {
    source: memoriaLocal.source || "android_local_primary",
    characterName: memoriaLocal.characterName || null,
    shortTermFocus: memoriaLocal.shortTermFocus || null,
    shortTermIntent: memoriaLocal.shortTermIntent || null,
    recentConversation,
    persistentMemories: Array.isArray(memoriaLocal.persistentMemories)
      ? memoriaLocal.persistentMemories
      : [],
    importantMemories: Array.isArray(memoriaLocal.importantMemories)
      ? memoriaLocal.importantMemories
      : [],
    codeMemories: Array.isArray(memoriaLocal.codeMemories)
      ? memoriaLocal.codeMemories
      : [],
    fiscalMemories: Array.isArray(memoriaLocal.fiscalMemories)
      ? memoriaLocal.fiscalMemories
      : []
  };
}

async function orquestador(mensajeUsuario, contexto = {}) {
  let memoriaUsuario = null;
  const memoriaLocal = Object.prototype.hasOwnProperty.call(contexto, "memoriaLocal")
    ? normalizarMemoriaLocal(contexto.memoriaLocal)
    : null;
  const persistirEnServidor =
    !memoriaLocal || memoriaLocal.source !== "android_local_primary";
  const nombrePersonajeDetectado = preferenciaNombre.extraerNombrePersonaje(
    mensajeUsuario,
    { memoriaLocal }
  );

  if (contexto.userId && nombrePersonajeDetectado && persistirEnServidor) {
    preferenciaNombre.guardarNombrePersonaje(
      contexto.userId,
      nombrePersonajeDetectado
    );
  }

  if (contexto.userId) {
    try {
      memoriaUsuario = obtenerUsuario(contexto.userId);
    } catch (err) {
      memoriaUsuario = null;
    }
  }

  // =========================================================
  // [ENTRY] 1. ENTRADA
  // =========================================================

  const entradaProcesada =
    procesadorEntrada.procesarEntrada(
      contexto.userId || "anonimo",
      mensajeUsuario,
      memoriaLocal?.recentConversation ||
        memoriaUsuario?.historialConversacion ||
        []
    );

  // =========================================================
  // [MEMORY] 2. MEMORIA (USUARIO BASE)
  // =========================================================

  // NUEVO: MEMORIA COGNITIVA COMPLETA
  let memoriaSistema = null;

  if (contexto.userId) {
    try {
      memoriaSistema = await memoriaOrquestador.ejecutar({
        userId: contexto.userId,
        mensaje: mensajeUsuario,
        entradaProcesada,
        persistirEnServidor
      });
    } catch (err) {
      console.error("Error en memoriaOrquestador:", err);
      memoriaSistema = null;
    }
  }

  // =========================================================
  // [CONTEXT] 3. CONTEXTO UNIFICADO
  // =========================================================

  const contextoCompleto = {
    ...contexto,
    mensajeUsuario,
    entradaProcesada,
    memoriaUsuario,
    memoriaLocal,

    //  NUEVO: CONTEXTO COGNITIVO COMPLETO
    memoriaSistema,
    memoriaEspecializada: {
      codigoReciente: contexto.userId
        ? codigoMemoria.contextoBreve(contexto.userId, 5)
        : [],
      documentosFiscales: contexto.userId
        ? documentosFiscales.resumen(contexto.userId)
        : null,
      premium: contexto.userId
        ? premiumManager.obtenerEstado(contexto.userId)
        : null
    }
  };

  if (nombrePersonajeDetectado) {
    contextoCompleto.memoriaLocal = {
      ...(contextoCompleto.memoriaLocal || {}),
      characterName: nombrePersonajeDetectado
    };
  }

  const nombrePersonaje = preferenciaNombre.obtenerNombrePersonaje({
    ...contextoCompleto,
    datosUsuario: contexto.userId ? datosUsuario.obtener(contexto.userId) : null
  });
  contextoCompleto.characterName = nombrePersonaje;

  if (memoriaLocal?.shortTermFocus) {
    contextoCompleto.memoriaSistema = {
      ...memoriaSistema,
      memoriaCorta: {
        ...(memoriaSistema?.memoriaCorta || {}),
        foco: memoriaLocal.shortTermFocus,
        intencionDetectada:
          memoriaLocal.shortTermIntent ||
          memoriaSistema?.memoriaCorta?.intencionDetectada
      }
    };
  }

  if (memoriaLocal?.recentConversation?.length) {
    contextoCompleto.memoriaSistema = {
      ...(contextoCompleto.memoriaSistema || {}),
      memoriaSelectiva: {
        ...(contextoCompleto.memoriaSistema?.memoriaSelectiva || {}),
        memoriaReciente: memoriaLocal.recentConversation
      }
    };
  }

  if (memoriaLocal?.codeMemories?.length) {
    contextoCompleto.memoriaEspecializada.codigoReciente =
      memoriaLocal.codeMemories;
  }

  if (memoriaLocal?.fiscalMemories?.length) {
    contextoCompleto.memoriaEspecializada.documentosFiscales = {
      source: "android_local_primary",
      totalDocumentos: memoriaLocal.fiscalMemories.length,
      items: memoriaLocal.fiscalMemories
    };
  }

  // =========================================================
  // [ADULT] Modo Adulto — gate Premium → keyword → intensidad
  // =========================================================
  let adultResult = {
    intercept: false,
    adult: contexto.userId ? adultMode.obtenerEstado(contexto.userId) : null,
    checkout: null,
    video: null
  };
  try {
    adultResult = await adultMode.procesarEnChat(
      contexto.userId,
      mensajeUsuario,
      {
        premium: contextoCompleto.memoriaEspecializada.premium,
        intentarCheckout: true
      }
    );
  } catch (error) {
    console.error("Error en adultMode:", error);
  }
  contextoCompleto.adultMode = adultResult?.adult || null;

  if (adultResult?.intercept) {
    const expresionMeta = adultResult.toneOverride || {
      tono: "calido",
      ritmo: "suave",
      microexpresion: "mirada_atenta",
      intensidad: "suave"
    };
    const video =
      adultResult.video ||
      selectorVideo.seleccionarVideo(contextoCompleto, expresionMeta);

    let checkout = adultResult.checkout || null;
    if (adultResult.needsCheckout && contexto.userId) {
      try {
        const link = await mercadoPagoApi.generarLinkPago(contexto.userId, "Modo Adulto");
        premiumManager.registrarCheckout(contexto.userId, {
          preferenceId: link?.id || link?.preferenceId,
          feature: "Modo Adulto",
          initPoint: link?.init_point || link?.sandbox_init_point
        });
        checkout = {
          initPoint: link?.init_point || link?.sandbox_init_point || null,
          preferenceId: link?.id || link?.preferenceId || null
        };
      } catch (error) {
        checkout = null;
      }
    }

    if (contexto.userId && adultResult.respuesta && persistirEnServidor) {
      historialConversacion.registrarMensaje(
        contexto.userId,
        adultResult.respuesta,
        "joi"
      );
    }

    return {
      respuesta: adultResult.respuesta,
      expresion: expresionMeta,
      video,
      premium: contextoCompleto.memoriaEspecializada.premium,
      adultMode: adultResult.adult,
      checkout,
      debug: {
        adultMode: adultResult,
        memoriaLocal,
        memoriaUsuario
      }
    };
  }

  const perfilPersonalidad =
    personalityEngine.analizar(
      mensajeUsuario,
      contextoCompleto
    );

  contextoCompleto.personalidad = perfilPersonalidad;

  if (
    nombrePersonajeDetectado ||
    preferenciaNombre.debePreguntarNombrePersonaje(mensajeUsuario, contextoCompleto)
  ) {
    const respuesta = nombrePersonajeDetectado
      ? preferenciaNombre.construirConfirmacionNombrePersonaje(nombrePersonajeDetectado)
      : preferenciaNombre.construirPreguntaNombrePersonaje();
    const expresion = expresionFinal.aplicarExpresionFinal(
      respuesta,
      contextoCompleto
    );
    const video = selectorVideo.seleccionarVideo(
      contextoCompleto,
      expresion.metadata
    );

    if (contexto.userId && respuesta && persistirEnServidor) {
      historialConversacion.registrarMensaje(
        contexto.userId,
        respuesta,
        "joi"
      );
    }

    return {
      respuesta: expresion.mensaje,
      expresion: expresion.metadata,
      video,
      premium: contextoCompleto.memoriaEspecializada.premium,
      debug: {
        memoriaLocal,
        memoriaUsuario,
        memoriaSistema,
        characterName: contextoCompleto.characterName,
        nombrePersonajeDetectado
      }
    };
  }

  let debugMemoriaEscritura = null;

  if (contexto.userId && persistirEnServidor) {
    try {
      debugMemoriaEscritura =
        writeBackEngine.evaluarWriteBack({
          userId: contexto.userId,
          mensaje: mensajeUsuario,
          entradaProcesada
        });
    } catch (error) {
      console.error("Error en writeBackEngine:", error);
      debugMemoriaEscritura = {
        guardado: false,
        error: error.message
      };
    }
  }

  // =========================================================
  // [TOOLS] Clima / noticias / despertador (hechos → opciones → cognición/aplicar)
  // =========================================================
  let herramientasDebug = null;
  let alarmaChat = null;
  let syncAlarms = false;
  try {
    const tools = await enriquecerConHerramientas(mensajeUsuario, contextoCompleto);
    herramientasDebug = tools.debug || null;
    alarmaChat = tools.alarma || null;
    syncAlarms = Boolean(tools.syncAlarms);
    if (Array.isArray(tools.hechosExternos) && tools.hechosExternos.length) {
      contextoCompleto.hechosExternos = tools.hechosExternos;
    }
    if (Array.isArray(tools.opciones) && tools.opciones.length) {
      contextoCompleto.opciones = [
        ...tools.opciones,
        ...(Array.isArray(contextoCompleto.opciones) ? contextoCompleto.opciones : [])
      ];
    }
  } catch (error) {
    console.error("Error en herramientasChat:", error);
    herramientasDebug = { error: error?.message || "herramientas_fallo" };
  }

  // =========================================================
  // [COGNITION] 4. COGNICIÓN (DECISIÓN CENTRAL)
  // =========================================================

  // Voz hablada: NO inyectar bancos naturalidad/gustos en cognición.
  // Contenido = borrador LLM → personalityEngine.aplicar (pautas/métodos).

  // Recall: si pregunta por su nombre / qué contó, armar opciones desde write-back
  // (sirve cuando el LLM falla o no reusa hechos).
  {
    const msg = String(mensajeUsuario || "");
    const preguntaNombre = /(?:c[oó]mo\s+me\s+llamo|cu[aá]l\s+es\s+mi\s+nombre|qu[eé]\s+(?:te\s+)?cont[eé]\s+de\s+m[ií]|qu[eé]\s+sab[eé]s\s+de\s+m[ií])/i.test(msg);
    const preguntaCansancio = /(?:segu[ií]s\s+notando|lo del cansancio|record[aá]s.*cansad)/i.test(msg);
    const datos = contextoCompleto.memoriaSistema?.datosUsuario || {};
    const nombre = datos?.identidad?.nombre || datos?.configuracion?.nombrePreferido || null;
    const intereses = Array.isArray(datos?.intereses) ? datos.intereses.filter(Boolean) : [];
    const persistente = Array.isArray(contextoCompleto.memoriaSistema?.memoriaPersistente)
      ? contextoCompleto.memoriaSistema.memoriaPersistente
      : [];
    const hechos = persistente
      .map((item) => (item && typeof item.texto === "string" ? item.texto.trim() : ""))
      .filter((x) => x && !/^__/i.test(x) && !/c[oó]mo\s+me\s+llamo/i.test(x))
      .slice(-6);
    const recientes = (
      contextoCompleto.memoriaSistema?.memoriaSelectiva?.memoriaReciente || []
    )
      .map((m) => String(m?.mensaje || ""))
      .filter(Boolean);

    if (preguntaNombre) {
      const parts = [];
      if (nombre) parts.push(`Te llamás ${nombre}`);
      const prefs = intereses.filter((i) => !/^(IA|Emprendimiento)$/i.test(i)).slice(0, 3);
      if (prefs.length) parts.push(`me contaste que ${prefs.join("; ")}`);
      else if (hechos.length) {
        const utiles = hechos.filter((h) => /llamo|gusta|laburo|trabajo|mate|noche/i.test(h)).slice(0, 2);
        if (utiles.length) parts.push(`me dijiste: ${utiles.join(" / ")}`);
      }
      const texto = parts.length
        ? parts.join(". ") + "."
        : "Todavía no me quedó claro tu nombre; contame de nuevo si querés.";
      contextoCompleto.opciones = [
        { tipo: "informativa", texto },
        ...(Array.isArray(contextoCompleto.opciones) ? contextoCompleto.opciones : [])
      ];
    } else if (preguntaCansancio) {
      const habloCansancio = recientes.some((m) => /cansad/i.test(m)) ||
        /cansad/i.test(String(contextoCompleto.memoriaSistema?.memoriaCorta?.contextoActual || ""));
      const texto = habloCansancio
        ? (nombre
            ? `${nombre}, sí… hoy te noté cansado. Si querés priorizamos descanso.`
            : "Sí… hoy te noté cansado. Si querés priorizamos descanso.")
        : "Si estás cansado, mejor no forzar. Contame cómo venís.";
      contextoCompleto.opciones = [
        { tipo: "informativa", texto },
        ...(Array.isArray(contextoCompleto.opciones) ? contextoCompleto.opciones : [])
      ];
    } else if (/(dormir|tarea m[aá]s|qu[eé] har[ií]as|en mi lugar|no s[eé] si)/i.test(msg)
               && /cansad|dormir|tarea|noche/i.test(msg + " " + recientes.join(" "))) {
      const texto = nombre
        ? `${nombre}, si venís cansado yo priorizaría dormir. La tarea puede esperar un rato.`
        : "Si venís cansado yo priorizaría dormir. La tarea puede esperar un rato.";
      contextoCompleto.opciones = [
        { tipo: "informativa", texto },
        ...(Array.isArray(contextoCompleto.opciones) ? contextoCompleto.opciones : [])
      ];
    }
  }

  if (perfilPersonalidad?.seguridad?.bloqueado) {
    return {
      respuesta: perfilPersonalidad.seguridad.mensaje,
      expresion: {
        tono: "serio",
        ritmo: "suave",
        microexpresion: "mirada_atenta",
        intensidad: "suave"
      },
      video: selectorVideo.seleccionarVideo(
        contextoCompleto,
        { tono: "serio" }
      ),
      premium: contextoCompleto.memoriaEspecializada.premium,
      debug: {
        entradaProcesada,
        memoriaUsuario,
        memoriaSistema,
        memoriaEspecializada:
          contextoCompleto.memoriaEspecializada,
        memoriaLocal,
        memoriaEscritura:
          debugMemoriaEscritura,
        personalidad: perfilPersonalidad,
        herramientas: herramientasDebug
      }
    };
  }

  const resultadoCognicion = await cognicion(mensajeUsuario, contextoCompleto);

  // Voz del producto = (cognición | borrador LLM) → personalityEngine.aplicar → estilo → expresión.
  // Con ME2_LLM_CHAT=true el borrador reemplaza la base hablada PERO siempre pasa por aplicar().
  // aplicar() reescribe assistantese / párrafos LLM; no se deja salir el draft crudo.
  let respuesta = resultadoCognicion?.respuesta || "No pude generar una respuesta.";
  const primerContactoLocal = veniceClient.esPrimerContacto(
    contextoCompleto,
    mensajeUsuario
  );
  const llmChatActivo =
    String(process.env.ME2_LLM_CHAT || "").toLowerCase() === "true";
  let debugLLM = {
    ...veniceClient.obtenerDiagnostico(),
    used: false,
    role: llmChatActivo ? "borrador_opcional" : "conectado_sin_voz",
    chatActivo: llmChatActivo,
    primerContacto: primerContactoLocal
  };

  // Hechos de herramientas (clima/noticias/alarma): la base hablada es cognición
  // con opciones informativas. No dejar que el borrador LLM las pise con fluff.
  const tieneHechosExternos =
    Array.isArray(contextoCompleto.hechosExternos) &&
    contextoCompleto.hechosExternos.length > 0;

  if (llmChatActivo && tieneHechosExternos) {
    contextoCompleto.borradorLLM = "";
    contextoCompleto.borradorLLMDescartado = "hechos_externos_prioritarios";
    debugLLM = {
      ...debugLLM,
      used: false,
      reason: "hechos_externos_prioritarios",
      role: "cognicion_herramientas",
      chatActivo: true,
      primerContacto: primerContactoLocal
    };
  } else if (llmChatActivo) {
    try {
      const resultadoLLM = await veniceClient.generarRespuesta({
        mensajeUsuario,
        contexto: contextoCompleto,
        respuestaBase: primerContactoLocal ? "" : respuesta
      });

      // Borrador LLM entra como base hablada ANTES de aplicar():
      // personalityEngine.aplicar DEBE reescribirlo (nunca salir crudo).
      if (resultadoLLM?.respuesta) {
        const draft = String(resultadoLLM.respuesta).trim();
        // Reject instruction/meta echoes before personalityEngine.aplicar.
        const metaLeak =
          typeof veniceClient.esBorradorMetaLeak === "function" &&
          veniceClient.esBorradorMetaLeak(draft);
        // Reject name-association / fake-memory inventions (existing reject path).
        const alucinacion =
          typeof veniceClient.esBorradorIncoherente === "function" &&
          veniceClient.esBorradorIncoherente(draft, mensajeUsuario, contextoCompleto);
        if (metaLeak || alucinacion) {
          const reason = metaLeak ? "meta_leak" : "borrador_incoherente";
          contextoCompleto.borradorLLM = "";
          contextoCompleto.borradorLLMDescartado = reason;
          debugLLM = {
            provider: resultadoLLM.provider,
            model: resultadoLLM.model,
            configured: resultadoLLM.configured,
            used: false,
            reason,
            usage: resultadoLLM.usage || null,
            role: metaLeak ? "borrador_descartado_meta" : "borrador_descartado_incoherente",
            chatActivo: true,
            primerContacto: primerContactoLocal,
            draftRechazado: draft.slice(0, 160)
          };
        } else {
          contextoCompleto.borradorLLM = draft;
          respuesta = draft;
          debugLLM = {
            provider: resultadoLLM.provider,
            model: resultadoLLM.model,
            configured: resultadoLLM.configured,
            used: resultadoLLM.used,
            usage: resultadoLLM.usage || null,
            role: "borrador_pre_aplicar",
            chatActivo: true,
            primerContacto: primerContactoLocal
          };
        }
      } else if (resultadoLLM?.reason) {
        debugLLM = {
          ...debugLLM,
          configured: resultadoLLM.configured,
          reason: resultadoLLM.reason
        };
      }
    } catch (error) {
      console.error("Error llamando a Venice:", error);
      debugLLM = {
        ...debugLLM,
        error: error.message
      };
    }
  }

  // =========================================================
  // [PERSONA] 5. PERSONALIDAD (QUIÉN LO DICE) — filtro final obligatorio
  // =========================================================

  if (perfilPersonalidad?.basePersona?.estado) {
    contextoCompleto.estado =
      perfilPersonalidad.basePersona.estado;
  } else if (
    personalidad &&
    typeof personalidad.decidirComportamiento === "function"
  ) {
    const decisionPersonalidad =
      personalidad.decidirComportamiento({
        mensajeUsuario,
        estado: contexto.estado || {}
      });

    if (decisionPersonalidad?.estado) {
      contextoCompleto.estado =
        decisionPersonalidad.estado;
    }
  }

  // =========================================================
  // [STYLE] 6. ESTILO EXPRESIVO (CÓMO LO DICE)
  // =========================================================

  // Orden: (cognición|borradorLLM) → personalidad.aplicar (voz) → estilo → expresión.
  respuesta = personalityEngine.aplicar(
    respuesta,
    perfilPersonalidad,
    contextoCompleto
  );
  debugLLM = {
    ...debugLLM,
    aplicarPath: contextoCompleto.aplicarPath || null,
    borradorLLM: contextoCompleto.borradorLLM
      ? String(contextoCompleto.borradorLLM).slice(0, 240)
      : null
  };

  if (!primerContactoLocal && typeof estiloExpresivo === "function") {
    respuesta = estiloExpresivo(respuesta, contextoCompleto);
  }

  const expresion =
    expresionFinal.aplicarExpresionFinal(
      respuesta,
      contextoCompleto
    );
  respuesta = expresion.mensaje;

  let video =
    selectorVideo.seleccionarVideo(
      contextoCompleto,
      expresion.metadata
    );

  if (adultResult?.video?.categoria && adultResult?.adult?.unlocked) {
    video = {
      ...video,
      ...adultResult.video,
      categoria: adultResult.video.categoria || video.categoria,
      etiqueta: adultResult.video.etiqueta || video.etiqueta
    };
  }

  if (adultResult?.toneOverride?.intensidad && adultResult?.adult?.allowAdultTone) {
    expresion.metadata = {
      ...expresion.metadata,
      ...adultResult.toneOverride
    };
  }

  if (contexto.userId && respuesta && persistirEnServidor) {
    historialConversacion.registrarMensaje(
      contexto.userId,
      respuesta,
      "joi"
    );
  }

  // =========================================================
  // [OUTPUT] 7. SALIDA FINAL
  // =========================================================

  return {
    respuesta,
    expresion: expresion.metadata,
    video,
    alarma: alarmaChat,
    syncAlarms,
    premium: contextoCompleto.memoriaEspecializada.premium,
    adultMode: adultResult?.adult || null,
    checkout: adultResult?.checkout || null,
    debug: {
      entradaProcesada,
      cognicion: resultadoCognicion,
      memoriaUsuario,

      // NUEVO DEBUG COMPLETO
      memoriaSistema,
      memoriaEspecializada:
        contextoCompleto.memoriaEspecializada,
      memoriaLocal,
      memoriaEscritura:
        debugMemoriaEscritura,
      llm: debugLLM,
      personalidad: perfilPersonalidad,
      herramientas: herramientasDebug
    }
  };
}

export default orquestador; 
