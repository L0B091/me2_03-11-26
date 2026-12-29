#!/usr/bin/env python3
"""Convierte un pack aprobado de la galeria del widget en cuadros para la app.

Uso:
  python3 scripts/widget_pack_to_frames.py widget-gallery/01_musica [--action musica]

Entrada: maestros <pack>/<clip>.mp4 (entrada.mp4, var1.mp4, var2.mp4, ..., salida.mp4).
Salida:  android/app/src/main/res/drawable-nodpi/widget_<accion>_<clip>_fNN.webp
         (360x360, circular, esquinas transparentes, 6 fps).

Los cuadros salen de los fotogramas con piel mate ANTES de la cuantizacion de paleta del GIF
(mismas funciones que mkgif_v2.py, que vive junto al pack). Con --closed todos los clips usan el modo 'closed' (labios cerrados). Por defecto solo 'salida' lo usa
y en musica/salida se descarta el cuadro de indice 40, igual que en el GIF aprobado.
Luego regenera WidgetActionRegistry.kt (orden fijo: entrada, var1..varN, salida).
"""
import argparse, glob, os, re, subprocess, sys, tempfile, shutil
import numpy as np
from PIL import Image, ImageDraw

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SIZE = 360
DROP = {'musica': {'salida': [40]}}

def load_mkgif(pack):
    """Carga matte() de mkgif_v2.py sin ejecutar su conversion (el script corre al importarse)."""
    cands = [os.path.join(pack, 'mkgif_v2.py'), os.path.join(ROOT, 'widget-gallery/01_musica/mkgif_v2.py')]
    path = next((p for p in cands if os.path.exists(p)), None)
    if not path: sys.exit('mkgif_v2.py no encontrado')
    full = open(path).read()
    src = full[:full.index('\nsrc,out=')] + '\nCLOSED = False' + full[full.index('\ndef matte'):full.index('\nfr=[]')]
    sys.path.insert(0, os.path.dirname(path))
    g = {'__name__': 'mkgif_v2_lib'}
    exec(compile(src, path, 'exec'), g)
    return g

def clip_order(name):
    if name == 'entrada': return (0, 0)
    m = re.fullmatch(r'var(\d+)', name)
    if m: return (1, int(m.group(1)))
    if name == 'salida': return (2, 0)
    return None

def frames_of(g, mp4, clip, action='musica', closed=False):
    g['CLOSED'] = closed or clip == 'salida'
    tmp = tempfile.mkdtemp(prefix='wpf_')
    try:
        subprocess.run(['ffmpeg', '-loglevel', 'error', '-y', '-i', mp4, '-vf',
                        'fps=6,crop=min(iw\\,ih):min(iw\\,ih),scale=720:720:flags=lanczos', tmp + '/%03d.png'], check=True)
        M = Image.new('L', (1440, 1440), 0); ImageDraw.Draw(M).ellipse((0, 0, 1439, 1439), fill=255)
        M = M.resize((SIZE, SIZE), Image.LANCZOS)
        out = []
        for i, f in enumerate(sorted(glob.glob(tmp + '/*.png'))):
            if i in DROP.get(action, {}).get(clip, []):
                continue
            a = np.asarray(Image.open(f).convert('RGB'), np.float32)
            s = Image.fromarray(g['matte'](a).astype('uint8')).resize((SIZE, SIZE), Image.LANCZOS).convert('RGBA')
            s.putalpha(M)
            out.append(s)
        return out
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('pack')
    ap.add_argument('--action')
    ap.add_argument('--out', default=os.path.join(ROOT, 'android/app/src/main/res/drawable-nodpi'))
    ap.add_argument('--quality', type=int, default=90)
    ap.add_argument('--no-registry', action='store_true')
    ap.add_argument('--closed', action='store_true', help='labios cerrados en todos los clips')
    a = ap.parse_args()
    pack = a.pack.rstrip('/')
    action = a.action or re.sub(r'^\d+_', '', os.path.basename(pack))
    g = load_mkgif(pack)
    clips = []
    for mp4 in glob.glob(os.path.join(pack, '*.mp4')):
        name = os.path.splitext(os.path.basename(mp4))[0]
        if clip_order(name) is not None:
            clips.append((name, mp4))
    clips.sort(key=lambda c: clip_order(c[0]))
    if not clips: sys.exit('sin clips entrada/varN/salida en ' + pack)
    os.makedirs(a.out, exist_ok=True)
    total = 0
    for name, mp4 in clips:
        for old in glob.glob(os.path.join(a.out, 'widget_%s_%s_f*.webp' % (action, name))):
            os.remove(old)
        fr = frames_of(g, mp4, name, action, a.closed)
        size = 0
        for i, im in enumerate(fr):
            p = os.path.join(a.out, 'widget_%s_%s_f%02d.webp' % (action, name, i))
            im.save(p, 'WEBP', quality=a.quality, method=6)
            size += os.path.getsize(p)
        total += size
        print('%s/%s: %d cuadros, %.2f MB' % (action, name, len(fr), size / 1e6))
    print('%s: total %.2f MB' % (action, total / 1e6))
    if not a.no_registry:
        subprocess.run([sys.executable, os.path.join(HERE, 'widget_registry.py')], check=True)

if __name__ == '__main__':
    main()
