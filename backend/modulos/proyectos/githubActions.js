// githubActions.js — Compilación y CI/CD en Proyectos mediante GitHub Actions.
// Seguridad: solo HTTPS a https://api.github.com, tokens nunca logueados y logs redactados.
import { redactar } from "../../seguridad/http.js";

const GITHUB_API = "https://api.github.com";
const RE_REPO = /^[A-Za-z0-9_.-]{1,100}\/[A-Za-z0-9_.-]{1,100}$/;
const RE_WORKFLOW_ID = /^[A-Za-z0-9._-]{1,80}$/;
const RE_REF = /^[A-Za-z0-9._\/-]{1,120}$/;
const RE_ANSI = /\x1B\[[0-9;]*[A-Za-z]/g;

export function validarRepo(repo) {
  const s = String(repo || "").trim();
  if (!RE_REPO.test(s) || s.includes("..")) return "";
  return s;
}

export function validarRef(ref) {
  const s = String(ref || "").trim();
  if (!s) return "";
  if (!RE_REF.test(s) || s.includes("..") || s.includes("//") || s.startsWith("/") || s.endsWith("/")) return "";
  return s;
}

function validarWorkflowId(workflowId) {
  const s = String(workflowId ?? "").trim();
  if (!RE_WORKFLOW_ID.test(s) || s.includes("..")) return "";
  return s;
}

function validarRunId(runId) {
  const n = Number(runId);
  if (!Number.isInteger(n) || n <= 0) return 0;
  return n;
}

function ghHeaders(token) {
  return {
    Authorization: "Bearer " + String(token || "").trim(),
    Accept: "application/vnd.github+json",
    "X-GitHub-Api-Version": "2022-11-28",
    "User-Agent": "ME2-Project-Agent"
  };
}

function limpiarTextoLog(raw, maxChars = 3000) {
  const sinAnsi = String(raw || "").replace(RE_ANSI, "");
  const recortado = sinAnsi.length > maxChars ? sinAnsi.slice(-maxChars) : sinAnsi;
  return redactar(recortado).trim();
}

export function plantillaWorkflow(tipoRaw) {
  const tipo = String(tipoRaw || "").trim().toLowerCase();
  if (tipo === "android") {
    return {
      ok: true,
      tipo: "android",
      ruta: ".github/workflows/me2-build.yml",
      mensaje: "Agregar workflow de compilación Android APK (ME2)",
      yaml: [
        "name: ME2 Build Android APK",
        "",
        "on:",
        "  workflow_dispatch:",
        "  push:",
        "    branches: [ main, master ]",
        "",
        "jobs:",
        "  build:",
        "    runs-on: ubuntu-latest",
        "    steps:",
        "      - name: Checkout",
        "        uses: actions/checkout@v4",
        "",
        "      - name: Configurar JDK 17",
        "        uses: actions/setup-java@v4",
        "        with:",
        "          distribution: temurin",
        "          java-version: '17'",
        "",
        "      - name: Compilar APK Debug",
        "        run: |",
        "          if [ -f ./gradlew ]; then",
        "            chmod +x ./gradlew",
        "            ./gradlew assembleDebug",
        "          elif [ -f ./android/gradlew ]; then",
        "            cd android",
        "            chmod +x ./gradlew",
        "            ./gradlew assembleDebug",
        "          else",
        "            echo 'No se encontró gradlew en la raíz ni en android/' >&2",
        "            exit 1",
        "          fi",
        "",
        "      - name: Subir APK",
        "        uses: actions/upload-artifact@v4",
        "        with:",
        "          name: app-debug-apk",
        "          path: '**/build/outputs/apk/debug/*.apk'",
        "          if-no-files-found: error",
        ""
      ].join("\n")
    };
  }
  if (tipo === "node") {
    return {
      ok: true,
      tipo: "node",
      ruta: ".github/workflows/me2-build.yml",
      mensaje: "Agregar workflow de compilación Node/Web (ME2)",
      yaml: [
        "name: ME2 Build Node",
        "",
        "on:",
        "  workflow_dispatch:",
        "  push:",
        "    branches: [ main, master ]",
        "",
        "jobs:",
        "  build:",
        "    runs-on: ubuntu-latest",
        "    steps:",
        "      - name: Checkout",
        "        uses: actions/checkout@v4",
        "",
        "      - name: Configurar Node 20",
        "        uses: actions/setup-node@v4",
        "        with:",
        "          node-version: '20'",
        "",
        "      - name: Instalar, testear y compilar",
        "        run: |",
        "          npm ci",
        "          npm test --if-present",
        "          npm run build --if-present",
        "",
        "      - name: Subir artefacto dist (si existe)",
        "        uses: actions/upload-artifact@v4",
        "        with:",
        "          name: web-build",
        "          path: dist/",
        "          if-no-files-found: ignore",
        ""
      ].join("\n")
    };
  }
  if (tipo === "python") {
    return {
      ok: true,
      tipo: "python",
      ruta: ".github/workflows/me2-build.yml",
      mensaje: "Agregar workflow de tests y build Python (ME2)",
      yaml: [
        "name: ME2 Build Python",
        "",
        "on:",
        "  workflow_dispatch:",
        "  push:",
        "    branches: [ main, master ]",
        "",
        "jobs:",
        "  build:",
        "    runs-on: ubuntu-latest",
        "    steps:",
        "      - name: Checkout",
        "        uses: actions/checkout@v4",
        "",
        "      - name: Configurar Python 3.11",
        "        uses: actions/setup-python@v5",
        "        with:",
        "          python-version: '3.11'",
        "",
        "      - name: Instalar dependencias",
        "        run: |",
        "          python -m pip install --upgrade pip",
        "          if [ -f requirements.txt ]; then pip install -r requirements.txt; fi",
        "          pip install pytest",
        "",
        "      - name: Ejecutar pytest",
        "        run: pytest",
        ""
      ].join("\n")
    };
  }
  return { ok: false, error: "Tipo de plantilla no soportado (usá android, node o python)." };
}

export async function listarWorkflowsYRuns({ token, repo, rama, ref, fetchImpl = fetch }) {
  const repoOk = validarRepo(repo);
  const tok = String(token || "").trim();
  const rawBranch = String(rama ?? ref ?? "").trim();
  const branchOk = validarRef(rawBranch);
  if (!repoOk) return { ok: false, status: 400, error: "Repositorio inválido (formato usuario/repo)." };
  if (!tok) return { ok: false, status: 400, error: "Falta el token de GitHub." };
  if (rawBranch && !branchOk) return { ok: false, status: 400, error: "Rama (ref) inválida." };

  const headers = ghHeaders(tok);
  const runsUrl = `${GITHUB_API}/repos/${repoOk}/actions/runs?per_page=8` + (branchOk ? `&branch=${encodeURIComponent(branchOk)}` : "");
  try {
    const [wfRes, runsRes, repoRes] = await Promise.all([
      fetchImpl(`${GITHUB_API}/repos/${repoOk}/actions/workflows`, { headers, signal: AbortSignal.timeout(12000) }),
      fetchImpl(runsUrl, { headers, signal: AbortSignal.timeout(12000) }),
      fetchImpl(`${GITHUB_API}/repos/${repoOk}`, { headers, signal: AbortSignal.timeout(10000) }).catch(() => null)
    ]);

    if (!runsRes.ok) {
      return { ok: false, status: runsRes.status, error: `GitHub Actions respondió HTTP ${runsRes.status}. Verificá el token y los permisos de Actions.` };
    }

    const wfJson = wfRes.ok ? await wfRes.json().catch(() => ({})) : {};
    const runsJson = await runsRes.json().catch(() => ({}));
    const repoJson = repoRes && repoRes.ok ? await repoRes.json().catch(() => ({})) : {};

    const workflows = Array.isArray(wfJson?.workflows)
      ? wfJson.workflows.map(w => ({
          id: w.id,
          name: String(w.name || ""),
          path: String(w.path || ""),
          state: String(w.state || "")
        }))
      : [];

    const runs = Array.isArray(runsJson?.workflow_runs)
      ? runsJson.workflow_runs.slice(0, 8).map(r => ({
          id: r.id,
          name: String(r.name || r.display_title || "Workflow"),
          status: String(r.status || ""),
          conclusion: r.conclusion ? String(r.conclusion) : null,
          html_url: String(r.html_url || ""),
          created_at: String(r.created_at || ""),
          head_branch: String(r.head_branch || ""),
          workflow_id: r.workflow_id || null,
          run_number: r.run_number || null
        }))
      : [];

    const defaultBranch = String(repoJson?.default_branch || "main");
    return {
      ok: true,
      repo: repoOk,
      defaultBranch,
      branch: branchOk || defaultBranch,
      workflows,
      runs
    };
  } catch (err) {
    return { ok: false, status: 502, error: "Error consultando GitHub Actions: " + redactar(err?.message || "timeout") };
  }
}

export async function dispararBuild({ token, repo, workflowId, ref, rama, fetchImpl = fetch }) {
  const repoOk = validarRepo(repo);
  const tok = String(token || "").trim();
  const wfOk = validarWorkflowId(workflowId);
  const rawRef = String(rama ?? ref ?? "").trim();
  if (!repoOk) return { ok: false, status: 400, error: "Repositorio inválido." };
  if (!tok) return { ok: false, status: 400, error: "Falta el token de GitHub." };
  if (!wfOk) return { ok: false, status: 400, error: "workflowId inválido." };
  let refOk = validarRef(rawRef);
  if (rawRef && !refOk) return { ok: false, status: 400, error: "Rama (ref) inválida." };

  const headers = { ...ghHeaders(tok), "Content-Type": "application/json" };
  if (!refOk) {
    try {
      const rInfo = await fetchImpl(`${GITHUB_API}/repos/${repoOk}`, { headers: ghHeaders(tok), signal: AbortSignal.timeout(8000) });
      const rJson = rInfo && rInfo.ok ? await rInfo.json().catch(() => ({})) : {};
      refOk = validarRef(rJson?.default_branch) || "main";
    } catch {
      refOk = "main";
    }
  }
  try {
    const res = await fetchImpl(
      `${GITHUB_API}/repos/${repoOk}/actions/workflows/${encodeURIComponent(wfOk)}/dispatches`,
      {
        method: "POST",
        headers,
        body: JSON.stringify({ ref: refOk }),
        signal: AbortSignal.timeout(12000)
      }
    );
    if (!res.ok) {
      const errBody = await res.text().catch(() => "");
      return {
        ok: false,
        status: res.status,
        error: `No se pudo disparar el workflow (HTTP ${res.status}). ${redactar(errBody.slice(0, 180))}`.trim()
      };
    }
    return { ok: true, repo: repoOk, workflowId: wfOk, ref: refOk, status: res.status };
  } catch (err) {
    return { ok: false, status: 502, error: "Error disparando build en GitHub Actions: " + redactar(err?.message || "timeout") };
  }
}

export async function listarArtefactos({ token, repo, runId, fetchImpl = fetch }) {
  const repoOk = validarRepo(repo);
  const tok = String(token || "").trim();
  const runNum = validarRunId(runId);
  if (!repoOk) return { ok: false, status: 400, error: "Repositorio inválido." };
  if (!tok) return { ok: false, status: 400, error: "Falta el token de GitHub." };
  if (!runNum) return { ok: false, status: 400, error: "runId inválido." };

  const headers = ghHeaders(tok);
  try {
    const [artRes, runRes] = await Promise.all([
      fetchImpl(`${GITHUB_API}/repos/${repoOk}/actions/runs/${runNum}/artifacts`, { headers, signal: AbortSignal.timeout(12000) }),
      fetchImpl(`${GITHUB_API}/repos/${repoOk}/actions/runs/${runNum}`, { headers, signal: AbortSignal.timeout(10000) }).catch(() => null)
    ]);

    if (!artRes.ok) {
      return { ok: false, status: artRes.status, error: `No se pudieron listar los artefactos (HTTP ${artRes.status}).` };
    }

    const artJson = await artRes.json().catch(() => ({}));
    const runJson = runRes && runRes.ok ? await runRes.json().catch(() => ({})) : {};

    const artifacts = Array.isArray(artJson?.artifacts)
      ? artJson.artifacts.map(a => ({
          id: a.id,
          name: String(a.name || "artefacto"),
          size_in_bytes: Number(a.size_in_bytes || 0),
          expired: Boolean(a.expired),
          archive_download_url: String(a.archive_download_url || ""),
          created_at: String(a.created_at || "")
        }))
      : [];

    return {
      ok: true,
      repo: repoOk,
      runId: runNum,
      runHtmlUrl: String(runJson?.html_url || `https://github.com/${repoOk}/actions/runs/${runNum}`),
      artifacts
    };
  } catch (err) {
    return { ok: false, status: 502, error: "Error listando artefactos: " + redactar(err?.message || "timeout") };
  }
}

export async function obtenerDetalleFallo({ token, repo, runId, fetchImpl = fetch }) {
  const repoOk = validarRepo(repo);
  const tok = String(token || "").trim();
  const runNum = validarRunId(runId);
  if (!repoOk) return { ok: false, status: 400, error: "Repositorio inválido." };
  if (!tok) return { ok: false, status: 400, error: "Falta el token de GitHub." };
  if (!runNum) return { ok: false, status: 400, error: "runId inválido." };

  const headers = ghHeaders(tok);
  try {
    const jobsRes = await fetchImpl(`${GITHUB_API}/repos/${repoOk}/actions/runs/${runNum}/jobs`, {
      headers,
      signal: AbortSignal.timeout(12000)
    });
    if (!jobsRes.ok) {
      return { ok: false, status: jobsRes.status, error: `No se pudieron leer los jobs del run (HTTP ${jobsRes.status}).` };
    }
    const jobsJson = await jobsRes.json().catch(() => ({}));
    const allJobs = Array.isArray(jobsJson?.jobs) ? jobsJson.jobs : [];
    const failedJobsRaw = allJobs.filter(j => j.conclusion === "failure" || j.conclusion === "timed_out" || j.conclusion === "cancelled");
    const targetJobs = failedJobsRaw.length ? failedJobsRaw : allJobs.slice(0, 3);

    const failedJobs = targetJobs.map(j => {
      const steps = Array.isArray(j.steps) ? j.steps : [];
      const failedSteps = steps
        .filter(s => s.conclusion === "failure" || s.conclusion === "timed_out")
        .map(s => ({ number: s.number, name: String(s.name || "Paso sin nombre"), conclusion: String(s.conclusion || "failure") }));
      return {
        id: j.id,
        name: String(j.name || "Job"),
        conclusion: String(j.conclusion || "unknown"),
        html_url: String(j.html_url || ""),
        failedSteps
      };
    });

    // Intentar leer los últimos ~3000 caracteres del log del primer job fallido.
    let logTail = "";
    const firstFailedJob = failedJobs[0];
    if (firstFailedJob?.id) {
      try {
        const logRes = await fetchImpl(`${GITHUB_API}/repos/${repoOk}/actions/jobs/${firstFailedJob.id}/logs`, {
          headers,
          redirect: "follow",
          signal: AbortSignal.timeout(10000)
        });
        if (logRes.ok) {
          const rawLog = await logRes.text();
          logTail = limpiarTextoLog(rawLog, 3000);
        }
      } catch {
        // Sin log disponible (p. ej. permisos limitados o expirado): seguimos con nombres de jobs y steps.
      }
    }

    const lineas = [`Build fallido en ${repoOk} (run #${runNum}):`];
    for (const j of failedJobs) {
      const pasos = j.failedSteps.length
        ? j.failedSteps.map(s => `#${s.number} "${s.name}"`).join(", ")
        : "sin detalle de paso";
      lineas.push(`- Job "${j.name}" (${j.conclusion}): pasos fallidos -> ${pasos}`);
    }
    if (logTail) {
      lineas.push("", "Últimas líneas del log:", logTail);
    }

    return {
      ok: true,
      repo: repoOk,
      runId: runNum,
      failedJobs,
      logTail,
      resumen: redactar(lineas.join("\n"))
    };
  } catch (err) {
    return { ok: false, status: 502, error: "Error obteniendo detalle del fallo: " + redactar(err?.message || "timeout") };
  }
}

export const dispararWorkflow = dispararBuild;

export default {
  validarRepo,
  validarRef,
  dispararWorkflow,
  plantillaWorkflow,
  listarWorkflowsYRuns,
  dispararBuild,
  listarArtefactos,
  obtenerDetalleFallo
};
