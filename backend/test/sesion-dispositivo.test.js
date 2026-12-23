import test from "node:test";
import assert from "node:assert/strict";

process.env.ME2_ALLOW_ANONYMOUS = "true";
const { default: app } = await import("../server.js");

async function conServidor(fn) {
  const server = app.listen(0);
  await new Promise(r => server.once("listening", r));
  try { await fn("http://127.0.0.1:" + server.address().port); } finally { server.close(); }
}

test("sesión por dispositivo: X-ME2-Device-Id identifica al dispositivo en rutas con requireAuth (Premium propio)", async () => {
  await conServidor(async base => {
    const dev = "abcd1234abcd1234abcd1234";
    const ok = await fetch(base + "/api/premium/dev_" + dev, { headers: { "X-ME2-Device-Id": dev } });
    assert.equal(ok.status, 200);
    const otro = await fetch(base + "/api/premium/dev_otrodispositivoxxxx", { headers: { "X-ME2-Device-Id": dev } });
    assert.equal(otro.status, 403, "no puede leer el Premium de otro dispositivo");
    const sin = await fetch(base + "/api/premium/anonimo");
    assert.equal(sin.status, 401);
    const malo = await fetch(base + "/api/premium/dev_x", { headers: { "X-ME2-Device-Id": "../x" } });
    assert.equal(malo.status, 401);
  });
});

test("sesión por dispositivo: /chat acepta el header y Premium/Mercado Pago quedan ligados a ese id", async () => {
  await conServidor(async base => {
    const dev = "ffff0000ffff0000ffff0000";
    const r = await fetch(base + "/chat", { method: "POST", headers: { "Content-Type": "application/json", "X-ME2-Device-Id": dev },
      body: JSON.stringify({ mensaje: "hola", contexto: { memoriaLocal: { source: "android_local_primary", recentConversation: [] } } }) });
    assert.notEqual(r.status, 401);
    const plan = await fetch(base + "/api/mercadopago/plan");
    assert.equal(plan.status, 200);
  });
});

test("sin ME2_ALLOW_ANONYMOUS el header de dispositivo no autentica", async () => {
  process.env.ME2_ALLOW_ANONYMOUS = "false";
  try {
    await conServidor(async base => {
      const dev = "abcd1234abcd1234abcd1234";
      const r = await fetch(base + "/api/premium/dev_" + dev, { headers: { "X-ME2-Device-Id": dev } });
      assert.equal(r.status, 401);
    });
  } finally { process.env.ME2_ALLOW_ANONYMOUS = "true"; }
});
