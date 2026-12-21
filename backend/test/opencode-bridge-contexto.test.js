
import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import opencodeBridge from "../herramientas/opencodeBridge.js";
import orquestadorChat from "../orquestador/orquestadorChat.js";

const repos = [{ name: "me2_03-11-26", branch: "main" }];
const det = (m, o = {}) => opencodeBridge.detectarSolicitudCodigo(m, { repos, ...o });

test("lenguaje natural sobre GitHub, PC, herramientas y código dispara el puente sin /dev", () => {
  for (const m of [
    "¿podés acceder a mi GitHub?",
    "fijate en github qué commits hice hoy",
    "hacé push de los cambios a github",
    "revisá los pull requests abiertos",
    "¿cuánto espacio queda en el disco de mi pc?",
    "¿está corriendo ollama en ubuntu?",
    "reiniciá el servicio de tailscale",
    "abrí blender y renderizá la escena",
    "generá una imagen con comfyui",
    "fijate si tengo mails nuevos en el correo",
    "convertí el video con ffmpeg",
    "mostrame qué hay en la carpeta Descargas de mi computadora",
    "revisá el código del backend y buscá el bug",
    "creá un script en python que ordene archivos",
    "compilá el apk"
  ]) {
    const r = det(m);
    assert.ok(r && (r.tipo === "ejecutar" || r.tipo === "listar_repos"), "debería ir al puente: " + m + " -> " + JSON.stringify(r));
  }
  assert.equal(det("¿qué repos tengo en github?")?.tipo, "listar_repos");
});

test("desarrollo Android en lenguaje natural dispara el puente sin /dev", () => {
  for (const m of [
    "compilá el apk de debug con gradlew",
    "abrí android studio y revisá el proyecto",
    "corré ./gradlew assembleDebug",
    "fijate qué dispositivos detecta adb",
    "instalá el apk en el celular con adb",
    "revisá el build.gradle.kts",
    "agregá una pantalla en kotlin",
    "abrí el emulador de android",
    "¿qué versión del sdk de android está instalada?",
    "actualizá el AndroidManifest",
    "actualizá las dependencias de gradle"
  ]) {
    const r = det(m);
    assert.ok(r && r.tipo === "ejecutar", "debería ir al puente: " + m + " -> " + JSON.stringify(r));
  }
});

test("la charla personal sobre Android sigue en el chat normal de ME2", () => {
  for (const m of [
    "me encanta android studio",
    "mi esposa tiene un celular android",
    "¿qué opinás de kotlin?"
  ]) {
    assert.equal(det(m), null, "no debería ir al puente: " + m);
  }
});

test("la charla personal sigue en el chat normal de ME2", () => {
  for (const m of [
    "hola, cómo andás?",
    "hoy estoy cansado del trabajo",
    "me gusta programar los fines de semana",
    "mi esposa juega juegos en el celular",
    "¿qué opinás de la música de los 80?",
    "ayer vi una película buenísima",
    "me encanta blender, es re lindo lo que se puede hacer",
    "estoy triste",
    "quiero programar un viaje con mi familia"
  ]) {
    assert.equal(det(m), null, "no debería ir al puente: " + m);
  }
});

test("el prompt enviado a OpenCode aclara que corre en la PC con gh y todas las herramientas", async () => {
  let recibido = null;
  const token = "tok-frame";
  const server = http.createServer(async (req, res) => {
    if (req.headers.authorization !== "Bearer " + token) { res.writeHead(401); res.end("{}"); return; }
    const url = new URL(req.url, "http://127.0.0.1");
    const json = (code, obj) => { res.writeHead(code, { "Content-Type": "application/json" }); res.end(JSON.stringify(obj)); };
    if (url.pathname === "/repos") return json(200, { ok: true, repos, github_not_cloned: [] });
    if (req.method === "POST" && url.pathname === "/jobs") {
      const chunks = []; for await (const c of req) chunks.push(c);
      recibido = JSON.parse(Buffer.concat(chunks).toString("utf8"));
      return json(202, { ok: true, job_id: "job_frame_1", status: "running" });
    }
    if (url.pathname === "/jobs/job_frame_1") return json(200, { ok: true, job_id: "job_frame_1", status: "done", reply: "Tenés 3 repos", session_id: "s1", elapsed_s: 0.1 });
    return json(404, { ok: false });
  });
  await new Promise(r => server.listen(0, "127.0.0.1", r));
  const prev = { U: process.env.ME2_BRIDGE_URL, T: process.env.ME2_BRIDGE_TOKEN, E: process.env.ME2_BRIDGE_ENABLED };
  try {
    process.env.ME2_BRIDGE_URL = "http://127.0.0.1:" + server.address().port;
    process.env.ME2_BRIDGE_TOKEN = token;
    process.env.ME2_BRIDGE_ENABLED = "true";
    opencodeBridge.limpiarEstadoTests();
    const r = await opencodeBridge.procesarTurno("¿podés acceder a mi GitHub? fijate mis commits", { userId: "u_frame", waitMs: 1500, pollMs: 25 });
    assert.equal(r?.estado, "done");
    assert.ok(recibido, "el puente recibió el job");
    assert.match(recibido.message, /gh/);
    assert.match(recibido.message, /L0B091/);
    assert.match(recibido.message, /ComfyUI/);
    assert.match(recibido.message, /Blender/);
    assert.match(recibido.message, /Android Studio/);
    assert.match(recibido.message, /ANDROID_HOME=~\/Android\/Sdk/);
    assert.match(recibido.message, /JDK 17/);
    assert.match(recibido.message, /\.\/gradlew assembleDebug/);
    assert.match(recibido.message, /adb/);
    assert.match(recibido.message, /~\/ComfyUI\/run-comfyui\.sh/);
    assert.match(recibido.message, /127\.0\.0\.1:8188/);
    assert.match(recibido.message, /Pedido del usuario:\n¿podés acceder a mi GitHub\? fijate mis commits/);
  } finally {
    if (prev.U === undefined) delete process.env.ME2_BRIDGE_URL; else process.env.ME2_BRIDGE_URL = prev.U;
    if (prev.T === undefined) delete process.env.ME2_BRIDGE_TOKEN; else process.env.ME2_BRIDGE_TOKEN = prev.T;
    if (prev.E === undefined) delete process.env.ME2_BRIDGE_ENABLED; else process.env.ME2_BRIDGE_ENABLED = prev.E;
    opencodeBridge.limpiarEstadoTests();
    await new Promise(r => server.close(r));
  }
});

test("contexto: enlace permanente con la PC, memoria verificada y primer contacto", async () => {
  const prev = { E: process.env.ME2_BRIDGE_ENABLED, T: process.env.ME2_BRIDGE_TOKEN, U: process.env.ME2_BRIDGE_URL, D: process.env.DOLPHIN_URL };
  // Puente habilitado pero apuntando a un puerto cerrado: no ejecuta nada, solo habilita el contexto.
  process.env.ME2_BRIDGE_ENABLED = "true";
  process.env.ME2_BRIDGE_TOKEN = "tok-ctx";
  process.env.ME2_BRIDGE_URL = "http://127.0.0.1:9";
  process.env.DOLPHIN_URL = "";
  try {
    const local = (recent, persistent = []) => ({
      memoriaLocal: { source: "android_local_primary", recentConversation: recent, persistentMemories: persistent, importantMemories: [] }
    });

    const primero = await orquestadorChat("hola", { userId: "anonimo", ...local([]) });
    const c1 = primero.debug.contexto;
    assert.match(c1, /\[ENLACE PC: Estás enlazada de forma permanente a la PC Ubuntu/);
    assert.match(c1, /ComfyUI .*Blender/);
    assert.match(c1, /Android Studio/);
    assert.match(c1, /ANDROID_HOME=~\/Android\/Sdk, APIs 34 y 35/);
    assert.match(c1, /JDK 17/);
    assert.match(c1, /~\/ComfyUI\/run-comfyui\.sh/);
    assert.match(c1, /\[MEMORIA VERIFICADA: VACÍA\./);
    assert.match(c1, /\[PRIMER CONTACTO: Es la primera vez/);
    assert.match(c1, /preguntale cómo se llama/);

    const conNombre = await orquestadorChat("hola, me llamo Emanuel", { userId: "anonimo", ...local([]) });
    assert.match(conNombre.debug.contexto, /\[PRIMER CONTACTO/);
    assert.doesNotMatch(conNombre.debug.contexto, /preguntale cómo se llama/);

    const despues = await orquestadorChat("¿cómo estás?", {
      userId: "anonimo",
      ...local([
        { role: "user", text: "hola", timestamp: 1 },
        { role: "assistant", text: "¡Hola! Soy ME2. ¿Cómo te llamás?", timestamp: 2 }
      ])
    });
    const c2 = despues.debug.contexto;
    assert.doesNotMatch(c2, /\[PRIMER CONTACTO/);
    assert.doesNotMatch(c2, /\[MEMORIA VERIFICADA: VACÍA/);
    assert.match(c2, /\[MEMORIA VERIFICADA: Usá ÚNICAMENTE/);

    const conRecuerdo = await orquestadorChat("hola", {
      userId: "anonimo",
      ...local([], [{ text: "Le gusta el mate", timestamp: 1 }])
    });
    assert.doesNotMatch(conRecuerdo.debug.contexto, /\[MEMORIA VERIFICADA: VACÍA/);
    assert.match(conRecuerdo.debug.contexto, /\[MEMORIA VERIFICADA: Usá ÚNICAMENTE/);

    process.env.ME2_BRIDGE_ENABLED = "false";
    const sinPuente = await orquestadorChat("hola", { userId: "anonimo", ...local([]) });
    assert.doesNotMatch(sinPuente.debug.contexto, /\[ENLACE PC/);
  } finally {
    for (const [k, v] of [["ME2_BRIDGE_ENABLED", prev.E], ["ME2_BRIDGE_TOKEN", prev.T], ["ME2_BRIDGE_URL", prev.U], ["DOLPHIN_URL", prev.D]]) {
      if (v === undefined) delete process.env[k]; else process.env[k] = v;
    }
  }
});
