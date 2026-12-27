from PIL import Image
import sys

src, dst = sys.argv[1], sys.argv[2]
im = Image.open(src).convert("RGB")
W, H = im.size
L3 = W  # image width = level^3
# per-channel levels = level^2 (L2), find L2 = cube root of total pixels
total = W * H
L2 = round(total ** (1/3))
assert L2 * L2 * L2 == total, (total, L2)

px = im.load()
# identity value v -> (r,g,b) input index, base L2, r fastest
# v = r + L2*g + L2^2*b ; x = v % L3, y = v // L3
SIZE = 32
lines = ["# Converted from HaldCLUT (CC0, sguyader/FilmSim)", "LUT_3D_SIZE %d" % SIZE]
inv = 1.0 / (L2 - 1)
for b in range(SIZE):
    bi = round(b / (SIZE - 1) * (L2 - 1))
    for g in range(SIZE):
        gi = round(g / (SIZE - 1) * (L2 - 1))
        for r in range(SIZE):
            ri = round(r / (SIZE - 1) * (L2 - 1))
            v = ri + L2 * gi + L2 * L2 * bi
            x, y = v % L3, v // L3
            c = px[x, y]
            lines.append("%.5f %.5f %.5f" % (c[0] / 255.0, c[1] / 255.0, c[2] / 255.0))
open(dst, "w").write("\n".join(lines) + "\n")
print("ok", dst, len(lines))
