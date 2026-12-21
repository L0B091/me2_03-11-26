import test from "node:test";
import assert from "node:assert/strict";
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import orquestadorChat from "../orquestador/orquestadorChat.js";
import historialConversacion from "../memoria/historialConversacion.js";
import memoriaConversacional from "../memoria/memoriaConversacional.js";
import datosUsuario from "../memoria/datosUsuario.js";
import registrarActividad from "../memoria/registrarActividad.js";
import { DATA_DIR } from "../utils/dataDir.js";

const local = (recent) => ({ memoriaLocal: { source: "android_local_primary", recentConversation: recent, persistentMemories: [], importantMemories: [] } });
const nuevoId = () => "pc-" + crypto.randomBytes(4).toString("hex");

test("primer contacto: se presenta como ME2, pide el nombre aunque Google tenga uno, y registra el turno 1 en disco", async () => {
  const prev = { E: process.env.ME2_BRIDGE_ENABLED, T: process.env.ME2_BRIDGE_TOKEN, U: process.env.ME2_BRIDGE_URL, D: process.env.DOLPHIN_URL };
  process.env.ME2_BRIDGE_ENABLED = "true";
  process.env.ME2_BRIDGE_TOKEN = "tok-pc";
  process.env.ME2_BRIDGE_URL = "http://127.0.0.1:9";
  process.env.DOLPHIN_URL = "";
  try {
    const userId = nuevoId();
    // Nombre de perfil de Google guardado en la cuenta.
    datosUsuario.actualizar(userId, { identidad: { nombre: "Emanuel Google", apodo: "Emanuel Google" } });
    const t1 = await orquestadorChat("hola", { userId, ...local([]) });
    const c1 = t1.debug.contexto;
    assert.match(c1, /\[PRIMER CONTACTO: Es la primera vez/);
    assert.match(c1, /como ME2/);
    assert.match(c1, /preguntale cómo se llama/);
    assert.match(c1, /\[ENLACE PC/);
    assert.match(c1, /\[MEMORIA VERIFICADA: VACÍA\./);
    assert.match(c1, /PROHIBIDO usar frases vagas/);
    // Turno 1 registrado en disco (historial del servidor).
    const h1 = historialConversacion.obtenerHistorial(userId, 40);
    assert.ok(h1.some(m => m.tipo === "usuario" && m.mensaje === "hola"), "turno 1 en disco");
    assert.ok(fs.existsSync(path.join(DATA_DIR, "historial")));

    // Turno 2: ME2 preguntó el nombre y el usuario responde solo "Emanuel".
    historialConversacion.registrarMensaje(userId, "¡Hola! Soy ME2. ¿Cómo te llamás?", "asistente");
    const recent = [
      { role: "user", text: "hola", timestamp: 1 },
      { role: "assistant", text: "¡Hola! Soy ME2. ¿Cómo te llamás?", timestamp: 2 }
    ];
    const t2 = await orquestadorChat("Emanuel", { userId, ...local(recent) });
    const c2 = t2.debug.contexto;
    assert.doesNotMatch(c2, /\[PRIMER CONTACTO/);
    assert.match(c2, /Nombre del usuario: Emanuel/);
    assert.equal(memoriaConversacional.obtener(userId).nombre, "Emanuel");
    assert.equal(datosUsuario.obtener(userId).identidad.nombre, "Emanuel");
    assert.ok(historialConversacion.obtenerHistorial(userId, 40).some(m => m.mensaje === "Emanuel"));

    // "Me llamo Emanuel" explícito también queda guardado.
    const otro = nuevoId();
    await orquestadorChat("hola", { userId: otro, ...local([]) });
    await orquestadorChat("me llamo Emanuel", { userId: otro, ...local([{ role: "user", text: "hola", timestamp: 1 }]) });
    assert.equal(memoriaConversacional.obtener(otro).nombre, "Emanuel");
  } finally {
    for (const [k, v] of [["ME2_BRIDGE_ENABLED", prev.E], ["ME2_BRIDGE_TOKEN", prev.T], ["ME2_BRIDGE_URL", prev.U], ["DOLPHIN_URL", prev.D]]) {
      if (v === undefined) delete process.env[k]; else process.env[k] = v;
    }
  }
});

test("enlace psicológico: horas de interacción -> porcentaje y etapa", () => {
  const c = registrarActividad.calcularEnlace;
  assert.deepEqual(c(0), { porcentajeEnlace: 0, etapa: "exploratoria" });
  assert.equal(c(1).etapa, "exploratoria");
  assert.deepEqual(c(2), { porcentajeEnlace: 25, etapa: "familiaridad" });
  assert.equal(c(6).etapa, "familiaridad");
  assert.deepEqual(c(10), { porcentajeEnlace: 55, etapa: "recuerdos" });
  assert.equal(c(20).etapa, "recuerdos");
  assert.deepEqual(c(30), { porcentajeEnlace: 80, etapa: "confianza" });
  assert.ok(c(60).porcentajeEnlace >= 94 && c(60).porcentajeEnlace <= 97);
  assert.equal(c(1000).porcentajeEnlace, 100);
  let prev = -1;
  for (let h = 0; h <= 120; h += 0.5) { const p = c(h).porcentajeEnlace; assert.ok(p >= prev); prev = p; }
});

test("enlace psicológico: acumula tiempo real con tope por hueco y arranca en 0%", () => {
  const userId = nuevoId();
  assert.equal(registrarActividad.obtenerEstadoEnlace(userId).porcentajeEnlace, 0);
  assert.equal(registrarActividad.obtenerEstadoEnlace(userId).intensidad, 1);
  const t0 = new Date("2026-12-01T10:00:00Z");
  registrarActividad.registrarActividad(userId, t0); // primer turno: base 1 min
  registrarActividad.registrarActividad(userId, new Date(t0.getTime() + 5 * 60000)); // +5 min
  let a = registrarActividad.obtenerActividad(userId);
  assert.equal(a.minutosInteraccion, 6);
  registrarActividad.registrarActividad(userId, new Date(t0.getTime() + 3 * 86400000)); // 3 días después: nueva sesión, solo base
  a = registrarActividad.obtenerActividad(userId);
  assert.equal(a.minutosInteraccion, 7);
  assert.equal(a.primeraInteraccion, t0.getTime());
  const e = registrarActividad.obtenerEstadoEnlace(userId, t0.getTime() + 3 * 86400000);
  assert.equal(e.dias, 3);
  assert.equal(e.etapa, "exploratoria");
});
