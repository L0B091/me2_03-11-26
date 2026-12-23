import login from "./login.js";

function obtenerBearerToken(header = "") {
  const value = String(header || "");
  if (!value.startsWith("Bearer ")) return null;
  return value.slice(7).trim() || null;
}

export function optionalAuth(req, _res, next) {
  const token = obtenerBearerToken(req.headers.authorization);
  req.auth = token ? login.validarToken(token) : null;
  req.authToken = token;
  next();
}

export function requireAuth(req, res, next) {
  const token = obtenerBearerToken(req.headers.authorization);
  const auth = token ? login.validarToken(token) : null;

  if (!auth && !token) {
    const dev = identidadDispositivo(req);
    if (dev) { req.auth = { userId: dev, dispositivo: true }; req.authToken = null; return next(); }
  }
  if (!auth) {
    return res.status(401).json({ ok: false, error: "Autenticación requerida" });
  }

  req.auth = auth;
  req.authToken = token;
  return next();
}

// Sesión local por dispositivo (login con Google apagado en la app): sin Bearer, con ME2_ALLOW_ANONYMOUS=true y el
// header X-ME2-Device-Id (id aleatorio estable guardado cifrado en el teléfono), la identidad es "dev_<id>".
// Así chat, Premium, Mercado Pago y memoria quedan separados por dispositivo (antes todo anónimo era "anonimo").
const RE_DEVICE_ID = /^[A-Za-z0-9_-]{16,64}$/;
export function identidadDispositivo(req) {
  if (String(process.env.ME2_ALLOW_ANONYMOUS || "").trim().toLowerCase() !== "true") return null;
  const raw = String(req.headers?.["x-me2-device-id"] || "").trim();
  return RE_DEVICE_ID.test(raw) ? "dev_" + raw : null;
}
