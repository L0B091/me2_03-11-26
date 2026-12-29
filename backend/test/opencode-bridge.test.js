import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import opencodeBridge from "../herramientas/opencodeBridge.js";
import orquestadorChat from "../orquestador/orquestadorChat.js";

function crearMockBridge() {
  const jobs = new Map();
  let seq = 1;
  const token = "test-bridge-token-123";

  const server = http.createServer(async (req, res) => {
    const auth = req.headers.authorization || "";
    if (auth !== "Bearer " + token) {
      res.writeHead(401, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ ok: false, error: "no autorizado" }));
      return;
    }
    const url = new URL(req.url, "http://127.0.0.1");
    if (req.method === "GET" && url.pathname === "/health") {
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ ok: true, host: "mock-pc", model: "ollama/qwen3-coder:30b" }));
      return;
    }
    if (req.method === "GET" && url.pathname === "/repos") {
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ ok: true, repos: [{ name: "me2_03-11-26", branch: "main" }], github_not_cloned: ["otro-repo"] }));
      return;
    }
    if (req.method === "POST" && url.pathname === "/jobs") {
      const chunks = [];
      for await (const c of req) chunks.push(c);
      const body = JSON.parse(Buffer.concat(chunks).toString("utf8"));
      const jobId = "job_mock_" + (seq++);
      const lento = String(body.message || "").includes("LENTO");
      const job = {
        job_id: jobId,
        status: "running",
        repo: body.repo || null,
        reply: "",
        session_id: body.session_id || null,
        exit_code: null,
        elapsed_s: 0.05
      };
      jobs.set(jobId, job);
      setTimeout(() => {
        job.status = "done";
        job.reply = "OK desde mock: " + body.message;
        job.session_id = "ses_123";
        job.exit_code = 0;
        job.elapsed_s = lento ? 0.35 : 0.05;
      }, lento ? 260 : 40);
      res.writeHead(202, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ ok: true, ...job }));
      return;
    }
    if (req.method === "GET" && url.pathname === "/jobs") {
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ ok: true, jobs: [...jobs.values()].reverse() }));
      return;
    }
    if (req.method === "GET" && url.pathname.startsWith("/jobs/")) {
      const id = url.pathname.slice("/jobs/".length);
      const job = jobs.get(id);
      if (!job) {
        res.writeHead(404, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ ok: false, error: "no encontrado" }));
        return;
      }
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ ok: true, ...job }));
      return;
    }
    res.writeHead(404, { "Content-Type": "application/json" });
    res.end(JSON.stringify({ ok: false, error: "not found" }));
  });

  return { server, token };
}

test("detectarSolicitudCodigo distingue charla normal de pedidos de código/repos", () => {
  const repos = [{ name: "me2_03-11-26", branch: "main" }];
  assert.equal(opencodeBridge.detectarSolicitudCodigo("hola, cómo andás?", { repos }), null);
  assert.equal(opencodeBridge.detectarSolicitudCodigo("hoy estoy cansado del trabajo", { repos }), null);
  assert.equal(opencodeBridge.detectarSolicitudCodigo("¿cómo va el trabajo?", { repos, tieneJobReciente: false }), null);
  assert.deepEqual(opencodeBridge.detectarSolicitudCodigo("¿cómo va el trabajo?", { repos, tieneJobReciente: true }), { tipo: "estado_job", jobId: null });
  assert.deepEqual(opencodeBridge.detectarSolicitudCodigo("/repos", { repos }), { tipo: "listar_repos" });
  assert.deepEqual(opencodeBridge.detectarSolicitudCodigo("/dev [me2_03-11-26] corré los tests", { repos }), {
    tipo: "ejecutar",
    repo: "me2_03-11-26",
    prompt: "corré los tests"
  });
  const nat = opencodeBridge.detectarSolicitudCodigo("revisá el repo me2_03-11-26 y corré los tests", { repos });
  assert.equal(nat?.tipo, "ejecutar");
  assert.equal(nat?.repo, "me2_03-11-26");
});

test("opencodeBridge ejecuta jobs rápidos, jobs en segundo plano y consulta /estado contra mock HTTP", async () => {
  const { server, token } = crearMockBridge();
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address();

  const prev = {
    URL: process.env.ME2_BRIDGE_URL,
    TOK: process.env.ME2_BRIDGE_TOKEN,
    EN: process.env.ME2_BRIDGE_ENABLED,
    WAIT: process.env.ME2_BRIDGE_WAIT_MS
  };

  try {
    process.env.ME2_BRIDGE_URL = "http://127.0.0.1:" + port;
    process.env.ME2_BRIDGE_TOKEN = token;
    process.env.ME2_BRIDGE_ENABLED = "true";
    process.env.ME2_BRIDGE_WAIT_MS = "100";
    opencodeBridge.limpiarEstadoTests();

    const health = await opencodeBridge.verificarSalud(2000);
    assert.equal(health.ok, true);
    assert.equal(health.status, "ok");

    const reposRes = await opencodeBridge.procesarTurno("/repos", { userId: "u_test" });
    assert.equal(reposRes.estado, "done");
    assert.match(reposRes.textoDirecto, /me2_03-11-26/);

    const fastRes = await opencodeBridge.procesarTurno("/dev [me2_03-11-26] git status", { userId: "u_test", waitMs: 500, pollMs: 25 });
    assert.equal(fastRes.estado, "done");
    assert.equal(fastRes.sessionId, "ses_123");
    assert.match(fastRes.reply, /git status/);

    const slowRes = await opencodeBridge.procesarTurno("/dev [me2_03-11-26] tarea LENTO", { userId: "u_test", waitMs: 90, pollMs: 25 });
    assert.equal(slowRes.estado, "running");
    assert.ok(slowRes.jobId);

    await new Promise(r => setTimeout(r, 250));
    const statusRes = await opencodeBridge.procesarTurno("¿cómo va el trabajo?", { userId: "u_test" });
    assert.equal(statusRes.estado, "done");
    assert.match(statusRes.reply, /tarea LENTO/);

    // Integración con orquestadorChat (sin Ollama levantado: cae al textoDirecto del bridge)
    const chatRes = await orquestadorChat("/dev [me2_03-11-26] tarea LENTO", { userId: "anonimo" });
    assert.equal(chatRes.acciones?.bridge?.estado, "running");
    assert.match(chatRes.respuesta || "", /segundo plano/i);
  } finally {
    opencodeBridge.limpiarEstadoTests();
    if (prev.URL === undefined) delete process.env.ME2_BRIDGE_URL; else process.env.ME2_BRIDGE_URL = prev.URL;
    if (prev.TOK === undefined) delete process.env.ME2_BRIDGE_TOKEN; else process.env.ME2_BRIDGE_TOKEN = prev.TOK;
    if (prev.EN === undefined) delete process.env.ME2_BRIDGE_ENABLED; else process.env.ME2_BRIDGE_ENABLED = prev.EN;
    if (prev.WAIT === undefined) delete process.env.ME2_BRIDGE_WAIT_MS; else process.env.ME2_BRIDGE_WAIT_MS = prev.WAIT;
    await new Promise(resolve => server.close(resolve));
  }
});

test("pedir que hable/explique un archivo o el repo abre el puente; la charla común no", () => {
  const repos = [{ name: "me2_03-11-26" }];
  for (const f of ["Hablame sobre el archivo de iniciativa conversacional", "explicame backend/server.js", "contame del repositorio", "resumime el código", "leé el archivo de alarmas"]) {
    assert.equal(opencodeBridge.detectarSolicitudCodigo(f, { repos })?.tipo, "ejecutar", f);
  }
  for (const f of ["hablame de vos", "contame algo lindo", "explicame por qué llueve"]) {
    assert.equal(opencodeBridge.detectarSolicitudCodigo(f, { repos }), null, f);
  }
});
