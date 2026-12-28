import fs from "fs";
import path from "path";

/**
 * Escritura atómica: escribe a un temporal en la misma carpeta y lo renombra encima del destino.
 * Si el proceso muere a mitad de escritura, el archivo anterior queda intacto (nunca queda JSON cortado).
 */
export function writeFileAtomic(filePath, data, encoding = "utf8") {
  const dir = path.dirname(filePath);
  const tmp = path.join(dir, `.${path.basename(filePath)}.${process.pid}.${Date.now()}.${Math.random().toString(16).slice(2)}.tmp`);
  try {
    fs.writeFileSync(tmp, data, encoding);
    fs.renameSync(tmp, filePath);
  } catch (error) {
    try { if (fs.existsSync(tmp)) fs.unlinkSync(tmp); } catch { /* ignorar */ }
    throw error;
  }
}

/**
 * Un archivo de memoria/historial existe pero no es JSON válido: se aparta como
 * <archivo>.corrupto-<fecha> (no se pierde ni se pisa en silencio) y se registra el error.
 */
export function apartarCorrupto(filePath, motivo) {
  try {
    if (!fs.existsSync(filePath)) return null;
    const destino = `${filePath}.corrupto-${new Date().toISOString().replace(/[:.]/g, "-")}`;
    fs.renameSync(filePath, destino);
    console.error(`[memoria] archivo ilegible apartado (${motivo}): ${filePath} -> ${destino}`);
    return destino;
  } catch (error) {
    console.error(`[memoria] no se pudo apartar archivo ilegible ${filePath}:`, error.message);
    return null;
  }
}

export default { writeFileAtomic, apartarCorrupto };
