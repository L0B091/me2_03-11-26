ME2 — Avatares animados para los 4 agentes de Proyectos
=======================================================

Colocá tus archivos animados (WebP animado o GIF, o PNG estático) en esta carpeta:
  android/app/src/main/assets/agent_avatars/

Convención de nombres (automática, sin tocar código Kotlin):

1. Agente Orquestador de Proyectos (orquestador):
   - orquestador_idle.webp    (o orquestador_idle.gif)    -> estado en espera / reposo
   - orquestador_working.webp (o orquestador_working.gif) -> estado trabajando
   - orquestador.webp / orquestador.gif / orquestador.png -> archivo único (fallback)

2. Agente Backend (backend):
   - backend_idle.webp        (o backend_idle.gif)
   - backend_working.webp     (o backend_working.gif)
   - backend.webp / backend.gif / backend.png

3. Agente Frontend (frontend):
   - frontend_idle.webp       (o frontend_idle.gif)
   - frontend_working.webp    (o frontend_working.gif)
   - frontend.webp / frontend.gif / frontend.png

4. Agente Publicidad (publicidad):
   - publicidad_idle.webp     (o publicidad_idle.gif)
   - publicidad_working.webp  (o publicidad_working.gif)
   - publicidad.webp / publicidad.gif / publicidad.png

Prioridad de carga:
- Si el agente está WORKING: <rol>_working.webp -> <rol>_working.gif -> <rol>_idle.webp -> <rol>_idle.gif -> <rol>.webp -> <rol>.gif -> <rol>.png.
- Si el agente está IDLE:    <rol>_idle.webp -> <rol>_idle.gif -> <rol>.webp -> <rol>.gif -> <rol>.png.
- Si todavía no hay archivo en esta carpeta para ese rol, la app usa el ícono animado Canvas integrado por defecto.
