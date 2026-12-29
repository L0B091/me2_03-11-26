import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import storage from "../utils/jsonStorage.js";
import memoriaConversacional from "../memoria/memoriaConversacional.js";
import gestor from "../memoria/gestorMemorias.js";

const uid = (p) => `${p}-${crypto.randomBytes(5).toString("hex")}`;
const archivo = (u) => path.join(storage.DATA_DIR, "memoria_llm", `${u}.json`);

test("gestor: migra los datos actuales sin perder nada y con ids estables", () => {
  const u = uid("gestor-migra");
  storage.writeUserData("memoria_llm", u, {
    userId: u,
    nombre: "Emanuel",
    ciudad: "Rosario",
    ubicacion: { lat: -32.95, lon: -60.65, ciudad: "Rosario" },
    gustos: ["ajedrez", "asado"],
    disgustos: ["mariscos"],
    hechos: ["mi perro se llama Toby (dicho el 2026-10-01)", "trabajo de contador (dicho el 2026-10-02)"],
    onboarding: { pendiente: null, horaConfirmada: true },
    actualizado: "2026-10-03T12:00:00.000Z"
  });

  const lista = gestor.listar(u);
  assert.equal(lista.length, 7);
  assert.deepEqual(lista.map(r => r.categoria).sort(), ["ciudad", "disgustos", "gustos", "gustos", "hechos", "hechos", "nombre"]);
  for (const r of lista) {
    assert.ok(r.id && typeof r.id === "string");
    assert.equal(r.origen, "yo");
    assert.ok(Number.isFinite(Date.parse(r.fecha)));
    assert.ok(Number.isFinite(Date.parse(r.actualizado)));
  }
  const hechos = lista.filter(r => r.categoria === "hechos");
  assert.deepEqual(hechos.map(r => r.valor).sort(), ["mi perro se llama Toby", "trabajo de contador"]);
  assert.equal(hechos.find(r => r.valor === "mi perro se llama Toby").fecha.slice(0, 10), "2026-10-01");

  // Los campos históricos siguen ahí, con el formato de siempre y sin tocar el resto del archivo.
  const disco = JSON.parse(fs.readFileSync(archivo(u), "utf8"));
  assert.equal(disco.nombre, "Emanuel");
  assert.equal(disco.ciudad, "Rosario");
  assert.deepEqual(disco.gustos, ["ajedrez", "asado"]);
  assert.deepEqual(disco.disgustos, ["mariscos"]);
  assert.deepEqual(disco.hechos, ["mi perro se llama Toby (dicho el 2026-10-01)", "trabajo de contador (dicho el 2026-10-02)"]);
  assert.deepEqual(disco.ubicacion, { lat: -32.95, lon: -60.65, ciudad: "Rosario" });
  assert.equal(disco.onboarding.horaConfirmada, true);
  assert.equal(disco.recuerdos.length, 7);

  // Releer no duplica ni cambia ids; migrar de nuevo es idempotente.
  const otra = gestor.listar(u);
  assert.deepEqual(otra.map(r => r.id), lista.map(r => r.id));
  assert.deepEqual(gestor.migrar(u).map(r => r.id), lista.map(r => r.id));
  assert.equal(JSON.parse(fs.readFileSync(archivo(u), "utf8")).recuerdos.length, 7);
});

test("gestor: agrega, edita y borra recuerdos uno por uno y espeja los campos históricos", () => {
  const u = uid("gestor-crud");
  memoriaConversacional.actualizarCampos(u, { nombre: "Ana", gustos: ["tenis"] });

  const r = gestor.agregar(u, { categoria: "gustos", valor: "  cine   de terror ", origen: "ME2" });
  assert.match(r.id, /^rec_/);
  assert.equal(r.valor, "cine de terror");
  assert.equal(r.origen, "ME2");
  assert.ok(Number.isFinite(Date.parse(r.fecha)));
  assert.deepEqual(gestor.listar(u).find(x => x.id === r.id), r);
  assert.deepEqual(memoriaConversacional.obtener(u).gustos, ["tenis", "cine de terror"]);

  // Duplicado (aunque cambien mayúsculas/espacios): no crea otro.
  const dup = gestor.agregar(u, { categoria: "gustos", valor: "CINE DE TERROR" });
  assert.equal(dup.id, r.id);
  assert.equal(gestor.listar(u).filter(x => x.categoria === "gustos").length, 2);

  // Editar conserva id y fecha de creación, actualiza valor y fecha de edición.
  const editado = gestor.editar(u, r.id, { valor: "cine" });
  assert.equal(editado.id, r.id);
  assert.equal(editado.valor, "cine");
  assert.equal(editado.origen, "ME2");
  assert.equal(editado.fecha, r.fecha);
  assert.ok(editado.actualizado >= r.actualizado);
  assert.deepEqual(memoriaConversacional.obtener(u).gustos, ["tenis", "cine"]);

  // Editar a un valor que ya existe falla sin tocar nada.
  assert.throws(() => gestor.editar(u, r.id, { valor: "tenis" }), /Ya existe/);
  assert.equal(gestor.obtener(u, r.id).valor, "cine");

  // Borrar saca el recuerdo de la lista y del campo histórico; no vuelve al releer.
  assert.equal(gestor.borrar(u, r.id), true);
  assert.equal(gestor.borrar(u, r.id), false);
  assert.equal(gestor.obtener(u, r.id), null);
  assert.deepEqual(gestor.listar(u).map(x => x.valor), ["Ana", "tenis"]);
  assert.deepEqual(memoriaConversacional.obtener(u).gustos, ["tenis"]);
  assert.deepEqual(gestor.listar(u).map(x => x.valor), ["Ana", "tenis"]);
});

test("gestor: borrar nombre o ciudad deja el campo histórico en null y no revive", () => {
  const u = uid("gestor-singular");
  memoriaConversacional.actualizarCampos(u, { nombre: "Luis", ciudad: "Córdoba" });
  const nombre = gestor.listar(u).find(r => r.categoria === "nombre");
  const ciudad = gestor.listar(u).find(r => r.categoria === "ciudad");
  assert.ok(nombre && ciudad);
  assert.equal(gestor.borrar(u, nombre.id), true);
  assert.equal(gestor.borrar(u, ciudad.id), true);
  const mem = memoriaConversacional.obtener(u);
  assert.equal(mem.nombre, null);
  assert.equal(mem.ciudad, null);
  assert.deepEqual(gestor.listar(u), []);
});

test("gestor: valida categoría, tipo, largo, vacío y origen", () => {
  const u = uid("gestor-valida");
  assert.throws(() => gestor.agregar(u, { categoria: "mascota", valor: "x" }), /Categoría inválida/);
  assert.throws(() => gestor.agregar(u, { categoria: "gustos", valor: 123 }), /texto/);
  assert.throws(() => gestor.agregar(u, { categoria: "gustos", valor: "   " }), /vacío/);
  assert.throws(() => gestor.agregar(u, { categoria: "nombre", valor: "x".repeat(81) }), /81|80/);
  assert.throws(() => gestor.agregar(u, { categoria: "hechos", valor: "x".repeat(241) }), /240/);
  assert.throws(() => gestor.agregar(u, { categoria: "gustos", valor: "ok", origen: "otro" }), /Origen inválido/);
  assert.throws(() => gestor.agregar(u, { categoria: "gustos", valor: "a\u0000b" }), /caracteres inválidos/);
  assert.deepEqual(gestor.listar(u), []);
  assert.equal(gestor.agregar("", { categoria: "gustos", valor: "x" }), null);
  assert.equal(gestor.editar(u, "inexistente", { valor: "x" }), null);
  assert.equal(gestor.borrar(u, "inexistente"), false);
});

test("gestor: toma lo que agrega memoriaConversacional y respeta cambios externos", () => {
  const u = uid("gestor-reconcile");
  memoriaConversacional.registrar(u, "Me llamo Pedro, vivo en Mendoza y me gusta el mate");
  memoriaConversacional.registrar(u, "Recordá que mi perro se llama Toby");
  let lista = gestor.listar(u);
  assert.equal(lista.find(r => r.categoria === "nombre").valor, "Pedro");
  assert.equal(lista.find(r => r.categoria === "ciudad").valor, "Mendoza");
  assert.equal(lista.find(r => r.categoria === "gustos").valor, "mate");
  assert.match(lista.find(r => r.categoria === "hechos").valor, /mi perro se llama Toby/);
  assert.match(memoriaConversacional.obtener(u).hechos[0], /\(dicho el \d{4}-\d{2}-\d{2}\)$/);

  // Otro módulo corrige el nombre: se actualiza el recuerdo existente, no se duplica.
  memoriaConversacional.actualizarCampos(u, { nombre: "Pedro Gómez" });
  lista = gestor.listar(u);
  const nombres = lista.filter(r => r.categoria === "nombre");
  assert.equal(nombres.length, 1);
  assert.equal(nombres[0].valor, "Pedro Gómez");

  // Otro módulo cambia la lista de gustos: se refleja en los recuerdos.
  memoriaConversacional.actualizarCampos(u, { gustos: ["mate", "fútbol"] });
  lista = gestor.listar(u);
  assert.deepEqual(lista.filter(r => r.categoria === "gustos").map(r => r.valor), ["mate", "fútbol"]);

  // Un usuario no ve ni modifica lo de otro.
  const otro = uid("gestor-otro");
  assert.deepEqual(gestor.listar(otro), []);
  const ajeno = gestor.listar(u)[0];
  assert.equal(gestor.editar(otro, ajeno.id, { valor: "hackeado" }), null);
  assert.equal(gestor.borrar(otro, ajeno.id), false);
  assert.ok(gestor.obtener(u, ajeno.id));
});
