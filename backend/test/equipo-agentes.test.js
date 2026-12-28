import test from "node:test";
import assert from "node:assert/strict";
import equipoAgentes, {
  AGENTES_PROYECTO,
  extraerPensamiento,
  extraerCambiosRepo,
  parsearPlanOrquestador,
  ejecutarEquipoProyecto,
  iniciarTrabajoEquipo,
  obtenerEstadoTrabajoEquipo,
  obtenerReportesPendientes,
  marcarReportesEntregados
} from "../modulos/proyectos/equipoAgentes.js";
import { redactar } from "../seguridad/http.js";

const PROYECTO_BASE = {
  id: "proj-dev-1",
  nombre: "App Dev ME2",
  descripcion: "App Android + API Node",
  repo: "L0B091/app-dev",
  notas: "Usar Kotlin y Express",
  historial: [],
  github: {
    readme: "# App Dev",
    archivos: ["server.js", "MainActivity.kt"],
    commits: ["abc123 init"],
    issues: [],
    contenidos: [{ ruta: "server.js", contenido: "console.log('hola');" }]
  }
};

test("roles: solo el Orquestador habla con el usuario; los 3 especialistas solo con el Orquestador", () => {
  assert.equal(AGENTES_PROYECTO.orquestador.hablaConUsuario, true);
  assert.equal(AGENTES_PROYECTO.backend.hablaConUsuario, false);
  assert.equal(AGENTES_PROYECTO.frontend.hablaConUsuario, false);
  assert.equal(AGENTES_PROYECTO.publicidad.hablaConUsuario, false);
});

test("extraerPensamiento quita <think>...</think> de la respuesta visible y resume para la traza", () => {
  const { limpio, pensamiento } = extraerPensamiento("<think>Primero reviso server.js y luego delego a backend.</think>Hola, ya coordiné al equipo.");
  assert.equal(limpio, "Hola, ya coordiné al equipo.");
  assert.match(pensamiento, /Primero reviso server\.js/);
  assert.doesNotMatch(limpio, /<think>/i);
});

test("redactar oculta tokens de GitHub (ghp_ y github_pat_)", () => {
  const out = redactar("token ghp_1234567890abcdef123456 y github_pat_abcdef1234567890");
  assert.doesNotMatch(out, /ghp_/);
  assert.doesNotMatch(out, /github_pat_/);
});

test("delegación secuencial a Backend, Frontend y Publicidad + web + GitHub propuesta + reporteAgentePrincipal", async () => {
  const llamadas = [];
  const snapshots = [];
  const mockLLM = async (messages) => {
    const sys = messages[0]?.content || "";
    llamadas.push(sys.slice(0, 60));
    if (sys.includes("AGENTE ORQUESTADOR") && sys.includes("<<<DELEGAR>>>")) {
      return {
        used: true,
        respuesta: [
          "<think>Necesito API en backend, pantalla en frontend y copy en publicidad.</think>",
          "<<<DELEGAR>>>",
          JSON.stringify({
            pensamiento: "Divido el trabajo entre Backend, Frontend y Publicidad.",
            delegaciones: [
              { agente: "backend", tarea: "Crear endpoint /api/ping en server.js", buscarWeb: "express healthcheck best practices", leerArchivos: ["server.js"] },
              { agente: "frontend", tarea: "Agregar botón de estado en MainActivity.kt" },
              { agente: "publicidad", tarea: "Armar 2 anuncios para desarrolladores", buscarWeb: "marketing app desarrolladores" }
            ]
          }),
          "<<<FIN_DELEGAR>>>"
        ].join("\n")
      };
    }
    if (sys.includes("AGENTE BACKEND")) {
      return {
        used: true,
        respuesta: [
          "<think>Agrego ruta /api/ping</think>",
          "Agregué el endpoint /api/ping con respuesta JSON.",
          '<<<ME2_ARCHIVO ruta="server.js" mensaje="Agregar /api/ping">>>',
          "app.get('/api/ping', (req, res) => res.json({ ok: true }));",
          "<<<FIN_ME2_ARCHIVO>>>"
        ].join("\n")
      };
    }
    if (sys.includes("AGENTE FRONTEND")) {
      return { used: true, respuesta: "Diseñé el indicador de estado en MainActivity.kt conectado a /api/ping." };
    }
    if (sys.includes("AGENTE PUBLICIDAD")) {
      return { used: true, respuesta: "Propuesta de copy: 'Programá desde el celu con tu equipo de agentes en ME2'." };
    }
    // Consolidación del Orquestador
    return {
      used: true,
      respuesta: [
        "Ya coordiné a todo el equipo: Backend armó el cambio en server.js, Frontend diseñó el indicador y Publicidad preparó el copy.",
        "<<<REPORTE_PRINCIPAL>>>En App Dev ME2, Backend propuso /api/ping, Frontend definió la UI y Publicidad armó los anuncios.<<<FIN_REPORTE_PRINCIPAL>>>"
      ].join("\n")
    };
  };

  const mockWeb = {
    buscarWeb: async (q) => ["[BÚSQUEDA WEB] Resultado para " + q + " — https://docs.example.dev/guide"],
    abrirUrl: async (url) => ({ ok: true, titulo: "Guía Dev", texto: "Mejores prácticas de Express y apps para devs.", url })
  };

  const userId = "test-equipo-" + Date.now();
  const res = await ejecutarEquipoProyecto({
    userId,
    mensaje: "Armemos /api/ping, la UI y un anuncio",
    proyecto: PROYECTO_BASE,
    llamarLLM: mockLLM,
    herramientasWeb: mockWeb,
    onUpdate: (s) => snapshots.push(s)
  });

  assert.equal(res.ok, true);
  assert.equal(res.delegaciones.length, 3);
  assert.deepEqual(res.delegaciones.map(d => d.agente), ["backend", "frontend", "publicidad"]);
  assert.equal(res.cambiosRepo.length, 1);
  assert.equal(res.cambiosRepo[0].ruta, "server.js");
  assert.equal(res.cambiosRepo[0].autoCommitAplicado, false);
  assert.equal(res.equipoEstado.orquestador.estado, "listo");
  assert.equal(res.equipoEstado.backend.estado, "listo");
  assert.equal(res.equipoEstado.frontend.estado, "listo");
  assert.equal(res.equipoEstado.publicidad.estado, "listo");
  assert.match(res.reporteAgentePrincipal, /App Dev ME2/);
  assert.doesNotMatch(res.respuesta, /<think>|<<<REPORTE_PRINCIPAL>>>/);

  // Traza incluye pensamiento, delegación, web y github
  assert.ok(res.traza.some(t => t.tipo === "pensamiento"));
  assert.ok(res.traza.some(t => t.tipo === "web" && t.meta?.dominio === "docs.example.dev"));
  assert.ok(res.traza.some(t => t.tipo === "github" && t.meta?.archivo === "server.js"));
  assert.ok(snapshots.length >= 4, "emite actualizaciones en vivo para polling");

  // Reporte persistido para el agente principal de ME2
  const pendientes = obtenerReportesPendientes(userId);
  assert.equal(pendientes.length, 1);
  assert.match(pendientes[0].resumen, /App Dev ME2/);
  const marcados = marcarReportesEntregados(userId, [pendientes[0].id]);
  assert.equal(marcados, 1);
  assert.equal(obtenerReportesPendientes(userId).length, 0);
});

test("watchdog: si un especialista devuelve vacío o se cuelga, el Orquestador lo reactiva y registra el reintento", async () => {
  let intentosBackend = 0;
  const mockLLM = async (messages) => {
    const sys = messages[0]?.content || "";
    if (sys.includes("<<<DELEGAR>>>")) {
      return {
        used: true,
        respuesta: '<<<DELEGAR>>>{"delegaciones":[{"agente":"backend","tarea":"Revisar esquema de datos"}]}<<<FIN_DELEGAR>>>'
      };
    }
    if (sys.includes("AGENTE BACKEND")) {
      intentosBackend++;
      if (intentosBackend === 1) {
        return { used: true, respuesta: "   " }; // estancado/vacío
      }
      return { used: true, respuesta: "Esquema revisado tras el aviso del watchdog: todo consistente." };
    }
    return { used: true, respuesta: "Backend completó la revisión tras la reactivación automática." };
  };

  const res = await ejecutarEquipoProyecto({
    userId: "test-wd-" + Date.now(),
    mensaje: "Revisá el esquema",
    proyecto: PROYECTO_BASE,
    llamarLLM: mockLLM,
    timeoutEspecialistaMs: 500
  });

  assert.equal(res.ok, true);
  assert.equal(intentosBackend, 2);
  assert.equal(res.delegaciones[0].watchdogReintentos, 1);
  assert.ok(res.traza.some(t => t.tipo === "watchdog" && t.estado === "listo"));
});

test("GitHub lectura con token y autoCommit opcional cuando el usuario lo habilita", async () => {
  const fetchCalls = [];
  const mockFetch = async (url, opts = {}) => {
    fetchCalls.push({ url, method: opts.method || "GET" });
    if ((opts.method || "GET") === "GET") {
      return {
        ok: true,
        status: 200,
        json: async () => ({
          encoding: "base64",
          content: Buffer.from("export const v = 1;", "utf8").toString("base64"),
          sha: "sha-prev-123"
        })
      };
    }
    return {
      ok: true,
      status: 200,
      json: async () => ({ commit: { sha: "commit-new-456" } })
    };
  };

  const mockLLM = async (messages) => {
    const sys = messages[0]?.content || "";
    if (sys.includes("<<<DELEGAR>>>")) {
      return {
        used: true,
        respuesta: '<<<DELEGAR>>>{"delegaciones":[{"agente":"backend","tarea":"Actualizar version.js","leerArchivos":["version.js"]}]}<<<FIN_DELEGAR>>>'
      };
    }
    if (sys.includes("AGENTE BACKEND")) {
      return {
        used: true,
        respuesta: 'Listo.\n<<<ME2_ARCHIVO ruta="version.js" mensaje="Bump version">>>\nexport const v = 2;\n<<<FIN_ME2_ARCHIVO>>>'
      };
    }
    return { used: true, respuesta: "Versión actualizada en GitHub." };
  };

  const res = await ejecutarEquipoProyecto({
    userId: "test-gh-" + Date.now(),
    mensaje: "Subí la versión a 2",
    proyecto: { ...PROYECTO_BASE, github: { ...PROYECTO_BASE.github, contenidos: [] } },
    githubToken: "ghp_secret_test_token_123456",
    autoCommit: true,
    llamarLLM: mockLLM,
    fetchImpl: mockFetch
  });

  assert.equal(res.ok, true);
  assert.equal(res.cambiosRepo.length, 1);
  assert.equal(res.cambiosRepo[0].autoCommitAplicado, true);
  assert.ok(fetchCalls.some(c => c.method === "GET" && c.url.includes("version.js")));
  assert.ok(fetchCalls.some(c => c.method === "PUT" && c.url.includes("version.js")));
});

test("trabajos asíncronos: iniciarTrabajoEquipo + obtenerEstadoTrabajoEquipo + aislamiento por usuario", async () => {
  const userId = "test-job-" + Date.now();
  const job = iniciarTrabajoEquipo({
    userId,
    mensaje: "Hola equipo",
    proyecto: PROYECTO_BASE,
    llamarLLM: async () => ({ used: true, respuesta: "Hola, soy el Orquestador. ¿Qué armamos hoy?" })
  });
  assert.ok(job.jobId);
  assert.equal(obtenerEstadoTrabajoEquipo("otro-usuario", job.jobId), null);

  let estado = null;
  for (let i = 0; i < 30; i++) {
    estado = obtenerEstadoTrabajoEquipo(userId, job.jobId);
    if (estado?.estado === "listo") break;
    await new Promise(r => setTimeout(r, 20));
  }
  assert.equal(estado?.estado, "listo");
  assert.match(estado.resultado.respuesta, /Orquestador/);
  assert.ok(estado.resultado.reporteAgentePrincipal);
});
