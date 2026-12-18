import os
from PIL import Image, ImageDraw

res_dir = "app/src/main/res"

def draw_simple_logo(size=512, transparent_bg=False):
    bg_color = (0, 0, 0, 0) if transparent_bg else (22, 27, 34, 255)
    img = Image.new("RGBA", (size, size), bg_color)
    draw = ImageDraw.Draw(img)

    pad = int(size * 0.08)
    stroke = max(4, int(size * 0.035))
    draw.ellipse([pad, pad, size - pad, size - pad], fill=(30, 36, 46, 255), outline=(255, 77, 136, 255), width=stroke)

    cx = size // 2
    cy = size // 2
    cw = int(size * 0.10)
    wick_w = max(3, int(size * 0.025))

    x1 = cx - int(size * 0.17)
    draw.line([(x1, cy - int(size * 0.14)), (x1, cy + int(size * 0.22))], fill=(255, 77, 136, 255), width=wick_w)
    draw.rounded_rectangle([x1 - cw // 2, cy - int(size * 0.05), x1 + cw // 2, cy + int(size * 0.14)], radius=8, fill=(255, 77, 136, 255))

    x2 = cx
    draw.line([(x2, cy - int(size * 0.22)), (x2, cy + int(size * 0.16))], fill=(255, 200, 60, 255), width=wick_w)
    draw.rounded_rectangle([x2 - cw // 2, cy - int(size * 0.14), x2 + cw // 2, cy + int(size * 0.08)], radius=8, fill=(255, 200, 60, 255))

    x3 = cx + int(size * 0.17)
    draw.line([(x3, cy - int(size * 0.28)), (x3, cy + int(size * 0.08))], fill=(46, 213, 115, 255), width=wick_w)
    draw.rounded_rectangle([x3 - cw // 2, cy - int(size * 0.20), x3 + cw // 2, cy - int(size * 0.01)], radius=8, fill=(46, 213, 115, 255))

    pts = [
        (cx - int(size * 0.26), cy + int(size * 0.16)),
        (cx - int(size * 0.08), cy + int(size * 0.06)),
        (cx + int(size * 0.08), cy - int(size * 0.06)),
        (cx + int(size * 0.26), cy - int(size * 0.18)),
    ]
    draw.line(pts, fill=(255, 255, 255, 240), width=max(4, int(size * 0.028)), joint="curve")
    return img

base_img = draw_simple_logo(512, transparent_bg=False)
sizes = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
}
for folder, sz in sizes.items():
    out_dir = os.path.join(res_dir, folder)
    os.makedirs(out_dir, exist_ok=True)
    resized = base_img.resize((sz, sz), Image.Resampling.LANCZOS)
    resized.save(os.path.join(out_dir, "ic_launcher.png"), "PNG")
    resized.save(os.path.join(out_dir, "ic_launcher_round.png"), "PNG")

fg_canvas = Image.new("RGBA", (432, 432), (0, 0, 0, 0))
safe_img = draw_simple_logo(300, transparent_bg=True)
fg_canvas.paste(safe_img, (66, 66), safe_img)
fg_canvas.save(os.path.join(res_dir, "mipmap-xxxhdpi", "ic_launcher_foreground.png"), "PNG")
print("Logo Kurumi Alert v9.1 berhasil dibuat!")
