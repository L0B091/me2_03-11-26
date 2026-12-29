import test from "node:test";
import assert from "node:assert/strict";
import crypto from "node:crypto";
import login from "../auth/login.js";
import { sincronizarPerfil } from "../auth/googleAuth.js";

process.env.DOLPHIN_BASE_URL = "";
process.env.OPENROUTER_API_KEY = "";
const { default: app } = await import("../server.js");

function usuarioGoogle(nombre) {
  const u = sincronizarPerfil({
    sub: `sub-${crypto.randomBytes(6).toString("hex")}`,
    email: `${nombre}_${crypto.randomBytes(4).toString("hex")}@example.com`,
    email_verified: true,
    name: nombre
  });
  return { id: u.id, token: login.iniciarSesionParaUsuario(u.email).token };
}

async function conServidor(fn) {
  const server = app.listen(0);
  try { return await fn(`http://127.0.0.1:${server.address().port}`); } finally { server.close(); }
}

const pedir = (url, method, path, { body, token, headers = {} } = {}) => fetch(`${url}${path}`, {
  method,
  headers: {
    ...(body !== undefined ? { "Content-Type": "application/json" } : {}),
    ...(token ? { Authorization: `Bearer ${token}` } : {}),
    ...headers
  },
  ...(body !== undefined ? { body: JSON.stringify(body) } : {})
});

test("memorias API: exige sesión (401 sin token o token inválido)", async () => {
  delete process.env.ME2_ALLOW_ANONYMOUS;
  await conServidor(async url => {
    assert.equal((await pedir(url, "GET", "/api/memorias")).status, 401);
    assert.equal((await pedir(url, "GET", "/api/memorias", { token: "vencido" })).status, 401);
    assert.equal((await pedir(url, "POST", "/api/memorias", { body: { categoria: "gustos", valor: "cine" } })).status, 401);
    assert.equal((await pedir(url, "PATCH", "/api/memorias/rec_x", { body: { valor: "x" } })).status, 401);
    assert.equal((await pedir(url, "DELETE", "/api/memorias/rec_x")).status, 401);
  });
});

test("memorias API: CRUD completo sin Premium, con datos válidos", async () => {
  const u = usuarioGoogle("gratis");
  await conServidor(async url => {
    const vacia = await pedir(url, "GET", "/api/memorias", { token: u.token });
    assert.equal(vacia.status, 200);
    assert.deepEqual((await vacia.json()).data, []);

    const alta = await pedir(url, "POST", "/api/memorias", { token: u.token, body: { categoria: "gustos", valor: "  ajedrez ", origen: "yo" } });
    assert.equal(alta.status, 201);
    const creado = (await alta.json()).data;
    assert.equal(creado.categoria, "gustos");
    assert.equal(creado.valor, "ajedrez");
    assert.equal(creado.origen, "yo");
    assert.match(creado.id, /^rec_/);
    assert.ok(Number.isFinite(Date.parse(creado.fecha)));

    const lista = await pedir(url, "GET", "/api/memorias", { token: u.token });
    assert.deepEqual((await lista.json()).data.map(r => r.id), [creado.id]);

    const edicion = await pedir(url, "PATCH", `/api/memorias/${creado.id}`, { token: u.token, body: { valor: "ajedrez y cine" } });
    assert.equal(edicion.status, 200);
    const editado = (await edicion.json()).data;
    assert.equal(editado.id, creado.id);
    assert.equal(editado.valor, "ajedrez y cine");
    assert.equal(editado.fecha, creado.fecha);

    const borrado = await pedir(url, "DELETE", `/api/memorias/${creado.id}`, { token: u.token });
    assert.equal(borrado.status, 200);
    assert.equal((await borrado.json()).ok, true);
    assert.equal((await pedir(url, "DELETE", `/api/memorias/${creado.id}`, { token: u.token })).status, 404);
    assert.deepEqual((await (await pedir(url, "GET", "/api/memorias", { token: u.token })).json()).data, []);
  });
});

test("memorias API: un usuario no ve ni toca lo de otro y el userId del body se ignora", async () => {
  const victima = usuarioGoogle("victima");
  const atacante = usuarioGoogle("atacante");
  await conServidor(async url => {
    const alta = await pedir(url, "POST", "/api/memorias", {
      token: victima.token,
      body: { categoria: "hechos", valor: "mi perro se llama Toby", origen: "yo" }
    });
    assert.equal(alta.status, 201);
    const recuerdo = (await alta.json()).data;

    // El atacante manda el userId de la víctima en el body: se guarda en SU propia memoria.
    const suya = await pedir(url, "POST", "/api/memorias", {
      token: atacante.token,
      body: { userId: victima.id, categoria: "gustos", valor: "tenis" }
    });
    assert.equal(suya.status, 201);
    const listaAtacante = (await (await pedir(url, "GET", `/api/memorias?userId=${victima.id}`, { token: atacante.token })).json()).data;
    assert.deepEqual(listaAtacante.map(r => r.valor), ["tenis"]);

    // No puede editar ni borrar el recuerdo de la víctima.
    assert.equal((await pedir(url, "PATCH", `/api/memorias/${recuerdo.id}`, { token: atacante.token, body: { valor: "hackeado" } })).status, 404);
    assert.equal((await pedir(url, "PATCH", `/api/memorias/${recuerdo.id}`, { token: atacante.token, body: { userId: victima.id, valor: "hackeado" } })).status, 404);
    assert.equal((await pedir(url, "DELETE", `/api/memorias/${recuerdo.id}`, { token: atacante.token })).status, 404);

    const listaVictima = (await (await pedir(url, "GET", "/api/memorias", { token: victima.token })).json()).data;
    assert.equal(listaVictima.length, 1);
    assert.equal(listaVictima[0].id, recuerdo.id);
    assert.equal(listaVictima[0].valor, "mi perro se llama Toby");
  });
});

test("memorias API: valida tipo, largo, categoría, origen y cuerpo inválido", async () => {
  const u = usuarioGoogle("valida");
  await conServidor(async url => {
    const casos = [
      {},
      { categoria: "mascota", valor: "x" },
      { categoria: "gustos" },
      { categoria: "gustos", valor: 42 },
      { categoria: "gustos", valor: "   " },
      { categoria: "gustos", valor: "x".repeat(81) },
      { categoria: "hechos", valor: "x".repeat(241) },
      { categoria: "gustos", valor: "cine", origen: "otro" }
    ];
    for (const body of casos) {
      const r = await pedir(url, "POST", "/api/memorias", { token: u.token, body });
      assert.equal(r.status, 400, JSON.stringify(body));
      assert.equal((await r.json()).ok, false);
    }
    const array = await pedir(url, "POST", "/api/memorias", { token: u.token, body: ["no", "es", "objeto"] });
    assert.equal(array.status, 400);

    const alta = await pedir(url, "POST", "/api/memorias", { token: u.token, body: { categoria: "gustos", valor: "cine" } });
    const recuerdo = (await alta.json()).data;
    const duplicado = await pedir(url, "POST", "/api/memorias", { token: u.token, body: { categoria: "gustos", valor: "CINE" } });
    assert.equal(duplicado.status, 201);
    assert.equal((await duplicado.json()).data.id, recuerdo.id);

    const otro = await pedir(url, "POST", "/api/memorias", { token: u.token, body: { categoria: "gustos", valor: "mate" } });
    const idOtro = (await otro.json()).data.id;
    assert.equal((await pedir(url, "PATCH", `/api/memorias/${recuerdo.id}`, { token: u.token, body: { valor: "mate" } })).status, 409);
    assert.equal((await pedir(url, "PATCH", `/api/memorias/${recuerdo.id}`, { token: u.token, body: { valor: "" } })).status, 400);
    assert.equal((await pedir(url, "PATCH", `/api/memorias/${recuerdo.id}`, { token: u.token, body: { categoria: "otra" } })).status, 400);
    assert.equal((await pedir(url, "PATCH", "/api/memorias/rec_inexistente", { token: u.token, body: { valor: "x" } })).status, 404);
    assert.equal((await pedir(url, "PATCH", `/api/memorias/${idOtro}`, { token: u.token, body: { valor: "cine" } })).status, 409);
  });
});

test("memorias API: acepta X-ME2-Device-Id cuando el modo dispositivo está habilitado (separado por dispositivo)", async () => {
  process.env.ME2_ALLOW_ANONYMOUS = "true";
  const devA = "A".repeat(24);
  const devB = "B".repeat(24);
  const h = id => ({ "X-ME2-Device-Id": id });
  try {
    await conServidor(async url => {
      const alta = await pedir(url, "POST", "/api/memorias", { headers: h(devA), body: { categoria: "gustos", valor: "cine" } });
      assert.equal(alta.status, 201);
      const recuerdo = (await alta.json()).data;
      const listaB = await pedir(url, "GET", "/api/memorias", { headers: h(devB) });
      assert.equal(listaB.status, 200);
      assert.deepEqual((await listaB.json()).data, []);
      assert.equal((await pedir(url, "DELETE", `/api/memorias/${recuerdo.id}`, { headers: h(devB) })).status, 404);
      const listaA = await pedir(url, "GET", "/api/memorias", { headers: h(devA) });
      assert.equal((await listaA.json()).data.length, 1);
    });
  } finally {
    delete process.env.ME2_ALLOW_ANONYMOUS;
  }
});
