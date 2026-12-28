ME2 — Catálogo de GIFs del chat principal
=========================================

El mismo orquestador del chat que gestiona la galería de clips del avatar
elige cuándo enviar un GIF animado dentro de la conversación.

Carpetas:
- backend/media/chat-gifs/general/  -> GIFs generales (saludos, risas, guiños, reacciones)
- backend/media/chat-gifs/adulto/   -> GIFs exclusivos de MODO ADULTO (solo se habilitan cuando modoAdulto === true)

Cómo agregar tus GIFs sin tocar código:
1. Copiá tus archivos .gif o .webp dentro de general/ o adulto/.
2. Agregá cada archivo al array "items" de backend/media/chat-gifs/catalog.json:

{
  "version": 1,
  "items": [
    {
      "id": "risa_01",
      "archivo": "risa_01.gif",
      "categoria": "general",
      "tags": ["jaja", "risa", "gracioso"],
      "emociones": ["RISAS", "AFECTO"]
    },
    {
      "id": "adulto_guiño_01",
      "archivo": "adulto_guino_01.gif",
      "categoria": "adulto",
      "tags": ["beso", "noche", "caliente"],
      "emociones": ["AFECTO", "COQUETO"]
    }
  ]
}

3. Reiniciá o simplemente dejá correr el backend: el catálogo se lee automáticamente.
