// apkDescargas.js — Descargas de APK: lista APKs de GitHub Releases y de artefactos de GitHub Actions,
// y entrega siempre un .apk listo para instalar (los artefactos vienen en .zip y se extraen en el servidor).
// Seguridad: solo https://api.github.com, token del usuario nunca logueado, repo/ids validados.
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { execFile } from "node:child_process";
import { validarRepo } from "./githubActions.js";

const GITHUB_API = "https://api.github.com";
export const MAX_APK_BYTES = 400 * 1024 * 1024;

function ghHeaders(token, accept = "application/vnd.github+json") {
  return {
    Authorization: "Bearer " + String(token || "").trim(),
    Accept: accept,
    "X-GitHub-Api-Version": "2022-11-28",
    "User-Agent": "ME2-Project-Agent"
  };
}

export function validarId(id) {
  const n = Number(id);
  return Number.isInteger(n) && n > 0 ? n : 0;
}

export function validarKind(kind) {
  const k = String(kind || "").trim().toLowerCase();
  return k === "release" || k === "artifact" ? k : "";
}

const pareceApk = (nombre) => /\.apk$/i.test(String(nombre || ""));
const artefactoPareceApk = (nombre) => /(apk|android|debug|release)/i.test(String(nombre || ""));

export function nombreSeguro(nombre, fallback = "app.apk") {
  const base = path.basename(String(nombre || "")).replace(/[^A-Za-z0-9._-]+/g, "_").replace(/^\.+/, "");
  const n = base || fallback;
  return pareceApk(n) ? n : n + ".apk";
}

/** Normaliza releases + artefactos a la lista común. Exportada para tests. */
export function normalizarLista(repo, releases = [], artifacts = []) {
  const out = [];
  for (const rel of Array.isArray(releases) ? releases : []) {
    if (rel?.draft) continue;
    for (const a of Array.isArray(rel?.assets) ? rel.assets : []) {
      if (!pareceApk(a?.name)) continue;
      out.push({
        id: Number(a.id),
        name: String(a.name),
        kind: "release",
        repo,
        branch: String(rel.target_commitish || ""),
        version: String(rel.tag_name || rel.name || ""),
        sizeBytes: Number(a.size || 0),
        createdAt: String(a.created_at || rel.published_at || rel.created_at || ""),
        downloadUrl: `/proyectos/descargas/apk?repo=${encodeURIComponent(repo)}&kind=release&id=${Number(a.id)}`
      });
    }
  }
  for (const a of Array.isArray(artifacts) ? artifacts : []) {
    if (a?.expired || !artefactoPareceApk(a?.name)) continue;
    out.push({
      id: Number(a.id),
      name: String(a.name),
      kind: "artifact",
      repo,
      branch: String(a.workflow_run?.head_branch || ""),
      version: a.workflow_run?.id ? "run " + a.workflow_run.id : "",
      sizeBytes: Number(a.size_in_bytes || 0),
      createdAt: String(a.created_at || ""),
      downloadUrl: `/proyectos/descargas/apk?repo=${encodeURIComponent(repo)}&kind=artifact&id=${Number(a.id)}`
    });
  }
  return out.sort((x, y) => String(y.createdAt).localeCompare(String(x.createdAt)));
}

export async function listarApks({ token, repo, fetchImpl = fetch }) {
  const repoOk = validarRepo(repo);
  const tok = String(token || "").trim();
  if (!repoOk) return { ok: false, status: 400, error: "Repositorio inválido." };
  if (!tok) return { ok: false, status: 400, error: "Falta el token de GitHub." };
  const headers = ghHeaders(tok);
  try {
    const [relRes, artRes] = await Promise.all([
      fetchImpl(`${GITHUB_API}/repos/${repoOk}/releases?per_page=30`, { headers, signal: AbortSignal.timeout(15000) }),
      fetchImpl(`${GITHUB_API}/repos/${repoOk}/actions/artifacts?per_page=50`, { headers, signal: AbortSignal.timeout(15000) })
    ]);
    if (!relRes.ok && !artRes.ok) {
      const st = relRes.status === 401 || artRes.status === 401 ? 401 : (relRes.status === 404 ? 404 : 502);
      return { ok: false, status: st, error: `No se pudieron leer los APKs de GitHub (HTTP ${relRes.status}/${artRes.status}).` };
    }
    const releases = relRes.ok ? await relRes.json().catch(() => []) : [];
    const arts = artRes.ok ? await artRes.json().catch(() => ({})) : {};
    const apks = normalizarLista(repoOk, releases, arts?.artifacts);
    return { ok: true, repo: repoOk, apks };
  } catch (err) {
    return { ok: false, status: 502, error: "Error consultando GitHub: " + String(err?.message || "timeout").slice(0, 200) };
  }
}

function extraerApkDeZip(zipPath, dir) {
  return new Promise((resolve, reject) => {
    execFile("unzip", ["-Z1", zipPath], { maxBuffer: 4 * 1024 * 1024 }, (err, stdout) => {
      if (err) return reject(new Error("zip_invalido"));
      const entradas = String(stdout).split(/\r?\n/).map(s => s.trim()).filter(Boolean);
      const apk = entradas.find(e => pareceApk(e) && !e.includes(".."));
      if (!apk) return reject(new Error("sin_apk"));
      // -j aplana rutas; -o sobrescribe. Solo se extrae esa entrada.
      execFile("unzip", ["-o", "-j", zipPath, apk, "-d", dir], { maxBuffer: 1024 * 1024 }, (err2) => {
        if (err2) return reject(new Error("unzip_fallo"));
        resolve({ file: path.join(dir, path.basename(apk)), name: path.basename(apk) });
      });
    });
  });
}

async function guardarRespuesta(res, file) {
  const buf = Buffer.from(await res.arrayBuffer());
  if (buf.length > MAX_APK_BYTES) throw new Error("demasiado_grande");
  fs.writeFileSync(file, buf);
  return buf.length;
}

/**
 * Descarga el APK (release directo o artefacto zip → apk). Devuelve { ok, file, name, sizeBytes, cleanup }.
 * El llamador debe invocar cleanup() al terminar de enviar.
 */
export async function obtenerApk({ token, repo, kind, id, fetchImpl = fetch }) {
  const repoOk = validarRepo(repo);
  const tok = String(token || "").trim();
  const k = validarKind(kind);
  const idOk = validarId(id);
  if (!repoOk) return { ok: false, status: 400, error: "Repositorio inválido." };
  if (!tok) return { ok: false, status: 400, error: "Falta el token de GitHub." };
  if (!k || !idOk) return { ok: false, status: 400, error: "APK inválido." };
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "me2-apk-"));
  const cleanup = () => { try { fs.rmSync(dir, { recursive: true, force: true }); } catch { /* nada */ } };
  try {
    if (k === "release") {
      const meta = await fetchImpl(`${GITHUB_API}/repos/${repoOk}/releases/assets/${idOk}`, { headers: ghHeaders(tok), signal: AbortSignal.timeout(15000) });
      if (!meta.ok) { cleanup(); return { ok: false, status: meta.status === 404 ? 404 : 502, error: `No se encontró el APK (HTTP ${meta.status}).` }; }
      const info = await meta.json().catch(() => ({}));
      if (!pareceApk(info?.name)) { cleanup(); return { ok: false, status: 400, error: "Ese archivo no es un APK." }; }
      const bin = await fetchImpl(`${GITHUB_API}/repos/${repoOk}/releases/assets/${idOk}`, {
        headers: ghHeaders(tok, "application/octet-stream"), redirect: "follow", signal: AbortSignal.timeout(300000)
      });
      if (!bin.ok) { cleanup(); return { ok: false, status: 502, error: `No se pudo descargar el APK (HTTP ${bin.status}).` }; }
      const file = path.join(dir, "app.apk");
      const size = await guardarRespuesta(bin, file);
      return { ok: true, file, name: nombreSeguro(info.name), sizeBytes: size, cleanup };
    }
    const bin = await fetchImpl(`${GITHUB_API}/repos/${repoOk}/actions/artifacts/${idOk}/zip`, {
      headers: ghHeaders(tok), redirect: "follow", signal: AbortSignal.timeout(300000)
    });
    if (!bin.ok) { cleanup(); return { ok: false, status: bin.status === 404 || bin.status === 410 ? 404 : 502, error: `No se pudo descargar el artefacto (HTTP ${bin.status}).` }; }
    const zip = path.join(dir, "artifact.zip");
    await guardarRespuesta(bin, zip);
    const { file, name } = await extraerApkDeZip(zip, dir);
    fs.rmSync(zip, { force: true });
    return { ok: true, file, name: nombreSeguro(name), sizeBytes: fs.statSync(file).size, cleanup };
  } catch (err) {
    cleanup();
    const m = String(err?.message || "");
    if (m === "sin_apk") return { ok: false, status: 404, error: "El artefacto no contiene ningún APK." };
    if (m === "demasiado_grande") return { ok: false, status: 413, error: "El archivo es demasiado grande." };
    return { ok: false, status: 502, error: "Error descargando el APK." };
  }
}

export default { listarApks, obtenerApk, normalizarLista, nombreSeguro, validarId, validarKind, MAX_APK_BYTES };
