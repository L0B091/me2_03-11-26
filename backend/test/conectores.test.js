import test from "node:test";
import assert from "node:assert/strict";
import conectoresApi, {
  normalizarConectores,
  resumenConectoresActivos,
  probarConector,
  ejecutarAccionExterna,
  deshacerAccionExterna,
  extraerAccionesExternas
} from "../modulos/proyectos/conectores.js";
import { ejecutarEquipoProyecto } from "../modulos/proyectos/equipoAgentes.js";
import { redactar } from "../seguridad/http.js";

const publicLookup = async () => [{ address: "93.184.216.34", family: 4 }];

test("redactar oculta tokens de conectores (Meta EAA, JSON token/pageAccessToken/apiToken)", () => {
  const sample = JSON.stringify({
    hostinger: { token: "hst_secret_1234567890" },
    meta: { pageAccessToken: "EAAZ1234567890abcdef1234567890" },
    cloudflare: { apiToken: "cf_secret_token_987654" }
  });
  const out = redactar(sample);
  assert.doesNotMatch(out, /hst_secret_1234567890/);
  assert.doesNotMatch(out, /EAAZ1234567890/);
  assert.doesNotMatch(out, /cf_secret_token_987654/);
});

test("SSRF: custom API bloquea localhost, 127.0.0.1, IPs privadas y esquemas inválidos", async () => {
  for (const badUrl of ["http://localhost:3000", "http://127.0.0.1:8080", "http://10.0.0.5/api", "http://169.254.169.254/latest/meta-data"]) {
    const r = await probarConector({
      tipo: "custom",
      config: { nombre: "Interna", baseUrl: badUrl, token: "abc12345" },
      fetchImpl: async () => { throw new Error("NO_DEBERIA_LLAMAR_FETCH"); }
    });
    assert.equal(r.ok, false, "debe bloquear " + badUrl);
    assert.match(r.detalle, /bloqueada|seguridad/i);
  }
});

test("probarConector y ejecutarAccionExterna para Hostinger, Meta, X, Cloudflare y API personalizada (stub fetch)", async () => {
  const calls = [];
  const mockFetch = async (url, opts = {}) => {
    calls.push({ url, method: opts.method || "GET", headers: opts.headers || {}, body: opts.body || null });
    if (url.includes("developers.hostinger.com/api/domains")) {
      return { ok: true, status: 200, text: async () => JSON.stringify([{ domain: "miapp.com" }]) };
    }
    if (url.includes("api.cloudflare.com/client/v4/zones")) {
      return { ok: true, status: 200, text: async () => JSON.stringify({ success: true, result: [{ id: "z1", name: "miapp.com", status: "active" }] }) };
    }
    if (url.includes("graph.facebook.com/v21.0/12345/feed")) {
      return { ok: true, status: 200, text: async () => JSON.stringify({ id: "12345_999" }) };
    }
    if (url.includes("graph.facebook.com/v21.0/12345?fields=id,name")) {
      return { ok: true, status: 200, text: async () => JSON.stringify({ id: "12345", name: "ME2 Dev Page" }) };
    }
    if (url.includes("api.x.com/2/users/me")) {
      return { ok: true, status: 200, text: async () => JSON.stringify({ data: { id: "u1", username: "me2dev" } }) };
    }
    if (url.includes("api.x.com/2/tweets")) {
      return { ok: true, status: 201, text: async () => JSON.stringify({ data: { id: "tw-777" } }) };
    }
    if (url.includes("api.custom.dev/v1/items")) {
      return { ok: true, status: 200, text: async () => JSON.stringify({ created: true }) };
    }
    return { ok: false, status: 404, text: async () => "not found" };
  };

  assert.equal((await probarConector({ tipo: "hostinger", config: { token: "h-tok" }, fetchImpl: mockFetch, lookup: publicLookup })).ok, true);
  assert.equal((await probarConector({ tipo: "cloudflare", config: { token: "cf-tok" }, fetchImpl: mockFetch, lookup: publicLookup })).ok, true);
  assert.equal((await probarConector({ tipo: "meta", config: { token: "m-tok", pageId: "12345" }, fetchImpl: mockFetch, lookup: publicLookup })).ok, true);
  assert.equal((await probarConector({ tipo: "x", config: { token: "x-tok" }, fetchImpl: mockFetch, lookup: publicLookup })).ok, true);

  const conectores = {
    hostinger: { token: "h-tok" },
    cloudflare: { token: "cf-tok" },
    meta: { token: "m-tok", pageId: "12345" },
    x: { token: "x-tok" },
    customApis: [{ id: "c1", nombre: "MiAPI", baseUrl: "https://api.custom.dev", headerName: "X-API-Key", headerPrefix: "", token: "k-999" }]
  };

  const resMeta = await ejecutarAccionExterna({
    accion: { tipoAccion: "meta_publicar", payload: { message: "Lanzamos ME2 Proyectos!" } },
    conectores,
    fetchImpl: mockFetch,
    lookup: publicLookup
  });
  assert.equal(resMeta.ok, true);
  assert.match(resMeta.detalle, /12345_999/);

  const resX = await ejecutarAccionExterna({
    accion: { tipoAccion: "x_publicar", payload: { text: "Nuevo equipo de 4 agentes en ME2" } },
    conectores,
    fetchImpl: mockFetch,
    lookup: publicLookup
  });
  assert.equal(resX.ok, true);
  assert.match(resX.detalle, /tw-777/);

  const resApi = await ejecutarAccionExterna({
    accion: { tipoAccion: "api_escribir", apiNombre: "MiAPI", metodo: "POST", ruta: "/v1/items", payload: { name: "demo" } },
    conectores,
    fetchImpl: mockFetch,
    lookup: publicLookup
  });
  assert.equal(resApi.ok, true);
  assert.ok(calls.some(c => c.headers["X-API-Key"] === "k-999"));
});

test("equipoAgentes: Backend lee Hostinger y Publicidad propone post en Meta (accionesExternas + traza, sin publicar solo)", async () => {
  const fetchCalls = [];
  const mockFetch = async (url, opts = {}) => {
    fetchCalls.push({ url, method: opts.method || "GET" });
    if (url.includes("developers.hostinger.com/api/domains")) {
      return { ok: true, status: 200, text: async () => JSON.stringify([{ domain: "kyoshi.com.ar" }]) };
    }
    if (url.includes("graph.facebook.com/v21.0/98765")) {
      return { ok: true, status: 200, text: async () => JSON.stringify({ id: "98765", name: "KYOSHI Producciones" }) };
    }
    return { ok: false, status: 404, text: async () => "" };
  };

  const mockLLM = async (messages) => {
    const sys = messages[0]?.content || "";
    // Nunca deben filtrarse tokens en los prompts al LLM
    assert.doesNotMatch(sys, /SECRET_HOSTINGER_TOK|EAA_SECRET_META_TOK/);
    if (sys.includes("<<<DELEGAR>>>")) {
      assert.match(sys, /Hostinger/);
      assert.match(sys, /Meta/);
      return {
        used: true,
        respuesta: [
          "<<<DELEGAR>>>",
          JSON.stringify({
            pensamiento: "Backend revisa dominios en Hostinger y Publicidad prepara post para Meta.",
            delegaciones: [
              { agente: "backend", tarea: "Listar dominios en Hostinger", leerConectores: [{ tipo: "hostinger", recurso: "dominios" }] },
              { agente: "publicidad", tarea: "Preparar publicación de lanzamiento en Facebook", leerConectores: [{ tipo: "meta" }] }
            ]
          }),
          "<<<FIN_DELEGAR>>>"
        ].join("\n")
      };
    }
    if (sys.includes("AGENTE BACKEND")) {
      return { used: true, respuesta: "Encontré el dominio kyoshi.com.ar activo en Hostinger." };
    }
    if (sys.includes("AGENTE PUBLICIDAD")) {
      return {
        used: true,
        respuesta: [
          "Dejé lista la propuesta de publicación para tu Página de Facebook:",
          "<<<ME2_ACCION_EXTERNA>>>",
          JSON.stringify({
            servicio: "Meta",
            tipoAccion: "meta_publicar",
            resumen: "Publicar lanzamiento en Facebook Page KYOSHI Producciones",
            metodo: "POST",
            payload: { message: "¡Lanzamos kyoshi.com.ar con ME2!" }
          }),
          "<<<FIN_ME2_ACCION_EXTERNA>>>"
        ].join("\n")
      };
    }
    return {
      used: true,
      respuesta: "Backend confirmó kyoshi.com.ar en Hostinger y Publicidad preparó el post de Meta para que lo confirmes.\n<<<REPORTE_PRINCIPAL>>>Hostinger revisado y post de Meta listo para confirmar.<<<FIN_REPORTE_PRINCIPAL>>>"
    };
  };

  const res = await ejecutarEquipoProyecto({
    userId: "test-con-team-" + Date.now(),
    mensaje: "Revisá mis dominios de Hostinger y armá un post en Facebook",
    proyecto: { id: "p-con", nombre: "Kyoshi Web", repo: "", historial: [] },
    conectores: {
      hostinger: { token: "SECRET_HOSTINGER_TOK" },
      meta: { token: "EAA_SECRET_META_TOK", pageId: "98765" }
    },
    llamarLLM: mockLLM,
    fetchImpl: mockFetch,
    lookup: publicLookup
  });

  assert.equal(res.ok, true);
  assert.equal(res.accionesExternas.length, 1);
  assert.equal(res.accionesExternas[0].tipoAccion, "meta_publicar");
  assert.equal(res.accionesExternas[0].payload.message, "¡Lanzamos kyoshi.com.ar con ME2!");
  // Jamás ejecutó POST automáticamente
  assert.equal(fetchCalls.some(c => c.method === "POST"), false);
  // Traza contiene mini-cards de hostinger y redes
  assert.ok(res.traza.some(t => t.tipo === "hostinger"));
  assert.ok(res.traza.some(t => t.tipo === "redes"));
});

test("deshacerAccionExterna elimina posts en Meta y X usando externalId (stub fetch)", async () => {
  const deleted = [];
  const mockFetch = async (url, opts = {}) => {
    deleted.push({ url, method: opts.method });
    return { ok: true, status: 200, text: async () => JSON.stringify({ success: true, data: { deleted: true } }) };
  };
  const conectores = { meta: { token: "EAA_DEL_TOK_1234567890", pageId: "123" }, x: { token: "x-del-tok" } };

  const dMeta = await deshacerAccionExterna({ servicio: "meta", externalId: "12345_999", conectores, fetchImpl: mockFetch, lookup: publicLookup });
  assert.equal(dMeta.ok, true);
  assert.ok(deleted.some(d => d.method === "DELETE" && d.url.includes("graph.facebook.com/v21.0/12345_999")));

  const dX = await deshacerAccionExterna({ servicio: "x", externalId: "tw-777", conectores, fetchImpl: mockFetch, lookup: publicLookup });
  assert.equal(dX.ok, true);
  assert.ok(deleted.some(d => d.method === "DELETE" && d.url.includes("api.x.com/2/tweets/tw-777")));
});
