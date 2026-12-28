import test from "node:test";
import assert from "node:assert/strict";
import estadoTurno from "../orquestador/estadoTurno.js";

process.env.ME2_ALLOW_ANONYMOUS = "true";
const { default: app } = await import("../server.js");

async function conServidor(fn) {
  const server = app.listen(0);
  await new Promise(r => server.once("listening", r));
  try { await fn("http://127.0.0.1:" + server.address().port); } finally { server.close(); }
}

test("estadoTurno: etapas en vivo, fin del turno, aislamiento por usuario y TTL", () => {
  estadoTurno._reset();
  const e = estadoTurno.iniciarTurno("u1", "req-1");
  assert.deepEqual(estadoTurno.consultarEstado("u1", "req-1"), { active: true, label: "Pensando…", stage: "pensando", updatedAt: e.updatedAt });
  estadoTurno.correrConTurno(e, () => {
    assert.equal(estadoTurno.marcarEtapa("memoria"), true);
    assert.equal(estadoTurno.consultarEstado("u1", "req-1").label, "Revisando memoria…");
    estadoTurno.marcarEtapa("web");
    assert.equal(estadoTurno.consultarEstado("u1", "req-1").label, "Buscando en internet…");
    estadoTurno.marcarEtapa("datos");
    assert.equal(estadoTurno.consultarEstado("u1", "req-1").label, "Consultando datos…");
    estadoTurno.marcarEtapa("imagen");
    assert.equal(estadoTurno.consultarEstado("u1", "req-1").label, "Generando imagen…");
    estadoTurno.marcarEtapa("video");
    assert.equal(estadoTurno.consultarEstado("u1", "req-1").label, "Generando video…");
    estadoTurno.marcarEtapa("escribiendo");
    assert.equal(estadoTurno.consultarEstado("u1", "req-1").label, "Escribiendo respuesta…");
    assert.equal(estadoTurno.marcarEtapa("inexistente"), false);
  });
  // Fuera de un turno no hay efecto; otro usuario no ve el turno.
  assert.equal(estadoTurno.marcarEtapa("web"), false);
  assert.equal(estadoTurno.consultarEstado("u2", "req-1").active, false);
  // Sin requestId: último turno del usuario.
  assert.equal(estadoTurno.consultarEstado("u1", null).stage, "escribiendo");
  estadoTurno.terminarTurno(e);
  const fin = estadoTurno.consultarEstado("u1", "req-1");
  assert.equal(fin.active, false);
  assert.equal(fin.label, "Escribiendo respuesta…");
  // TTL: vencido → inactivo y limpiado.
  const e2 = estadoTurno.iniciarTurno("u1", "req-2", 1000);
  assert.equal(estadoTurno.consultarEstado("u1", "req-2", 1000 + estadoTurno.TTL_MS - 1).active, true);
  assert.equal(estadoTurno.consultarEstado("u1", "req-2", 1000 + estadoTurno.TTL_MS + 1).active, false);
  assert.equal(e2.active, true);
  // requestId inválido se ignora (no rompe).
  assert.equal(estadoTurno.normalizarRequestId("../x"), null);
  assert.equal(estadoTurno.normalizarRequestId("a".repeat(81)), null);
  assert.equal(estadoTurno.normalizarRequestId(" 550e8400-e29b-41d4-a716-446655440000 "), "550e8400-e29b-41d4-a716-446655440000");
});

test("estadoTurno: turnos concurrentes no se mezclan (AsyncLocalStorage)", async () => {
  estadoTurno._reset();
  const a = estadoTurno.iniciarTurno("u1", "A");
  const b = estadoTurno.iniciarTurno("u1", "B");
  await Promise.all([
    estadoTurno.correrConTurno(a, async () => { await new Promise(r => setTimeout(r, 20)); estadoTurno.marcarEtapa("imagen"); }),
    estadoTurno.correrConTurno(b, async () => { await new Promise(r => setTimeout(r, 5)); estadoTurno.marcarEtapa("web"); })
  ]);
  assert.equal(estadoTurno.consultarEstado("u1", "A").stage, "imagen");
  assert.equal(estadoTurno.consultarEstado("u1", "B").stage, "web");
  // Terminar A no afecta a B (el último del usuario es B).
  estadoTurno.terminarTurno(a);
  assert.equal(estadoTurno.consultarEstado("u1", "B").active, true);
});

test("GET /chat/status: misma auth que /chat, estado en vivo durante /chat y fin al terminar", async () => {
  await conServidor(async base => {
    const dev = "5151aaaa5151aaaa5151aaaa";
    const h = { "X-ME2-Device-Id": dev };
    // Misma regla que /chat: sin identidad, 401 salvo modo anónimo de desarrollo (igual que POST /chat).
    const sin = await fetch(base + "/chat/status");
    const sinChat = await fetch(base + "/chat", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ mensaje: "hola" }) });
    assert.equal(sin.status, sinChat.status === 401 ? 401 : 200, "misma auth que /chat");

    const vacio = await fetch(base + "/chat/status?requestId=no-existe-123", { headers: h });
    assert.equal(vacio.status, 200);
    const vj = await vacio.json();
    assert.equal(vj.active, false);
    assert.equal(typeof vj.label, "string");
    assert.equal(typeof vj.stage, "string");
    assert.equal(typeof vj.updatedAt, "number");

    const rid = "test-" + Date.now();
    const chat = fetch(base + "/chat", {
      method: "POST",
      headers: { ...h, "Content-Type": "application/json", "X-Request-Id": rid },
      body: JSON.stringify({ mensaje: "hola, ¿cómo estás?" })
    });
    let visto = null;
    for (let i = 0; i < 200; i++) {
      const s = await (await fetch(base + "/chat/status?requestId=" + rid, { headers: h })).json();
      if (s.updatedAt) { visto = s; if (s.active) break; }
      await new Promise(r => setTimeout(r, 5));
    }
    const resp = await chat;
    assert.ok([200, 503].includes(resp.status), "status " + resp.status);
    assert.ok(visto, "el turno quedó registrado con su requestId");
    // Otro dispositivo no puede ver ese turno aunque conozca el requestId.
    const otro = await (await fetch(base + "/chat/status?requestId=" + rid, { headers: { "X-ME2-Device-Id": "6262bbbb6262bbbb6262bbbb" } })).json();
    assert.equal(otro.active, false);
    assert.equal(otro.updatedAt, 0);
    const fin = await (await fetch(base + "/chat/status?requestId=" + rid, { headers: h })).json();
    assert.equal(fin.active, false, "terminado al responder /chat");
    const ultimo = await (await fetch(base + "/chat/status", { headers: h })).json();
    assert.equal(ultimo.active, false);
  });
});

test("POST /chat con requestId inválido o en el body sigue funcionando igual", async () => {
  await conServidor(async base => {
    const h = { "X-ME2-Device-Id": "5151aaaa5151aaaa5151aaaa", "Content-Type": "application/json", "X-Request-Id": "mal id!" };
    const r = await fetch(base + "/chat", { method: "POST", headers: h, body: JSON.stringify({ mensaje: "hola", requestId: "body-req-1" }) });
    assert.ok([200, 503].includes(r.status), "status " + r.status);
    const s = await (await fetch(base + "/chat/status?requestId=body-req-1", { headers: h })).json();
    assert.ok(s.updatedAt > 0, "requestId del body registrado");
    assert.equal(s.active, false);
  });
});

test("reaccionUsuario: solo emojis de la allowlist, null si no corresponde", () => {
  assert.deepEqual([...estadoTurno.REACCIONES_USUARIO], ["❤️", "👍", "😂", "😮", "🔥", "😢"]);
  assert.equal(estadoTurno.reaccionUsuarioPermitida("😂"), "😂");
  assert.equal(estadoTurno.reaccionUsuarioPermitida("❤"), "❤️");
  assert.equal(estadoTurno.reaccionUsuarioPermitida("🙏"), null);
  assert.equal(estadoTurno.reaccionUsuarioPermitida(null), null);
  assert.equal(estadoTurno.reaccionUsuarioPermitida(""), null);
});

test("/chat incluye reaccionUsuario (null o emoji permitido)", async () => {
  await conServidor(async base => {
    const r = await fetch(base + "/chat", { method: "POST", headers: { "X-ME2-Device-Id": "5151aaaa5151aaaa5151aaaa", "Content-Type": "application/json" }, body: JSON.stringify({ mensaje: "gracias, sos genial!" }) });
    if (r.status === 200) {
      const j = await r.json();
      assert.ok("reaccionUsuario" in j);
      assert.ok(j.reaccionUsuario === null || estadoTurno.REACCIONES_USUARIO.includes(j.reaccionUsuario));
    } else assert.equal(r.status, 503);
  });
});
