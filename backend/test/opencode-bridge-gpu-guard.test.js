import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import opencodeBridge from "../herramientas/opencodeBridge.js";
import orquestadorChat from "../orquestador/orquestadorChat.js";
import historialConversacion from "../memoria/historialConversacion.js";

// Guardia de GPU: mientras un trabajo de OpenCode sigue corriendo, ningún mensaje posterior debe caer en Ollama
// (cola en la única GPU -> timeout en Android "Oops, no hay internet."). Y el hilo de la conversación no se pierde.

const LLM_REPLY = "respuesta normal del chat";
const REPLY_BG = "Revisé el repo: hay 3 tests rotos en LoginTest y los arreglé.";

function escuchar(server) {
  return new Promise(r => server.listen(0, "127.0.0.1", () => r("http://127.0.0.1:" + server.address().port)));
}

function crearMockLLM() {
  const estado = { llamadas: 0, cuerpos: [] };
  const server = http.createServer(async (req, res) => {
    const chunks = []; for await (const c of req) chunks.push(c);
    estado.llamadas++;
    estado.cuerpos.push(Buffer.concat(chunks).toString("utf8"));
    res.writeHead(200, { "Content-Type": "application/json" });
    res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content: LLM_REPLY } }] }));
  });
  return { server, estado };
}

function crearMockBridge() {
  const jobs = new Map();
  const posts = [];
  let seq = 1;
  const token = "tok-guard";
  const server = http.createServer(async (req, res) => {
    const json = (code, obj) => { res.writeHead(code, { "Content-Type": "application/json" }); res.end(JSON.stringify(obj)); };
    if (req.headers.authorization !== "Bearer " + token) return json(401, { ok: false, error: "no autorizado" });
    const url = new URL(req.url, "http://127.0.0.1");
    if (url.pathname === "/health") return json(200, { ok: true });
    if (url.pathname === "/repos") return json(200, { ok: true, repos: [{ name: "me2_03-11-26", branch: "main" }], github_not_cloned: [] });
    if (req.method === "POST" && url.pathname === "/jobs") {
      const chunks = []; for await (const c of req) chunks.push(c);
      const body = JSON.parse(Buffer.concat(chunks).toString("utf8"));
      posts.push(body);
      const id = "job_g_" + (seq++);
      const msg = String(body.message || "");
      const job = { job_id: id, status: "running", repo: body.repo || null, reply: "", session_id: null, elapsed_s: 31 };
      jobs.set(id, job);
      if (!msg.includes("LENTO")) {
        setTimeout(() => { job.status = "done"; job.reply = "Rápido OK"; job.session_id = "ses_g"; }, 20);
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
  return { server, token, jobs, posts };
}

async function conEntorno(fn) {
  const llm = crearMockLLM();
  const bridge = crearMockBridge();
  const llmUrl = await escuchar(llm.server);
  const bridgeUrl = await escuchar(bridge.server);
  const keys = ["ME2_BRIDGE_URL", "ME2_BRIDGE_TOKEN", "ME2_BRIDGE_ENABLED", "ME2_BRIDGE_WAIT_MS", "DOLPHIN_URL", "DOLPHIN_MODEL", "DOLPHIN_RETRIES"];
  const prev = Object.fromEntries(keys.map(k => [k, process.env[k]]));
  process.env.ME2_BRIDGE_URL = bridgeUrl;
  process.env.ME2_BRIDGE_TOKEN = bridge.token;
  process.env.ME2_BRIDGE_ENABLED = "true";
  process.env.ME2_BRIDGE_WAIT_MS = "150";
  process.env.DOLPHIN_URL = llmUrl + "/v1";
  process.env.DOLPHIN_MODEL = "mock";
  process.env.DOLPHIN_RETRIES = "1";
  opencodeBridge.limpiarEstadoTests();
  try {
    await fn({ llm, bridge });
  } finally {
    for (const k of keys) { if (prev[k] === undefined) delete process.env[k]; else process.env[k] = prev[k]; }
    opencodeBridge.limpiarEstadoTests();
    await Promise.all([new Promise(r => llm.server.close(r)), new Promise(r => bridge.server.close(r))]);
  }
}

async function lanzarLento(userId, extra = {}) {
  const r = await orquestadorChat("/dev [me2_03-11-26] tarea LENTO", { userId, ...extra });
  assert.equal(r.acciones?.bridge?.estado, "running");
  return r.acciones.bridge.jobId;
}

function terminar(bridge, jobId, status = "done") {
  const job = bridge.jobs.get(jobId);
  job.status = status;
  if (status === "done") job.reply = REPLY_BG; else job.error = "se cortó la compilación";
  job.elapsed_s = 48;
}

function historialServidor(userId) {
  return (historialConversacion.obtenerHistorial(userId, 50) || []).map(m => m.tipo + ": " + m.mensaje);
}

test("repreguntas naturales con trabajo reciente van a estado_job", () => {
  const repos = [{ name: "me2_03-11-26" }];
  for (const frase of ["QUE HICISTE?", "terminaste?", "ya está?", "qué pasó?", "y?", "¿Y?", "cómo va?", "qué encontraste", "novedades?", "pudiste?"]) {
    assert.deepEqual(opencodeBridge.detectarSolicitudCodigo(frase, { repos, tieneJobReciente: true }), { tipo: "estado_job", jobId: null }, frase);
    assert.equal(opencodeBridge.detectarSolicitudCodigo(frase, { repos, tieneJobReciente: false }), null, "sin trabajo reciente: " + frase);
  }
  assert.equal(opencodeBridge.detectarSolicitudCodigo("quiero café y medialunas", { repos, tieneJobReciente: true }), null, "'y' en medio de una frase no es repregunta");
});

test("guardia GPU: con el trabajo corriendo, cualquier mensaje responde al instante sin llamar al modelo ni lanzar otro trabajo", async () => {
  await conEntorno(async ({ llm, bridge }) => {
    const userId = "u_guard_run";
    const jobId = await lanzarLento(userId);
    const postsAntes = bridge.posts.length;
    for (const msg of ["QUE HICISTE?", "hola", "che fijate", "revisá el repo me2_03-11-26 y corré los tests", "/dev [me2_03-11-26] otra cosa"]) {
      const r = await orquestadorChat(msg, { userId });
      assert.equal(r.acciones?.bridge?.estado, "running", msg);
      assert.equal(r.acciones?.bridge?.jobId, jobId, msg);
      assert.match(r.respuesta, /Sigo corriendo el trabajo anterior en tu PC/, msg);
      assert.equal(r.debug.llm.used, false, msg);
    }
    assert.equal(llm.estado.llamadas, 0, "0 llamadas al modelo del chat");
    assert.equal(bridge.posts.length, postsAntes, "no lanza un segundo trabajo de OpenCode");

    // /repos y /estado siguen funcionando directo
    const repos = await orquestadorChat("/repos", { userId });
    assert.equal(repos.acciones?.bridge?.tipo, "listar_repos");
    const estado = await orquestadorChat("/estado", { userId });
    assert.equal(estado.acciones?.bridge?.estado, "running");
    assert.equal(llm.estado.llamadas, 0);
  });
});

test("al terminar, 'QUE HICISTE?' devuelve el resultado directo, limpia el pendiente y la charla normal vuelve al modelo", async () => {
  await conEntorno(async ({ llm, bridge }) => {
    const userId = "u_guard_done";
    const jobId = await lanzarLento(userId);
    await orquestadorChat("QUE HICISTE?", { userId });
    terminar(bridge, jobId);
    const r = await orquestadorChat("QUE HICISTE?", { userId });
    assert.equal(r.acciones?.bridge?.tipo, "estado_job");
    assert.equal(r.acciones?.bridge?.estado, "done");
    assert.equal(r.respuesta, REPLY_BG);
    assert.equal(llm.estado.llamadas, 0);
    assert.ok(historialServidor(userId).includes("asistente: " + REPLY_BG), "el resultado queda en el historial");

    const normal = await orquestadorChat("todo bien?", { userId });
    assert.equal(normal.acciones?.bridge, undefined);
    assert.equal(llm.estado.llamadas, 1);
    assert.equal(normal.respuesta, LLM_REPLY);
  });
});

test("al terminar con un mensaje no relacionado, la charla normal sigue y el modelo recibe el resultado del trabajo", async () => {
  await conEntorno(async ({ llm, bridge }) => {
    const userId = "u_guard_otro";
    const jobId = await lanzarLento(userId);
    terminar(bridge, jobId);
    const r = await orquestadorChat("qué hora es?", { userId });
    assert.equal(r.acciones?.bridge?.tipo, "contexto_job");
    assert.equal(llm.estado.llamadas, 1, "la GPU está libre: la charla normal llama al modelo");
    assert.equal(r.respuesta, LLM_REPLY);
    assert.match(llm.estado.cuerpos[0], /TRABAJO OPENCODE TERMINADO EN SEGUNDO PLANO/);
    assert.match(llm.estado.cuerpos[0], /hay 3 tests rotos en LoginTest/);

    // ya entregado al contexto: el turno siguiente no lo repite
    await orquestadorChat("dale", { userId });
    assert.doesNotMatch(llm.estado.cuerpos[1], /TRABAJO OPENCODE TERMINADO/);
  });
});

test("trabajo terminado con error y mensaje no relacionado: el error llega al contexto del chat", async () => {
  await conEntorno(async ({ llm, bridge }) => {
    const userId = "u_guard_err";
    const jobId = await lanzarLento(userId);
    terminar(bridge, jobId, "error");
    await orquestadorChat("contame un chiste", { userId });
    assert.equal(llm.estado.llamadas, 1);
    assert.match(llm.estado.cuerpos[0], /terminó con error.*se cortó la compilación/);
  });
});

test("OpenCode recibe el historial reciente de la conversación (usuario logueado con historial en el servidor)", async () => {
  await conEntorno(async ({ bridge }) => {
    const userId = "u_guard_hist";
    await orquestadorChat("quiero arreglar la pantalla de login", { userId });
    process.env.ME2_BRIDGE_WAIT_MS = "2000";
    await orquestadorChat("revisá el repo me2_03-11-26", { userId });
    const prompt = bridge.posts.at(-1).message;
    assert.match(prompt, /Contexto reciente de la conversación:/);
    assert.match(prompt, /Usuario: quiero arreglar la pantalla de login/);
    assert.match(prompt, /ME2: respuesta normal del chat/);
    assert.ok(prompt.indexOf("Contexto reciente") < prompt.indexOf("Pedido del usuario:"));
  });
});

test("OpenCode recibe el historial reciente de Android (memoria local primaria)", async () => {
  await conEntorno(async ({ bridge }) => {
    const userId = "u_guard_android";
    process.env.ME2_BRIDGE_WAIT_MS = "2000";
    const memoriaLocal = {
      source: "android_local_primary",
      recentConversation: [
        { role: "user", text: "el botón de Google no anda" },
        { role: "assistant", text: "Lo reviso en tu PC." }
      ]
    };
    const r = await orquestadorChat("Si podía entrar a mi github", { userId, memoriaLocal });
    assert.equal(r.acciones?.bridge?.estado, "done");
    const prompt = bridge.posts.at(-1).message;
    assert.match(prompt, /Usuario: el botón de Google no anda/);
    assert.match(prompt, /ME2: Lo reviso en tu PC\./);
    // espejo en disco del servidor para usuarios Android logueados
    assert.ok(historialServidor(userId).some(l => l.startsWith("asistente: Rápido OK")), "la respuesta directa queda guardada en el servidor");
  });
});

test("resultado terminado sin mostrar llega también a un pedido nuevo de OpenCode", async () => {
  await conEntorno(async ({ bridge }) => {
    const userId = "u_guard_nuevo";
    const jobId = await lanzarLento(userId);
    terminar(bridge, jobId);
    process.env.ME2_BRIDGE_WAIT_MS = "2000";
    await orquestadorChat("/dev [me2_03-11-26] ahora compilá el apk", { userId });
    const prompt = bridge.posts.at(-1).message;
    assert.match(prompt, /Resultado del trabajo anterior de OpenCode/);
    assert.match(prompt, /hay 3 tests rotos en LoginTest/);
  });
});

test("el bloque de historial usa como máximo 6 turnos y recorta cada uno", () => {
  const hist = Array.from({ length: 9 }, (_, i) => ({ tipo: i % 2 ? "asistente" : "usuario", mensaje: "turno" + i + " " + "x".repeat(400) }));
  const p = opencodeBridge.encuadrarPrompt("hola", null, hist);
  assert.doesNotMatch(p, /turno2 /);
  assert.match(p, /turno3 /);
  assert.match(p, /turno8 /);
  assert.doesNotMatch(p, /x{301}/);
});
