import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import opencodeBridge from "../herramientas/opencodeBridge.js";
import orquestadorChat from "../orquestador/orquestadorChat.js";
import historialConversacion from "../memoria/historialConversacion.js";

// Cuando OpenCode/el puente resolvió el turno, su respuesta va directo al usuario:
// el modelo del chat NO se vuelve a llamar (antes reescribía y negaba el acceso a GitHub/PC).

const DENIAL = "No, no tengo acceso a tu cuenta de GitHub.";
const REPLY_GITHUB = "# Acceso a la cuenta de GitHub\n\nSí, tengo acceso a tu cuenta de GitHub como **L0B091** (GitHub CLI gh autenticado).";

function escuchar(server) {
  return new Promise(r => server.listen(0, "127.0.0.1", () => r("http://127.0.0.1:" + server.address().port)));
}

function crearMockLLM() {
  const estado = { llamadas: 0 };
  const server = http.createServer(async (req, res) => {
    for await (const _ of req) { /* drenar */ }
    estado.llamadas++;
    res.writeHead(200, { "Content-Type": "application/json" });
    res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content: DENIAL } }] }));
  });
  return { server, estado };
}

function crearMockBridge({ modo = "normal" } = {}) {
  const jobs = new Map();
  let seq = 1;
  const token = "tok-passthrough";
  const server = http.createServer(async (req, res) => {
    const json = (code, obj) => { res.writeHead(code, { "Content-Type": "application/json" }); res.end(JSON.stringify(obj)); };
    if (req.headers.authorization !== "Bearer " + token) return json(401, { ok: false, error: "no autorizado" });
    const url = new URL(req.url, "http://127.0.0.1");
    if (url.pathname === "/health") return json(200, { ok: true });
    if (url.pathname === "/repos") {
      if (modo === "repos_error") return json(500, { ok: false, error: "repos caídos" });
      return json(200, { ok: true, repos: [{ name: "me2_03-11-26", branch: "main" }], github_not_cloned: [] });
    }
    if (req.method === "POST" && url.pathname === "/jobs") {
      const chunks = []; for await (const c of req) chunks.push(c);
      const body = JSON.parse(Buffer.concat(chunks).toString("utf8"));
      const id = "job_pt_" + (seq++);
      const msg = String(body.message || "");
      const job = { job_id: id, status: "running", repo: body.repo || null, reply: "", session_id: null, elapsed_s: 0.1 };
      jobs.set(id, job);
      if (!msg.includes("LENTO")) {
        setTimeout(() => {
          if (msg.includes("FALLA")) { job.status = "error"; job.error = "explotó el build"; }
          else { job.status = "done"; job.reply = REPLY_GITHUB; job.session_id = "ses_pt"; }
        }, 30);
      }
      return json(202, { ok: true, ...job });
    }
    if (req.method === "GET" && url.pathname === "/jobs") return json(200, { ok: true, jobs: [...jobs.values()].reverse() });
    const m = url.pathname.match(/^\/jobs\/(.+)$/);
    if (m) {
      const job = jobs.get(decodeURIComponent(m[1]));
      return job ? json(200, { ok: true, ...job }) : json(404, { ok: false, error: "no existe" });
    }
    return json(404, { ok: false });
  });
  return { server, token };
}

async function conEntorno({ modo = "normal", waitMs = "2000" } = {}, fn) {
  const llm = crearMockLLM();
  const bridge = crearMockBridge({ modo });
  const llmUrl = await escuchar(llm.server);
  const bridgeUrl = await escuchar(bridge.server);
  const keys = ["ME2_BRIDGE_URL", "ME2_BRIDGE_TOKEN", "ME2_BRIDGE_ENABLED", "ME2_BRIDGE_WAIT_MS", "DOLPHIN_URL", "DOLPHIN_MODEL", "DOLPHIN_RETRIES"];
  const prev = Object.fromEntries(keys.map(k => [k, process.env[k]]));
  process.env.ME2_BRIDGE_URL = bridgeUrl;
  process.env.ME2_BRIDGE_TOKEN = bridge.token;
  process.env.ME2_BRIDGE_ENABLED = "true";
  process.env.ME2_BRIDGE_WAIT_MS = waitMs;
  process.env.DOLPHIN_URL = llmUrl + "/v1";
  process.env.DOLPHIN_MODEL = "mock";
  process.env.DOLPHIN_RETRIES = "1";
  opencodeBridge.limpiarEstadoTests();
  try {
    await fn({ llm });
  } finally {
    for (const k of keys) { if (prev[k] === undefined) delete process.env[k]; else process.env[k] = prev[k]; }
    opencodeBridge.limpiarEstadoTests();
    await Promise.all([new Promise(r => llm.server.close(r)), new Promise(r => bridge.server.close(r))]);
  }
}

function ultimoAsistente(userId) {
  const h = historialConversacion.obtenerHistorial(userId, 50) || [];
  return [...h].reverse().find(m => m?.tipo === "asistente")?.mensaje ?? null;
}

test("done: la respuesta de OpenCode sobre GitHub pasa directo, sin segunda llamada al modelo, y queda en el historial", async () => {
  await conEntorno({}, async ({ llm }) => {
    const userId = "u_pt_done";
    const r = await orquestadorChat("Si podía entrar a mi github", { userId });
    assert.equal(r.acciones?.bridge?.estado, "done");
    assert.equal(llm.estado.llamadas, 0, "no debe llamar a dolphinClient.chat");
    assert.match(r.respuesta, /Sí, tengo acceso a tu cuenta de GitHub como L0B091/);
    assert.doesNotMatch(r.respuesta, /No, no tengo acceso/);
    assert.doesNotMatch(r.respuesta, /^#|\*\*/m, "textoPlano limpia el markdown");
    assert.equal(r.debug.llm.used, false);
    assert.equal(r.debug.llm.reason, "opencode_bridge_done");
    assert.equal(r.debug.llm.bridgeJobId, r.acciones.bridge.jobId);
    assert.equal(ultimoAsistente(userId), r.respuesta, "la respuesta se guarda en el historial");
  });
});

test("listar_repos: la lista del puente pasa directo sin llamar al modelo", async () => {
  await conEntorno({}, async ({ llm }) => {
    const userId = "u_pt_repos";
    const r = await orquestadorChat("¿qué repos tengo en github?", { userId });
    assert.equal(r.acciones?.bridge?.tipo, "listar_repos");
    assert.equal(r.acciones?.bridge?.estado, "done");
    assert.equal(llm.estado.llamadas, 0);
    assert.match(r.respuesta, /Repos en ~\/proyectos: me2_03-11-26 \(main\)/);
    assert.equal(r.debug.llm.reason, "opencode_bridge_done");
    assert.equal(ultimoAsistente(userId), r.respuesta);
  });
});

test("listar_repos con error: el aviso de error pasa directo sin llamar al modelo", async () => {
  await conEntorno({ modo: "repos_error" }, async ({ llm }) => {
    const r = await orquestadorChat("/repos", { userId: "u_pt_repos_err" });
    assert.equal(r.acciones?.bridge?.estado, "error");
    assert.equal(llm.estado.llamadas, 0);
    assert.match(r.respuesta, /No pude consultar los repos/);
    assert.equal(r.debug.llm.reason, "opencode_bridge_error");
  });
});

test("running: el estado del trabajo en segundo plano pasa directo sin llamar al modelo", async () => {
  await conEntorno({ waitMs: "150" }, async ({ llm }) => {
    const r = await orquestadorChat("/dev [me2_03-11-26] tarea LENTO", { userId: "u_pt_run" });
    assert.equal(r.acciones?.bridge?.estado, "running");
    assert.equal(llm.estado.llamadas, 0);
    assert.match(r.respuesta, /segundo plano/i);
    assert.equal(r.debug.llm.reason, "opencode_bridge_running");
    assert.equal(r.debug.llm.bridgeJobId, r.acciones.bridge.jobId);
  });
});

test("estado_job: done y empty pasan directo sin llamar al modelo", async () => {
  await conEntorno({}, async ({ llm }) => {
    const vacio = await orquestadorChat("/estado", { userId: "u_pt_estado_vacio" });
    assert.equal(vacio.acciones?.bridge?.tipo, "estado_job");
    assert.equal(vacio.acciones?.bridge?.estado, "empty");
    assert.match(vacio.respuesta, /No hay ningún trabajo reciente/);
    assert.equal(vacio.debug.llm.reason, "opencode_bridge_empty");

    const userId = "u_pt_estado";
    const lanzado = await orquestadorChat("/dev [me2_03-11-26] revisá github", { userId });
    assert.equal(lanzado.acciones?.bridge?.estado, "done");
    const estado = await orquestadorChat("/estado", { userId });
    assert.equal(estado.acciones?.bridge?.tipo, "estado_job");
    assert.equal(estado.acciones?.bridge?.estado, "done");
    assert.match(estado.respuesta, /Sí, tengo acceso a tu cuenta de GitHub/);
    assert.equal(estado.debug.llm.reason, "opencode_bridge_done");
    assert.equal(llm.estado.llamadas, 0);
    assert.equal(ultimoAsistente(userId), estado.respuesta);
  });
});

test("error: el error de OpenCode pasa directo sin llamar al modelo", async () => {
  await conEntorno({}, async ({ llm }) => {
    const r = await orquestadorChat("/dev [me2_03-11-26] FALLA", { userId: "u_pt_err" });
    assert.equal(r.acciones?.bridge?.estado, "error");
    assert.equal(llm.estado.llamadas, 0);
    assert.match(r.respuesta, /terminó con error.*explotó el build/);
    assert.equal(r.debug.llm.reason, "opencode_bridge_error");
  });
});

test("sin turno del puente, la charla normal sigue llamando al modelo del chat", async () => {
  await conEntorno({}, async ({ llm }) => {
    const r = await orquestadorChat("hola, ¿cómo andás?", { userId: "u_pt_normal" });
    assert.equal(r.acciones?.bridge, undefined);
    assert.equal(llm.estado.llamadas, 1);
    assert.equal(r.respuesta, DENIAL);
  });
});

test("el encuadre de OpenCode pide responder como ME2 en texto plano rioplatense", async () => {
  const { ENCUADRE_OPENCODE } = await import("../herramientas/opencodeBridge.js");
  assert.match(ENCUADRE_OPENCODE, /como ME2/);
  assert.match(ENCUADRE_OPENCODE, /texto plano/);
  assert.match(ENCUADRE_OPENCODE, /sin títulos Markdown/);
});
