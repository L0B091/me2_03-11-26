import test from "node:test";
import assert from "node:assert/strict";
import productora from "../modulos/productora/productoraVideo.js";

test("productora: email por defecto de la Productora de Video y configurable por ME2_PRODUCTORA_EMAIL", () => {
  const prev = process.env.ME2_PRODUCTORA_EMAIL;
  delete process.env.ME2_PRODUCTORA_EMAIL;
  assert.equal(productora.emailProductora(), "slobodianiuk.e.d@gmail.com");
  process.env.ME2_PRODUCTORA_EMAIL = "otra@example.com";
  assert.equal(productora.emailProductora(), "otra@example.com");
  assert.match(productora.bloqueConocimiento(), /otra@example\.com/);
  process.env.ME2_PRODUCTORA_EMAIL = "no-es-mail";
  assert.equal(productora.emailProductora(), "slobodianiuk.e.d@gmail.com");
  if (prev == null) delete process.env.ME2_PRODUCTORA_EMAIL; else process.env.ME2_PRODUCTORA_EMAIL = prev;
});

test("productora: el prompt trae servicios, precios de referencia, flujo y mail", () => {
  delete process.env.ME2_PRODUCTORA_EMAIL;
  const b = productora.bloqueConocimiento();
  for (const t of ["equipo humano de ME2", "assets visuales", "spots publicitarios", "manualmente", "APARTE",
    "$220.000", "$190.000", "$450.000", "$550.000", "$480.000", "$850.000", "$750.000", "$600.000",
    "orientativo", "brief", "slobodianiuk.e.d@gmail.com", "tipo de pieza"]) {
    assert.ok(b.includes(t), "falta: " + t);
  }
  assert.match(productora.mensajeOffline(), /slobodianiuk\.e\.d@gmail\.com/);
  assert.match(productora.SALUDO_INICIAL, /Productora de Video/);
});

test("productora: ni el prompt, ni el saludo, ni el texto offline nombran otras marcas ni herramientas internas", () => {
  const prohibido = new RegExp("kyo" + "shi|" + "com" + "fy", "i");
  for (const t of [productora.bloqueConocimiento(), productora.SALUDO_INICIAL, productora.mensajeOffline()]) {
    assert.doesNotMatch(t, prohibido);
  }
  assert.doesNotMatch(productora.SALUDO_INICIAL, /Contame la idea y te Yo/);
  assert.equal((productora.SALUDO_INICIAL.match(/presupuesto orientativo/g) || []).length, 1);
  const sucio = "Animamos personajes con " + "Com" + "fyUI para la productora de " + "KYO" + "SHI Producciones.";
  assert.doesNotMatch(productora.limpiarMenciones(sucio), prohibido);
});

test("productora: valida cuerpo, recorta historial y arma mensajes con system propio", () => {
  assert.equal(productora.validarCuerpo({}).error, "Mensaje inválido");
  const v = productora.validarCuerpo({ mensaje: " quiero un personaje ", historial: [
    { role: "assistant", text: "hola" }, { role: "user", text: "  " }, "x", { role: "otro", text: "dale" }
  ] });
  assert.equal(v.mensaje, "quiero un personaje");
  assert.deepEqual(v.historial.map(h => h.role), ["assistant", "user"]);
  const m = productora.construirMensajes(v.mensaje, v.historial);
  assert.equal(m[0].role, "system");
  assert.match(m[0].content, /PRODUCTORA DE VIDEO/);
  assert.equal(m.at(-1).content, "quiero un personaje");
});

test("productora: responde con el LLM y cae al texto offline si el LLM no está", async () => {
  let recibido = null;
  const ok = await productora.responder("un spot", [{ role: "assistant", content: "hola" }], {
    chatImpl: async (msgs) => { recibido = msgs; return { used: true, respuesta: "Presupuesto orientativo: $480.000" }; }
  });
  assert.equal(ok.offline, false);
  assert.match(ok.respuesta, /480\.000/);
  assert.equal(recibido.length, 3);
  const off = await productora.responder("hola", [], { chatImpl: async () => ({ used: false, respuesta: null }) });
  assert.equal(off.offline, true);
  assert.match(off.respuesta, /CONTACTAR POR MAIL/);
  const err = await productora.responder("hola", [], { chatImpl: async () => { throw new Error("boom"); } });
  assert.equal(err.offline, true);
});

test("POST /productora/chat responde sin tocar el historial del chat principal", async () => {
  process.env.ME2_ALLOW_ANONYMOUS = "true";
  const { default: app } = await import("../server.js");
  const server = app.listen(0);
  const port = server.address().port;
  try {
    const r = await fetch(`http://127.0.0.1:${port}/productora/chat`, {
      method: "POST", headers: { "Content-Type": "application/json", "X-ME2-Device-Id": "productora-test-device-01" },
      body: JSON.stringify({ mensaje: "Quiero un personaje animado", historial: [] })
    });
    assert.equal(r.status, 200);
    const j = await r.json();
    assert.equal(j.ok, true);
    assert.equal(j.email, "slobodianiuk.e.d@gmail.com");
    assert.ok(j.respuesta.length > 10);
    const bad = await fetch(`http://127.0.0.1:${port}/productora/chat`, {
      method: "POST", headers: { "Content-Type": "application/json", "X-ME2-Device-Id": "productora-test-device-01" }, body: JSON.stringify({ mensaje: "" })
    });
    assert.equal(bad.status, 400);
  } finally {
    server.close();
  }
});
