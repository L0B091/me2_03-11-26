import test from "node:test";
import assert from "node:assert/strict";
import githubActions from "../modulos/proyectos/githubActions.js";
import { redactar } from "../seguridad/http.js";

test("plantillaWorkflow genera YAML válido para android, node y python y rechaza desconocidos", () => {
  for (const tipo of ["android", "node", "python"]) {
    const res = githubActions.plantillaWorkflow(tipo);
    assert.equal(res.ok, true);
    assert.equal(res.ruta, ".github/workflows/me2-build.yml");
    assert.ok(res.yaml.includes("workflow_dispatch:"));
    assert.ok(res.yaml.includes("actions/checkout@v4"));
  }
  const android = githubActions.plantillaWorkflow("android");
  assert.ok(android.yaml.includes("assembleDebug"));
  assert.ok(android.yaml.includes("upload-artifact@v4"));

  const node = githubActions.plantillaWorkflow("node");
  assert.ok(node.yaml.includes("npm ci"));

  const py = githubActions.plantillaWorkflow("python");
  assert.ok(py.yaml.includes("pytest"));

  const bad = githubActions.plantillaWorkflow("cobol");
  assert.equal(bad.ok, false);
});

test("listarWorkflowsYRuns consulta GitHub API por HTTPS y devuelve workflows + 8 runs", async () => {
  const urls = [];
  const fakeFetch = async (url, opts) => {
    urls.push({ url, auth: opts?.headers?.Authorization });
    if (url.endsWith("/actions/workflows")) {
      return {
        ok: true,
        status: 200,
        json: async () => ({
          workflows: [{ id: 101, name: "ME2 Build Android APK", path: ".github/workflows/me2-build.yml", state: "active" }]
        })
      };
    }
    if (url.includes("/actions/runs?per_page=8")) {
      return {
        ok: true,
        status: 200,
        json: async () => ({
          workflow_runs: [
            {
              id: 5001,
              name: "ME2 Build Android APK",
              status: "completed",
              conclusion: "success",
              html_url: "https://github.com/L0B091/demo/actions/runs/5001",
              created_at: "2026-12-27T12:00:00Z",
              head_branch: "main",
              workflow_id: 101,
              run_number: 7
            }
          ]
        })
      };
    }
    return {
      ok: true,
      status: 200,
      json: async () => ({ default_branch: "main" })
    };
  };

  const res = await githubActions.listarWorkflowsYRuns({
    token: "ghp_secretTokenValue1234567890",
    repo: "L0B091/demo",
    fetchImpl: fakeFetch
  });

  assert.equal(res.ok, true);
  assert.equal(res.defaultBranch, "main");
  assert.equal(res.workflows.length, 1);
  assert.equal(res.runs.length, 1);
  assert.equal(res.runs[0].id, 5001);
  assert.equal(res.runs[0].conclusion, "success");
  assert.ok(urls.every(u => u.url.startsWith("https://api.github.com/repos/L0B091/demo")));
});

test("dispararBuild envía POST workflow_dispatch con ref validado", async () => {
  let called = null;
  const fakeFetch = async (url, opts) => {
    called = { url, method: opts.method, body: JSON.parse(opts.body) };
    return { ok: true, status: 204, text: async () => "" };
  };

  const res = await githubActions.dispararBuild({
    token: "ghp_secretTokenValue1234567890",
    repo: "L0B091/demo",
    workflowId: "101",
    ref: "main",
    fetchImpl: fakeFetch
  });

  assert.equal(res.ok, true);
  assert.equal(res.status, 204);
  assert.equal(called.method, "POST");
  assert.equal(called.url, "https://api.github.com/repos/L0B091/demo/actions/workflows/101/dispatches");
  assert.deepEqual(called.body, { ref: "main" });

  // Rechaza repo o ref inválidos
  const badRepo = await githubActions.dispararBuild({ token: "ghp_1234567890123456", repo: "../evil", workflowId: "101", ref: "main", fetchImpl: fakeFetch });
  assert.equal(badRepo.ok, false);
});

test("listarArtefactos devuelve metadatos de artefactos y URL del run", async () => {
  const fakeFetch = async (url) => {
    if (url.endsWith("/artifacts")) {
      return {
        ok: true,
        status: 200,
        json: async () => ({
          artifacts: [
            {
              id: 99,
              name: "app-debug-apk",
              size_in_bytes: 12345678,
              expired: false,
              archive_download_url: "https://api.github.com/repos/L0B091/demo/actions/artifacts/99/zip",
              created_at: "2026-12-27T12:05:00Z"
            }
          ]
        })
      };
    }
    return {
      ok: true,
      status: 200,
      json: async () => ({ html_url: "https://github.com/L0B091/demo/actions/runs/5001" })
    };
  };

  const res = await githubActions.listarArtefactos({
    token: "ghp_secretTokenValue1234567890",
    repo: "L0B091/demo",
    runId: 5001,
    fetchImpl: fakeFetch
  });

  assert.equal(res.ok, true);
  assert.equal(res.runHtmlUrl, "https://github.com/L0B091/demo/actions/runs/5001");
  assert.equal(res.artifacts.length, 1);
  assert.equal(res.artifacts[0].name, "app-debug-apk");
});

test("obtenerDetalleFallo extrae jobs/steps fallidos, recorta log a ~3000 chars y redacta tokens", async () => {
  const secretTok = "ghp_SuperSecretToken9876543210";
  const bigLog = "x".repeat(4500) + "\nERROR: compileDebugKotlin failed with Bearer " + secretTok + " token=" + secretTok;

  const fakeFetch = async (url) => {
    if (url.endsWith("/jobs")) {
      return {
        ok: true,
        status: 200,
        json: async () => ({
          jobs: [
            {
              id: 777,
              name: "build",
              conclusion: "failure",
              html_url: "https://github.com/L0B091/demo/runs/777",
              steps: [
                { number: 1, name: "Checkout", conclusion: "success" },
                { number: 2, name: "Compilar APK Debug", conclusion: "failure" }
              ]
            }
          ]
        })
      };
    }
    if (url.endsWith("/jobs/777/logs")) {
      return { ok: true, status: 200, text: async () => bigLog };
    }
    return { ok: false, status: 404, text: async () => "" };
  };

  const res = await githubActions.obtenerDetalleFallo({
    token: secretTok,
    repo: "L0B091/demo",
    runId: 5002,
    fetchImpl: fakeFetch
  });

  assert.equal(res.ok, true);
  assert.equal(res.failedJobs.length, 1);
  assert.equal(res.failedJobs[0].name, "build");
  assert.equal(res.failedJobs[0].failedSteps[0].name, "Compilar APK Debug");
  assert.ok(res.logTail.length <= 3005);
  assert.ok(res.logTail.includes("compileDebugKotlin failed"));
  assert.equal(res.logTail.includes(secretTok), false, "El token nunca debe aparecer en logTail");
  assert.equal(res.resumen.includes(secretTok), false, "El token nunca debe aparecer en resumen");
  assert.equal(redactar("token " + secretTok).includes(secretTok), false);
});
