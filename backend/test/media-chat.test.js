import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import imagenesChat from "../modulos/media/imagenesChat.js";
import gifsChat from "../modulos/media/gifsChat.js";
import { validarCuerpoChat } from "../seguridad/http.js";

const TINY_PNG_B64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aRX0AAAAASUVORK5CYII=";
const TINY_GIF_BYTES = Buffer.from("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", "base64");

test("validarCuerpoChat acepta imagenBase64 sola o con mensaje y rechaza formatos inválidos", () => {
  const okSoloImg = validarCuerpoChat({ mensaje: "", imagenBase64: TINY_PNG_B64, imagenMimeType: "image/png" });
  assert.equal(okSoloImg.error, undefined);
  assert.equal(okSoloImg.imagenes.length, 1);
  assert.equal(okSoloImg.imagenes[0].mimeType, "image/png");
  assert.ok(okSoloImg.mensaje.length > 0);

  const okDataUri = validarCuerpoChat({ mensaje: "Explicame este error", imagenBase64: `data:image/jpeg;base64,${TINY_PNG_B64}` });
  assert.equal(okDataUri.error, undefined);
  assert.equal(okDataUri.imagenes[0].mimeType, "image/jpeg");

  const badMime = validarCuerpoChat({ mensaje: "hola", imagenBase64: TINY_PNG_B64, imagenMimeType: "application/pdf" });
  assert.ok(badMime.error);
  assert.equal(badMime.status, 400);

  const sinNada = validarCuerpoChat({ mensaje: "   " });
  assert.equal(sinNada.error, "Mensaje inválido");
});

test("consultarVision rutea al modelo ME2_VISION_MODEL (qwen3-vl por defecto) vía Ollama /api/chat", async () => {
  const prevModel = process.env.ME2_VISION_MODEL;
  const prevUrl = process.env.ME2_VISION_URL;
  const prevProto = process.env.ME2_VISION_PROTOCOL;
  delete process.env.ME2_VISION_MODEL;
  process.env.ME2_VISION_URL = "http://127.0.0.1:11434";
  delete process.env.ME2_VISION_PROTOCOL;

  let capturedUrl = null;
  let capturedBody = null;
  try {
    const res = await imagenesChat.consultarVision(
      [{ role: "user", content: "Explicame este error" }],
      [{ base64: TINY_PNG_B64, mimeType: "image/png" }],
      {
        fetchImpl: async (url, opts) => {
          capturedUrl = url;
          capturedBody = JSON.parse(opts.body);
          return {
            ok: true,
            status: 200,
            text: async () => JSON.stringify({ message: { content: "Es un NullPointerException en la línea 42." } })
          };
        }
      }
    );
    assert.equal(res.used, true);
    assert.equal(res.model, "qwen3-vl");
    assert.equal(capturedUrl, "http://127.0.0.1:11434/api/chat");
    assert.equal(capturedBody.model, "qwen3-vl");
    assert.deepEqual(capturedBody.messages[0].images, [TINY_PNG_B64]);
    assert.match(res.respuesta, /NullPointerException/);
  } finally {
    if (prevModel === undefined) delete process.env.ME2_VISION_MODEL; else process.env.ME2_VISION_MODEL = prevModel;
    if (prevUrl === undefined) delete process.env.ME2_VISION_URL; else process.env.ME2_VISION_URL = prevUrl;
    if (prevProto === undefined) delete process.env.ME2_VISION_PROTOCOL; else process.env.ME2_VISION_PROTOCOL = prevProto;
  }
});

test("consultarVision devuelve mensaje amigable en español si Ollama no responde", async () => {
  const res = await imagenesChat.consultarVision(
    [{ role: "user", content: "Describilo" }],
    [{ base64: TINY_PNG_B64, mimeType: "image/png" }],
    {
      fetchImpl: async () => { throw new Error("ECONNREFUSED"); }
    }
  );
  assert.equal(res.used, false);
  assert.match(res.respuesta, /qwen3-vl|visión/i);
});

test("detectarPedidoGeneracionImagen detecta pedidos de crear/dibujar/variación de imágenes", () => {
  assert.ok(imagenesChat.detectarPedidoGeneracionImagen("Creame una imagen de un perro astronauta")?.prompt.includes("perro astronauta"));
  assert.ok(imagenesChat.detectarPedidoGeneracionImagen("Hacé una variación de esta imagen: gato cyberpunk")?.prompt.includes("gato cyberpunk"));
  assert.equal(imagenesChat.detectarPedidoGeneracionImagen("Creá un archivo kotlin para el adapter"), null);
});

test("generarImagen funciona con ComfyUI stub y guarda el PNG con URL segura", async () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "me2-gen-test-"));
  const prevApi = process.env.ME2_IMAGE_API_URL;
  delete process.env.ME2_IMAGE_API_URL;
  try {
    const fakePng = Buffer.from(TINY_PNG_B64, "base64");
    const r = await imagenesChat.generarImagen("un zorro futurista", {
      outputDir: tmpDir,
      comfyUrl: "http://127.0.0.1:8188",
      pollIntervalMs: 1,
      maxPolls: 2,
      fetchImpl: async (url) => {
        if (url.endsWith("/prompt")) {
          return { ok: true, status: 200, json: async () => ({ prompt_id: "job-123" }) };
        }
        if (url.includes("/history/job-123")) {
          return {
            ok: true,
            status: 200,
            json: async () => ({ "job-123": { outputs: { "9": { images: [{ filename: "me2_gen_001.png", subfolder: "", type: "output" }] } } } })
          };
        }
        if (url.includes("/view?")) {
          return {
            ok: true,
            status: 200,
            headers: { get: () => "image/png" },
            arrayBuffer: async () => fakePng
          };
        }
        throw new Error("unexpected url " + url);
      }
    });
    assert.equal(r.ok, true);
    assert.equal(r.provider, "comfyui");
    assert.match(r.imagenUrl, /^\/media\/generated\/gen_.*\.png$/);
    assert.equal(r.imagenBase64, TINY_PNG_B64);
    assert.ok(fs.existsSync(path.join(tmpDir, r.filename)));
    // Resolver seguro acepta el archivo generado y rechaza path traversal
    assert.ok(imagenesChat.resolverArchivoGenerado(r.filename, tmpDir));
    assert.equal(imagenesChat.resolverArchivoGenerado("../secret.png", tmpDir), null);
    assert.equal(imagenesChat.resolverArchivoGenerado("..\\..\\etc\\passwd", tmpDir), null);
  } finally {
    if (prevApi !== undefined) process.env.ME2_IMAGE_API_URL = prevApi;
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});

test("generarImagen responde aviso amigable cuando ComfyUI no está activo", async () => {
  const prevApi = process.env.ME2_IMAGE_API_URL;
  delete process.env.ME2_IMAGE_API_URL;
  try {
    const r = await imagenesChat.generarImagen("un atardecer en Buenos Aires", {
      comfyUrl: "http://127.0.0.1:8188",
      pollIntervalMs: 1,
      maxPolls: 1,
      fetchImpl: async () => { throw new Error("ECONNREFUSED"); }
    });
    assert.equal(r.ok, false);
    assert.equal(r.unavailable, true);
    assert.match(r.mensaje, /generador local/i);
    assert.doesNotMatch(r.mensaje, /ComfyUI/i);
  } finally {
    if (prevApi !== undefined) process.env.ME2_IMAGE_API_URL = prevApi;
  }
});

test("gifsChat selecciona GIFs generales y aplica gating estricto de modo adulto + anti path traversal", () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "me2-gifs-test-"));
  fs.mkdirSync(path.join(tmpDir, "general"), { recursive: true });
  fs.mkdirSync(path.join(tmpDir, "adulto"), { recursive: true });
  fs.writeFileSync(path.join(tmpDir, "general", "risa.gif"), TINY_GIF_BYTES);
  fs.writeFileSync(path.join(tmpDir, "adulto", "beso.gif"), TINY_GIF_BYTES);
  fs.writeFileSync(path.join(tmpDir, "catalog.json"), JSON.stringify({
    version: 1,
    items: [
      { id: "g_risa", archivo: "risa.gif", categoria: "general", tags: ["jaja", "risa"], emociones: ["RISAS"] },
      { id: "a_beso", archivo: "beso.gif", categoria: "adulto", tags: ["beso", "noche"], emociones: ["COQUETO"] }
    ]
  }));

  try {
    // Modo normal: jamás selecciona categoría adulto aunque coincida el tag
    const noAdulto = gifsChat.seleccionarGifChat({
      mensaje: "mandame un beso esta noche",
      respuesta: "buenas noches",
      emocion: "COQUETO",
      modoAdulto: false,
      catalogDir: tmpDir,
      persistir: false
    });
    assert.equal(noAdulto, null);

    // Modo normal: sí selecciona categoría general
    const gen = gifsChat.seleccionarGifChat({
      mensaje: "jaja qué buena risa",
      respuesta: "jajaja tal cual",
      emocion: "RISAS",
      modoAdulto: false,
      catalogDir: tmpDir,
      persistir: false
    });
    assert.ok(gen);
    assert.equal(gen.categoria, "general");
    assert.equal(gen.url, "/media/chat-gifs/general/risa.gif");

    // Modo adulto activo: sí puede seleccionar categoría adulto
    const adult = gifsChat.seleccionarGifChat({
      mensaje: "mandame un beso esta noche",
      respuesta: "acá va",
      emocion: "COQUETO",
      modoAdulto: true,
      catalogDir: tmpDir,
      persistir: false
    });
    assert.ok(adult);
    assert.equal(adult.categoria, "adulto");
    assert.equal(adult.url, "/media/chat-gifs/adulto/beso.gif");

    // Anti path traversal en resolverArchivoGifChat
    assert.ok(gifsChat.resolverArchivoGifChat("general", "risa.gif", tmpDir));
    assert.equal(gifsChat.resolverArchivoGifChat("general", "../adulto/beso.gif", tmpDir), null);
    assert.equal(gifsChat.resolverArchivoGifChat("../etc", "passwd", tmpDir), null);
    assert.equal(gifsChat.resolverArchivoGifChat("otro", "risa.gif", tmpDir), null);
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});
