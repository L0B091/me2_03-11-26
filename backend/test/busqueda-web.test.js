import test from "node:test";
import assert from "node:assert/strict";
import bw, { _limpiarCache } from "../herramientas/busquedaWeb.js";

const resp = (text, status = 200, type = "text/html") => ({ ok: status >= 200 && status < 300, status, text: async () => text, headers: { get: () => type } });
const DDG = '<div class="result"><a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Flistado.mercadolibre.com.ar%2Fbusca%2Dpolo&amp;rut=x">Buscapolo - MercadoLibre</a>' +
  '<a class="result__snippet" href="x">Encontrá Buscapolo en Mercado Libre</a></div>' +
  '<div class="result"><a class="result__a" href="https://articulo.mercadolibre.com.ar/MLA-123">Busca polo digital</a><a class="result__snippet" href="x">Precio</a></div>';

test("detección: pedidos de links/precios/noticias sí; charla común y clima no", () => {
  assert.equal(bw.necesitaBusqueda("dame el link de compra de Mercado Libre para un busca polo"), true);
  assert.equal(bw.necesitaBusqueda("buscá noticias de hoy"), true);
  assert.equal(bw.necesitaBusqueda("cuánto sale un celular samsung"), true);
  assert.equal(bw.necesitaBusqueda("hola, ¿cómo estás?"), false);
  assert.equal(bw.necesitaBusqueda("qué clima hace hoy"), false);
  assert.equal(bw.consultaProducto("dame el link de compra de Mercado Libre para un busca polo"), "busca polo");
  assert.equal(bw.urlListadoML("busca polo"), "https://listado.mercadolibre.com.ar/busca-polo");
});

test("DuckDuckGo: parsea títulos, URLs reales (uddg) y resúmenes; contexto [BÚSQUEDA WEB] con ML listado", async () => {
  _limpiarCache();
  const calls = [];
  const fetchImpl = async (url) => {
    calls.push(String(url));
    if (String(url).includes("api.mercadolibre.com")) return resp('{"message":"forbidden"}', 403, "application/json");
    if (String(url).includes("duckduckgo")) return resp(DDG);
    return resp("<html><body><h1>Buscapolo</h1><script>x()<\/script><p>Busca polo digital desde $10.000</p></body></html>");
  };
  const l = await bw.contextoBusquedaWeb("dame el link de compra de Mercado Libre para un busca polo", { fetchImpl });
  const txt = l.join("\n");
  assert.match(txt, /\[BÚSQUEDA WEB/);
  assert.match(txt, /https:\/\/listado\.mercadolibre\.com\.ar\/busca-polo/);
  assert.match(txt, /Buscapolo - MercadoLibre — https:\/\/listado\.mercadolibre\.com\.ar\/busca-polo/);
  assert.match(txt, /https:\/\/articulo\.mercadolibre\.com\.ar\/MLA-123/);
  assert.match(txt, /Contenido: Buscapolo Busca polo digital desde \$10\.000/);
  assert.match(txt, /Nunca inventes/);
  // cache: segunda llamada no vuelve a la red
  const antes = calls.length;
  await bw.contextoBusquedaWeb("dame el link de compra de Mercado Libre para un busca polo", { fetchImpl });
  assert.equal(calls.length, antes);
});

test("Mercado Libre API disponible: incluye título, precio y permalink", async () => {
  _limpiarCache();
  const fetchImpl = async (url) => {
    if (String(url).includes("api.mercadolibre.com")) return resp(JSON.stringify({ results: [{ title: "Buscapolo digital", price: 15999, currency_id: "ARS", permalink: "https://articulo.mercadolibre.com.ar/MLA-9" }] }), 200, "application/json");
    if (String(url).includes("duckduckgo")) return resp(DDG);
    return resp("<html>ok</html>");
  };
  const txt = (await bw.contextoBusquedaWeb("precio de un busca polo en mercadolibre", { fetchImpl })).join("\n");
  assert.match(txt, /ML 1\. Buscapolo digital — \$15999 ARS — https:\/\/articulo\.mercadolibre\.com\.ar\/MLA-9/);
});

test("DDG bloqueado → fallback Bing", async () => {
  _limpiarCache();
  const bing = '<li class="b_algo"><h2><a href="https://www.ejemplo.com/nota">Nota de ejemplo</a></h2><p>Resumen</p></li>';
  const fetchImpl = async (url) => {
    if (String(url).includes("duckduckgo")) return resp("Unfortunately, bots use DuckDuckGo too", 202);
    if (String(url).includes("bing.com")) return resp(bing);
    return resp("<html>texto</html>");
  };
  const txt = (await bw.contextoBusquedaWeb("buscá noticias sobre tecnología", { fetchImpl })).join("\n");
  assert.match(txt, /Nota de ejemplo — https:\/\/www\.ejemplo\.com\/nota/);
});

test("fallas de red: nunca lanza; ML igual deja el link de listado", async () => {
  _limpiarCache();
  const fetchImpl = async () => { throw new Error("sin red"); };
  const txt = (await bw.contextoBusquedaWeb("link de mercadolibre para zapatillas", { fetchImpl })).join("\n");
  assert.match(txt, /https:\/\/listado\.mercadolibre\.com\.ar\/zapatillas/);
  _limpiarCache();
  assert.deepEqual(await bw.contextoBusquedaWeb("noticias de hoy", { fetchImpl }), []);
});

test("toggle ME2_WEB_SEARCH_ENABLED=false apaga la búsqueda", async () => {
  process.env.ME2_WEB_SEARCH_ENABLED = "false";
  try {
    assert.deepEqual(await bw.contextoBusquedaWeb("link mercadolibre", { fetchImpl: async () => resp("") }), []);
  } finally { delete process.env.ME2_WEB_SEARCH_ENABLED; }
});

import { asegurarLinks as _al } from "../herramientas/busquedaWeb.js";
test("asegurarLinks agrega links reales si el modelo niega la web", () => {
  const lineas = ["Mercado Libre — búsqueda «busca polo»: https://listado.mercadolibre.com.ar/busca-polo"];
  const r = _al("Ahora que lo decís… no puedo acceder directamente a Mercado Libre ni generar enlaces de compra.", lineas);
  if (!r.includes("https://listado.mercadolibre.com.ar/busca-polo") || /no puedo acceder/.test(r)) throw new Error(r);
  const ok = "Mirá: https://listado.mercadolibre.com.ar/busca-polo";
  if (_al(ok, lineas) !== ok) throw new Error("cambió respuesta correcta");
});
