import HttpError from "../utils/httpError.js";

async function fetchJson(url, opciones = {}) {
  const respuesta = await fetch(url, { signal: AbortSignal.timeout(opciones.timeoutMs || 8000) });
  const raw = await respuesta.text();
  const data = raw ? JSON.parse(raw) : null;
  if (!respuesta.ok || data?.status === "error") {
    throw new HttpError(respuesta.status || 502, data?.message || "No se pudieron obtener noticias", data);
  }
  return data;
}

function mapArticulos(data) {
  const articulos = Array.isArray(data?.articles) ? data.articles : [];
  return articulos.map(articulo => ({
    titulo: articulo.title,
    descripcion: articulo.description,
    link: articulo.url,
    fecha: articulo.publishedAt,
    fuente: articulo?.source?.name || null,
    imagen: articulo.urlToImage || null
  })).filter(a => a.titulo);
}

export async function obtenerNoticias(ciudad = "", categorias = [], opciones = {}) {
  const apiKey = String(process.env.NEWS_API_KEY || "").trim();
  if (!apiKey) {
    throw new HttpError(503, "NEWS_API_KEY no está configurado");
  }

  // top-headlines country=ar often returns 0 on free tier; try it first, then everything.
  const headlines = new URL("https://newsapi.org/v2/top-headlines");
  headlines.searchParams.set("pageSize", "5");
  headlines.searchParams.set("country", "ar");
  headlines.searchParams.set("apiKey", apiKey);
  if (categorias.length > 0) {
    headlines.searchParams.set("q", categorias.join(" OR "));
  } else if (ciudad) {
    headlines.searchParams.set("q", ciudad);
  }

  let mapped = [];
  try {
    mapped = mapArticulos(await fetchJson(headlines, opciones));
  } catch {
    mapped = [];
  }

  if (mapped.length === 0) {
    const everything = new URL("https://newsapi.org/v2/everything");
    everything.searchParams.set("pageSize", "5");
    everything.searchParams.set("language", "es");
    everything.searchParams.set("sortBy", "publishedAt");
    everything.searchParams.set("apiKey", apiKey);
    const qParts = [];
    if (categorias.length > 0) qParts.push(categorias.join(" OR "));
    if (ciudad) qParts.push(ciudad);
    if (qParts.length === 0) qParts.push("Argentina OR Buenos Aires");
    everything.searchParams.set("q", qParts.join(" "));
    mapped = mapArticulos(await fetchJson(everything, opciones));
  }

  return mapped;
}

export function generarMensajePush(noticia) {
  if (!noticia) return "";
  return `${noticia.titulo}${noticia.descripcion ? ` - ${noticia.descripcion}` : ""}`;
}

export default {
  obtenerNoticias,
  generarMensajePush
};
