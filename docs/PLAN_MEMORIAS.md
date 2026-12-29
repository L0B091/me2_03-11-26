# Plan de memorias

Rama: `memorias`. Trabajar de a un paso por vez: leer este archivo, hacer solo el primer paso sin marcar, correr los tests de ese paso, marcarlo, hacer commit y push, avisar en dos líneas y frenar.

- [x] 1. Backend: `backend/memoria/gestorMemorias.js` sobre `memoriaConversacional.js`. Listar, agregar, editar y borrar recuerdos uno por uno (nombre, ciudad, gustos, disgustos, hechos), con id estable, fecha, origen (yo o ME2) y escritura segura. Migrar los datos actuales sin perder nada. Tests.
- [ ] 2. Backend: `GET/POST /api/memorias` y `PATCH/DELETE /api/memorias/:id` con `requireAuth`. El usuario sale siempre de la sesión, nunca del body. Validar largo y tipo. Sin exigir Premium. Test: un usuario no ve ni toca lo de otro.
- [ ] 3. Backend: un recuerdo borrado no vuelve por el historial, `memoriaPersistente` ni la sincronización con el celular. Tests.
- [ ] 4. Gestión autónoma, activa por defecto en `orquestador/orquestadorChat.js`: tras cada mensaje mío, el modelo local decide si agrega, corrige o borra un recuerdo, aunque no use frases fijas. JSON validado; si es inválido, no toca nada. Corre después de responder, para no demorar el chat. Sin duplicados, claves, tarjetas ni datos pasajeros. Tests.
- [ ] 5. Si pido recordar, corregir o borrar algo, se hace antes de contestar y solo confirma si salió bien; si es ambiguo, pregunta. El siguiente mensaje y las notificaciones usan lo actualizado. Test de punta a punta: cuento un dato sin decir "recordá", lo usa, lo corrijo, lo borro y no vuelve.
- [ ] 6. Android: métodos de `/api/memorias` en `Me2BackendClient.kt`, con la misma autenticación o `X-ME2-Device-Id` que el resto. Tests.
- [ ] 7. Android: `ImageButton memoriasButton` a la izquierda de `clearChatButton` (la escoba) en `activity_main.xml`, con el mismo tamaño, padding y fondo, y `contentDescription` "Memorias". Ícono vector `ic_memorias`: cerebro de líneas finas, con el color y trazo de `ic_clear_b3`. Nada en la bitácora. Abre una pantalla con las memorias por categoría.
- [ ] 8. Android: agregar, editar y borrar cada memoria, con confirmación al borrar. Carga, lista vacía, error y sin conexión. Si falla, no mostrar el cambio como guardado. El teclado no tapa el campo que edito.
- [ ] 9. Android: incluir las notas persistentes e importantes de `LocalMemoryStore.kt`. Celular y servidor quedan iguales, y `applyBackendFacts` no revive lo borrado. Tests.
- [ ] 10. Correr `npm test` en backend y `./gradlew testDebugUnitTest` en segundo plano con setsid nohup y log en `/tmp/me2-memorias.log`.
- [ ] 11. Leer ese log, corregir lo que falle y decirme qué quedó hecho, qué falta y el último commit subido.
