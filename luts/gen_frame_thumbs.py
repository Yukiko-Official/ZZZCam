# -*- coding: utf-8 -*-
"""预生成 22 张边框卡片缩略图（352x200 透明底 PNG）到 res/drawable-nodpi/
直接用原透明底素材按比例 fit 进卡片（横版铺满，竖版居中），保留透明通道。
"""
import glob, os
from PIL import Image

RES = r"D:/WBPRO/ZZZCam/app/src/main/res/drawable-nodpi"
W, H = 352, 200

for p in sorted(glob.glob(os.path.join(RES, "frame_*.png"))):
    name = os.path.splitext(os.path.basename(p))[0]  # frame_xxx
    art = Image.open(p).convert("RGBA")
    s = min(W / art.width, H / art.height)
    aw, ah = round(art.width * s), round(art.height * s)
    art = art.resize((aw, ah), Image.LANCZOS)
    out = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    out.paste(art, ((W - aw) // 2, (H - ah) // 2), art)
    out.save(os.path.join(RES, "thumb_%s.png" % name))
    print("thumb_%s.png (%dx%d)" % (name, aw, ah))
