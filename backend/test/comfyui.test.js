import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import comfyui from "../modulos/media/comfyui.js";
import imagenesChat from "../modulos/media/imagenesChat.js";

const TINY_PNG = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aRX0AAAAASUVORK5CYII=", "base64");
const FAKE_MP4 = Buffer.from("000000186674797069736f6d0000020069736f6d69736f32617663316d703431", "hex");

const ENV_KEYS = [
  "COMFYUI_URL", "COMFYUI_CHECKPOINT", "COMFYUI_WORKFLOW_PATH", "COMFYUI_STEPS", "COMFYUI_CFG",
  "COMFYUI_WIDTH", "COMFYUI_HEIGHT", "COMFYUI_TIMEOUT_MS", "COMFYUI_NEGATIVE_PROMPT",
  "COMFYUI_VIDEO_WORKFLOW_PATH", "COMFYUI_VIDEO_TIMEOUT_MS", "ME2_COMFY_VIDEO_ENABLED",
  "ME2_COMFYUI_URL", "ME2_COMFYUI_CHECKPOINT", "ME2_IMAGE_API_URL"
];

function conEnvLimpio(fn) {
  return async () => {
    const prev = {};
    for (const k of ENV_KEYS) { prev[k] = process.env[k]; delete process.env[k]; }
    comfyui.limpiarCacheCheckpoints();
    try { await fn(); } finally {
      for (const k of ENV_KEYS) { if (prev[k] === undefined) delete process.env[k]; else process.env[k] = prev[k]; }
      comfyui.limpiarCacheCheckpoints();
    }
  };
}

function json(status, data) {
  return { ok: status >= 200 && status < 300, status, json: async () => data, text: async () => JSON.stringify(data) };
}

function binario(buf, contentType) {
  return { ok: true, status: 200, headers: { get: () => contentType }, arrayBuffer: async () => buf };
}

test("configComfyUI usa defaults: URL local 8188, 24 pasos, cfg 6.5, 1024x1024, 180 s imagen y 600 s video", conEnvLimpio(() => {
  const cfg = comfyui.configComfyUI();
  assert.equal(cfg.url, "http://127.0.0.1:8188");
  assert.equal(cfg.steps, 24);
  assert.equal(cfg.cfg, 6.5);
  assert.equal(cfg.width, 1024);
  assert.equal(cfg.height, 1024);
  assert.equal(cfg.timeoutMs, 180000);
  assert.equal(cfg.videoTimeoutMs, 600000);
  assert.match(cfg.negativePrompt, /watermark/);
}));

test("resolverCheckpoint descubre el primer checkpoint disponible y lo cachea", conEnvLimpio(async () => {
  let llamadas = 0;
  const fetchImpl = async (url) => {
    assert.equal(url, "http://127.0.0.1:8188/object_info/CheckpointLoaderSimple");
    llamadas++;
    return json(200, { CheckpointLoaderSimple: { input: { required: { ckpt_name: [["modelo_a.safetensors", "modelo_b.safetensors"]] } } } });
  };
  const a = await comfyui.resolverCheckpoint({ fetchImpl });
  const b = await comfyui.resolverCheckpoint({ fetchImpl });
  assert.equal(a.checkpoint, "modelo_a.safetensors");
  assert.equal(a.origen, "auto");
  assert.equal(b.checkpoint, "modelo_a.safetensors");
  assert.equal(b.origen, "cache");
  assert.equal(llamadas, 1);

  process.env.COMFYUI_CHECKPOINT = "fijo.safetensors";
  const c = await comfyui.resolverCheckpoint({ fetchImpl });
  assert.equal(c.checkpoint, "fijo.safetensors");
  assert.equal(llamadas, 1);
}));

test("aplicarPlaceholders sustituye textos escapando JSON y deja números como números", () => {
  const tpl = JSON.stringify({
    "1": { class_type: "X", inputs: { text: "{{PROMPT}}", neg: "neg: {{NEGATIVE_PROMPT}}", seed: "{{SEED}}", w: "{{WIDTH}}", ckpt: "{{CHECKPOINT}}", img: "{{INPUT_IMAGE}}", frames: "{{FRAMES}}", fps: "{{FPS}}" } }
  });
  const wf = comfyui.aplicarPlaceholders(tpl, {
    PROMPT: 'un "gato"\ncon barra \\', NEGATIVE_PROMPT: "borroso", SEED: 42, WIDTH: 768, CHECKPOINT: "m.safetensors", INPUT_IMAGE: "sub/a.png", FRAMES: 16, FPS: 8
  });
  const i = wf["1"].inputs;
  assert.equal(i.text, 'un "gato"\ncon barra \\');
  assert.equal(i.neg, "neg: borroso");
  assert.equal(i.seed, 42);
  assert.equal(i.w, 768);
  assert.equal(i.frames, 16);
  assert.equal(i.fps, 8);
  assert.equal(i.img, "sub/a.png");
});

test("generateImageWithComfyUI: workflow personalizado, /prompt -> /history -> /view PNG", conEnvLimpio(async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "me2-comfy-"));
  const wfPath = path.join(dir, "wf.json");
  fs.writeFileSync(wfPath, JSON.stringify({
    "10": { class_type: "CheckpointLoaderSimple", inputs: { ckpt_name: "{{CHECKPOINT}}" } },
    "11": { class_type: "CLIPTextEncode", inputs: { text: "{{PROMPT}}" } },
    "12": { class_type: "EmptyLatentImage", inputs: { width: "{{WIDTH}}", height: "{{HEIGHT}}", batch_size: 1 } },
    "13": { class_type: "KSampler", inputs: { seed: "{{SEED}}" } }
  }));
  process.env.COMFYUI_WORKFLOW_PATH = wfPath;
  let enviado = null;
  const urls = [];
  const fetchImpl = async (url, opts = {}) => {
    urls.push(url);
    if (url.endsWith("/system_stats")) return json(200, { system: {} });
    if (url.endsWith("/object_info/CheckpointLoaderSimple")) return json(200, { CheckpointLoaderSimple: { input: { required: { ckpt_name: [["auto.safetensors"]] } } } });
    if (url.endsWith("/prompt")) { enviado = JSON.parse(opts.body).prompt; return json(200, { prompt_id: "p1" }); }
    if (url.includes("/history/p1")) {
      if (urls.filter(u => u.includes("/history/p1")).length < 2) return json(200, {});
      return json(200, { p1: { outputs: { "20": { images: [{ filename: "me2_0001.png", subfolder: "", type: "output" }] } } } });
    }
    if (url.includes("/view?")) {
      assert.match(url, /filename=me2_0001\.png/);
      return binario(TINY_PNG, "image/png");
    }
    throw new Error("url inesperada " + url);
  };
  try {
    const r = await comfyui.generateImageWithComfyUI("un faro", { fetchImpl, pollIntervalMs: 1, seed: 7 });
    assert.equal(r.ok, true);
    assert.equal(r.mediaTipo, "image");
    assert.equal(r.mimeType, "image/png");
    assert.ok(r.buffer.equals(TINY_PNG));
    assert.equal(enviado["10"].inputs.ckpt_name, "auto.safetensors");
    assert.equal(enviado["11"].inputs.text, "un faro");
    assert.equal(enviado["12"].inputs.width, 1024);
    assert.equal(enviado["13"].inputs.seed, 7);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
}));

test("workflow por defecto: CheckpointLoaderSimple -> CLIP x2 -> EmptyLatent -> KSampler -> VAEDecode -> SaveImage", () => {
  const wf = comfyui.workflowTxt2Img({ prompt: "p", negativePrompt: "n", seed: 1, width: 1024, height: 1024, checkpoint: "c", steps: 24, cfg: 6.5 });
  const tipos = Object.values(wf).map(n => n.class_type).sort();
  assert.deepEqual(tipos, ["CLIPTextEncode", "CLIPTextEncode", "CheckpointLoaderSimple", "EmptyLatentImage", "KSampler", "SaveImage", "VAEDecode"]);
  assert.equal(wf["3"].inputs.steps, 24);
  assert.equal(wf["3"].inputs.cfg, 6.5);
});

test("generarImagen: ComfyUI apagado cae a la API de imágenes si está configurada, sin romper", conEnvLimpio(async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "me2-comfy-"));
  process.env.ME2_IMAGE_API_URL = "http://api.local/v1";
  try {
    const r = await imagenesChat.generarImagen("un lago", {
      outputDir: dir,
      fetchImpl: async (url) => {
        if (url.includes("api.local")) return json(200, { data: [{ b64_json: TINY_PNG.toString("base64") }] });
        throw new Error("ECONNREFUSED");
      }
    });
    assert.equal(r.ok, true);
    assert.equal(r.provider, "image_api");
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
}));

test("generarImagen: si ComfyUI responde, es el generador principal aunque haya API configurada", conEnvLimpio(async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "me2-comfy-"));
  process.env.ME2_IMAGE_API_URL = "http://api.local/v1";
  try {
    const r = await imagenesChat.generarImagen("un lago", {
      outputDir: dir,
      pollIntervalMs: 1,
      fetchImpl: async (url) => {
        if (url.includes("api.local")) throw new Error("no debería usar la API");
        if (url.endsWith("/system_stats")) return json(200, {});
        if (url.includes("/object_info/")) return json(200, { CheckpointLoaderSimple: { input: { required: { ckpt_name: [["a.safetensors"]] } } } });
        if (url.endsWith("/prompt")) return json(200, { prompt_id: "z" });
        if (url.includes("/history/z")) return json(200, { z: { outputs: { "9": { images: [{ filename: "a.png", subfolder: "", type: "output" }] } } } });
        if (url.includes("/view?")) return binario(TINY_PNG, "image/png");
        throw new Error("url inesperada " + url);
      }
    });
    assert.equal(r.ok, true);
    assert.equal(r.provider, "comfyui");
    assert.equal(r.mediaTipo, "image");
    assert.match(r.imagenUrl, /^\/media\/generated\/gen_.*\.png$/);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
}));

test("uploadImageToComfyUI sube multipart a /upload/image y devuelve el nombre para LoadImage", conEnvLimpio(async () => {
  let visto = null;
  const fetchImpl = async (url, opts) => {
    visto = { url, opts };
    return json(200, { name: "me2_input_1.png", subfolder: "", type: "input" });
  };
  const r = await comfyui.uploadImageToComfyUI(TINY_PNG, "personaje.png", { fetchImpl });
  assert.equal(visto.url, "http://127.0.0.1:8188/upload/image");
  assert.equal(visto.opts.method, "POST");
  assert.ok(visto.opts.body instanceof FormData);
  const archivo = visto.opts.body.get("image");
  assert.equal(archivo.name, "personaje.png");
  assert.equal(Buffer.from(await archivo.arrayBuffer()).equals(TINY_PNG), true);
  assert.equal(r.inputImage, "me2_input_1.png");
}));

test("extraerSalidas detecta imágenes y videos (gifs/videos de VHS_VideoCombine, mp4/webm/gif)", () => {
  const img = comfyui.extraerSalidas({ outputs: { "9": { images: [{ filename: "a.png", type: "output" }] } } });
  assert.equal(img[0].mediaTipo, "image");
  const vhs = comfyui.extraerSalidas({ outputs: { "30": { gifs: [{ filename: "me2_0001.mp4", subfolder: "", type: "output", format: "video/h264-mp4" }] } } });
  assert.equal(vhs[0].mediaTipo, "video");
  assert.equal(vhs[0].filename, "me2_0001.mp4");
  const vids = comfyui.extraerSalidas({ outputs: { "31": { videos: [{ filename: "clip.webm", type: "output" }] } } });
  assert.equal(vids[0].mediaTipo, "video");
  const gif = comfyui.extraerSalidas({ outputs: { "9": { images: [{ filename: "anim.gif", type: "output" }] } } });
  assert.equal(gif[0].mediaTipo, "video");
});

function workflowVideo(dir, conImagen) {
  const p = path.join(dir, "video_api.json");
  fs.writeFileSync(p, JSON.stringify({
    "1": { class_type: "LoadImage", inputs: { image: conImagen ? "{{INPUT_IMAGE}}" : "x.png" } },
    "2": { class_type: "CLIPTextEncode", inputs: { text: "{{PROMPT}}" } },
    "3": { class_type: "VHS_VideoCombine", inputs: { frame_rate: "{{FPS}}", frames: "{{FRAMES}}", seed: "{{SEED}}" } }
  }));
  return p;
}

test("generarVideo img2vid: sube la imagen adjunta, reemplaza {{INPUT_IMAGE}} y guarda el mp4", conEnvLimpio(async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "me2-comfy-"));
  process.env.COMFYUI_VIDEO_WORKFLOW_PATH = workflowVideo(dir, true);
  let subida = false;
  let enviado = null;
  const fetchImpl = async (url, opts = {}) => {
    if (url.endsWith("/system_stats")) return json(200, {});
    if (url.endsWith("/upload/image")) { subida = true; return json(200, { name: "subida.png", subfolder: "me2", type: "input" }); }
    if (url.endsWith("/prompt")) { enviado = JSON.parse(opts.body).prompt; return json(200, { prompt_id: "v1" }); }
    if (url.includes("/history/v1")) return json(200, { v1: { status: { completed: true }, outputs: { "3": { gifs: [{ filename: "me2_vid_0001.mp4", subfolder: "", type: "output", format: "video/h264-mp4" }] } } } });
    if (url.includes("/view?")) { assert.match(url, /filename=me2_vid_0001\.mp4/); return binario(FAKE_MP4, "video/mp4"); }
    throw new Error("url inesperada " + url);
  };
  try {
    const r = await imagenesChat.generarVideo("animá esta imagen", {
      outputDir: dir,
      pollIntervalMs: 1,
      inputImage: { base64: TINY_PNG.toString("base64"), mimeType: "image/png" },
      fetchImpl
    });
    assert.equal(subida, true);
    assert.equal(enviado["1"].inputs.image, "me2/subida.png");
    assert.equal(enviado["2"].inputs.text, "animá esta imagen");
    assert.equal(r.ok, true);
    assert.equal(r.mediaTipo, "video");
    assert.equal(r.mimeType, "video/mp4");
    assert.match(r.videoUrl, /^\/media\/generated\/gen_.*\.mp4$/);
    assert.equal(r.mediaUrl, r.videoUrl);
    assert.equal(r.gifUrl, null);
    const guardado = imagenesChat.resolverArchivoGenerado(r.filename, dir);
    assert.ok(guardado);
    assert.equal(guardado.mimeType, "video/mp4");
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
}));

test("generarVideo txt2vid con salida GIF queda reproducible como gifUrl", conEnvLimpio(async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "me2-comfy-"));
  process.env.COMFYUI_VIDEO_WORKFLOW_PATH = workflowVideo(dir, false);
  try {
    const r = await imagenesChat.generarVideo("un zorro corriendo", {
      outputDir: dir,
      pollIntervalMs: 1,
      fetchImpl: async (url) => {
        if (url.endsWith("/system_stats")) return json(200, {});
        if (url.endsWith("/upload/image")) throw new Error("no debería subir imagen");
        if (url.endsWith("/prompt")) return json(200, { prompt_id: "v2" });
        if (url.includes("/history/v2")) return json(200, { v2: { outputs: { "3": { gifs: [{ filename: "anim.webp", type: "output", format: "image/webp" }] } } } });
        if (url.includes("/view?")) return binario(TINY_PNG, "image/webp");
        throw new Error("url inesperada " + url);
      }
    });
    assert.equal(r.ok, true);
    assert.equal(r.mediaTipo, "video");
    assert.match(r.gifUrl, /\.webp$/);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
}));

test("generarVideo sin COMFYUI_VIDEO_WORKFLOW_PATH explica qué variable configurar", conEnvLimpio(async () => {
  const r = await imagenesChat.generarVideo("un video de olas", { fetchImpl: async () => { throw new Error("no debería llamar"); } });
  assert.equal(r.ok, false);
  assert.match(r.mensaje, /COMFYUI_VIDEO_WORKFLOW_PATH/);
}));

test("generarVideo img2vid sin imagen adjunta pide adjuntarla", conEnvLimpio(async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "me2-comfy-"));
  process.env.COMFYUI_VIDEO_WORKFLOW_PATH = workflowVideo(dir, true);
  try {
    const r = await imagenesChat.generarVideo("hacé un video", { fetchImpl: async (url) => url.endsWith("/system_stats") ? json(200, {}) : Promise.reject(new Error("no")) });
    assert.equal(r.ok, false);
    assert.equal(r.faltaImagen, true);
    assert.match(r.mensaje, /Adjuntá/);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
}));

test("ME2_COMFY_VIDEO_ENABLED=false apaga el video limpiamente; por defecto está activo", conEnvLimpio(async () => {
  assert.equal(comfyui.videoComfyHabilitado(), true);
  process.env.ME2_COMFY_VIDEO_ENABLED = "false";
  assert.equal(comfyui.videoComfyHabilitado(), false);
  const r = await imagenesChat.generarVideo("un video", { fetchImpl: async () => { throw new Error("no debería llamar"); } });
  assert.equal(r.ok, false);
  assert.equal(r.deshabilitado, true);
  assert.doesNotMatch(r.mensaje, /COMFYUI/);
  process.env.ME2_COMFY_VIDEO_ENABLED = "0";
  assert.equal(comfyui.videoComfyHabilitado(), false);
  process.env.ME2_COMFY_VIDEO_ENABLED = "true";
  assert.equal(comfyui.videoComfyHabilitado(), true);
}));

test("detectarPedidoVideo reconoce pedidos de video/clip/animar imagen y no confunde código", () => {
  assert.equal(imagenesChat.detectarPedidoVideo("generá un video de un gato en la playa")?.prompt, "un gato en la playa");
  assert.ok(imagenesChat.detectarPedidoVideo("hacé un clip de un auto rojo"));
  assert.ok(imagenesChat.detectarPedidoVideo("animá esta imagen", { tieneImagen: true })?.img2vid);
  assert.equal(imagenesChat.detectarPedidoVideo("creá un archivo kotlin para video"), null);
  assert.equal(imagenesChat.detectarPedidoVideo("creame una imagen de un perro"), null);
  assert.equal(imagenesChat.detectarPedidoVideo("qué video me recomendás", { tieneImagen: true }), null);
});

test("generarVideo offline devuelve aviso en español sin romper", conEnvLimpio(async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "me2-comfy-"));
  process.env.COMFYUI_VIDEO_WORKFLOW_PATH = workflowVideo(dir, false);
  try {
    const r = await imagenesChat.generarVideo("un video", { fetchImpl: async () => { throw new Error("ECONNREFUSED"); } });
    assert.equal(r.ok, false);
    assert.match(r.mensaje, /no está activo/);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
}));

test("estadoComfyUI informa configuración sin red", conEnvLimpio(() => {
  const e = comfyui.estadoComfyUI();
  assert.equal(e.configured, true);
  assert.equal(e.url, "http://127.0.0.1:8188");
  assert.equal(e.videoEnabled, true);
}));
