// productoraVideo.js — Productora de Video de ME2: servicio aparte, hecho a mano por nuestro equipo humano.
// Chat propio (POST /productora/chat) con su propio prompt; NO usa ni escribe la memoria/historial del chat principal.
import dolphinClient from "../../llm/dolphinClient.js";

export const EMAIL_POR_DEFECTO = "slobodianiuk.e.d@gmail.com";

export function emailProductora() {
  const e = String(process.env.ME2_PRODUCTORA_EMAIL || "").trim();
  return /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(e) ? e : EMAIL_POR_DEFECTO;
}

export const PRECIOS_REFERENCIA = [
  "Personaje animado para tu proyecto (devs/creadores): $220.000 por personaje (USD 130). Loops de 2–5 s, 4 loops (idle, caminar, saludar, etc.), sprite sheet PNG transparente, GIF, MP4 y WebM transparente, 2 revisiones, entrega 5–8 días hábiles",
  "Básico · Personaje para redes: $190.000 por video (~USD 110). 15–30 s, 1 personaje, guion corto, música libre, subtítulos, vertical, 2 revisiones, 5–7 días hábiles",
  "Estándar · Spot animado: $450.000 por 45 s (~USD 265) o $550.000 por 60 s (~USD 320). 1 o 2 personajes, voz con IA, música, subtítulos, vertical y horizontal, 2 revisiones, 7–12 días hábiles",
  "Premium · Cortometraje: $950.000 de 1 a 2 min (~USD 560) o $1.350.000 hasta 3 min (~USD 790). Historia y guion, storyboard, 2 a 4 personajes, voz, música y efectos, 2 formatos, 3 revisiones, 2–4 semanas",
  "Mensual · Contenido para redes: $600.000 por mes (~USD 350). 4 clips de 15–30 s con el mismo personaje, subtítulos, vertical, 1 revisión por clip",
  "Tu corto: $750.000 por corto (~USD 440). 1–2 min con tus personajes, guion y storyboard, edición y sonido, 2 revisiones, 2–3 semanas",
  "Spot publicitario: $480.000 por spot (~USD 280). 20–30 s, guion de venta, personaje o mascota de la marca, voz con IA y música, logo y llamado a la acción, 3 formatos, 2 revisiones, 7–10 días hábiles",
  "Campaña para anuncios: $850.000 por campaña (~USD 500). 1 spot de 30 s + 3 versiones de 15 s, todos los formatos, subtítulos, 2 revisiones, 10–15 días hábiles",
  "Adicionales: revisión extra $35.000; personaje adicional $90.000; voz en off con IA $20.000 (voz humana a cotizar); subtítulos $20.000; formato extra $30.000; loop o acción extra para juegos $45.000; entrega urgente +30%"
];

export function bloqueConocimiento() {
  const email = emailProductora();
  return [
    "[PRODUCTORA DE VIDEO · ME2]",
    "Sos ME2 y en este apartado atendés nuestra propia Productora de Video, un servicio APARTE: creación y animación de personajes, assets visuales para apps y juegos, y spots publicitarios. Lo hace manualmente nuestro equipo humano de ME2; no lo genera la app sola.",
    "Podés mencionar con naturalidad que el usuario puede primero crear o diseñar las imágenes de su propio personaje en el chat de ME2, y después traer esas imágenes a la Productora de Video para animarlas, convertirlas en assets o en spots publicitarios; todo eso lo hace a mano un dev/productor.",
    "Precios de referencia (estimativos, sujetos a confirmación final de la productora; en pesos, actualización mensual):",
    ...PRECIOS_REFERENCIA.map(p => "  • " + p),
    "IMPORTANTE: la Productora de Video de ME2 la atiende personalmente un productor/desarrollador humano real, NO una IA. Vos, ME2, en este apartado solo explicás el servicio, juntás el brief y das un presupuesto orientativo; cuando el usuario le escribe por mail a la productora, una persona real se encarga de todo. Decilo con naturalidad y nunca prometas que la producción la hace una IA ni que se entrega automáticamente.",
    "Flujo:",
    "  1. Si el usuario recién llega, explicá brevemente el servicio.",
    "  2. Hacé 2 o 3 preguntas concretas de alcance: tipo de pieza, estilo, duración o cantidad, plazo.",
    "  3. Con eso, dá un presupuesto orientativo claro basado en los precios de referencia, aclarando que es estimativo y lo confirma la productora.",
    "  4. Escribí un brief corto listo para enviar y dale el mail de la productora para confirmar y arrancar: " + email + ". También puede usar el botón CONTACTAR POR MAIL de esta pantalla.",
    "REGLAS DE NOMBRES: nunca menciones al usuario herramientas internas de producción ni software con el que trabaja el equipo. Nunca nombres otras marcas o productoras: el estudio es nuestra propia Productora de Video, el equipo de producción de ME2, atendido por personas reales.",
    "No inventes precios fuera de esta lista; si algo no encaja, decí que la productora lo cotiza. No pidas datos sensibles. Respondé en español rioplatense, cálida y breve."
  ].join("\n");
}

export const SALUDO_INICIAL =
  "¡Hola! Soy ME2. Contamos con nuestra propia Productora de Video, un servicio aparte hecho a mano por nuestro equipo humano (no por IA): " +
  "creamos y animamos personajes, armamos assets visuales para apps y juegos, y producimos spots publicitarios. " +
  "Si querés, podés diseñar primero tu personaje en el chat de ME2 y después traerlo acá para animarlo o transformarlo en un spot. " +
  "Contame tu idea y te armo un presupuesto orientativo.";

export function mensajeOffline() {
  return [
    "Ahora no tengo conexión con el servidor, pero te cuento igual: nuestra Productora de Video es un servicio aparte, hecho a mano por nuestro equipo humano de ME2 (no por IA). Creamos y animamos personajes, armamos assets visuales para apps y juegos y producimos spots publicitarios.",
    "",
    "Precios de referencia (orientativos, los confirma la productora):",
    "• Personaje animado para tu proyecto: $220.000",
    "• Personaje para redes (15–30 s): $190.000",
    "• Spot animado: $450.000 (45 s) / $550.000 (60 s)",
    "• Spot publicitario (20–30 s): $480.000",
    "• Campaña para anuncios: $850.000",
    "• Cortometraje: desde $750.000",
    "",
    "Escribime tu idea (qué pieza, estilo, duración y plazo) y cuando vuelva la conexión te armo el presupuesto. También podés escribir directo a la productora con el botón CONTACTAR POR MAIL o a " + emailProductora()
  ].join("\n");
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
      return { ok: true, respuesta: limpiarMenciones(r.respuesta.trim()), email: emailProductora(), offline: false };
    }
  } catch (e) {
    console.error("[productora] LLM:", e?.message || e);
  }
  return { ok: true, respuesta: mensajeOffline(), email: emailProductora(), offline: true };
}

export default { emailProductora, bloqueConocimiento, SALUDO_INICIAL, mensajeOffline, validarCuerpo, construirMensajes, responder, limpiarMenciones, PRECIOS_REFERENCIA };
