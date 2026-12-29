import test from "node:test";
import assert from "node:assert/strict";
import crypto from "node:crypto";
import gestor from "../memoria/gestorMemorias.js";
import memoriaConversacional from "../memoria/memoriaConversacional.js";
import datosUsuario from "../memoria/datosUsuario.js";
import { construirContextoLLM } from "../orquestador/gestorContextoLLM.js";
import orquestadorChat from "../orquestador/orquestadorChat.js";

const uid = (p) => `${p}-${crypto.randomBytes(5).toString("hex")}`;

test("borrado: no vuelve por la extracción automática ni por una copia vieja en memoria_llm", () => {
  const u = uid("borrado-mirror");
  memoriaConversacional.registrar(u, "Me gusta el ajedrez y mi perro se llama Toby");
  const gustos = gestor.listar(u).filter(r => r.categoria === "gustos");
  const hechos = gestor.listar(u).filter(r => r.categoria === "hechos");
  assert.ok(gustos.length && hechos.length);
  const idGusto = gustos.find(r => r.valor === "ajedrez").id;
  const idHecho = hechos.find(r => /Toby/.test(r.valor)).id;
  assert.equal(gestor.borrar(u, idGusto), true);
  assert.equal(gestor.borrar(u, idHecho), true);
  assert.equal(gestor.borrados(u).length, 2);

  // El usuario lo vuelve a decir en un mensaje normal: no revive solo.
  memoriaConversacional.registrar(u, "Me gusta el ajedrez y mi perro se llama Toby");
  assert.deepEqual(memoriaConversacional.obtener(u).gustos, []);
  assert.equal(memoriaConversacional.obtener(u).hechos.some(h => /Toby/.test(h)), false);
  assert.deepEqual(gestor.listar(u).filter(r => r.categoria === "gustos"), []);
  assert.equal(gestor.listar(u).some(r => /Toby/.test(r.valor)), false);

  // Un módulo viejo reescribe los campos históricos con el valor borrado: el gestor lo limpia y no lo lista.
  memoriaConversacional.actualizarCampos(u, { gustos: ["ajedrez", "cine"], hechos: ["mi perro se llama Toby (dicho el 2026-10-01)", "trabajo de contador (dicho el 2026-10-01)"] });
  assert.deepEqual(gestor.listar(u).filter(r => r.categoria === "gustos").map(r => r.valor), ["cine"]);
  assert.deepEqual(gestor.listar(u).filter(r => r.categoria === "hechos").map(r => r.valor), ["trabajo de contador"]);
  assert.deepEqual(memoriaConversacional.obtener(u).gustos, ["cine"]);
  assert.equal(memoriaConversacional.obtener(u).hechos.some(h => /Toby/.test(h)), false);

  // Si el usuario lo agrega explícitamente, sí vuelve (y se limpia el tombstone).
  const nuevo = gestor.agregar(u, { categoria: "gustos", valor: "ajedrez" });
  assert.equal(nuevo.valor, "ajedrez");
  assert.ok(gestor.listar(u).some(r => r.id === nuevo.id));
  assert.equal(gestor.esBorrado(u, "gustos", "ajedrez"), false);
});

test("borrado: corregir un recuerdo borra el valor viejo (no vuelve por una copia anterior)", () => {
  const u = uid("borrado-corrige");
  const viejo = gestor.agregar(u, { categoria: "ciudad", valor: "Rosario" });
  const nuevo = gestor.editar(u, viejo.id, { valor: "Córdoba" });
  assert.equal(nuevo.valor, "Córdoba");
  assert.equal(gestor.esBorrado(u, "ciudad", "Rosario"), true);
  memoriaConversacional.actualizarCampos(u, { ciudad: "Rosario" });
  assert.deepEqual(gestor.listar(u).map(r => r.valor), ["Córdoba"]);
  assert.equal(memoriaConversacional.obtener(u).ciudad, "Córdoba");
});

test("borrado: no vuelve por el historial ni por memoriaPersistente en el contexto del LLM", async () => {
  const u = uid("borrado-ctx");
  datosUsuario.crear(u);
  datosUsuario.actualizar(u, { identidad: { nombre: "Toby", apodo: "Toby" }, intereses: ["ajedrez", "cine"] });
  const nombre = gestor.agregar(u, { categoria: "nombre", valor: "Toby" });
  const gusto = gestor.agregar(u, { categoria: "gustos", valor: "ajedrez" });
  assert.equal(gestor.borrar(u, nombre.id), true);
  assert.equal(gestor.borrar(u, gusto.id), true);

  // La ficha del usuario (que vive en memoriaPersistente) tampoco conserva lo borrado.
  const perfil = datosUsuario.obtener(u);
  assert.equal(perfil.identidad.nombre, null);
  assert.equal(perfil.intereses.includes("ajedrez"), false);
  assert.equal(perfil.intereses.includes("cine"), true);

  const fuentes = {
    datosUsuario,
    memoriaPersistente: {
      relevantes() {
        return [
          { texto: "Le gusta el ajedrez", categoria: "preferencias", importancia: 3, timestamp: 10 },
          { texto: "Le gusta el cine", categoria: "preferencias", importancia: 3, timestamp: 10 }
        ];
      }
    },
    recuerdosImportantes: { obtenerTodos() { return {}; } },
    historialConversacion: {
      obtenerHistorial() {
        return [
          { tipo: "usuario", mensaje: "Me gusta el ajedrez y me llamo Toby", timestamp: 20 },
          { tipo: "usuario", mensaje: "Me gusta el cine", timestamp: 20 }
        ];
      }
    },
    codigoMemoria: { buscarArchivos() { return []; } },
    documentosFiscales: { listarDocumentos() { return []; } }
  };

  const porPreferencias = await construirContextoLLM({
    userId: u, fuentes,
    mensajeUsuario: "¿Qué habíamos hablado de lo que me gusta? te conté de mis preferencias"
  });
  const texto = JSON.stringify(porPreferencias);
  assert.equal(/ajedrez/i.test(texto), false, "ni memoriaPersistente ni historial traen el gusto borrado");
  assert.equal(/Toby/i.test(texto), false, "el nombre borrado tampoco vuelve por el historial");
  assert.ok(texto.includes("cine"), "lo que no se borró sigue disponible");

  const porNombre = await construirContextoLLM({ userId: u, fuentes, mensajeUsuario: "¿Cuál era mi nombre?" });
  assert.equal(porNombre.perfil?.nombre ?? null, null);
  assert.equal(JSON.stringify(porNombre).includes("Toby"), false);
  assert.deepEqual(porNombre.perfil?.intereses || [], ["cine"]);
});

test("borrado: no vuelve por la sincronización con el celular (memoriaLocal vieja) ni contamina el espejo", async () => {
  const u = uid("borrado-phone");
  const gusto = gestor.agregar(u, { categoria: "gustos", valor: "ajedrez" });
  const hecho = gestor.agregar(u, { categoria: "hechos", valor: "mi perro se llama Toby" });
  assert.equal(gestor.borrar(u, gusto.id), true);
  assert.equal(gestor.borrar(u, hecho.id), true);

  const memoriaLocal = {
    source: "android_local_primary",
    recentConversation: [],
    gustos: ["ajedrez", "cine"],
    disgustos: [],
    persistentMemories: [{ text: "Le gusta el ajedrez", timestamp: 1 }],
    importantMemories: [{ text: "mi perro se llama Toby", timestamp: 2 }]
  };
  const r = await orquestadorChat("hola", { userId: u, memoriaLocal });
  assert.equal(/ajedrez/i.test(r.debug.contexto), false, "el gusto borrado que reenvía el teléfono no entra al contexto");
  assert.equal(/Toby/i.test(r.debug.contexto), false, "el hecho borrado que reenvía el teléfono no entra al contexto");
  assert.match(r.debug.contexto, /cine/);
  assert.ok(Array.isArray(r.memoriasBorradas) && r.memoriasBorradas.length >= 2, "el servidor informa los borrados para que el teléfono los limpie");
  assert.equal(JSON.stringify(r).includes("Le gusta el ajedrez"), false);

  // El mensaje del usuario reafirma lo borrado: no se re-guarda ni en el espejo ni en el delta para el teléfono.
  const r2 = await orquestadorChat("Me gusta el ajedrez y mi perro se llama Toby", { userId: u, memoriaLocal: { ...memoriaLocal, gustos: [], persistentMemories: [], importantMemories: [] } });
  assert.equal(JSON.stringify(r2.memoriaLocalDelta || {}).includes("ajedrez"), false);
  assert.equal(/Toby/i.test(JSON.stringify(r2.memoriaLocalDelta || {})), false);
  assert.deepEqual(memoriaConversacional.obtener(u).gustos, []);
  assert.equal(memoriaConversacional.obtener(u).hechos.some(h => /Toby/.test(h)), false);
  assert.deepEqual(gestor.listar(u), []);

  // Algo no borrado que manda el teléfono sigue funcionando normal.
  const r3 = await orquestadorChat("hola", { userId: u, memoriaLocal: { ...memoriaLocal, gustos: ["cine"], persistentMemories: [], importantMemories: [] } });
  assert.match(r3.debug.contexto, /cine/);
});
