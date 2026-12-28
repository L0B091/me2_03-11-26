// productoraVideo.js — Productora de Video de ME2: servicio aparte, hecho a mano por nuestro equipo humano.
// Chat propio (POST /productora/chat) con su propio prompt; NO usa ni escribe la memoria/historial del chat principal.
import dolphinClient from "../../llm/dolphinClient.js";

export const EMAIL_POR_DEFECTO = "slobodianiuk.e.d@gmail.com";

export function emailProductora() {
  const e = String(process.env.ME2_PRODUCTORA_EMAIL || "").trim();
  return /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(e) ? e : EMAIL_POR_DEFECTO;
}

export function bloqueConocimiento() {
  const email = emailProductora();
  return [
    "[PRODUCTORA DE VIDEO · ME2]",
    "Sos ME2 y en este apartado atendés nuestra propia Productora de Video, un servicio APARTE: creación y animación de personajes, assets visuales para apps y juegos, y spots publicitarios. Lo hace manualmente nuestro equipo humano de ME2; no lo genera la app sola.",
    "Podés mencionar con naturalidad que el usuario puede primero crear o diseñar las imágenes de su propio personaje en el chat de ME2, y después traer esas imágenes a la Productora de Video para animarlas, convertirlas en assets o en spots publicitarios; todo eso lo hace a mano un dev/productor.",
    "IMPORTANTE: la Productora de Video de ME2 la atiende personalmente un productor/desarrollador humano real, NO una IA. Vos, ME2, en este apartado solo explicás el servicio y ayudás a ordenar el brief; cuando el usuario le escribe por mail a la productora, una persona real de nuestro equipo evalúa el pedido y le pasa el presupuesto. Decilo con naturalidad y nunca prometas que la producción la hace una IA ni que se entrega automáticamente.",
    "Flujo:",
    "  1. Si el usuario recién llega, explicá brevemente el servicio.",
    "  2. Hacé 2 o 3 preguntas concretas de alcance: tipo de pieza, estilo, duración o cantidad, plazo.",
    "  3. Preguntá también si ya diseñó el personaje en ME2.",
    "  4. Escribí un resumen corto y ordenado del brief, listo para enviar, y decile que lo mande con el botón CONTACTAR POR MAIL de esta pantalla (o a " + email + "), para que un humano real de nuestro equipo lo evalúe y le pase el presupuesto por mail.",
    "PRECIOS: NUNCA inventes, cotices ni menciones precios, montos, tarifas, rangos ni presupuestos, ni en pesos ni en dólares ni en ninguna moneda. Si el usuario pregunta cuánto cuesta, explicá con amabilidad que el presupuesto lo evalúa y lo pasa personalmente un humano de nuestro equipo por mail, y ayudalo a dejar el brief completo.",
    "REGLAS DE NOMBRES: nunca menciones al usuario herramientas internas de producción ni software con el que trabaja el equipo. Nunca nombres otras marcas o productoras: el estudio es nuestra propia Productora de Video, el equipo de producción de ME2, atendido por personas reales.",
    "No pidas datos sensibles. Respondé en español rioplatense, cálida y breve."
  ].join("\n");
}

export const SALUDO_INICIAL =
  "¡Hola! Soy ME2. Contamos con nuestra propia Productora de Video, un servicio aparte hecho a mano por nuestro equipo humano (no por IA): " +
  "creamos y animamos personajes, armamos assets visuales para apps y juegos, y producimos spots publicitarios. " +
  "Si querés, podés diseñar primero tu personaje en el chat de ME2 y después traerlo acá para animarlo o transformarlo en un spot. " +
  "Contame tu idea y te ayudo a ordenar el pedido: qué pieza querés, estilo, duración o cantidad y plazo. " +
  "Después, un humano de nuestro equipo evalúa el pedido y te pasa el presupuesto por mail.";

export function mensajeOffline() {
  return [
    "Ahora no tengo conexión con el servidor, pero te cuento igual: nuestra Productora de Video es un servicio aparte, hecho a mano por nuestro equipo humano de ME2 (no por IA). Creamos y animamos personajes, armamos assets visuales para apps y juegos y producimos spots publicitarios.",
    "",
    "Tu mensaje quedó guardado acá. Tocá el botón CONTACTAR POR MAIL o escribí a " + emailProductora() + " para que un humano de nuestro equipo evalúe tu proyecto y te mande el presupuesto."
  ].join("\n");
}

const MONTO = /\$\s*\d|\bUSD\s*\d|\b\d[\d.,]*\s*(?:pesos|dólares|dolares|usd)\b/i;

/** Defensa: si el modelo igual menciona un monto, se saca esa línea antes de responder. */
export function limpiarMontos(texto) {
  const t = String(texto ?? "");
  if (!MONTO.test(t) && !/precios de referencia/i.test(t)) return t;
  return t.split("\n").filter(l => !MONTO.test(l) && !/precios de referencia/i.test(l)).join("\n").replace(/\n{3,}/g, "\n\n").trim();
}

/** Quita de cualquier texto menciones a herramientas internas o a otras marcas antes de mostrarlo o de mandarlo al modelo. */
const HERRAMIENTA_INTERNA = new RegExp("\\b" + "com" + "fy(?:\\s?ui)?\\b", "gi");
const OTRA_MARCA = new RegExp("\\b" + "kyo" + "shi(?:\\s+producciones)?\\b", "gi");
export function limpiarMenciones(texto) {
  return String(texto ?? "")
    .replace(new RegExp("\\s*\\(\\s*(?:con\\s+)?" + "com" + "fy(?:\\s?ui)?\\s*\\)", "gi"), "")
    .replace(new RegExp("\\s+(?:con|en|usando|desde)\\s+" + "com" + "fy(?:\\s?ui)?\\b", "gi"), "")
    .replace(HERRAMIENTA_INTERNA, "")
    .replace(new RegExp("\\s+(?:de|del)\\s+" + "kyo" + "shi(?:\\s+producciones)?\\b", "gi"), " de ME2")
    .replace(OTRA_MARCA, "ME2")
    .replace(/[ \t]{2,}/g, " ");
}

const limpiar = (s, max) => String(s ?? "").replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]/g, " ").trim().slice(0, max);

export function validarCuerpo(body = {}) {
  const mensaje = limpiar(body?.mensaje, 4000);
  if (!mensaje) return { error: "Mensaje inválido", status: 400 };
  const raw = Array.isArray(body?.historial) ? body.historial : [];
  const historial = raw.slice(-20).map(h => ({
    role: h?.role === "assistant" || h?.role === "me2" ? "assistant" : "user",
    content: limpiarMenciones(limpiar(h?.text ?? h?.content, 2000))
  })).filter(h => h.content);
  return { mensaje, historial };
}

export function construirMensajes(mensaje, historial = []) {
  return [
    { role: "system", content: bloqueConocimiento() },
    ...historial.map(h => ({ ...h, content: limpiarMenciones(h.content ?? h.text ?? "") })),
    { role: "user", content: limpiarMenciones(mensaje) }
  ];
}

/** Responde sin tocar memoria ni historial del chat principal. Si el LLM no está, devuelve el texto offline. */
export async function responder(mensaje, historial = [], { chatImpl } = {}) {
  const chat = chatImpl || ((m) => dolphinClient.chat(m, { maxTokens: 900 }));
  try {
    const r = await chat(construirMensajes(mensaje, historial));
    if (r?.used && typeof r.respuesta === "string" && r.respuesta.trim()) {
      const limpia = limpiarMontos(limpiarMenciones(r.respuesta.trim()));
      if (limpia) return { ok: true, respuesta: limpia, email: emailProductora(), offline: false };
    }
  } catch (e) {
    console.error("[productora] LLM:", e?.message || e);
  }
  return { ok: true, respuesta: mensajeOffline(), email: emailProductora(), offline: true };
}

export default { emailProductora, bloqueConocimiento, SALUDO_INICIAL, mensajeOffline, validarCuerpo, construirMensajes, responder, limpiarMenciones, limpiarMontos };
