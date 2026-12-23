import test from "node:test";
import assert from "node:assert/strict";
import storage from "../utils/jsonStorage.js";
import premiumManager from "../modulos/premium/premiumManager.js";
import flujoPremium from "../modulos/premium/flujoPremium.js";
import verificacionEdad from "../auth/verificacionEdad.js";
import { evaluarAutonomia } from "../orquestador/orquestadorNotificaciones.js";

const H = 3600e3;
const D = 24 * H;
let n = 0;
const u = () => "test-renov-" + process.pid + "-" + Date.now() + "-" + (n++);
const link = async () => ({ url: "http://localhost/mock/checkout/renov1", preferenceId: "renov1", mock: true });

function fijarPremium(id, hastaMs) {
  const reg = storage.readUserData("premium", id, { userId: id, premiumHasta: null, historial: [] });
  storage.writeUserData("premium", id, { ...reg, userId: id, premiumHasta: hastaMs == null ? null : new Date(hastaMs).toISOString() });
}
const registro = id => storage.readUserData("premium", id, {});
const activo = { premiumActivo: true };

async function contextoChat(mensaje, id) {
  const { default: orquestadorChat } = await import("../orquestador/orquestadorChat.js");
  const r = await orquestadorChat(mensaje, { userId: id, memoriaLocal: { source: "android_local_primary", recentConversation: [] } });
  return r;
}

test("aviso: Premium activo que vence en 2 días → pendiente con días restantes, fecha y precio ARS 8000; registrar marca lastRenewalReminderAt", () => {
  const id = u();
  const ahora = Date.now();
  fijarPremium(id, ahora + 2 * D - 60000);
  const a = premiumManager.obtenerAvisoRenovacion(id, { ahora });
  assert.equal(a.pendiente, true);
  assert.equal(a.diasRestantes, 2);
  assert.equal(a.precioArs, Number(process.env.PREMIUM_PRICE_ARS || 8000));
  assert.equal(a.precioArs, 8000);
  assert.ok(a.venceEl && typeof a.venceEl === "string");
  assert.equal(registro(id).lastRenewalReminderAt, undefined, "sin registrar no marca");
  const b = premiumManager.obtenerAvisoRenovacion(id, { ahora, registrar: true });
  assert.equal(b.pendiente, true);
  assert.equal(Date.parse(registro(id).lastRenewalReminderAt), ahora);
  assert.equal(registro(id).premiumHasta, new Date(ahora + 2 * D - 60000).toISOString(), "no pisa premiumHasta");
});

test("chat: Premium que vence en 2 días → recordatorio una vez; 5 min después no repite (cooldown); tras 24 h vuelve a avisar", async () => {
  const id = u();
  const ahora = Date.now();
  fijarPremium(id, ahora + 2 * D - 60000);
  const t1 = await flujoPremium.procesar(id, "hola, ¿cómo estás?", { premium: activo, generarLink: link, ahora });
  const l1 = t1.lineas.join("\n");
  assert.match(l1, /Recordatorio de renovación/);
  assert.match(l1, /vence en 2 días/);
  assert.match(l1, /ARS 8000 por 30 días por Mercado Pago/);
  assert.ok(registro(id).lastRenewalReminderAt);

  const t2 = await flujoPremium.procesar(id, "todo bien", { premium: activo, generarLink: link, ahora: ahora + 5 * 60000 });
  assert.doesNotMatch(t2.lineas.join("\n"), /Recordatorio de renovación/);

  fijarPremium(id, ahora + 2 * D - 60000); // sigue vigente; queda ~1 día
  const t3 = await flujoPremium.procesar(id, "buen día", { premium: activo, generarLink: link, ahora: ahora + 24 * H + 60000 });
  assert.match(t3.lineas.join("\n"), /Recordatorio de renovación/);
  assert.match(t3.lineas.join("\n"), /vence en 1 día\b/);
});

test("chat (orquestador): el recordatorio llega al contexto del LLM", async () => {
  const id = u();
  fijarPremium(id, Date.now() + 2 * D - 60000);
  const r = await contextoChat("hola", id);
  assert.match(r.debug.contexto, /Recordatorio de renovación.*vence en 2 días.*ARS 8000/s);
  const r2 = await contextoChat("contame algo", id);
  assert.doesNotMatch(r2.debug.contexto, /Recordatorio de renovación/);
});

test("Premium que vence en 15 días → no avisa", async () => {
  const id = u();
  const ahora = Date.now();
  fijarPremium(id, ahora + 15 * D);
  assert.equal(premiumManager.obtenerAvisoRenovacion(id, { ahora }).pendiente, false);
  const t = await flujoPremium.procesar(id, "hola", { premium: activo, generarLink: link, ahora });
  assert.doesNotMatch(t.lineas.join("\n"), /Recordatorio de renovación/);
  assert.equal(registro(id).lastRenewalReminderAt, undefined);
});

test("usuario Free o Premium ya vencido → no hay recordatorio 'por vencer'", async () => {
  const ahora = Date.now();
  const libre = u();
  assert.equal(premiumManager.obtenerAvisoRenovacion(libre, { ahora }).motivo, "sin_premium");
  const t = await flujoPremium.procesar(libre, "hola", { premium: { premiumActivo: false }, generarLink: link, ahora });
  assert.doesNotMatch(t.lineas.join("\n"), /Recordatorio de renovación/);

  const vencido = u();
  fijarPremium(vencido, ahora - 2 * H);
  assert.equal(premiumManager.obtenerAvisoRenovacion(vencido, { ahora }).motivo, "vencido");
  const t2 = await flujoPremium.procesar(vencido, "hola", { premium: { premiumActivo: false }, generarLink: link, ahora });
  assert.doesNotMatch(t2.lineas.join("\n"), /Recordatorio de renovación/);
});

test("un pago aprobado (renovación) reinicia lastRenewalReminderAt", () => {
  const id = u();
  const ahora = Date.now();
  fijarPremium(id, ahora + D);
  premiumManager.obtenerAvisoRenovacion(id, { ahora, registrar: true });
  assert.ok(registro(id).lastRenewalReminderAt);
  premiumManager.activarPremium(id, "pay-renov-" + id, {});
  assert.ok(!registro(id).lastRenewalReminderAt);
  assert.equal(premiumManager.obtenerAvisoRenovacion(id).motivo, "fuera_de_ventana");
});

test("'quiero renovar' con Premium activo → link de Mercado Pago para renovar (sin recordatorio encima)", async () => {
  for (const frase of ["quiero renovar", "renovar", "renovar premium", "renovar suscripción", "renovar membresía", "quiero renovar mi membresía"]) {
    assert.equal(flujoPremium.esPedidoRenovar(frase), true, frase);
  }
  assert.equal(flujoPremium.esPedidoRenovar("no quiero renovar"), false);
  const id = u();
  fijarPremium(id, Date.now() + 2 * D);
  const r = await flujoPremium.procesar(id, "quiero renovar", { premium: activo, generarLink: link });
  assert.equal(r.evento, "link_renovacion");
  assert.equal(r.link.url, "http://localhost/mock/checkout/renov1");
  assert.match(r.lineas.join("\n"), /http:\/\/localhost\/mock\/checkout\/renov1/);
  assert.match(r.lineas.join("\n"), /ARS 8000/);
  assert.doesNotMatch(r.lineas.join("\n"), /Recordatorio de renovación/);
});

test("'renovar suscripción' con Premium vencido y edad 18+ verificada → link; el chat devuelve el checkout", async () => {
  const id = u();
  fijarPremium(id, Date.now() - D);
  verificacionEdad.guardar(id, "1990-01-15", "test");
  const r = await flujoPremium.procesar(id, "renovar suscripción", { premium: { premiumActivo: false }, generarLink: link });
  assert.equal(r.evento, "link_renovacion");
  assert.match(r.lineas.join("\n"), /mock\/checkout\/renov1/);

  const sinEdad = u();
  const s = await flujoPremium.procesar(sinEdad, "quiero renovar", { premium: { premiumActivo: false }, generarLink: link });
  assert.equal(s.evento, "edad_sin_dato");
  assert.equal(s.link, null);
});

function solicitud(userId, ahora) {
  return {
    userId, ahora, memoriaLocal: { recentConversation: [], persistentMemories: [], importantMemories: [] },
    registro: [], perfilRitmo: { zonaHoraria: "America/Argentina/Buenos_Aires", observaciones: [], ultimaInteraccion: ahora - 30 * H },
    disponibilidad: { enPrimerPlano: false, notificacionesHabilitadas: true }, eventos: []
  };
}
const opts = (ahora, generar) => ({
  ahora, llmConfigurado: true, newsConfigurado: false, climaConfigurado: false, companiaConfigurada: false,
  calendario: async () => [], generar
});
// Martes 15:00 hora de Argentina (fuera de descanso)
const TARDE = Date.parse("2026-12-22T15:00:00-03:00");

test("iniciativa: Premium por vencer → iniciativa de recordatorio de renovación; luego cooldown 24 h", async () => {
  const id = u();
  fijarPremium(id, TARDE + 2 * D);
  let pedido = null;
  const r = await evaluarAutonomia(solicitud(id, TARDE), opts(TARDE, async ini => { pedido = ini; return { used: true, respuesta: "Che, tu Premium vence en dos días; si querés renovarlo, avisame." }; }));
  assert.equal(r.decision, "INICIAR");
  assert.equal(r.fuenteElegida, "renovacion_premium");
  assert.match(pedido.contexto.evidencia, /Recordatorio de renovación.*ARS 8000/s);
  assert.equal(Date.parse(registro(id).lastRenewalReminderAt), TARDE);

  const luego = TARDE + 5 * H;
  const r2 = await evaluarAutonomia(solicitud(id, luego), opts(luego, async () => ({ used: true, respuesta: "x" })));
  assert.notEqual(r2.fuenteElegida, "renovacion_premium");
});

test("iniciativa: si el chat ya avisó hace menos de 24 h, la iniciativa no repite; Premium lejos de vencer tampoco", async () => {
  const id = u();
  fijarPremium(id, TARDE + 2 * D);
  premiumManager.obtenerAvisoRenovacion(id, { ahora: TARDE - 2 * H, registrar: true });
  const r = await evaluarAutonomia(solicitud(id, TARDE), opts(TARDE, async () => ({ used: true, respuesta: "x" })));
  assert.notEqual(r.fuenteElegida, "renovacion_premium");

  const lejos = u();
  fijarPremium(lejos, TARDE + 15 * D);
  const r2 = await evaluarAutonomia(solicitud(lejos, TARDE), opts(TARDE, async () => ({ used: true, respuesta: "x" })));
  assert.notEqual(r2.fuenteElegida, "renovacion_premium");
  assert.equal(registro(lejos).lastRenewalReminderAt, undefined);
});

test("iniciativa: si el LLM no genera mensaje, el aviso NO se marca como mostrado", async () => {
  const id = u();
  fijarPremium(id, TARDE + 2 * D);
  const r = await evaluarAutonomia(solicitud(id, TARDE), opts(TARDE, async () => ({ used: false })));
  assert.equal(r.decision, "ESPERAR");
  assert.equal(registro(id).lastRenewalReminderAt, undefined);
});
