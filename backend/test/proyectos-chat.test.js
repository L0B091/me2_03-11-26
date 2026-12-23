import test from "node:test";
import assert from "node:assert/strict";
import proyectosChat from "../modulos/premium/proyectosChat.js";
import premiumManager from "../modulos/premium/premiumManager.js";
import historialConversacion from "../memoria/historialConversacion.js";
import storage from "../utils/jsonStorage.js";
import { validarCuerpoChat } from "../seguridad/http.js";

let n = 0;
const u = () => "test-proy-" + process.pid + "-" + Date.now() + "-" + (n++);
function fijarPremium(id) {
  const reg = storage.readUserData("premium", id, { userId: id, premiumHasta: null, historial: [] });
  storage.writeUserData("premium", id, { ...reg, userId: id, premiumHasta: new Date(Date.now() + 10 * 86400e3).toISOString() });
}
const chat = async (mensaje, ctx) => (await import("../orquestador/orquestadorChat.js")).default(mensaje, ctx);

test("proyectosChat: sanea el objeto proyecto (repo owner/name, historial, github) y arma hechos", () => {
  assert.equal(proyectosChat.normalizarProyecto(null), null);
  assert.equal(proyectosChat.normalizarProyecto({ id: "a" }), null);
  const p = proyectosChat.normalizarProyecto({
    id: "p1", nombre: "App  Delivery", descripcion: "Pedidos", repo: "no valido", notas: "usar Kotlin",
    historial: [{ role: "user", text: "hola" }, { role: "assistant", text: "buenas" }],
    github: { readme: "# App", commits: ["abc fix"], issues: [{ titulo: "#1 bug" }], archivos: ["app"] }
  });
  assert.equal(p.nombre, "App Delivery");
  assert.equal(p.repo, "");
  assert.deepEqual(p.historial.map(h => h.tipo), ["usuario", "asistente"]);
  const ok = proyectosChat.normalizarProyecto({ id: "p1", nombre: "X", repo: "L0B091/me2" });
  assert.equal(ok.repo, "L0B091/me2");
  const l = proyectosChat.lineasContexto(p, { premiumActivo: true }).join("\n");
  assert.match(l, /PROYECTO ACTIVO/);
  assert.match(l, /usar Kotlin/);
  assert.match(proyectosChat.lineasContexto(p, { premiumActivo: false }).join("\n"), /Premium/);
});

test("/chat acepta contexto.proyecto (whitelist) y descarta proyecto inválido", () => {
  const v = validarCuerpoChat({ mensaje: "hola", contexto: { proyecto: { id: "p1", nombre: "X" }, userId: "otro" } });
  assert.equal(v.contexto.proyecto.id, "p1");
  assert.equal(v.contexto.userId, undefined);
  const bad = validarCuerpoChat({ mensaje: "hola", contexto: { proyecto: ["x"] } });
  assert.equal(bad.contexto.proyecto, undefined);
});

test("chat de proyecto: inyecta nombre/descripcion/repo/notas/GitHub y usa SOLO el historial del proyecto", async () => {
  const id = u();
  fijarPremium(id);
  assert.equal(premiumManager.obtenerEstado(id).premiumActivo, true);
  const r = await chat("¿en qué estábamos?", {
    userId: id,
    memoriaLocal: { source: "android_local_primary", recentConversation: [
      { role: "user", text: "FRASE_SOLO_CHAT_PRINCIPAL" }, { role: "assistant", text: "ok principal" }
    ] },
    proyecto: {
      id: "p1", nombre: "Delivery", descripcion: "App de pedidos", repo: "emanuel/delivery", notas: "usar Room",
      historial: [{ role: "user", text: "FRASE_SOLO_PROYECTO" }, { role: "assistant", text: "dale" }],
      github: { readme: "README_DELIVERY", commits: ["2026-12-20 abc123 agrega login"], issues: ["#3 crash al abrir"] }
    }
  });
  const ctx = r.debug.contexto;
  assert.match(ctx, /PROYECTO ACTIVO/);
  assert.match(ctx, /Delivery/);
  assert.match(ctx, /App de pedidos/);
  assert.match(ctx, /emanuel\/delivery/);
  assert.match(ctx, /usar Room/);
  assert.match(ctx, /README_DELIVERY/);
  assert.match(ctx, /crash al abrir/);
  assert.equal(r.debug.historialEnviado, 2, "solo los 2 mensajes del historial del proyecto");
  assert.doesNotMatch(ctx, /FRASE_SOLO_CHAT_PRINCIPAL/);
  assert.doesNotMatch(JSON.stringify(r.debug.llm || {}), /FRASE_SOLO_CHAT_PRINCIPAL/);
  assert.equal(r.acciones?.bridge, undefined, "el chat de proyecto no usa el puente de la PC");
  const servidor = historialConversacion.obtenerHistorial(id, 50) || [];
  assert.equal(servidor.some(m => /en qué estábamos/.test(String(m.mensaje))), false, "no escribe en el historial principal");
});

test("chat principal (sin proyecto): sigue usando su propio historial y no menciona proyecto", async () => {
  const id = u();
  const r = await chat("hola", {
    userId: id,
    memoriaLocal: { source: "android_local_primary", recentConversation: [{ role: "user", text: "FRASE_SOLO_CHAT_PRINCIPAL" }] }
  });
  assert.doesNotMatch(r.debug.contexto, /PROYECTO ACTIVO/);
  assert.equal(r.debug.historialEnviado, 1);
});

test("chat de proyecto con usuario Free: no usa datos del proyecto (gating Premium)", async () => {
  const id = u();
  const r = await chat("hola", {
    userId: id, memoriaLocal: { source: "android_local_primary", recentConversation: [] },
    proyecto: { id: "p1", nombre: "Secreto", notas: "NOTA_PRIVADA", historial: [] }
  });
  assert.doesNotMatch(r.debug.contexto, /NOTA_PRIVADA/);
});
