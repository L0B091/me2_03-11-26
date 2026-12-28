// conectores.js — Conectores externos de ME2 Proyectos:
//   - Hostinger (dominios, hosting)
//   - Meta (Facebook Page / Instagram Business vía Graph API)
//   - X / Twitter (v2 API)
//   - Cloudflare (zonas / DNS)
//   - APIs profesionales personalizadas (baseUrl + header + token)
//
// Seguridad:
//   - Los tokens viven cifrados en el teléfono; viajan solo por request y NUNCA se loguean ni se persisten en disco.
//   - Todas las URLs pasan por validarUrlPublica (guardia SSRF de navegacionWeb.js: bloquea localhost e IPs privadas).
//   - Las lecturas pueden ser usadas por los agentes; las escrituras/publicaciones SIEMPRE requieren confirmación
//     explícita del usuario vía POST /proyectos/conectores/ejecutar.

import crypto from "node:crypto";
import { validarUrlPublica } from "../../herramientas/navegacionWeb.js";

const limpiar = (v, max = 300) => typeof v === "string"
  ? v.replace(/[\u0000-\u001F\u007F]/g, " ").trim().slice(0, max)
  : "";

const limpiarToken = (v) => typeof v === "string"
  ? v.replace(/[\u0000-\u001F\u007F\r\n]/g, "").trim().slice(0, 1200)
  : "";

const METODOS_ESCRITURA = new Set(["POST", "PUT", "PATCH", "DELETE"]);

/** Sanea el objeto de conectores recibido desde el teléfono (nunca loguear el resultado). */
export function normalizarConectores(raw) {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    return { hostinger: null, meta: null, x: null, cloudflare: null, customApis: [] };
  }
  const hTok = limpiarToken(typeof raw.hostinger === "string" ? raw.hostinger : raw.hostinger?.token);
  const cfTok = limpiarToken(typeof raw.cloudflare === "string" ? raw.cloudflare : raw.cloudflare?.token);
  const xTok = limpiarToken(typeof raw.x === "string" ? raw.x : raw.x?.token);
  const mObj = raw.meta && typeof raw.meta === "object" ? raw.meta : null;
  const mTok = limpiarToken(typeof raw.meta === "string" ? raw.meta : (mObj?.token ?? mObj?.pageAccessToken));
  const mPageId = limpiar(mObj?.pageId, 80).replace(/[^\w.-]/g, "");
  const mIgId = limpiar(mObj?.igBusinessId, 80).replace(/[^\w.-]/g, "");

  const customApis = Array.isArray(raw.customApis)
    ? raw.customApis.slice(0, 12).map((a, idx) => {
        if (!a || typeof a !== "object") return null;
        const nombre = limpiar(a.nombre, 60);
        const baseUrl = limpiar(a.baseUrl, 260).replace(/\/+$/, "");
        const token = limpiarToken(a.token);
        const headerName = limpiar(a.headerName || "Authorization", 60).replace(/[^\w-]/g, "") || "Authorization";
        const headerPrefix = typeof a.headerPrefix === "string" ? a.headerPrefix.replace(/[\r\n\u0000-\u001F]/g, "").slice(0, 30) : "Bearer ";
        if (!nombre || !/^https?:\/\//i.test(baseUrl)) return null;
        return {
          id: limpiar(a.id, 64) || ("api-" + idx),
          nombre,
          baseUrl,
          headerName,
          headerPrefix,
          token
        };
      }).filter(Boolean)
    : [];

  return {
    hostinger: hTok ? { token: hTok } : null,
    meta: mTok ? { token: mTok, pageId: mPageId, igBusinessId: mIgId } : null,
    x: xTok ? { token: xTok } : null,
    cloudflare: cfTok ? { token: cfTok } : null,
    customApis
  };
}

/** Devuelve SOLO nombres y metadata no sensible para inyectar en el prompt del Orquestador/especialistas. */
export function resumenConectoresActivos(conectores) {
  const c = normalizarConectores(conectores);
  const lista = [];
  if (c.hostinger) lista.push("Hostinger (dominios y hosting)");
  if (c.cloudflare) lista.push("Cloudflare (zonas y DNS)");
  if (c.meta) lista.push("Meta (Facebook/Instagram" + (c.meta.pageId ? ", Page ID configurado" : "") + ")");
  if (c.x) lista.push("X / Twitter");
  for (const api of c.customApis) {
    lista.push("API personalizada «" + api.nombre + "» (" + api.baseUrl + ")");
  }
  return lista;
}

function headersCustomApi(api) {
  const h = { Accept: "application/json", "User-Agent": "ME2-Project-Connector" };
  if (api.token) {
    h[api.headerName || "Authorization"] = (api.headerPrefix ?? "Bearer ") + api.token;
  }
  return h;
}

function construirUrlCustom(baseUrl, ruta = "") {
  const r = limpiar(ruta, 240);
  if (!r) return baseUrl;
  if (/^https?:\/\//i.test(r)) {
    if (!r.startsWith(baseUrl)) throw new Error("ruta_fuera_de_base_url");
    return r;
  }
  return baseUrl + (r.startsWith("/") ? r : ("/" + r));
}

async function fetchSeguroJson(urlRaw, opts = {}, { fetchImpl = fetch, lookup } = {}) {
  const u = await validarUrlPublica(urlRaw, lookup ? { lookup } : {});
  const res = await fetchImpl(u.href, {
    ...opts,
    redirect: "manual",
    signal: AbortSignal.timeout(opts.timeoutMs || 12000)
  });
  const text = await res.text();
  let json = null;
  try { json = text ? JSON.parse(text) : null; } catch { json = null; }
  return { ok: res.ok, status: res.status, json, text: text.slice(0, 2500), url: u.href };
}

// ---------------------------------------------------------------- Lecturas seguras (para agentes)

export async function hostingerLeer({ token, recurso = "dominios", fetchImpl = fetch, lookup } = {}) {
  if (!token) return { ok: false, motivo: "sin_token", detalle: "Hostinger no tiene token configurado." };
  const path = recurso === "sitios" ? "/api/hosting/v1/websites" : "/api/domains/v1/portfolio";
  const r = await fetchSeguroJson("https://developers.hostinger.com" + path, {
    method: "GET",
    headers: { Authorization: "Bearer " + token, Accept: "application/json", "User-Agent": "ME2-Project-Connector" }
  }, { fetchImpl, lookup });
  if (!r.ok) return { ok: false, status: r.status, motivo: "hostinger_http_" + r.status, detalle: "Hostinger respondió HTTP " + r.status };
  const resumen = r.json ? JSON.stringify(r.json).slice(0, 2400) : r.text;
  return { ok: true, status: r.status, recurso, datos: r.json, resumen };
}

export async function cloudflareLeer({ token, fetchImpl = fetch, lookup } = {}) {
  if (!token) return { ok: false, motivo: "sin_token", detalle: "Cloudflare no tiene token configurado." };
  const r = await fetchSeguroJson("https://api.cloudflare.com/client/v4/zones", {
    method: "GET",
    headers: { Authorization: "Bearer " + token, Accept: "application/json", "User-Agent": "ME2-Project-Connector" }
  }, { fetchImpl, lookup });
  if (!r.ok || r.json?.success === false) {
    return { ok: false, status: r.status, motivo: "cloudflare_http_" + r.status, detalle: "Cloudflare rechazó el token (HTTP " + r.status + ")." };
  }
  const zonas = Array.isArray(r.json?.result) ? r.json.result.slice(0, 20).map(z => ({ id: z.id, name: z.name, status: z.status })) : [];
  return { ok: true, status: r.status, zonas, resumen: zonas.length ? ("Zonas Cloudflare: " + zonas.map(z => z.name + " (" + z.status + ")").join(", ")) : "Token válido, sin zonas cargadas." };
}

export async function metaLeer({ token, pageId = "", fetchImpl = fetch, lookup } = {}) {
  if (!token) return { ok: false, motivo: "sin_token", detalle: "Meta no tiene token configurado." };
  const target = pageId ? encodeURIComponent(pageId) : "me";
  const r = await fetchSeguroJson("https://graph.facebook.com/v21.0/" + target + "?fields=id,name", {
    method: "GET",
    headers: { Authorization: "Bearer " + token, Accept: "application/json", "User-Agent": "ME2-Project-Connector" }
  }, { fetchImpl, lookup });
  if (!r.ok || r.json?.error) {
    return { ok: false, status: r.status, motivo: "meta_http_" + r.status, detalle: "Meta Graph API respondió HTTP " + r.status + (r.json?.error?.message ? ": " + String(r.json.error.message).slice(0, 120) : "") };
  }
  const nombre = r.json?.name || r.json?.id || "Cuenta conectada";
  return { ok: true, status: r.status, cuenta: r.json, resumen: "Meta conectado: " + nombre + (r.json?.id ? (" (ID " + r.json.id + ")") : "") };
}

export async function xLeer({ token, fetchImpl = fetch, lookup } = {}) {
  if (!token) return { ok: false, motivo: "sin_token", detalle: "X no tiene token configurado." };
  const r = await fetchSeguroJson("https://api.x.com/2/users/me", {
    method: "GET",
    headers: { Authorization: "Bearer " + token, Accept: "application/json", "User-Agent": "ME2-Project-Connector" }
  }, { fetchImpl, lookup });
  if (!r.ok || r.json?.errors) {
    return { ok: false, status: r.status, motivo: "x_http_" + r.status, detalle: "X API respondió HTTP " + r.status };
  }
  const u = r.json?.data || {};
  return { ok: true, status: r.status, usuario: u, resumen: "X conectado: @" + (u.username || u.name || "usuario") };
}

export async function apiLeer({ api, ruta = "", fetchImpl = fetch, lookup } = {}) {
  if (!api?.baseUrl) return { ok: false, motivo: "sin_api", detalle: "API personalizada no encontrada." };
  const url = construirUrlCustom(api.baseUrl, ruta);
  const r = await fetchSeguroJson(url, {
    method: "GET",
    headers: headersCustomApi(api)
  }, { fetchImpl, lookup });
  if (!r.ok) return { ok: false, status: r.status, motivo: "api_http_" + r.status, detalle: api.nombre + " respondió HTTP " + r.status };
  return { ok: true, status: r.status, url: r.url, resumen: (r.json ? JSON.stringify(r.json) : r.text).slice(0, 2200) };
}

// ---------------------------------------------------------------- Validación (/proyectos/conectores/probar)

export async function probarConector({ tipo, config, fetchImpl = fetch, lookup } = {}) {
  const t = String(tipo || "").trim().toLowerCase();
  try {
    if (t === "hostinger") {
      const token = limpiarToken(config?.token);
      if (!token) return { ok: false, detalle: "Ingresá el API token de Hostinger." };
      const r = await hostingerLeer({ token, recurso: "dominios", fetchImpl, lookup });
      return r.ok ? { ok: true, detalle: "Conexión exitosa con Hostinger." } : { ok: false, detalle: r.detalle || "Token de Hostinger inválido." };
    }
    if (t === "cloudflare") {
      const token = limpiarToken(config?.token);
      if (!token) return { ok: false, detalle: "Ingresá el API token de Cloudflare." };
      const r = await cloudflareLeer({ token, fetchImpl, lookup });
      return r.ok ? { ok: true, detalle: r.resumen } : { ok: false, detalle: r.detalle || "Token de Cloudflare inválido." };
    }
    if (t === "meta") {
      const token = limpiarToken(config?.token ?? config?.pageAccessToken);
      const pageId = limpiar(config?.pageId, 80).replace(/[^\w.-]/g, "");
      if (!token) return { ok: false, detalle: "Ingresá el Page Access Token de Meta." };
      const r = await metaLeer({ token, pageId, fetchImpl, lookup });
      return r.ok ? { ok: true, detalle: r.resumen } : { ok: false, detalle: r.detalle || "Token de Meta inválido." };
    }
    if (t === "x") {
      const token = limpiarToken(config?.token);
      if (!token) return { ok: false, detalle: "Ingresá el Access/Bearer Token de X." };
      const r = await xLeer({ token, fetchImpl, lookup });
      return r.ok ? { ok: true, detalle: r.resumen } : { ok: false, detalle: r.detalle || "Token de X inválido." };
    }
    if (t === "custom" || t === "api") {
      const norm = normalizarConectores({ customApis: [config] }).customApis[0];
      if (!norm) return { ok: false, detalle: "Ingresá un nombre y una URL base válida (https://…)." };
      const r = await apiLeer({ api: norm, ruta: limpiar(config?.testPath, 160), fetchImpl, lookup });
      return r.ok ? { ok: true, detalle: "Conexión exitosa con " + norm.nombre + " (HTTP " + r.status + ")." } : { ok: false, detalle: r.detalle || "No se pudo conectar." };
    }
    return { ok: false, detalle: "Tipo de conector no soportado." };
  } catch (err) {
    const msg = String(err?.message || "error_conexion");
    if (/bloqueada|privada|local|esquema|invalida/i.test(msg)) {
      return { ok: false, detalle: "URL bloqueada por seguridad (solo se permiten direcciones públicas https/http)." };
    }
    return { ok: false, detalle: "Error al probar la conexión: " + msg.slice(0, 120) };
  }
}

// ---------------------------------------------------------------- Propuestas de acciones externas (confirm-before-execute)

/**
 * Extrae bloques <<<ME2_ACCION_EXTERNA>>>{...}<<<FIN_ME2_ACCION_EXTERNA>>> emitidos por los especialistas.
 * NUNCA se ejecutan automáticamente: se devuelven al usuario para confirmar.
 */
export function extraerAccionesExternas(texto = "", agente = "publicidad") {
  const acciones = [];
  const re = /<<<ME2_ACCION_EXTERNA>>>([\s\S]*?)<<<FIN_ME2_ACCION_EXTERNA>>>/gi;
  const visible = String(texto || "").replace(re, (_, inner) => {
    try {
      const obj = JSON.parse(String(inner || "").trim());
      if (!obj || typeof obj !== "object") return "";
      const tipoAccion = String(obj.tipoAccion || "").trim().toLowerCase();
      const permitidos = new Set(["meta_publicar", "x_publicar", "hostinger_escribir", "cloudflare_escribir", "api_escribir"]);
      if (!permitidos.has(tipoAccion)) return "";
      const metodo = String(obj.metodo || "POST").trim().toUpperCase();
      acciones.push({
        id: crypto.randomUUID(),
        agente,
        servicio: limpiar(obj.servicio || tipoAccion.split("_")[0], 60),
        tipoAccion,
        resumen: limpiar(obj.resumen || "Acción externa propuesta", 180),
        metodo: METODOS_ESCRITURA.has(metodo) ? metodo : "POST",
        ruta: limpiar(obj.ruta || "", 200),
        apiNombre: limpiar(obj.apiNombre || "", 60),
        payload: obj.payload && typeof obj.payload === "object" ? obj.payload : (typeof obj.texto === "string" ? { message: obj.texto, text: obj.texto } : {})
      });
    } catch { /* bloque malformado ignorado */ }
    return "";
  }).trim();
  return { visible, acciones };
}

// ---------------------------------------------------------------- Ejecución confirmada (/proyectos/conectores/ejecutar)

export async function ejecutarAccionExterna({ accion, conectores, fetchImpl = fetch, lookup } = {}) {
  if (!accion || typeof accion !== "object") {
    return { ok: false, status: 400, detalle: "Acción inválida." };
  }
  const c = normalizarConectores(conectores);
  const tipo = String(accion.tipoAccion || "").trim().toLowerCase();
  const metodo = METODOS_ESCRITURA.has(String(accion.metodo || "POST").toUpperCase())
    ? String(accion.metodo || "POST").toUpperCase()
    : "POST";
  const payload = accion.payload && typeof accion.payload === "object" ? accion.payload : {};

  try {
    if (tipo === "meta_publicar") {
      if (!c.meta?.token) return { ok: false, status: 400, detalle: "Meta no está conectado." };
      const pageId = limpiar(accion.pageId || c.meta.pageId, 80).replace(/[^\w.-]/g, "") || "me";
      const message = limpiar(payload.message || payload.texto || payload.text, 2000);
      if (!message) return { ok: false, status: 400, detalle: "Falta el texto de la publicación para Meta." };
      const r = await fetchSeguroJson("https://graph.facebook.com/v21.0/" + encodeURIComponent(pageId) + "/feed", {
        method: "POST",
        headers: {
          Authorization: "Bearer " + c.meta.token,
          "Content-Type": "application/json",
          Accept: "application/json"
        },
        body: JSON.stringify({ message, ...(payload.link ? { link: String(payload.link).slice(0, 400) } : {}) })
      }, { fetchImpl, lookup });
      return r.ok
        ? { ok: true, status: r.status, externalId: r.json?.id || null, resultado: r.json || r.text, detalle: "Publicación enviada a Meta (ID: " + (r.json?.id || "ok") + ")." }
        : { ok: false, status: r.status, resultado: r.json || r.text, detalle: "Meta rechazó la publicación (HTTP " + r.status + ")." };
    }

    if (tipo === "x_publicar") {
      if (!c.x?.token) return { ok: false, status: 400, detalle: "X no está conectado." };
      const text = limpiar(payload.text || payload.texto || payload.message, 280);
      if (!text) return { ok: false, status: 400, detalle: "Falta el texto del post para X." };
      const r = await fetchSeguroJson("https://api.x.com/2/tweets", {
        method: "POST",
        headers: {
          Authorization: "Bearer " + c.x.token,
          "Content-Type": "application/json",
          Accept: "application/json"
        },
        body: JSON.stringify({ text })
      }, { fetchImpl, lookup });
      return r.ok
        ? { ok: true, status: r.status, externalId: r.json?.data?.id || null, resultado: r.json || r.text, detalle: "Post publicado en X (ID: " + (r.json?.data?.id || "ok") + ")." }
        : { ok: false, status: r.status, resultado: r.json || r.text, detalle: "X rechazó el post (HTTP " + r.status + ")." };
    }

    if (tipo === "hostinger_escribir") {
      if (!c.hostinger?.token) return { ok: false, status: 400, detalle: "Hostinger no está conectado." };
      const ruta = limpiar(accion.ruta, 200);
      if (!ruta.startsWith("/api/")) return { ok: false, status: 400, detalle: "La ruta de Hostinger debe empezar con /api/." };
      const r = await fetchSeguroJson("https://developers.hostinger.com" + ruta, {
        method: metodo,
        headers: {
          Authorization: "Bearer " + c.hostinger.token,
          "Content-Type": "application/json",
          Accept: "application/json"
        },
        body: JSON.stringify(payload)
      }, { fetchImpl, lookup });
      return r.ok
        ? { ok: true, status: r.status, resultado: r.json || r.text, detalle: "Acción ejecutada en Hostinger (HTTP " + r.status + ")." }
        : { ok: false, status: r.status, resultado: r.json || r.text, detalle: "Hostinger respondió HTTP " + r.status + "." };
    }

    if (tipo === "cloudflare_escribir") {
      if (!c.cloudflare?.token) return { ok: false, status: 400, detalle: "Cloudflare no está conectado." };
      const ruta = limpiar(accion.ruta, 200);
      if (!ruta.startsWith("/")) return { ok: false, status: 400, detalle: "Ruta de Cloudflare inválida." };
      const r = await fetchSeguroJson("https://api.cloudflare.com/client/v4" + ruta, {
        method: metodo,
        headers: {
          Authorization: "Bearer " + c.cloudflare.token,
          "Content-Type": "application/json",
          Accept: "application/json"
        },
        body: JSON.stringify(payload)
      }, { fetchImpl, lookup });
      return r.ok
        ? { ok: true, status: r.status, resultado: r.json || r.text, detalle: "Cambio aplicado en Cloudflare (HTTP " + r.status + ")." }
        : { ok: false, status: r.status, resultado: r.json || r.text, detalle: "Cloudflare respondió HTTP " + r.status + "." };
    }

    if (tipo === "api_escribir") {
      const api = c.customApis.find(a => a.nombre.toLowerCase() === String(accion.apiNombre || accion.servicio || "").trim().toLowerCase()) || c.customApis[0];
      if (!api) return { ok: false, status: 400, detalle: "API personalizada no encontrada." };
      const url = construirUrlCustom(api.baseUrl, accion.ruta || "");
      const r = await fetchSeguroJson(url, {
        method: metodo,
        headers: { ...headersCustomApi(api), "Content-Type": "application/json" },
        body: JSON.stringify(payload)
      }, { fetchImpl, lookup });
      return r.ok
        ? { ok: true, status: r.status, resultado: r.json || r.text, detalle: "Acción ejecutada en " + api.nombre + " (HTTP " + r.status + ")." }
        : { ok: false, status: r.status, resultado: r.json || r.text, detalle: api.nombre + " respondió HTTP " + r.status + "." };
    }

    return { ok: false, status: 400, detalle: "Tipo de acción externa no soportado." };
  } catch (err) {
    const msg = String(err?.message || "error_ejecucion");
    if (/bloqueada|privada|local|esquema|invalida|fuera_de_base/i.test(msg)) {
      return { ok: false, status: 400, detalle: "Destino bloqueado por seguridad (SSRF)." };
    }
    return { ok: false, status: 500, detalle: "Error ejecutando la acción: " + msg.slice(0, 120) };
  }
}

// ---------------------------------------------------------------- Deshacer acción externa (Meta / X)

export async function deshacerAccionExterna({ servicio, externalId, conectores, fetchImpl = fetch, lookup } = {}) {
  const s = String(servicio || "").trim().toLowerCase();
  const id = limpiar(externalId, 120).replace(/[^\w.-]/g, "");
  if (!id) return { ok: false, status: 400, detalle: "Falta el identificador externo de la publicación." };
  const c = normalizarConectores(conectores);
  try {
    if (s === "meta" || s === "facebook" || s === "instagram") {
      if (!c.meta?.token) return { ok: false, status: 400, detalle: "Meta no está conectado." };
      const r = await fetchSeguroJson("https://graph.facebook.com/v21.0/" + encodeURIComponent(id), {
        method: "DELETE",
        headers: { Authorization: "Bearer " + c.meta.token, Accept: "application/json" }
      }, { fetchImpl, lookup });
      return r.ok
        ? { ok: true, status: r.status, resultado: r.json || r.text, detalle: "Publicación eliminada en Meta." }
        : { ok: false, status: r.status, resultado: r.json || r.text, detalle: "Meta no permitió eliminar la publicación (HTTP " + r.status + ")." };
    }
    if (s === "x" || s === "twitter") {
      if (!c.x?.token) return { ok: false, status: 400, detalle: "X no está conectado." };
      const r = await fetchSeguroJson("https://api.x.com/2/tweets/" + encodeURIComponent(id), {
        method: "DELETE",
        headers: { Authorization: "Bearer " + c.x.token, Accept: "application/json" }
      }, { fetchImpl, lookup });
      return r.ok
        ? { ok: true, status: r.status, resultado: r.json || r.text, detalle: "Post eliminado en X." }
        : { ok: false, status: r.status, resultado: r.json || r.text, detalle: "X no permitió eliminar el post (HTTP " + r.status + ")." };
    }
    return { ok: false, status: 400, detalle: "Este servicio no soporta deshacer automáticamente." };
  } catch (err) {
    return { ok: false, status: 500, detalle: "Error al deshacer: " + String(err?.message || "desconocido").slice(0, 120) };
  }
}

export default {
  normalizarConectores,
  resumenConectoresActivos,
  hostingerLeer,
  cloudflareLeer,
  metaLeer,
  xLeer,
  apiLeer,
  probarConector,
  extraerAccionesExternas,
  ejecutarAccionExterna,
  deshacerAccionExterna
};
