# -*- coding: utf-8 -*-
"""用样张预生成 6 张滤镜卡片缩略图（352x200 PNG）到 res/drawable-nodpi/"""
import glob, os
from PIL import Image

LUTS = {
    "none": None,
    "acros": "fuji_ACROS.cube",
    "velvia": "fuji_VELVIA.cube",
    "astia": "fuji_ASTIA.cube",
    "classic_neg": "fuji_CLASSIC_NEG.cube",
    "nostalgic_neg": "fuji_NOSTALGIC_NEG.cube",
}
OUT = r"D:/WBPRO/ZZZCam/app/src/main/res/drawable-nodpi"
W, H = 352, 200

def load_cube(p):
    size, data = 0, []
    for line in open(p):
        line = line.strip()
        if not line or line.startswith('#'): continue
        t = line.split()
        if t[0] == 'LUT_3D_SIZE': size = int(t[1]); continue
        if len(t) == 3:
            try: data.append(tuple(map(float, t)))
            except: pass
    return size, data

def trilinear(size, data, r, g, b):
    # 输入 0..255
    fx, fy, fz = r/255*(size-1), g/255*(size-1), b/255*(size-1)
    x0, y0, z0 = int(fx), int(fy), int(fz)
    if x0 > size-2: x0 = size-2
    if y0 > size-2: y0 = size-2
    if z0 > size-2: z0 = size-2
    dx, dy, dz = fx-x0, fy-y0, fz-z0
    def at(i, j, k):
        t = data[(k*size + j)*size + i]
        return t[0], t[1], t[2]
    out = [0.0, 0.0, 0.0]
    for ch in range(3):
        c000 = at(x0, y0, z0)[ch];   c100 = at(x0+1, y0, z0)[ch]
        c010 = at(x0, y0+1, z0)[ch]; c110 = at(x0+1, y0+1, z0)[ch]
        c001 = at(x0, y0, z0+1)[ch]; c101 = at(x0+1, y0, z0+1)[ch]
        c011 = at(x0, y0+1, z0+1)[ch]; c111 = at(x0+1, y0+1, z0+1)[ch]
        c00 = c000+(c100-c000)*dx; c10 = c010+(c110-c010)*dx
        c01 = c001+(c101-c001)*dx; c11 = c011+(c111-c011)*dx
        c0 = c00+(c10-c00)*dy; c1 = c01+(c11-c01)*dy
        out[ch] = c0+(c1-c0)*dz
    return out

src = Image.open(r"D:/WBPRO/ZZZCam/luts/sample.jpg")
# cover 裁剪到卡片比例
s = max(W/src.width, H/src.height)
sw, sh = round(src.width*s), round(src.height*s)
src = src.resize((sw, sh), Image.LANCZOS)
src = src.crop(((sw-W)//2, (sh-H)//2, (sw-W)//2+W, (sh-H)//2+H))

os.makedirs(OUT, exist_ok=True)
for name, lut in LUTS.items():
    if lut is None:
        src.save(os.path.join(OUT, "thumb_filter_%s.png" % name))
        print("thumb_filter_%s.png (原图)" % name)
        continue
    size, data = load_cube(os.path.join(r"D:/WBPRO/ZZZCam/luts", lut))
    px = src.load()
    dst = src.copy()
    dp = dst.load()
    for y in range(H):
        for x in range(W):
            r, g, b = px[x, y][:3]
            o = trilinear(size, data, r, g, b)
            dp[x, y] = (min(max(int(o[0]*255),0),255),
                        min(max(int(o[1]*255),0),255),
                        min(max(int(o[2]*255),0),255))
    dst.save(os.path.join(OUT, "thumb_filter_%s.png" % name))
    print("thumb_filter_%s.png" % name)
