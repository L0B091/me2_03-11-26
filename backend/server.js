import express from "express";
import path from "path";
import { pathToFileURL } from "url";
import dotenv from "dotenv";
import { rateLimit } from "express-rate-limit";

import orquestadorChat from "./orquestador/orquestadorChat.js";
import equipoAgentes from "./modulos/proyectos/equipoAgentes.js";
import conectoresApi from "./modulos/proyectos/conectores.js";
import githubActions from "./modulos/proyectos/githubActions.js";
import proyectosChat from "./modulos/premium/proyectosChat.js";
import productoraVideo from "./modulos/productora/productoraVideo.js";
import apkDescargas from "./modulos/proyectos/apkDescargas.js";
import fsNode from "node:fs";
import dolphinClient from "./llm/dolphinClient.js";
import opencodeBridge from "./herramientas/opencodeBridge.js";
import horaApi from "./api/hora.js";
import relojApi from "./api/reloj.js";
import climaApi, { UBICACION_DEFAULT, ubicacionDevHabilitada } from "./api/clima.js";
import memoriaConversacional from "./memoria/memoriaConversacional.js";
import gestorMemorias from "./memoria/gestorMemorias.js";
import noticiasApi from "./api/noticias.js";
import calendarioApi from "./api/calendario.js";
import notificacionesApi from "./api/notificaciones.js";
import mercadoPagoApi from "./api/mercadoPago.js";
import premiumManager from "./modulos/premium/premiumManager.js";
import backupManager from "./modulos/premium/backupManager.js";
import premiumLocal from "./modulos/premium/premiumLocal.js";
import adultMode from "./modulos/premium/adultMode.js";
import gestorDeAlarmas from "./modulos/gestorDeAlarmas.js";
import protocoloDespertador from "./modulos/protocoloDespertador.js";
import orquestadorNotificaciones from "./orquestador/orquestadorNotificaciones.js";
import codigoMemoria from "./memoria/codigoMemoria.js";
import documentosFiscales from "./memoria/documentosFiscales.js";
import googleAuth from "./auth/googleAuth.js";
import login from "./auth/login.js";
import { optionalAuth, requireAuth, identidadDispositivo } from "./auth/authMiddleware.js";
import bitacoraManager from "./modulos/bitacora/bitacoraManager.js";
import datosUsuario from "./memoria/datosUsuario.js";
import flujoPremium from "./modulos/premium/flujoPremium.js";
import selectorMedia from "./modulos/media/selectorMedia.js";
import imagenesChat from "./modulos/media/imagenesChat.js";
import comfyui from "./modulos/media/comfyui.js";
import gifsChat from "./modulos/media/gifsChat.js";
import verificacionEdad from "./auth/verificacionEdad.js";
import { headersSeguridad, corsEstricto, authPorDefecto, validarCuerpoChat, instalarRedaccionLogs, origenesPermitidos } from "./seguridad/http.js";
import { horaServidor } from "./utils/horaServidor.js";
import estadoTurno from "./orquestador/estadoTurno.js";

// La suite de tests corre hermética (scripts/runTests.mjs): no debe leer backend/.env.
if (process.env.ME2_SKIP_DOTENV !== "1") dotenv.config();
instalarRedaccionLogs();

const app = express();
const HOST = process.env.HOST || "0.0.0.0";
const PORT = process.env.PORT || 3000;
const authRateLimit = rateLimit({
  windowMs: 60 * 1000,
  limit: 10,
  standardHeaders: true,
  legacyHeaders: false
});
const healthRateLimit = rateLimit({
  windowMs: 60 * 1000,
  limit: 60,
  standardHeaders: true,
  legacyHeaders: false
});
const paymentRateLimit = rateLimit({
  windowMs: 60 * 1000, limit: 20, standardHeaders: true, legacyHeaders: false
});
// /chat: cada turno es una llamada al LLM → límite por IP (configurable).
const chatRateLimit = rateLimit({
  windowMs: 60 * 1000,
  limit: Math.max(1, Number(process.env.ME2_CHAT_RATE_LIMIT) || 30),
  standardHeaders: true,
  legacyHeaders: false
});
const initiativeRateLimit = rateLimit({
  windowMs: 60 * 1000, limit: 6, standardHeaders: true, legacyHeaders: false
});

app.disable("x-powered-by");
// Detrás de un proxy (Render/Fly/NGINX) configurar TRUST_PROXY (p. ej. 1) para que el rate limit vea la IP real.
if (process.env.TRUST_PROXY) app.set("trust proxy", Number(process.env.TRUST_PROXY) || process.env.TRUST_PROXY);
// El sondeo de estado en vivo (~1 consulta cada 650 ms) no consume el cupo general de la API.
const apiRateLimit = rateLimit({
  windowMs: 60 * 1000, limit: Math.max(10, Number(process.env.ME2_API_RATE_LIMIT) || 120), standardHeaders: true, legacyHeaders: false,
  skip: (req) => req.method === "GET" && req.path === "/chat/status"
});
const chatStatusRateLimit = rateLimit({
  windowMs: 60 * 1000, limit: Math.max(60, Number(process.env.ME2_CHAT_STATUS_RATE_LIMIT) || 300), standardHeaders: true, legacyHeaders: false
});
const fuentesRateLimit = rateLimit({ windowMs: 60 * 1000, limit: 30, standardHeaders: true, legacyHeaders: false });

// Reloj propio de ME2: cada respuesta lleva la hora del servidor (el teléfono no confía en su propio reloj).
app.use(horaServidor);
app.use(headersSeguridad);
app.use(corsEstricto);
app.use(apiRateLimit);
// Auth por defecto: todo exige Bearer válido salvo la whitelist de públicos (seguridad/http.js → RUTAS_PUBLICAS).
app.use(authPorDefecto);
// Límites de tamaño: el respaldo cifrado puede ser grande; el resto de la API, no.
app.put("/api/premium/:userId/backup", express.json({ limit: process.env.ME2_BACKUP_MAX_BODY || "5mb" }));
app.post("/chat", express.json({ limit: process.env.ME2_CHAT_MAX_BODY || "4mb" }));
app.use(express.json({ limit: process.env.ME2_MAX_BODY || "100kb" }));

function handleAsync(handler) {
  return (req, res, next) => {
    Promise.resolve(handler(req, res, next)).catch(next);
  };
}

function authStatus() {
  return {
    googleEnabled: googleAuth.googleAuthEnabled(),
    googleConfigured: Boolean(String(process.env.GOOGLE_CLIENT_ID || "").trim()),
    mercadoPagoConfigured: Boolean(String(process.env.MERCADO_PAGO_ACCESS_TOKEN || "").trim()),
    openWeatherConfigured: Boolean(String(process.env.OPENWEATHER_API_KEY || "").trim()),
    newsConfigured: Boolean(String(process.env.NEWS_API_KEY || "").trim()),
    newsProvider: noticiasApi.proveedorNoticias(),
    weatherProvider: "open-meteo / met-norway (sin key)",
    devDefaultLocation: ubicacionDevHabilitada(),
    googleCalendarConfigured: calendarioApi.adapters.google.disponible(),
    cloudBackupAdapter: backupManager.adaptadorActivo()
  };
}

function ensureOwnUser(req) {
  const requested = String(req.params.userId || req.auth?.userId || "");
  if (!req.auth || !requested || requested !== req.auth.userId) {
    const error = new Error("No autorizado para acceder a este usuario");
    error.status = 403;
    throw error;
  }
  return requested;
}

function ensurePremium(userId, feature = "Premium") {
  const premium = premiumManager.obtenerEstado(userId);
  if (!premium.premiumActivo) {
    const error = new Error(`Premium requerido para ${feature}`);
    error.status = 403;
    throw error;
  }
  return premium;
}

function serializarAlarma(alarma) {
  if (!alarma) return null;
  return {
    ...alarma,
    dispatchPlan: orquestadorNotificaciones.construirDespachosAndroid(alarma)
  };
}

app.get("/", (req, res) => {
  res.json({ ok: true, servicio: "ME2 BACKEND", estado: "activo" });
});

// /health mínimo en público; el diagnóstico (integraciones, LLM, CORS) solo en desarrollo.
app.get("/health", healthRateLimit, handleAsync(async (req, res) => {
  const base = { ok: true, estado: "activo", timestamp: new Date().toISOString() };
  if (process.env.NODE_ENV !== "development") return res.status(200).json(base);
  const bridge = await opencodeBridge.verificarSalud(1500);
  // Estado de configuración del generador local (solo lee variables de entorno, sin red: no bloquea /health).
  return res.status(200).json({ ...base, llm: dolphinClient.obtenerDiagnostico(), bridge, integrations: authStatus(), cors: origenesPermitidos(), comfyui: comfyui.estadoComfyUI() });
}));

// Login local: deshabilitado salvo LOCAL_AUTH_ENABLED=true (dev). Google es el único método de producción.
function localAuthGate(_req, res, next) {
  if (!login.localAuthEnabled()) {
    return res.status(404).json({ ok: false, error: "Login local deshabilitado: usá Google" });
  }
  return next();
}

app.post("/api/auth/register", authRateLimit, localAuthGate, handleAsync(async (req, res) => {
  const { email, password, displayName } = req.body || {};
  const resultado = login.registrarUsuario(email, password, { displayName });
  if (!resultado.ok) {
    return res.status(400).json(resultado);
  }

  datosUsuario.actualizar(resultado.perfil.userId, {
    identidad: {
      nombre: displayName || email,
      apodo: displayName || email
    },
    cuentas: {
      email
    }
  });

  return res.status(201).json({ ok: true, ...resultado });
}));

app.post("/api/auth/login", authRateLimit, localAuthGate, handleAsync(async (req, res) => {
  const { email, password } = req.body || {};
  const resultado = login.loginUsuario(email, password);
  if (!resultado.ok) {
    return res.status(401).json(resultado);
  }
  return res.json({ ok: true, ...resultado });
}));

app.post("/api/auth/google", authRateLimit, handleAsync(async (req, res) => {
  const { idToken, serverAuthCode } = req.body || {};
  const resultado = await googleAuth.autenticarConGoogle(idToken, serverAuthCode || null);
  return res.status(200).json({ ok: true, ...resultado });
}));

// Verificación de edad bajo demanda (Premium / Modo Adulto): Android pide el scope de fecha de nacimiento con
// autorización incremental y manda el serverAuthCode; acá se canjea y se lee la fecha (People API).
app.post("/api/auth/google/edad", authRateLimit, requireAuth, handleAsync(async (req, res) => {
  const code = req.body?.serverAuthCode;
  if (typeof code !== "string" || !code || code.length > 2048) return res.status(400).json({ ok: false, error: "serverAuthCode requerido" });
  let sync;
  try {
    sync = await verificacionEdad.sincronizarDesdeLogin(req.auth.userId, code);
  } catch (error) {
    console.error("[edad] no se pudo leer la fecha de nacimiento:", error.message);
    return res.status(502).json({ ok: false, error: "No se pudo leer la fecha de nacimiento de Google" });
  }
  const ev = verificacionEdad.evaluar(req.auth.userId);
  return res.json({ ok: true, data: { estado: ev.estado, sincronizado: sync.sincronizado, motivo: sync.motivo || null } });
}));

app.get("/api/auth/me", requireAuth, (req, res) => {
  const { token: _token, ...publico } = req.auth;
  res.json({ ok: true, data: publico });
});

app.post("/api/auth/logout", requireAuth, (req, res) => {
  try { adultMode.bloquearSesion(req.auth.userId); } catch {}
  res.json(login.cerrarSesion(req.authToken));
});

app.get("/api/bitacora/me", requireAuth, (req, res) => {
  res.json({ ok: true, data: bitacoraManager.obtenerBitacora(req.auth.userId) });
});

app.patch("/api/bitacora/me", requireAuth, (req, res) => {
  res.json({ ok: true, data: bitacoraManager.actualizarBitacora(req.auth.userId, req.body || {}) });
});

app.get("/api/hora", (req, res) => {
  res.json({ ok: true, data: horaApi.obtenerHoraActual(req.query.zonaHoraria) });
});

app.get("/api/reloj/:userId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  res.json({
    ok: true,
    data: {
      ahora: relojApi.obtenerHoraActual(),
      minutosDesdeUltimaInteraccion: relojApi.tiempoDesdeUltimaInteraccion(userId)
    }
  });
});

app.post("/api/reloj/:userId/interaccion", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  relojApi.guardarUltimaInteraccion(userId);
  res.json({ ok: true, data: { userId, ultimaInteraccionRegistrada: true } });
});

app.get("/api/clima", fuentesRateLimit, requireAuth, handleAsync(async (req, res) => {
  let lat = req.query.lat != null ? Number(req.query.lat) : null;
  let lon = req.query.lon != null ? Number(req.query.lon) : null;
  let ciudad = null;
  if (lat == null || lon == null) {
    const ubicacion = memoriaConversacional.obtener(req.auth.userId)?.ubicacion || null;
    const dev = !ubicacion && ubicacionDevHabilitada() ? UBICACION_DEFAULT : null;
    const u = ubicacion || dev;
    if (!u) return res.status(400).json({ ok: false, disponible: false, motivo: "ubicacion_desconocida" });
    ({ lat, lon } = u);
    ciudad = u.ciudad;
  }
  try {
    const data = await climaApi(lat, lon, { ciudad });
    res.json({ ok: true, data });
  } catch (error) {
    res.status(error.status === 400 ? 400 : 503).json({ ok: false, disponible: false, error: error.message });
  }
}));

app.get("/api/noticias", fuentesRateLimit, requireAuth, handleAsync(async (req, res) => {
  const ciudad = String(req.query.ciudad || "");
  const categorias = String(req.query.categorias || "")
    .split(",")
    .map(item => item.trim())
    .filter(Boolean);

  try {
    const data = await noticiasApi.obtenerNoticias(ciudad, categorias);
    res.json({ ok: true, proveedor: noticiasApi.proveedorNoticias(), data });
  } catch (error) {
    res.status(503).json({ ok: false, disponible: false, error: error.message });
  }
}));

app.get("/api/calendario/:userId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  res.json({ ok: true, data: calendarioApi.listarEventos(userId) });
});

app.post("/api/calendario/:userId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  const data = calendarioApi.agregarEvento(userId, req.body);
  res.json({ ok: data.exito !== false, data });
});

app.delete("/api/calendario/:userId/:eventoId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  const data = calendarioApi.eliminarEvento(userId, req.params.eventoId);
  res.json({ ok: data.exito, data });
});

app.get("/api/notificaciones/:userId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  res.json({ ok: true, data: notificacionesApi.listarNotificaciones(userId) });
});

app.post("/api/notificaciones/:userId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  const { titulo, mensaje, tipo } = req.body || {};
  res.json({ ok: true, data: notificacionesApi.enviarNotificacion(userId, titulo, mensaje, tipo) });
});

app.post("/api/notificaciones/:userId/:id/leida", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  const data = notificacionesApi.marcarLeida(userId, req.params.id);
  res.json({ ok: Boolean(data), data });
});

app.get("/api/alarmas/:userId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  const data = gestorDeAlarmas
    .obtenerAlarmasPorUsuario(userId)
    .map(serializarAlarma);
  res.json({ ok: true, data });
});

app.post("/api/alarmas/:userId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  const alarma = gestorDeAlarmas.crearAlarma(
    userId,
    req.body?.hora,
    {
      titulo: req.body?.titulo,
      mensaje: req.body?.mensaje
    }
  );
  res.status(201).json({ ok: true, data: serializarAlarma(alarma) });
});

app.patch("/api/alarmas/:userId/:alarmId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  const payload = { ...req.body };
  if (payload.hora) {
    const hora = gestorDeAlarmas.normalizarHora(payload.hora);
    if (!hora) {
      return res.status(400).json({ ok: false, error: "Hora inválida" });
    }
    payload.hora = hora;
  }
  const data = gestorDeAlarmas.actualizarAlarma(userId, payload, req.params.alarmId);
  res.json({ ok: Boolean(data), data: serializarAlarma(data) });
});

app.delete("/api/alarmas/:userId/:alarmId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  gestorDeAlarmas.cerrarAlarma(userId, req.params.alarmId);
  res.json({ ok: true, data: { userId, alarmId: req.params.alarmId, estado: "RESOLVED" } });
});

app.post("/api/alarmas/:userId/:alarmId/evento", requireAuth, handleAsync(async (req, res) => {
  const userId = ensureOwnUser(req);
  const stage = Number(req.body?.stage || 1);
  const estado = String(req.body?.estado || "disparada");

  const data = estado === "respondio"
    ? await protocoloDespertador.registrarRespuestaUsuario(userId, req.params.alarmId)
    : protocoloDespertador.registrarDisparoAndroid(userId, stage, req.params.alarmId);

  res.json({
    ok: Boolean(data),
    data: {
      ...data,
      alarma: serializarAlarma(gestorDeAlarmas.obtenerAlarma(userId, req.params.alarmId))
    }
  });
}));

app.get("/api/mercadopago/plan", (req, res) => {
  res.json({ ok: true, data: mercadoPagoApi.explicarPremium(String(req.query.feature || "M/A")) });
});

app.post("/api/mercadopago/checkout", paymentRateLimit, requireAuth, handleAsync(async (req, res) => {
  const data = await mercadoPagoApi.generarLinkPago(req.auth.userId, req.body?.feature || "M/A");
  res.json({ ok: true, data });
}));

app.post("/api/mercadopago/verify", paymentRateLimit, requireAuth, handleAsync(async (req, res) => {
  const data = await mercadoPagoApi.verificarPago(req.body?.paymentId, req.auth.userId);
  res.json({ ok: Boolean(data?.ok), data });
}));

app.post("/api/mercadopago/webhook", paymentRateLimit, handleAsync(async (req, res) => {
  const data = await mercadoPagoApi.procesarWebhook(req.body || {}, req.query || {}, req.headers || {});
  res.json({ ok: true, data });
}));

app.get("/api/premium/:userId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  const estado = premiumManager.obtenerEstado(userId);
  res.json({
    ok: true,
    data: {
      ...estado,
      adultMode: adultMode.obtenerEstado(userId)
    }
  });
});

app.get("/api/premium/:userId/adult", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  res.json({ ok: true, data: adultMode.obtenerEstado(userId) });
});

app.post("/api/premium/:userId/adult/enable", requireAuth, handleAsync(async (req, res) => {
  const userId = ensureOwnUser(req);
  ensurePremium(userId, "Modo Adulto");
  const result = adultMode.habilitarExtension(userId);
  // La palabra clave no viaja por API: la entrega el chat (LLM) en el próximo turno.
  if (result.keyword) flujoPremium.alActivarPremium(userId, result.keyword);
  res.json({ ok: true, data: { ok: result.ok, recienAsignada: result.recienAsignada, estado: result.estado } });
}));

// Medios del chat. Catálogo adulto: solo con Premium + palabra clave desbloqueada en la sesión.
app.get("/api/media/:catalogo/:id", requireAuth, (req, res) => {
  const { catalogo, id } = req.params;
  if (!["normal", "xxx"].includes(catalogo)) return res.status(404).json({ ok: false, error: "Catálogo inexistente" });
  if (catalogo === "xxx") {
    const a = adultMode.obtenerEstado(req.auth.userId);
    if (!(a.premiumActivo && a.unlocked)) return res.status(403).json({ ok: false, error: "Modo adulto no activo en esta sesión" });
  }
  const f = selectorMedia.archivoDe(catalogo, id);
  if (!f) return res.status(404).json({ ok: false, error: "Medio no encontrado" });
  res.sendFile(f.ruta, { dotfiles: "deny" });
});

// Imágenes generadas en el chat principal (validación estricta anti path-traversal).
app.get("/media/generated/:filename", requireAuth, (req, res) => {
  const encontrado = imagenesChat.resolverArchivoGenerado(req.params.filename);
  if (!encontrado) return res.status(404).json({ ok: false, error: "Imagen no encontrada" });
  res.setHeader("Cache-Control", "private, max-age=3600");
  res.setHeader("Content-Type", encontrado.mimeType);
  return res.sendFile(encontrado.ruta, { dotfiles: "deny" });
});

// GIFs del chat principal (general y adulto con gating estricto + anti path-traversal).
app.get("/media/chat-gifs/:categoria/:filename", requireAuth, (req, res) => {
  const { categoria, filename } = req.params;
  if (categoria !== "general" && categoria !== "adulto") {
    return res.status(400).json({ ok: false, error: "Categoría de GIF inválida" });
  }
  if (categoria === "adulto") {
    const a = adultMode.obtenerEstado(req.auth.userId);
    if (!(a?.premiumActivo && a?.unlocked)) {
      return res.status(403).json({ ok: false, error: "Modo adulto no activo en esta sesión" });
    }
  }
  const encontrado = gifsChat.resolverArchivoGifChat(categoria, filename);
  if (!encontrado) return res.status(404).json({ ok: false, error: "GIF no encontrado" });
  res.setHeader("Cache-Control", "private, max-age=3600");
  res.setHeader("Content-Type", encontrado.mimeType);
  return res.sendFile(encontrado.ruta, { dotfiles: "deny" });
});

app.get("/media/*", requireAuth, (_req, res) => {
  return res.status(400).json({ ok: false, error: "Ruta de medio inválida" });
});

// Mercado Pago simulado (solo sin MERCADO_PAGO_ACCESS_TOKEN)
app.get("/api/mercadopago/mock/checkout/:preferenceId", (req, res) => {
  if (!mercadoPagoApi.modoMock()) return res.status(404).json({ ok: false, error: "No disponible" });
  res.json({ ok: true, mock: true, preferenceId: req.params.preferenceId, pagar: "POST /api/mercadopago/mock/pagar { preferenceId }" });
});

app.post("/api/mercadopago/mock/pagar", paymentRateLimit, requireAuth, handleAsync(async (req, res) => {
  const data = await mercadoPagoApi.pagarMock(req.body?.preferenceId, req.body?.estado || "approved", req.auth.userId);
  res.json({ ok: true, data });
}));

// Dev: simula la fecha de nacimiento que devolvería Google People API (adaptador de verificación de edad).
app.post("/api/dev/verificacion-edad", requireAuth, (req, res) => {
  if (process.env.NODE_ENV !== "development") return res.status(404).json({ ok: false, error: "No disponible" });
  const reg = verificacionEdad.guardar(req.auth.userId, req.body?.fechaNacimiento ?? null, "dev_mock_google");
  res.json({ ok: true, data: { tieneFecha: Boolean(reg.fechaNacimiento), fuente: reg.fuente } });
});

app.get("/api/premium/:userId/backup/materials", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  const premium = premiumManager.obtenerEstado(userId);
  if (!premium.premiumActivo) {
    return res.status(403).json({ ok: false, error: "Premium requerido para respaldo" });
  }
  res.json({ ok: true, data: premiumManager.obtenerMateriales(userId) });
});

app.get("/api/premium/:userId/backup", requireAuth, handleAsync(async (req, res) => {
  const userId = ensureOwnUser(req);
  const premium = premiumManager.obtenerEstado(userId);
  if (!premium.premiumActivo) {
    return res.status(403).json({ ok: false, error: "Premium requerido para restaurar respaldo" });
  }
  res.json({ ok: true, data: await backupManager.obtenerBackup(userId) });
}));

app.put("/api/premium/:userId/backup", requireAuth, handleAsync(async (req, res) => {
  const userId = ensureOwnUser(req);
  const premium = premiumManager.obtenerEstado(userId);
  if (!premium.premiumActivo) {
    return res.status(403).json({ ok: false, error: "Premium requerido para guardar respaldo" });
  }
  const backup = req.body?.backup || {};
  res.json({ ok: true, data: await backupManager.guardarBackup(userId, backup) });
}));

// Restauración en un teléfono nuevo: devuelve el respaldo cifrado y deja el hilo de continuidad (cuándo/dónde fue la
// última interacción) para el primer chat posterior.
app.post("/api/premium/:userId/backup/restore", requireAuth, handleAsync(async (req, res) => {
  const userId = ensureOwnUser(req);
  const premium = premiumManager.obtenerEstado(userId);
  if (!premium.premiumActivo) {
    return res.status(403).json({ ok: false, error: "Premium requerido para restaurar respaldo" });
  }
  res.json({ ok: true, data: await backupManager.restaurarBackup(userId, { dispositivo: req.body?.dispositivo || null }) });
}));

// Estado de los módulos Premium locales cuando NO hay teléfono (simulación / web). En Android viven en el teléfono.
app.get("/api/premium/:userId/local/:modulo", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  ensurePremium(userId, "módulos Premium");
  const data = premiumLocal.obtenerEstadoServidor(userId, req.params.modulo);
  if (!data) return res.status(404).json({ ok: false, error: "Módulo inexistente" });
  res.json({ ok: true, data });
});

app.get("/api/memoria/codigo/:userId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  ensurePremium(userId, "memoria de código");
  const q = String(req.query.q || "");
  const data = q ? codigoMemoria.buscarArchivos(userId, q) : codigoMemoria.listarArchivos(userId);
  res.json({ ok: true, data });
});

app.post("/api/memoria/codigo/:userId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  ensurePremium(userId, "memoria de código");
  res.json({ ok: true, data: codigoMemoria.guardarArchivo(userId, req.body) });
});

app.get("/api/memoria/codigo/:userId/:archivoId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  ensurePremium(userId, "memoria de código");
  const data = codigoMemoria.obtenerArchivo(userId, req.params.archivoId);
  res.json({ ok: Boolean(data), data });
});

app.delete("/api/memoria/codigo/:userId/:archivoId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  ensurePremium(userId, "memoria de código");
  res.json({ ok: codigoMemoria.eliminarArchivo(userId, req.params.archivoId) });
});

app.get("/api/memoria/fiscal/:userId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  ensurePremium(userId, "gestor fiscal");
  res.json({
    ok: true,
    data: {
      documentos: documentosFiscales.listarDocumentos(userId),
      resumen: documentosFiscales.resumen(userId)
    }
  });
});

app.post("/api/memoria/fiscal/:userId", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  ensurePremium(userId, "gestor fiscal");
  res.json({ ok: true, data: documentosFiscales.guardarDocumento(userId, req.body) });
});

app.post("/api/memoria/fiscal/:userId/:documentoId/estado", requireAuth, (req, res) => {
  const userId = ensureOwnUser(req);
  ensurePremium(userId, "gestor fiscal");
  const data = documentosFiscales.actualizarEstado(userId, req.params.documentoId, req.body?.estado);
  res.json({ ok: Boolean(data), data });
});

app.post("/api/memoria/fiscal/:userId/:documentoId/programar-envio", requireAuth, handleAsync(async (req, res) => {
  const userId = ensureOwnUser(req);
  ensurePremium(userId, "gestor fiscal");
  const data = await documentosFiscales.programarEnvioContador(userId, req.params.documentoId, req.body || {});
  res.json({ ok: Boolean(data), data });
}));

// Memorias del usuario (nombre, ciudad, gustos, disgustos, hechos): sin Premium.
// La identidad sale SIEMPRE de la sesión (req.auth.userId); nunca del body ni de un :userId.
function cuerpoMemoria(body) {
  if (body == null) return {};
  if (typeof body !== "object" || Array.isArray(body)) {
    const error = new Error("Cuerpo inválido");
    error.code = "MEMORIA_INVALIDA";
    throw error;
  }
  return body;
}

function responderErrorMemoria(res, error) {
  if (error?.code === "MEMORIA_INVALIDA") return res.status(400).json({ ok: false, error: error.message });
  if (error?.code === "MEMORIA_DUPLICADA") return res.status(409).json({ ok: false, error: error.message });
  throw error;
}

app.get("/api/memorias", requireAuth, (req, res) => {
  res.json({ ok: true, data: gestorMemorias.listar(req.auth.userId), borrados: gestorMemorias.borrados(req.auth.userId) });
});

app.post("/api/memorias", requireAuth, (req, res) => {
  try {
    const body = cuerpoMemoria(req.body);
    // Solo estos campos: userId y cualquier otro dato del body se ignoran.
    const recuerdo = gestorMemorias.agregar(req.auth.userId, {
      categoria: body.categoria,
      valor: body.valor,
      origen: body.origen
    });
    res.status(201).json({ ok: true, data: recuerdo });
  } catch (error) {
    responderErrorMemoria(res, error);
  }
});

app.patch("/api/memorias/:id", requireAuth, (req, res) => {
  try {
    const body = cuerpoMemoria(req.body);
    const cambios = {};
    if (body.categoria !== undefined) cambios.categoria = body.categoria;
    if (body.valor !== undefined) cambios.valor = body.valor;
    if (body.origen !== undefined) cambios.origen = body.origen;
    const recuerdo = gestorMemorias.editar(req.auth.userId, req.params.id, cambios);
    if (!recuerdo) return res.status(404).json({ ok: false, error: "Recuerdo no encontrado" });
    res.json({ ok: true, data: recuerdo });
  } catch (error) {
    responderErrorMemoria(res, error);
  }
});

app.delete("/api/memorias/:id", requireAuth, (req, res) => {
  try {
    const borrado = gestorMemorias.borrar(req.auth.userId, req.params.id);
    if (!borrado) return res.status(404).json({ ok: false, error: "Recuerdo no encontrado" });
    res.json({ ok: true, data: { id: req.params.id, eliminado: true } });
  } catch (error) {
    responderErrorMemoria(res, error);
  }
});

// Identidad de /chat e iniciativas: SIEMPRE la del token. Nunca se acepta el userId del body.
// Sin token: 401, salvo ME2_ALLOW_ANONYMOUS=true (solo dev/demo), y entonces la identidad es "anonimo" (sin persistencia).
function anonimoPermitido() {
  return String(process.env.ME2_ALLOW_ANONYMOUS || "").trim().toLowerCase() === "true";
}

function identidadObligatoria(req, res, next) {
  if (req.authToken && !req.auth) return res.status(401).json({ ok: false, error: "Sesión vencida o inválida" });
  if (!req.auth && !anonimoPermitido()) return res.status(401).json({ ok: false, error: "Autenticación requerida" });
  const dispositivo = req.auth ? null : identidadDispositivo(req);
  if (dispositivo) req.auth = { userId: dispositivo, dispositivo: true };
  req.identidad = req.auth?.userId || "anonimo";
  return next();
}

app.post("/api/iniciativas/evaluar", initiativeRateLimit, optionalAuth, identidadObligatoria, handleAsync(async (req, res) => {
  // prefetch: el teléfono pide una iniciativa generada AHORA (con conexión) para entregarla más tarde sin red.
  // Se evalúa como si fuera `entregarDesde` (acotado a 5 min–6 h); el teléfono la descarta si el contexto cambia.
  const prefetch = req.body?.prefetch === true;
  const ahoraReal = Date.now();
  const entregarDesde = prefetch
    ? Math.min(ahoraReal + 6 * 3600e3, Math.max(ahoraReal + 5 * 60e3, Number(req.body?.entregarDesde) || ahoraReal + 3600e3))
    : undefined;
  const data = await orquestadorNotificaciones.evaluarAutonomia({
    ...req.body, userId: req.identidad
  }, prefetch ? { ahora: entregarDesde, prefetch: true } : {});
  // Diagnóstico (sin textos): qué decidió el orquestador de iniciativa.
  console.log(`[iniciativa] ${prefetch ? "prefetch " : ""}${data?.decision || "?"} ${data?.decision === "INICIAR" ? `fuente=${data.fuenteElegida || "?"}` : `motivo=${data?.motivoEspera || "?"}`}${data?.fallosFuentes?.length ? ` fallos=${data.fallosFuentes.join(",")}` : ""}`);
  return res.json({ ok: true, data });
}));

app.post("/chat", chatRateLimit, optionalAuth, identidadObligatoria, handleAsync(async (req, res) => {
  // Validación + whitelist de campos de contexto: nunca userId/premium/adulto del cliente.
  const valido = validarCuerpoChat(req.body);
  if (valido.error) return res.status(valido.status || 400).json({ ok: false, error: valido.error });
  const { mensaje, contexto, imagenes } = valido;

  const effectiveUserId = req.identidad;
  // Diagnóstico del despertador que manda el teléfono (armado, permisos, disparo, notificación): solo al log.
  if (contexto.diagAlarmas) {
    for (const linea of contexto.diagAlarmas) console.log(`[alarma-diag] ${String(effectiveUserId || "").slice(0, 8)} ${linea}`);
    delete contexto.diagAlarmas;
  }
  // Estado en vivo del turno (GET /chat/status): requestId del header X-Request-Id o del body.
  const requestId = estadoTurno.normalizarRequestId(req.get("X-Request-Id")) || estadoTurno.normalizarRequestId(req.body?.requestId);
  const turno = estadoTurno.iniciarTurno(effectiveUserId, requestId);
  let resultado;
  try {
    resultado = await estadoTurno.correrConTurno(turno, () => orquestadorChat(mensaje, {
      ...contexto,
      imagenes,
      userId: effectiveUserId,
      timestamp: Date.now()
    }));
  } finally {
    estadoTurno.terminarTurno(turno);
  }

  if (req.auth) {
    relojApi.guardarUltimaInteraccion(req.auth.userId);
  }

  if (!resultado?.respuesta && !resultado?.media && !resultado?.imagenUrl && !resultado?.imagenBase64 && !resultado?.gifUrl) {
    return res.status(503).json({
      ok: false,
      error: "LLM no disponible",
      acciones: resultado?.acciones || null,
      debug: process.env.NODE_ENV === "development" ? resultado?.debug || null : undefined
    });
  }

  return res.status(200).json({
    ok: true,
    respuesta: resultado.respuesta || "",
    formato: resultado.formato || "texto",
    acciones: resultado?.acciones || null,
    video: resultado?.video || null,
    clip: resultado?.clip || null,
    audiovisual: resultado?.audiovisual || null,
    clima: resultado?.clima || null,
    media: resultado?.media || null,
    imagenUrl: resultado?.imagenUrl || null,
    imagenBase64: resultado?.imagenBase64 || null,
    imagenMimeType: resultado?.imagenMimeType || null,
    imagenPrompt: resultado?.imagenPrompt || null,
    gifUrl: resultado?.gifUrl || null,
    mediaUrl: resultado?.mediaUrl || null,
    mediaTipo: resultado?.mediaTipo || null,
    videoUrl: resultado?.videoUrl || null,
    gifCategoria: resultado?.gifCategoria || null,
    reaccion: resultado?.reaccion || null,
    // Reacción de ME2 sobre el mensaje del usuario (solo ❤️ 👍 😂 😮 🔥 😢); null la mayoría de las veces.
    reaccionUsuario: estadoTurno.reaccionUsuarioPermitida(resultado?.reaccion?.emoji),
    expresion: resultado?.expresion || null,
    premium: resultado?.premium || null,
    adultMode: resultado?.adultMode || null,
    checkout: resultado?.checkout || null,
    equipoEstado: resultado?.equipoEstado || null,
    delegaciones: resultado?.delegaciones || null,
    cambiosRepo: resultado?.cambiosRepo || null,
    accionesExternas: resultado?.accionesExternas || null,
    reporteAgentePrincipal: resultado?.reporteAgentePrincipal || null,
    traza: resultado?.traza || null,
    debug: process.env.NODE_ENV === "development" ? resultado?.debug || null : undefined
  });
}));

// Estado en vivo del turno actual del chat principal (barra de estado sobre el campo de texto en Android).
// Misma autenticación que /chat. ?requestId=... o, sin él, el último turno del usuario.
app.get("/chat/status", chatStatusRateLimit, optionalAuth, identidadObligatoria, (req, res) => {
  res.setHeader("Cache-Control", "no-store");
  const requestId = req.query?.requestId;
  return res.json({ ok: true, ...estadoTurno.consultarEstado(req.identidad, typeof requestId === "string" ? requestId : null) });
});

// Productora de Video de ME2: chat privado del apartado, sin memoria ni historial del chat principal.
app.post("/productora/chat", chatRateLimit, optionalAuth, identidadObligatoria, handleAsync(async (req, res) => {
  const v = productoraVideo.validarCuerpo(req.body);
  if (v.error) return res.status(v.status || 400).json({ ok: false, error: v.error });
  const r = await productoraVideo.responder(v.mensaje, v.historial);
  return res.status(200).json(r);
}));

// Equipo de 4 agentes de Proyectos (ejecución secuencial con estado y traza en vivo por polling)
app.post("/proyectos/equipo/iniciar", chatRateLimit, optionalAuth, identidadObligatoria, handleAsync(async (req, res) => {
  const { mensaje, proyecto, githubToken, autoCommit, conectores } = req.body || {};
  if (typeof mensaje !== "string" || !mensaje.trim()) {
    return res.status(400).json({ ok: false, error: "Mensaje inválido" });
  }
  if (mensaje.length > 4000) {
    return res.status(413).json({ ok: false, error: "Mensaje demasiado largo" });
  }
  const proyectoNorm = proyectosChat.normalizarProyecto(proyecto);
  if (!proyectoNorm) {
    return res.status(400).json({ ok: false, error: "Proyecto inválido" });
  }
  const estadoPremium = premiumManager.obtenerEstado(req.identidad);
  if (!estadoPremium.premiumActivo) {
    return res.status(403).json({ ok: false, error: "Proyectos requiere ME2 Premium activo" });
  }
  const job = equipoAgentes.iniciarTrabajoEquipo({
    userId: req.identidad,
    mensaje: mensaje.trim(),
    proyecto,
    githubToken: typeof githubToken === "string" ? githubToken.trim() : "",
    autoCommit: autoCommit === true,
    conectores: conectores || proyecto?.conectores || null
  });
  return res.status(202).json({ ok: true, ...job });
}));

app.get("/proyectos/equipo/estado/:jobId", optionalAuth, identidadObligatoria, (req, res) => {
  const job = equipoAgentes.obtenerEstadoTrabajoEquipo(req.identidad, req.params.jobId);
  if (!job) return res.status(404).json({ ok: false, error: "Trabajo no encontrado" });
  return res.json({ ok: true, ...job });
});

app.post("/proyectos/conectores/probar", chatRateLimit, optionalAuth, identidadObligatoria, handleAsync(async (req, res) => {
  const { tipo, config } = req.body || {};
  const resultado = await conectoresApi.probarConector({ tipo, config });
  return res.status(resultado.ok ? 200 : 400).json(resultado);
}));

app.post("/proyectos/conectores/ejecutar", chatRateLimit, optionalAuth, identidadObligatoria, handleAsync(async (req, res) => {
  const { accion, conectores } = req.body || {};
  const resultado = await conectoresApi.ejecutarAccionExterna({ accion, conectores });
  return res.status(resultado.ok ? 200 : (resultado.status >= 400 && resultado.status < 600 ? resultado.status : 400)).json(resultado);
}));

app.post("/proyectos/conectores/deshacer", chatRateLimit, optionalAuth, identidadObligatoria, handleAsync(async (req, res) => {
  const { servicio, externalId, conectores } = req.body || {};
  const resultado = await conectoresApi.deshacerAccionExterna({ servicio, externalId, conectores });
  return res.status(resultado.ok ? 200 : (resultado.status >= 400 && resultado.status < 600 ? resultado.status : 400)).json(resultado);
}));

// GitHub Actions (compilar apps/programas, listar runs/artefactos y obtener detalle de fallos para auto-corrección)
app.get("/proyectos/actions/plantilla", optionalAuth, identidadObligatoria, (req, res) => {
  const resultado = githubActions.plantillaWorkflow(req.query?.tipo);
  return res.status(resultado.ok ? 200 : 400).json(resultado);
});

app.post("/proyectos/actions/runs", chatRateLimit, optionalAuth, identidadObligatoria, handleAsync(async (req, res) => {
  const { token, repo, rama, ref } = req.body || {};
  const resultado = await githubActions.listarWorkflowsYRuns({ token, repo, rama: rama ?? ref });
  return res.status(resultado.ok ? 200 : (resultado.status >= 400 && resultado.status < 600 ? resultado.status : 400)).json(resultado);
}));

app.post("/proyectos/actions/disparar", chatRateLimit, optionalAuth, identidadObligatoria, handleAsync(async (req, res) => {
  const { token, repo, workflowId, ref, rama } = req.body || {};
  const resultado = await githubActions.dispararBuild({ token, repo, workflowId, ref: rama ?? ref });
  return res.status(resultado.ok ? 200 : (resultado.status >= 400 && resultado.status < 600 ? resultado.status : 400)).json(resultado);
}));

app.post("/proyectos/actions/artefactos", chatRateLimit, optionalAuth, identidadObligatoria, handleAsync(async (req, res) => {
  const { token, repo, runId } = req.body || {};
  const resultado = await githubActions.listarArtefactos({ token, repo, runId });
  return res.status(resultado.ok ? 200 : (resultado.status >= 400 && resultado.status < 600 ? resultado.status : 400)).json(resultado);
}));

// Descargas de APK (GitHub Releases + artefactos de Actions) con el token de GitHub del propio usuario.
app.post("/proyectos/descargas/listar", chatRateLimit, optionalAuth, identidadObligatoria, handleAsync(async (req, res) => {
  const { token, repo } = req.body || {};
  const resultado = await apkDescargas.listarApks({ token, repo });
  return res.status(resultado.ok ? 200 : (resultado.status >= 400 && resultado.status < 600 ? resultado.status : 400)).json(resultado);
}));

app.post("/proyectos/descargas/apk", chatRateLimit, optionalAuth, identidadObligatoria, handleAsync(async (req, res) => {
  const { token, repo, kind, id } = req.body || {};
  const r = await apkDescargas.obtenerApk({ token, repo, kind, id });
  if (!r.ok) return res.status(r.status >= 400 && r.status < 600 ? r.status : 400).json({ ok: false, error: r.error });
  res.setHeader("Content-Type", "application/vnd.android.package-archive");
  res.setHeader("Content-Length", String(r.sizeBytes));
  res.setHeader("Content-Disposition", `attachment; filename="${r.name}"`);
  res.setHeader("X-ME2-Apk-Name", r.name);
  const stream = fsNode.createReadStream(r.file);
  const limpiar = () => r.cleanup();
  stream.on("close", limpiar);
  stream.on("error", () => { limpiar(); res.destroy(); });
  res.on("close", limpiar);
  stream.pipe(res);
}));

app.post("/proyectos/actions/fallo", chatRateLimit, optionalAuth, identidadObligatoria, handleAsync(async (req, res) => {
  const { token, repo, runId } = req.body || {};
  const resultado = await githubActions.obtenerDetalleFallo({ token, repo, runId });
  return res.status(resultado.ok ? 200 : (resultado.status >= 400 && resultado.status < 600 ? resultado.status : 400)).json(resultado);
}));

app.get("/proyectos/reportes", optionalAuth, identidadObligatoria, (req, res) => {
  const reportes = equipoAgentes.obtenerReportesPendientes(req.identidad);
  return res.json({ ok: true, reportes });
});

app.post("/proyectos/reportes/leidos", optionalAuth, identidadObligatoria, (req, res) => {
  const ids = Array.isArray(req.body?.ids) ? req.body.ids : [];
  const marcados = equipoAgentes.marcarReportesEntregados(req.identidad, ids);
  return res.json({ ok: true, marcados });
});

app.use((req, res) => {
  res.status(404).json({ ok: false, error: "Ruta no encontrada" });
});

app.use((err, _req, res, _next) => {
  const status = Number(err.status || err.statusCode) || 500;
  console.error("💥 Error global:", { status, message: err.message || "Fallo inesperado del servidor" });
  // 5xx: sin detalles internos al cliente (en producción).
  const interno = status >= 500 && process.env.NODE_ENV === "production";
  res.status(status).json({
    ok: false,
    error: interno ? "Fallo inesperado del servidor" : (err.type === "entity.too.large" ? "Cuerpo demasiado grande" : err.message || "Fallo inesperado del servidor"),
    details: interno ? undefined : err.details || undefined
  });
});

export function iniciarServidor(port = PORT, host = HOST) {
  // Sin tick de alarmas en el servidor: el protocolo de 3 intentos lo ejecuta Android (AlarmManager) y el backend
  // solo registra los eventos que informa el teléfono (/api/alarmas/:userId/:alarmId/evento).
  const server = app.listen(port, host, () => {
    console.log(`🚀 ME2 corriendo en http://localhost:${server.address().port} (bind ${host})`);
  });
  return server;
}

export default app;

// `node server.js` levanta el servidor; importarlo (tests) solo expone la app.
if (process.argv[1] && pathToFileURL(path.resolve(process.argv[1])).href === import.meta.url) {
  iniciarServidor();
}
