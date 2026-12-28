import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { execFileSync } from "node:child_process";
import apk from "../modulos/proyectos/apkDescargas.js";

test("descargas: normaliza releases (.apk) y artefactos, ignora drafts, expirados y no-APK", () => {
  const lista = apk.normalizarLista("L0B091/app", [
    { tag_name: "v1", target_commitish: "main", assets: [
      { id: 1, name: "app-debug.apk", size: 10, created_at: "2026-12-01T00:00:00Z" },
      { id: 2, name: "notas.txt", size: 1 }
    ] },
    { tag_name: "v0", draft: true, assets: [{ id: 3, name: "borrador.apk" }] }
  ], [
    { id: 10, name: "app-release", size_in_bytes: 20, created_at: "2026-12-02T00:00:00Z", workflow_run: { id: 99, head_branch: "dev" } },
    { id: 11, name: "logs", created_at: "2026-12-03T00:00:00Z" },
    { id: 12, name: "apk-viejo", expired: true }
  ]);
  assert.deepEqual(lista.map(x => [x.id, x.kind]), [[10, "artifact"], [1, "release"]]);
  assert.equal(lista[0].branch, "dev");
  assert.equal(lista[1].version, "v1");
  assert.equal(lista[1].downloadUrl, "/proyectos/descargas/apk?repo=L0B091%2Fapp&kind=release&id=1");
  assert.equal(apk.nombreSeguro("../../x y.apk"), "x_y.apk");
  assert.equal(apk.validarKind("RELEASE"), "release");
  assert.equal(apk.validarKind("zip"), "");
});

test("descargas: listarApks valida repo/token y combina respuestas", async () => {
  assert.equal((await apk.listarApks({ token: "t", repo: "malo" })).status, 400);
  assert.equal((await apk.listarApks({ token: "", repo: "a/b" })).status, 400);
  const fetchImpl = async (url) => ({
    ok: true, status: 200,
    json: async () => url.includes("/releases")
      ? [{ tag_name: "v2", assets: [{ id: 5, name: "a.apk", size: 3, created_at: "2026-12-05T00:00:00Z" }] }]
      : { artifacts: [{ id: 6, name: "debug-apk", created_at: "2026-12-06T00:00:00Z" }] }
  });
  const r = await apk.listarApks({ token: "t", repo: "a/b", fetchImpl });
  assert.equal(r.ok, true);
  assert.deepEqual(r.apks.map(x => x.id), [6, 5]);
});

test("descargas: artefacto zip se extrae y devuelve el .apk interno; release se baja directo", async () => {
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), "apk-test-"));
  fs.writeFileSync(path.join(tmp, "salida.apk"), Buffer.from("PK-apk-falso"));
  execFileSync("python3", ["-c", "import zipfile; z=zipfile.ZipFile('art.zip','w'); z.write('salida.apk'); z.close()"], { cwd: tmp });
  const zipBytes = fs.readFileSync(path.join(tmp, "art.zip"));
  const fetchImpl = async (url, opts) => {
    if (url.endsWith("/zip")) return { ok: true, status: 200, arrayBuffer: async () => zipBytes };
    if (url.includes("/releases/assets/")) {
      if (opts.headers.Accept === "application/octet-stream") return { ok: true, status: 200, arrayBuffer: async () => Buffer.from("apk-release") };
      return { ok: true, status: 200, json: async () => ({ name: "ME2-debug.apk" }) };
    }
    return { ok: false, status: 404 };
  };
  const a = await apk.obtenerApk({ token: "t", repo: "a/b", kind: "artifact", id: 6, fetchImpl });
  assert.equal(a.ok, true);
  assert.equal(a.name, "salida.apk");
  assert.equal(fs.readFileSync(a.file, "utf8"), "PK-apk-falso");
  a.cleanup();
  assert.equal(fs.existsSync(path.dirname(a.file)), false);
  const b = await apk.obtenerApk({ token: "t", repo: "a/b", kind: "release", id: 5, fetchImpl });
  assert.equal(b.name, "ME2-debug.apk");
  assert.equal(fs.readFileSync(b.file, "utf8"), "apk-release");
  b.cleanup();
  const bad = await apk.obtenerApk({ token: "t", repo: "a/b", kind: "otro", id: 5, fetchImpl });
  assert.equal(bad.status, 400);
  fs.rmSync(tmp, { recursive: true, force: true });
});

test("POST /proyectos/descargas/* valida entrada", async () => {
  process.env.ME2_ALLOW_ANONYMOUS = "true";
  const { default: app } = await import("../server.js");
  const server = app.listen(0);
  const port = server.address().port;
  const h = { "Content-Type": "application/json", "X-ME2-Device-Id": "descargas-test-device-01" };
  try {
    const r = await fetch(`http://127.0.0.1:${port}/proyectos/descargas/listar`, { method: "POST", headers: h, body: JSON.stringify({ repo: "a/b" }) });
    assert.equal(r.status, 400);
    const d = await fetch(`http://127.0.0.1:${port}/proyectos/descargas/apk`, { method: "POST", headers: h, body: JSON.stringify({ token: "t", repo: "a/b", kind: "zip", id: 1 }) });
    assert.equal(d.status, 400);
  } finally {
    server.close();
    delete process.env.ME2_ALLOW_ANONYMOUS;
  }
});
