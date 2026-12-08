/**
 * Thin chat tools: clima / noticias / despertador.
 * Injects spoken facts into contexto (opciones + hechosExternos); never dumps raw JSON.
 */
import obtenerClima from "../api/clima.js";
import noticiasApi from "../api/noticias.js";
import gestorDeAlarmas from "./gestorDeAlarmas.js";

const BA = { lat: -34.6037, lon: -58.3816 };

const RE_CLIMA =
  /\b(clima|tiempo|temperatura|lluvia|llueve|nublad|solead|hace\s+(fr[ií]o|calor)|c[oó]mo\s+est[aá]\s+el\s+(clima|tiempo))\b/i;
const RE_NOTICIAS =
  /\b(noticias?|news|titulares?|qu[eé]\s+pas[oó]|qu[eé]\s+hay\s+de\s+nuevo|informaci[oó]n\s+del\s+d[ií]a)\b/i;
const RE_CANCEL_ALARMA =
  /\b(cancel[aá](r|me)?|sac[aá]|apag[aá]|borr[aá])\s+(la\s+)?alarma\b|\bcancel[aá]\s+el\s+despertador\b|\bno\s+me\s+despiert/i;
const RE_SET_ALARMA =
  /\b(despertame|despert[aá]me|despi[eé]rtame|pon[eé]\s+(una\s+)?alarma|program[aá]\s+(una\s+)?alarma|alarmame|despertador)\b/i;

function parseHoraDesdeTexto(texto = "") {
  const t = String(texto).toLowerCase().normalize("NFD").replace(/\p{M}/gu, "");
  const m = t.match(
    /(?:a\s+las?\s+|para\s+las?\s+|a\s+la\s+)?(\d{1,2})(?::(\d{2}))?(?:\s*(am|pm|hs|hrs?))?(?:\s+de\s+la\s+(manana|tarde|noche))?/
  );
  if (!m) return null;
  let h = Number(m[1]);
  const min = m[2] != null ? Number(m[2]) : 0;
  const ampm = m[3] || "";
  const periodo = m[4] || "";
  if (!Number.isInteger(h) || h < 0 || h > 23 || min < 0 || min > 59) return null;
  if (ampm === "pm" && h < 12) h += 12;
  if (ampm === "am" && h === 12) h = 0;
  if (periodo === "tarde" && h < 12) h += 12;
  if (periodo === "noche" && h < 12 && h !== 0) h += 12;
  if (periodo === "manana" && h === 12) h = 0;
  return gestorDeAlarmas.normalizarHora(
    `${String(h).padStart(2, "0")}:${String(min).padStart(2, "0")}`
  );
}

function coordsDesdeContexto(contexto = {}) {
  const lat = Number(contexto.lat ?? contexto.coords?.lat);
  const lon = Number(contexto.lon ?? contexto.coords?.lon);
  return {
    lat: Number.isFinite(lat) ? lat : BA.lat,
    lon: Number.isFinite(lon) ? lon : BA.lon
  };
}

function fraseClima(c) {
  const ciudad = c.ciudad ? ` en ${c.ciudad}` : "";
  const desc = c.descripcion || "sin detalle";
  const temp =
    typeof c.temperatura === "number" ? `${Math.round(c.temperatura)}°C` : "?";
  return `Ahora mismo${ciudad} hay ${desc}, unos ${temp}. ${c.mensajeCorto || ""}`.trim();
}

function fraseNoticias(arts) {
  const tops = (arts || []).slice(0, 3).map((a) => a.titulo).filter(Boolean);
  if (!tops.length) return "No encontré titulares frescos ahora; si querés, preguntame de nuevo en un rato.";
  if (tops.length === 1) return `Lo más reciente: ${tops[0]}.`;
  return `Algunos titulares: ${tops[0]}; también ${tops[1]}${tops[2] ? `; y ${tops[2]}` : ""}.`;
}

/**
 * @returns {{ opciones: Array, hechosExternos: string[], alarma: object|null, syncAlarms: boolean, debug: object }}
 */
export async function enriquecerConHerramientas(mensajeUsuario, contexto = {}) {
  const msg = String(mensajeUsuario || "");
  const out = {
    opciones: [],
    hechosExternos: [],
    alarma: null,
    syncAlarms: false,
    debug: { clima: null, noticias: null, alarma: null }
  };

  // --- Despertador ---
  if (RE_CANCEL_ALARMA.test(msg) && contexto.userId) {
    const activas = gestorDeAlarmas.obtenerAlarmasPorUsuario(contexto.userId);
    if (activas.length === 0) {
      out.opciones.push({
        tipo: "informativa",
        texto: "No tenés ninguna alarma activa para cancelar."
      });
    } else {
      for (const a of activas) gestorDeAlarmas.cerrarAlarma(contexto.userId, a.id);
      out.syncAlarms = true;
      out.alarma = { accion: "cancelada", cantidad: activas.length };
      out.opciones.push({
        tipo: "informativa",
        texto:
          activas.length === 1
            ? `Listo, cancelé la alarma de las ${activas[0].hora}.`
            : `Listo, cancelé ${activas.length} alarmas.`
      });
      out.hechosExternos.push("alarma_cancelada");
    }
    out.debug.alarma = out.alarma;
    return out;
  }

  if (RE_SET_ALARMA.test(msg) && contexto.userId) {
    const hora = parseHoraDesdeTexto(msg);
    if (!hora) {
      out.opciones.push({
        tipo: "informativa",
        texto: "Decime a qué hora te despierto, por ejemplo: «despertame a las 7»."
      });
      out.debug.alarma = { error: "hora_invalida" };
      return out;
    }
    const creada = gestorDeAlarmas.crearAlarma(contexto.userId, hora, {
      titulo: "Hora de despertar",
      mensaje: "ME2 registró tu protocolo de despertar."
    });
    out.alarma = creada;
    out.syncAlarms = true;
    out.opciones.push({
      tipo: "informativa",
      texto: `Dale, te despierto a las ${hora}. Cuando abras la app sincronizo el despertador.`
    });
    out.hechosExternos.push(`alarma_programada: ${hora}`);
    out.debug.alarma = { id: creada.id, hora };
    return out;
  }

  // --- Clima ---
  if (RE_CLIMA.test(msg)) {
    try {
      const { lat, lon } = coordsDesdeContexto(contexto);
      const clima = await obtenerClima(lat, lon);
      const frase = fraseClima(clima);
      out.opciones.push({ tipo: "informativa", texto: frase });
      out.hechosExternos.push(
        `clima: ${clima.ciudad || "BA"} ${Math.round(clima.temperatura)}°C, ${clima.descripcion}`
      );
      out.debug.clima = {
        temperatura: clima.temperatura,
        descripcion: clima.descripcion,
        ciudad: clima.ciudad
      };
    } catch (err) {
      out.opciones.push({
        tipo: "informativa",
        texto: "Ahora no pude consultar el clima; probá de nuevo en un momento."
      });
      out.debug.clima = { error: err?.message || "clima_fallo" };
    }
  }

  // --- Noticias ---
  if (RE_NOTICIAS.test(msg)) {
    try {
      const arts = await noticiasApi.obtenerNoticias("", []);
      const frase = fraseNoticias(arts);
      out.opciones.push({ tipo: "informativa", texto: frase });
      for (const a of (arts || []).slice(0, 3)) {
        if (a?.titulo) out.hechosExternos.push(`noticia: ${a.titulo}`);
      }
      out.debug.noticias = { count: arts?.length || 0, titulos: (arts || []).slice(0, 3).map((a) => a.titulo) };
    } catch (err) {
      out.opciones.push({
        tipo: "informativa",
        texto: "No pude traer noticias ahora; si querés, intentamos más tarde."
      });
      out.debug.noticias = { error: err?.message || "noticias_fallo" };
    }
  }

  return out;
}

export default { enriquecerConHerramientas, parseHoraDesdeTexto };
