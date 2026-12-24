# SPDX-License-Identifier: AGPL-3.0-or-later
"""Build the native HyperOS P3R frame track and the editor preview. Requires skia-python, numpy, ffmpeg."""
import struct
import subprocess
from pathlib import Path

import skia

import sys

# Use a working directory outside the APK containing the five exported PNG layers.
ROOT = Path(sys.argv[1]).resolve()
W, H = 1080, 2338
layers = {p.stem: skia.Image.open(str(p)) for p in ROOT.glob("*.png")}
surface = skia.Surface(W, H)
canvas = surface.getCanvas()
sampling = skia.SamplingOptions(skia.FilterMode.kLinear)


def layer(name, x, y, w, h, angle=0):
    canvas.save()
    canvas.translate(x, y)
    canvas.rotate(angle)
    paint = skia.Paint(AntiAlias=True)
    if name == 'flash':
        paint.setBlendMode(skia.BlendMode.kLighten)
    canvas.drawImageRect(layers[name], skia.Rect.MakeXYWH(-w/2, -h/2, w, h), sampling, paint)
    canvas.restore()


def draw(lock, home, zoom=0, pulse=1, angle=0):
    canvas.clear(skia.ColorWHITE)
    canvas.save()
    canvas.scale(W/1170, H/2532)
    layer('background', 585.239+73.816*zoom, 1040.2+1155.39*zoom,
          (4413.5+4363.67*zoom)*.26533, (7846.22+8702.78*zoom)*.26533)
    if lock:
        layer('paper', 585.403+home, -260.091+home+702*lock, 793.359, 350.094, 13-20.748*lock)
        layer('swipe', -1008.43+1553.002*lock, 4543.29-2340*lock, 1521.145, 822.583)
        layer('flash', 584, -156.5+625*lock, 900*pulse, 351*pulse, -5.69458+.95515*lock-.00542*home)
    if home:
        layer('crest', 1850-838*home, 1266, 1175, 1174, angle-180)
    canvas.restore()
    # FullAodTemplateView and MiuiFullAodManager supply the preview and adaptive doze dim.
    # Keep this track at source brightness so the AOD is never dimmed twice.
    return surface.makeImageSnapshot()


def encode(name, frames, fps, intra):
    target = ROOT / (name + '.mp4')
    args = ['ffmpeg', '-v', 'error', '-y', '-f', 'rawvideo', '-pix_fmt', 'rgba',
            '-s', f'{W}x{H}', '-r', str(fps), '-i', '-', '-pix_fmt', 'yuv420p',
            '-c:v', 'libx264', '-threads', '6', '-crf', '20', '-preset', 'fast',
            '-g', '1' if intra else str(fps), '-movflags', '+faststart', str(target)]
    with subprocess.Popen(args, stdin=subprocess.PIPE) as proc:
        for frame in frames:
            proc.stdin.write(frame.toarray(colorType=skia.ColorType.kRGBA_8888_ColorType).tobytes())
        proc.stdin.close()
        if proc.wait():
            raise RuntimeError('ffmpeg encoding failed')
    # Valid MP4 free box. The editor renames its video copies on save and restore.
    marker = ('HyperChanger:P3R:v1:' + name).encode('ascii')
    with target.open('ab') as out:
        out.write(struct.pack('>I4s', len(marker) + 8, b'free') + marker)


def track():
    # Native Folme applies the spring. Frame values here are positions, not elapsed time.
    for i in range(49):
        yield draw(i/48, 0)
    for i in range(1, 97):
        progress = i/96
        # Map the foreground spring position to the half-speed background.
        lo, hi = 0., 1.
        for _ in range(24):
            v = (lo+hi)/2
            if 1-3*v*v+2*v**3 < progress:
                hi = v
            else:
                lo = v
        yield draw(1-progress, progress, 1-3*lo+2*lo**1.5)
    for i in range(1, 7):
        yield draw(1, 0, pulse=1+.05*i/6)
    for i in range(180):
        yield draw(0, 1, 1, angle=i*2)
    yield draw(0, 1, 1)


def preview():
    for i in range(60):
        yield draw(1, 0, pulse=1+.05*max(0, 1-abs(i%15-3.75)/3.75))



NAMES = ("preview.mp4", "lock.jpg", "home.jpg", "aod.jpg", "background.png",
         "paper.png", "swipe.png", "crest.png", "flash.png", "linkage.mp4")


def bundle(root):
    parts = [(root / name).read_bytes() for name in NAMES]
    footer = struct.pack(">10I", *map(len, parts)) + b"HyperChanger:P3R:v1:bundle"
    payload = b"".join(parts[1:]) + footer
    (root / "P3R.mp4").write_bytes(parts[0] + struct.pack(">I4s", len(payload)+8, b"free") + payload)


if __name__ == '__main__':
    draw(0, 0).save(str(ROOT/'aod.jpg'), skia.kJPEG, 96)
    draw(1, 0).save(str(ROOT/'lock.jpg'), skia.kJPEG, 96)
    draw(0, 1, 1).save(str(ROOT/'home.jpg'), skia.kJPEG, 96)
    encode('preview', preview(), 30, False)
    encode('linkage', track(), 60, True)
    bundle(ROOT)
