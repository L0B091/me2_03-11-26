#!/usr/bin/env python3
"""Genera WidgetActionRegistry.kt a partir de los cuadros widget_<accion>_<clip>_fNN.webp de drawable-nodpi.
Orden dentro de una accion: entrada, var1, var2, ... (numerico), salida."""
import glob, os, re
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, 'android/app/src/main/res/drawable-nodpi')
OUT = os.path.join(ROOT, 'android/app/src/main/java/com/me2/android/widget/WidgetActionRegistry.kt')

def clip_order(name):
    if name == 'entrada': return (0, 0)
    m = re.fullmatch(r'var(\d+)', name)
    if m: return (1, int(m.group(1)))
    if name == 'salida': return (2, 0)
    return (3, 0)

acts = {}
for p in glob.glob(os.path.join(RES, 'widget_*_f*.webp')):
    m = re.fullmatch(r'widget_([a-z0-9]+)_([a-z]+\d*)_f(\d+)\.webp', os.path.basename(p))
    if not m: continue
    acts.setdefault(m.group(1), {}).setdefault(m.group(2), []).append((int(m.group(3)), os.path.basename(p)[:-5]))

# Orden de la galeria (01_musica, 02_celular, ...); las acciones sin carpeta quedan al final.
order = {}
for d in glob.glob(os.path.join(ROOT, 'widget-gallery', '*')):
    m = re.fullmatch(r'(\d+)_(.+)', os.path.basename(d))
    if m and os.path.isdir(d):
        order[m.group(2)] = int(m.group(1))

def action_order(act):
    return (order.get(act, 10**6), act)

lines = ['package com.me2.android.widget', '', 'import com.me2.android.R', '',
         '/** GENERADO por scripts/widget_registry.py (via scripts/widget_pack_to_frames.py). No editar a mano.',
         ' *  Acciones del widget: cada una reproduce entrada, var1..varN (orden numerico) y salida, en bucle. */',
         'object WidgetActionRegistry {',
         '    val ACTIONS: List<WidgetAction> = listOf(']
for act in sorted(acts, key=action_order):
    lines.append('        WidgetAction("%s", listOf(' % act)
    for clip in sorted(acts[act], key=clip_order):
        fr = [n for _, n in sorted(acts[act][clip])]
        lines.append('            WidgetClip("%s", intArrayOf(' % clip)
        for k in range(0, len(fr), 6):
            lines.append('                ' + ', '.join('R.drawable.' + n for n in fr[k:k+6]) + ',')
        lines.append('            )),')
    lines.append('        )),')
lines += ['    )', '}', '']
open(OUT, 'w').write('\n'.join(lines))
print('registry:', ', '.join('%s(%d clips)' % (a, len(c)) for a, c in sorted(acts.items(), key=lambda kv: action_order(kv[0]))))
