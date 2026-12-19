#!/usr/bin/env python3
"""Adapt the user-supplied Gemini artwork to Android icons (requires Pillow)."""
import math
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / 'app/src/main/res'
BACKGROUND = '#76b897'
SIZE = 432  # 108dp at xxxhdpi


def artwork():
    source = Image.open(ROOT / 'branding/lince-gemini-original.png').convert('RGBA')
    # The supplied image has a green tile and gray outer corners. Only the central
    # artwork is extracted; Android supplies the background and launcher mask.
    width, height = source.size
    source = source.crop((round(width * .10), round(height * .16),
                          round(width * .90), round(height * .84)))
    alpha = Image.new('L', source.size)
    pixels = source.load()
    alpha.putdata([max(0, min(255, round((52 - (pixels[x, y][1] - pixels[x, y][0])) * 255 / 30)))
                   for y in range(source.height) for x in range(source.width)])
    source.putalpha(alpha)
    bounds = alpha.point(lambda a: 255 if a > 128 else 0).getbbox()
    source = source.crop(bounds)
    center = (source.width / 2, source.height / 2)
    radius = max(math.hypot(x - center[0], y - center[1])
                 for y in range(source.height) for x in range(source.width)
                 if source.getpixel((x, y))[3] > 128)
    # Keep every part of the lynx and character inside the 66dp safe circle.
    scale = 31 * 4 / radius
    source = source.resize((round(source.width * scale), round(source.height * scale)), Image.Resampling.LANCZOS)
    foreground = Image.new('RGBA', (SIZE, SIZE))
    foreground.alpha_composite(source, ((SIZE - source.width) // 2, (SIZE - source.height) // 2))
    return foreground


def save(image, directory, name):
    folder = RES / directory
    folder.mkdir(parents=True, exist_ok=True)
    image.save(folder / f'{name}.png', optimize=True)


def main():
    foreground = artwork()
    readme_icon = Image.new('RGBA', (SIZE, SIZE), BACKGROUND)
    readme_icon.alpha_composite(foreground)
    readme_icon.crop((72, 72, SIZE - 72, SIZE - 72)).save(ROOT / 'branding/lince-icon.png', optimize=True)
    # Debug and release use the same artwork. Keep the debug resource names for
    # package/resource compatibility, but do not add a visual build marker to
    # the user's launcher icon.
    debug = foreground.copy()
    mono = Image.new('RGBA', foreground.size, 'black')
    mono.putalpha(foreground.getchannel('A'))
    mono_debug = Image.new('RGBA', debug.size, 'black')
    mono_debug.putalpha(debug.getchannel('A'))
    for name, image in [('ic_launcher_foreground', foreground), ('ic_launcher_foreground_debug', debug),
                        ('ic_launcher_foreground_monochrome', mono), ('ic_launcher_foreground_monochrome_debug', mono_debug)]:
        save(image, 'drawable-xxxhdpi', name)
    # Compatibility name used by setup/about and a tintable notification icon.
    save(mono.resize((96, 96), Image.Resampling.LANCZOS), 'drawable-xxxhdpi', 'ic_brand_goose')

    for density, pixels in [('mdpi', 48), ('hdpi', 72), ('xhdpi', 96), ('xxhdpi', 144), ('xxxhdpi', 192)]:
        for suffix, image in [('', foreground), ('_debug', debug)]:
            # Pre-26 icons have no adaptive viewport, so use the visible 72dp area.
            legacy = Image.new('RGBA', (SIZE, SIZE), BACKGROUND)
            legacy.alpha_composite(image)
            legacy = legacy.crop((72, 72, SIZE - 72, SIZE - 72)).resize((pixels, pixels), Image.Resampling.LANCZOS)
            for rounded in [False, True]:
                icon = legacy.copy()
                mask = Image.new('L', (pixels * 4, pixels * 4))
                draw = ImageDraw.Draw(mask)
                if rounded:
                    draw.ellipse((0, 0, pixels * 4, pixels * 4), fill=255)
                else:
                    draw.rounded_rectangle((0, 0, pixels * 4, pixels * 4), radius=pixels * .72, fill=255)
                icon.putalpha(mask.resize(icon.size, Image.Resampling.LANCZOS))
                save(icon, f'mipmap-{density}', 'ic_launcher' + ('_round' if rounded else '') + suffix)

    preview = Image.new('RGB', (768, 280), '#eeeae4')
    for index, image in enumerate([foreground, debug, mono]):
        tile = Image.new('RGBA', (SIZE, SIZE), BACKGROUND if index < 2 else '#dce6d5')
        if index < 2:
            tile.alpha_composite(image)
        else:
            tile.paste('#334335', (0, 0, SIZE, SIZE), image.getchannel('A'))
        tile = tile.crop((72, 72, SIZE - 72, SIZE - 72)).resize((224, 224), Image.Resampling.LANCZOS)
        mask = Image.new('L', (224, 224))
        ImageDraw.Draw(mask).ellipse((0, 0, 224, 224), fill=255)
        preview.paste(tile, (16 + index * 256, 28), mask)
    evidence = ROOT / 'build/lince-toolbar-theme-cleanup/evidence'
    evidence.mkdir(parents=True, exist_ok=True)
    preview.save(evidence / 'icon-preview.png')


if __name__ == '__main__':
    main()
