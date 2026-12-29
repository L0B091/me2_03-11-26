import numpy as np
from PIL import Image, ImageFilter
from scipy import ndimage

REF = None
def load(p, size=None):
    im = Image.open(p).convert('RGB')
    if size and im.size != size: im = im.resize(size, Image.LANCZOS)
    return np.asarray(im, np.float32)

def skin_candidate(im):
    R,G,B = im[...,0], im[...,1], im[...,2]
    return (R > G + 12) & (G >= B - 8) & (R > 80) & (R - B > 22) & (R < 245)

def region_prior(h, w):
    # central figure: face, neck, chest-hands. Exclude outer bokeh edges.
    yy, xx = np.mgrid[0:h, 0:w]
    cx = w*0.5
    # ellipse covering head+torso
    e = ((xx-cx)/(w*0.40))**2 + ((yy-h*0.55)/(h*0.62))**2 < 1
    return e

def mask_for(im):
    h,w = im.shape[:2]
    m = skin_candidate(im) & region_prior(h,w)
    m = ndimage.binary_opening(m, iterations=1)
    m = ndimage.binary_closing(m, iterations=2)
    # keep reasonably large components
    lab, n = ndimage.label(m)
    if n:
        sizes = ndimage.sum(m, lab, range(1, n+1))
        keep = np.zeros(n+1, bool)
        for i,s in enumerate(sizes, 1):
            if s > 150: keep[i] = True
        m = keep[lab]
    return m

def feather(m, r=6):
    im = Image.fromarray((m*255).astype(np.uint8))
    im = im.filter(ImageFilter.GaussianBlur(r))
    return np.asarray(im, np.float32)/255.0

def ref_stats():
    ref = load('pose_base_APROBADA.png', (720,720))
    m = mask_for(ref)
    return ref, m, ref[m].mean(0), ref[m].std(0)

def local_median_skin(im, m, size=21):
    # median over skin pixels: fill non-skin with nan-like via nearest? use median filter on luminance where non-skin replaced by local skin mean
    lum = im.mean(2)
    filled = lum.copy()
    if m.any():
        # replace non-skin with median of skin so filter isn't pulled by dark hair
        filled[~m] = np.median(lum[m])
    med = ndimage.median_filter(filled, size=size)
    return med

def correct(im, ref_mean, ref_std, strength=1.0):
    m = mask_for(im)
    if m.sum() < 500:
        return im, m
    mu = im[m].mean(0); sd = im[m].std(0) + 1e-3
    matched = (im - mu) / sd * ref_std + ref_mean
    # specular clamp on matched image, inside mask
    lum = matched.mean(2)
    med = local_median_skin(matched, m, 25)
    excess = lum - med
    # pixels much brighter than local median
    thr = 10.0
    w = np.clip((excess - thr) / 18.0, 0, 1) * m
    # pull toward local median color: scale rgb so luminance approaches median + small allowance
    target_lum = med + 6.0
    scale = np.ones_like(lum)
    bright = lum > 1
    scale[bright] = np.clip(target_lum[bright] / lum[bright], 0.55, 1.0)
    pulled = matched * (1 - w[...,None]) + matched * scale[...,None] * w[...,None]
    a = feather(m, 5)[...,None] * strength
    out = im*(1-a) + pulled*a
    return np.clip(out, 0, 255), m
