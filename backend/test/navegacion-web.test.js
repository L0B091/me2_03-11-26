import test from "node:test";
import assert from "node:assert/strict";
import nav from "../herramientas/navegacionWeb.js";
import { _limpiarCache } from "../herramientas/busquedaWeb.js";

process.env.DOLPHIN_URL = process.env.DOLPHIN_URL || "http://modelo.test/v1";
process.env.DOLPHIN_MODEL = process.env.DOLPHIN_MODEL || "qwen3-coder:30b";

const resp = (text, status = 200, headers = {}) => ({
  ok: status >= 200 && status < 300, status, text: async () => text, json: async () => JSON.parse(text),
  headers: { get: k => headers[k.toLowerCase()] ?? (k.toLowerCase() === "content-type" ? "text/html" : null) }
});
const modelo = (...mensajes) => {
  let i = 0;
  const bodies = [];
  const f = async (_url, opts) => { bodies.push(JSON.parse(opts.body)); return resp(JSON.stringify({ choices: [{ message: mensajes[Math.min(i++, mensajes.length - 1)] }] })); };
  f.bodies = bodies;
  return f;
};
const lookupPublico = async () => [{ address: "8.8.8.8", family: 4 }];
const PAGINA = '<html><head><title>Nota</title></head><body><h1>Título de la nota</h1><p>Contenido importante.</p><a href="/otra">Otra página</a><a href="https://externo.com/x">Externo</a></body></html>';

test("disparadores: pedidos explícitos o URL sí; charla común no", () => {
  for (const m of ["navegá por internet", "entrá a la página de clarín", "abrí el link", "investigá sobre baterías", "averiguá el precio", "buscá en internet recetas", "seguí el link", "mirá https://example.com/a"]) {
    assert.equal(nav.pideNavegacion(m), true, m);
  }
  assert.equal(nav.pideNavegacion("hola, ¿cómo estás?"), false);
});

test("SSRF: bloquea localhost, IPs privadas, esquemas raros y dominios que resuelven a IP privada", async () => {
  for (const u of ["http://localhost:3000/", "http://127.0.0.1/", "http://10.0.0.5/", "http://192.168.1.1/admin", "http://172.16.0.1/", "http://169.254.169.254/", "http://[::1]/", "file:///etc/passwd", "ftp://example.com"]) {
    await assert.rejects(nav.validarUrlPublica(u, { lookup: lookupPublico }), undefined, u);
  }
  await assert.rejects(nav.validarUrlPublica("http://interno.test/", { lookup: async () => [{ address: "192.168.0.10" }] }));
  assert.equal((await nav.validarUrlPublica("https://example.com/a", { lookup: lookupPublico })).hostname, "example.com");
  // redirección hacia IP privada también bloqueada
  const fetchWeb = async () => resp("", 302, { location: "http://127.0.0.1:3000/secreto" });
  await assert.rejects(nav.abrirPagina("https://example.com/", { fetchImpl: fetchWeb, lookup: lookupPublico }));
});

test("tool calling nativo: buscar_web → abrir_url → finalizar; URLs inventadas se quitan", async () => {
  _limpiarCache();
  const ddg = '<a class="result__a" href="https://example.com/nota">Nota</a><a class="result__snippet" href="x">Resumen</a>';
  const fetchWeb = async (url) => String(url).includes("duckduckgo") || String(url).includes("bing") ? resp(ddg) : resp(PAGINA);
  const fetchModelo = modelo(
    { tool_calls: [{ id: "c1", function: { name: "buscar_web", arguments: JSON.stringify({ consulta: "nota" }) } }] },
    { tool_calls: [{ id: "c2", function: { name: "abrir_url", arguments: { url: "https://example.com/nota" } } }] },
    { tool_calls: [{ id: "c3", function: { name: "finalizar", arguments: { respuesta: "Leí la nota: contenido importante. https://example.com/nota y también https://inventado.com/falso" } } }] }
  );
  const r = await nav.navegar("investigá sobre la nota", { fetchWeb, fetchModelo, lookup: lookupPublico });
  assert.equal(r.ok, true);
  assert.equal(r.pasos, 3);
  assert.match(r.respuesta, /https:\/\/example\.com\/nota/);
  assert.doesNotMatch(r.respuesta, /inventado\.com/);
  assert.ok(fetchModelo.bodies[0].tools?.length === 3, "manda tools");
  assert.ok(fetchModelo.bodies[2].messages.some(m => m.role === "tool" && /Contenido importante/.test(m.content) && /https:\/\/example\.com\/otra/.test(m.content)));
});

test("protocolo de texto ACCION: abrir_url → finalizar", async () => {
  const fetchWeb = async () => resp(PAGINA);
  const fetchModelo = modelo(
    { content: "ACCION: abrir_url https://example.com/nota" },
    { content: "ACCION: finalizar La página dice: contenido importante. Fuente: https://example.com/nota" }
  );
  const r = await nav.navegar("abrí la página https://example.com/nota", { fetchWeb, fetchModelo, lookup: lookupPublico });
  assert.equal(r.ok, true);
  assert.match(r.respuesta, /contenido importante/);
  assert.match(r.respuesta, /https:\/\/example\.com\/nota/);
});

test("abrir_url a destino privado devuelve error a la herramienta y el loop sigue", async () => {
  let abiertas = 0;
  const fetchWeb = async () => { abiertas++; return resp(PAGINA); };
  const fetchModelo = modelo(
    { content: "ACCION: abrir_url http://127.0.0.1:3000/health" },
    { content: "ACCION: finalizar No pude abrir esa dirección." }
  );
  const r = await nav.navegar("entrá a http://127.0.0.1:3000/health", { fetchWeb, fetchModelo, lookup: lookupPublico });
  assert.equal(abiertas, 0, "nunca se descarga un destino local");
  assert.equal(r.ok, true);
  assert.ok(fetchModelo.bodies[1].messages.some(m => /bloqueado|local/i.test(String(m.content))));
});

test("si el loop falla (modelo caído) devuelve ok:false para usar la búsqueda normal", async () => {
  const r = await nav.navegar("navegá por internet", { fetchModelo: async () => { throw new Error("caído"); }, lookup: lookupPublico });
  assert.equal(r.ok, false);
  const r2 = await nav.navegar("hola qué tal");
  assert.equal(r2.ok, false);
});
