import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import opencodeBridge, * as opencodeBridgeModule from "../herramientas/opencodeBridge.js";
import orquestadorChat from "../orquestador/orquestadorChat.js";

// Candados de seguridad y auditoría del puente OpenCode: /auditoria responde directo desde GET /audit
// y los pedidos bloqueados por el bridge (403 blocked:true) se explican sin pasar por el modelo del chat.

const LLM_REPLY = "respuesta normal del chat";
const BLOQUEO = "Frené este pedido por seguridad: implica push forzado a git (git push --force / -f), que puede pisar el historial remoto. No ejecuté nada en tu PC.";

function escuchar(server) {
  return new Promise(r => server.listen(0, "127.0.0.1", () => r("http://127.0.0.1:" + server.address().port)));
}

function crearMockLLM() {
  const estado = { llamadas: 0 };
  const server = http.createServer(async (req, res) => {
    for await (const _ of req) { /* drenar */ }
    estado.llamadas++;
    res.writeHead(200, { "Content-Type": "application/json" });
    res.end(JSON.stringify({ choices: [{ message: { role: "assistant", content: LLM_REPLY } }] }));
  });
  return { server, estado };
}

const ENTRIES = [
  { ts: "2026-12-21T03:10:00Z", event: "blocked", job_id: null, repo: "me2_03-11-26", prompt_preview: "git push --force", status: "blocked", blocked_reason: "git_force_push" },
  { ts: "2026-12-21T03:05:00Z", event: "job_done", job_id: "job_aaa111", repo: "me2_03-11-26", prompt_preview: "./gradlew assembleDebug", status: "done", exit_code: 0, elapsed_s: 42.2 },
  { ts: "2026-12-21T03:04:00Z", event: "job_started", job_id: "job_aaa111", repo: "me2_03-11-26", prompt_preview: "./gradlew assembleDebug", status: "running" }
];

function crearMockBridge({ bloquear = false } = {}) {
  const token = "tok-guardrails";
  const estado = { auditCalls: [], posts: [], jobs: new Map() };
  const server = http.createServer(async (req, res) => {
    const json = (code, obj) => { res.writeHead(code, { "Content-Type": "application/json" }); res.end(JSON.stringify(obj)); };
    if (req.headers.authorization !== "Bearer " + token) return json(401, { ok: false, error: "no autorizado" });
    const url = new URL(req.url, "http://127.0.0.1");
    if (url.pathname === "/health") return json(200, { ok: true });
    if (url.pathname === "/repos") return json(200, { ok: true, repos: [{ name: "me2_03-11-26", branch: "main" }], github_not_cloned: [] });
    if (url.pathname === "/audit") {
      estado.auditCalls.push(url.search);
      return json(200, { ok: true, entries: ENTRIES });
    }
    if (req.method === "POST" && url.pathname === "/jobs") {
      const chunks = []; for await (const c of req) chunks.push(c);
      estado.posts.push(JSON.parse(Buffer.concat(chunks).toString("utf8")));
      if (bloquear) return json(403, { ok: false, blocked: true, rule: "git_force_push", blocked_reason: "push forzado a git", error: BLOQUEO });
      const job = { job_id: "job_ok_1", status: "done", repo: null, reply: "Listo, compilé.", session_id: "s1", elapsed_s: 3 };
      estado.jobs.set(job.job_id, job);
      return json(202, { ok: true, ...job });
    }
    const m = url.pathname.match(/^\/jobs\/(.+)$/);
    if (m) {
      const job = estado.jobs.get(decodeURIComponent(m[1]));
      return job ? json(200, { ok: true, ...job }) : json(404, { ok: false });
    }
    return json(404, { ok: false });
  });
  return { server, token, estado };
}

async function conEntorno(opts, fn) {
  const llm = crearMockLLM();
  const bridge = crearMockBridge(opts);
  const llmUrl = await escuchar(llm.server);
  const bridgeUrl = await escuchar(bridge.server);
  const keys = ["ME2_BRIDGE_URL", "ME2_BRIDGE_TOKEN", "ME2_BRIDGE_ENABLED", "ME2_BRIDGE_WAIT_MS", "DOLPHIN_URL", "DOLPHIN_MODEL", "DOLPHIN_RETRIES"];
  const prev = Object.fromEntries(keys.map(k => [k, process.env[k]]));
  process.env.ME2_BRIDGE_URL = bridgeUrl;
  process.env.ME2_BRIDGE_TOKEN = bridge.token;
  process.env.ME2_BRIDGE_ENABLED = "true";
  process.env.ME2_BRIDGE_WAIT_MS = "2000";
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

test("/auditoria y frases naturales se detectan como auditoría", () => {
  for (const frase of ["/auditoria", "/auditoría", "log de auditoría", "qué comandos corrió", "mostrame la auditoría"]) {
    assert.deepEqual(opencodeBridge.detectarSolicitudCodigo(frase), { tipo: "auditoria" }, frase);
  }
  assert.equal(opencodeBridge.detectarSolicitudCodigo("hola, cómo estás?"), null);
});

test("/auditoria consulta GET /audit?limit=15 y devuelve un resumen directo sin llamar al modelo", async () => {
  await conEntorno({}, async ({ llm, bridge }) => {
    for (const frase of ["/auditoria", "mostrame la auditoría", "qué comandos corrió"]) {
      const r = await orquestadorChat(frase, { userId: "u_audit_" + frase.length });
      assert.equal(r.acciones?.bridge?.tipo, "auditoria", frase);
      assert.equal(r.debug.llm.used, false, frase);
      assert.match(r.respuesta, /Últimas 3 acciones registradas en tu PC/, frase);
      assert.match(r.respuesta, /BLOQUEADO por seguridad · en me2_03-11-26 · \(regla: git_force_push\): git push --force/, frase);
      assert.match(r.respuesta, /terminó bien · job_aaa111 · en me2_03-11-26 · \(código 0, 42s\)/, frase);
      assert.ok(r.respuesta.indexOf("BLOQUEADO") < r.respuesta.indexOf("terminó bien"), "más nuevas primero");
    }
    assert.equal(llm.estado.llamadas, 0, "no llama al modelo del chat");
    assert.equal(bridge.estado.auditCalls.length, 3);
    for (const q of bridge.estado.auditCalls) assert.equal(q, "?limit=15");
    assert.equal(bridge.estado.posts.length, 0, "no lanza trabajos de OpenCode");
  });
});

test("pedido bloqueado por el bridge (blocked: true) se explica directo", async () => {
  await conEntorno({ bloquear: true }, async ({ llm, bridge }) => {
    const r = await orquestadorChat("/dev [me2_03-11-26] hacé git push --force", { userId: "u_blocked" });
    assert.equal(bridge.estado.posts.length, 1);
    assert.equal(r.acciones?.bridge?.estado, "blocked");
    assert.equal(r.respuesta, BLOQUEO);
    assert.equal(llm.estado.llamadas, 0);
  });
});

test("ENCUADRE_OPENCODE incluye autonomía total y candados destructivos", () => {
  const e = opencodeBridgeModule.ENCUADRE_OPENCODE;
  for (const t of ["~/proyectos", "~/ComfyUI", "~/Android", "./gradlew", "adb", "git", "gh", "Blender", "ffmpeg", "Node", "Python", "autonomía total"]) {
    assert.ok(e.includes(t), "falta " + t);
  }
  for (const t of ["NUNCA", "rm -rf", "git push --force", "gh repo delete", "claves SSH", "sudo", "pises main"]) {
    assert.ok(e.includes(t), "falta " + t);
  }
});
