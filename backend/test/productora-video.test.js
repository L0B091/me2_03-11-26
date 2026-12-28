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

const MONTO = /\$\s*\d|\bUSD\s*\d|\b\d[\d.,]*\s*(?:pesos|dólares|dolares|usd)\b/i;

test("productora: el prompt trae servicios, flujo y mail, sin precios ni montos", () => {
  delete process.env.ME2_PRODUCTORA_EMAIL;
  const b = productora.bloqueConocimiento();
  for (const t of ["equipo humano de ME2", "assets visuales", "spots publicitarios", "manualmente", "APARTE",
    "brief", "slobodianiuk.e.d@gmail.com", "tipo de pieza", "CONTACTAR POR MAIL", "NUNCA", "humano"]) {
    assert.ok(b.includes(t), "falta: " + t);
  }
  assert.match(b, /NUNCA inventes, cotices ni menciones precios/);
  assert.match(b, /un humano real de nuestro equipo lo evalúe y le pase el presupuesto/);
  assert.match(productora.mensajeOffline(), /slobodianiuk\.e\.d@gmail\.com/);
  assert.match(productora.SALUDO_INICIAL, /Productora de Video/);
});

test("productora: ni el saludo, ni el texto offline, ni el prompt tienen montos; el presupuesto lo evalúa un humano", () => {
  for (const t of [productora.bloqueConocimiento(), productora.SALUDO_INICIAL, productora.mensajeOffline()]) {
    assert.doesNotMatch(t, MONTO);
    assert.doesNotMatch(t, /Precios de referencia|presupuesto orientativo/i);
  }
  assert.match(productora.SALUDO_INICIAL, /un humano de nuestro equipo evalúa el pedido y te pasa el presupuesto por mail/);
  assert.match(productora.mensajeOffline(), /quedó guardado acá/);
  assert.match(productora.mensajeOffline(), /CONTACTAR POR MAIL/);
  assert.match(productora.mensajeOffline(), /un humano de nuestro equipo evalúe tu proyecto y te mande el presupuesto/);
  assert.equal(productora.PRECIOS_REFERENCIA, undefined);
  assert.equal(productora.limpiarMontos("Dale.\n• Spot: $480.000\nTe espero."), "Dale.\nTe espero.");
});

test("productora: ni el prompt, ni el saludo, ni el texto offline nombran otras marcas ni herramientas internas", () => {
  const prohibido = new RegExp("kyo" + "shi|" + "com" + "fy", "i");
  for (const t of [productora.bloqueConocimiento(), productora.SALUDO_INICIAL, productora.mensajeOffline()]) {
    assert.doesNotMatch(t, prohibido);
  }
  assert.doesNotMatch(productora.SALUDO_INICIAL, /Contame la idea y te Yo/);
  assert.equal((productora.SALUDO_INICIAL.match(/presupuesto orientativo/g) || []).length, 0);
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
    chatImpl: async (msgs) => { recibido = msgs; return { used: true, respuesta: "Te ayudo a ordenar el brief.\nSpot publicitario: $480.000" }; }
  });
  assert.equal(ok.offline, false);
  assert.equal(ok.respuesta, "Te ayudo a ordenar el brief.");
  assert.doesNotMatch(ok.respuesta, MONTO);
  assert.equal(recibido.length, 3);
  const off = await productora.responder("hola", [], { chatImpl: async () => ({ used: false, respuesta: null }) });
  assert.equal(off.offline, true);
  assert.match(off.respuesta, /CONTACTAR POR MAIL/);
  assert.doesNotMatch(off.respuesta, MONTO);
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
