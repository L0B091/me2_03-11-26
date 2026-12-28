import test from "node:test";
import assert from "node:assert/strict";
import { validarRama, leerArchivoGitHub, commitArchivoGitHub, ejecutarEquipoProyecto } from "../modulos/proyectos/equipoAgentes.js";
import { normalizarProyecto, lineasContexto } from "../modulos/premium/proyectosChat.js";
import { listarWorkflowsYRuns, dispararBuild } from "../modulos/proyectos/githubActions.js";

test("validarRama acepta ramas válidas y rechaza traversal/vacías", () => {
  assert.equal(validarRama("me2/tienda-kyoshi"), "me2/tienda-kyoshi");
  assert.equal(validarRama("feature/v1.2_fix"), "feature/v1.2_fix");
  assert.equal(validarRama(""), "");
  assert.equal(validarRama("../evil"), "");
  assert.equal(validarRama("/leading"), "");
  assert.equal(validarRama("trailing/"), "");
  assert.equal(validarRama("a//b"), "");
  assert.equal(validarRama("rama con espacios"), "");
});

test("normalizarProyecto preserva rama válida y lineasContexto la informa", () => {
  const p = normalizarProyecto({ id: "p1", nombre: "App", repo: "L0B091/demo", rama: "me2/app-v2" });
  assert.equal(p.rama, "me2/app-v2");
  const lines = lineasContexto(p, { premiumActivo: true }).join("\n");
  assert.match(lines, /rama activa: me2\/app-v2/);
});

test("leerArchivoGitHub agrega ?ref= cuando se especifica rama y rechaza rama inválida", async () => {
  const urls = [];
  const fetchMock = async (url) => {
    urls.push(String(url));
    return {
      ok: true,
      status: 200,
      json: async () => ({ encoding: "base64", content: Buffer.from("hola rama").toString("base64"), sha: "abc123" })
    };
  };
  const r = await leerArchivoGitHub({ repo: "L0B091/demo", ruta: "src/app.js", rama: "me2/feat-1", githubToken: "ghp_test", fetchImpl: fetchMock });
  assert.equal(r.ok, true);
  assert.equal(r.rama, "me2/feat-1");
  assert.equal(r.contenido, "hola rama");
  assert.match(urls[0], /\/contents\/src\/app\.js\?ref=me2%2Ffeat-1$/);

  const bad = await leerArchivoGitHub({ repo: "L0B091/demo", ruta: "src/app.js", rama: "../bad", githubToken: "ghp_test", fetchImpl: fetchMock });
  assert.equal(bad.ok, false);
  assert.equal(bad.motivo, "rama_invalida");
});

test("commitArchivoGitHub lee SHA con ?ref= y envía branch en el PUT", async () => {
  const calls = [];
  const fetchMock = async (url, opts = {}) => {
    calls.push({ url: String(url), method: opts.method || "GET", body: opts.body ? JSON.parse(opts.body) : null });
    if ((opts.method || "GET") === "GET") {
      return { ok: true, status: 200, json: async () => ({ sha: "oldsha99" }) };
    }
    return { ok: true, status: 200, json: async () => ({ commit: { sha: "newsha77" } }) };
  };
  const r = await commitArchivoGitHub({
    repo: "L0B091/demo",
    ruta: "README.md",
    contenido: "# Hola",
    mensaje: "Update README",
    rama: "me2/dev",
    githubToken: "ghp_test",
    fetchImpl: fetchMock
  });
  assert.equal(r.ok, true);
  assert.equal(r.rama, "me2/dev");
  assert.equal(r.commitSha, "newsha77");
  assert.match(calls[0].url, /\?ref=me2%2Fdev$/);
  assert.equal(calls[1].method, "PUT");
  assert.equal(calls[1].body.branch, "me2/dev");
  assert.equal(calls[1].body.sha, "oldsha99");
});

test("ejecutarEquipoProyecto lleva proyecto.rama a lectura y commit de GitHub", async () => {
  const ghCalls = [];
  const fetchMock = async (url, opts = {}) => {
    ghCalls.push({ url: String(url), method: opts.method || "GET", body: opts.body ? JSON.parse(opts.body) : null });
    if ((opts.method || "GET") === "GET") {
      return { ok: true, status: 200, json: async () => ({ encoding: "base64", content: Buffer.from("v1").toString("base64"), sha: "sha1" }) };
    }
    return { ok: true, status: 200, json: async () => ({ commit: { sha: "sha2" } }) };
  };
  const mockLLM = async (messages) => {
    const sys = messages[0]?.content || "";
    if (sys.includes("AGENTE ORQUESTADOR") && sys.includes("<<<DELEGAR>>>")) {
      return {
        used: true,
        respuesta: [
          "<<<DELEGAR>>>",
          JSON.stringify({ pensamiento: "Actualizar index.js", delegaciones: [{ agente: "backend", tarea: "Actualizar index.js", leerArchivos: ["index.js"] }] }),
          "<<<FIN_DELEGAR>>>"
        ].join("\n")
      };
    }
    if (sys.includes("AGENTE BACKEND")) {
      return {
        used: true,
        respuesta: 'Listo.\n<<<ME2_ARCHIVO ruta="index.js" mensaje="feat en rama">>>\nconsole.log("ok");\n<<<FIN_ME2_ARCHIVO>>>'
      };
    }
    return { used: true, respuesta: "Actualicé index.js en tu rama." };
  };

  const res = await ejecutarEquipoProyecto({
    userId: "u-rama-" + Date.now(),
    mensaje: "Actualizá index.js",
    proyecto: { id: "p-rama", nombre: "Demo", repo: "L0B091/demo", rama: "me2/demo-rama" },
    githubToken: "ghp_test",
    autoCommit: true,
    llamarLLM: mockLLM,
    fetchImpl: fetchMock
  });

  assert.equal(res.cambiosRepo.length, 1);
  assert.equal(res.cambiosRepo[0].rama, "me2/demo-rama");
  assert.equal(res.cambiosRepo[0].autoCommitAplicado, true);
  assert.ok(ghCalls.some(c => c.method === "GET" && c.url.includes("?ref=me2%2Fdemo-rama")));
  assert.ok(ghCalls.some(c => c.method === "PUT" && c.body?.branch === "me2/demo-rama"));
});

test("githubActions filtra runs por rama y dispara en la rama elegida o default_branch", async () => {
  const calls = [];
  const fetchMock = async (url, opts = {}) => {
    calls.push({ url: String(url), method: opts.method || "GET", body: opts.body ? JSON.parse(opts.body) : null });
    if (String(url).includes("/actions/workflows") && (opts.method || "GET") === "GET") {
      return { ok: true, status: 200, json: async () => ({ workflows: [{ id: 10, name: "Build", path: ".github/workflows/me2-build.yml", state: "active" }] }) };
    }
    if (String(url).includes("/actions/runs")) {
      return { ok: true, status: 200, json: async () => ({ workflow_runs: [] }) };
    }
    if (String(url).includes("/dispatches")) {
      return { ok: true, status: 204, text: async () => "" };
    }
    return { ok: true, status: 200, json: async () => ({ default_branch: "develop" }) };
  };

  const listed = await listarWorkflowsYRuns({ token: "ghp_t", repo: "L0B091/demo", rama: "me2/ci", fetchImpl: fetchMock });
  assert.equal(listed.ok, true);
  assert.equal(listed.branch, "me2/ci");
  assert.ok(calls.some(c => c.url.includes("/actions/runs?per_page=8&branch=me2%2Fci")));

  const d1 = await dispararBuild({ token: "ghp_t", repo: "L0B091/demo", workflowId: "10", rama: "me2/ci", fetchImpl: fetchMock });
  assert.equal(d1.ok, true);
  assert.equal(d1.ref, "me2/ci");

  const d2 = await dispararBuild({ token: "ghp_t", repo: "L0B091/demo", workflowId: "10", fetchImpl: fetchMock });
  assert.equal(d2.ok, true);
  assert.equal(d2.ref, "develop");
});
