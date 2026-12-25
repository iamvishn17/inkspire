#!/usr/bin/env python3
"""Source of the built-in brushes. Run to regenerate app/src/main/assets/brushes.json."""
import json, os, sys

KEYS = ("kind size opacity flow hardness spacing roundness angle angleMode tip grain grainStrength grainScale grainMode "
        "sizeMin sizeCurve opacityMin flowMin tiltSize tiltOpacity velocitySize jitterSize jitterAngle jitterFlow scatter count "
        "jitterHue jitterSat jitterVal jitterSub mix stretch wetEdge blend stabilizer taperIn taperOut maxMode aa strength airbrush target").split()
BASE = dict(kind=0, size=20, opacity=1, flow=1, hardness=1, spacing=.08, roundness=1, angle=0, angleMode=0, tip=0, grain=0,
            grainStrength=0, grainScale=1, grainMode=1, sizeMin=1, sizeCurve=1, opacityMin=1, flowMin=1, tiltSize=0, tiltOpacity=0,
            velocitySize=0, jitterSize=0, jitterAngle=0, jitterFlow=0, scatter=0, count=1, jitterHue=0, jitterSat=0, jitterVal=0,
            jitterSub=0, mix=0, stretch=.5, wetEdge=0, blend=0, stabilizer=8, taperIn=0, taperOut=0, maxMode=0, aa=1, strength=.8,
            airbrush=0, target=0)
SMUDGE, BLUR, PUSH, BLOAT, PINCH, TWIRL = 2, 3, 4, 5, 6, 7
MULTIPLY, ADD_GLOW = 2, 12
G = []

def group(name, icon, *brushes):
    G.append(dict(name=name, icon=icon, brushes=[dict(name=n, p={k: v for k, v in b.items()}) for n, b in brushes]))
    for _, b in brushes:
        assert not set(b) - set(KEYS), set(b) - set(KEYS)

def B(name, **k): return name, k

group("Pen", "pen",
  B("G-pen", size=12, sizeMin=.04, sizeCurve=1.25, spacing=.05, stabilizer=14),
  B("Real G-pen", size=14, sizeMin=.03, sizeCurve=1.5, spacing=.04, grain=1, grainStrength=.22, grainMode=1, jitterSize=.05, stabilizer=12),
  B("Mapping pen", size=6, sizeMin=.10, sizeCurve=.9, spacing=.06, stabilizer=18),
  B("Fineliner", size=6, spacing=.06, stabilizer=12),
  B("Brush pen", size=36, sizeMin=.02, sizeCurve=1.7, spacing=.03, taperOut=.6, stabilizer=22),
  B("Calligraphy", size=30, roundness=.18, angle=-40, spacing=.03, sizeMin=.75, stabilizer=16),
  B("Dry ink", size=34, tip=6, angleMode=1, spacing=.03, sizeMin=.25, sizeCurve=1.2, flow=.55, opacityMin=.55, stabilizer=10),
  B("Pixel pen", size=1, aa=0, spacing=.3, stabilizer=0))
group("Pencil", "pencil",
  B("HB pencil", size=9, tip=3, angleMode=3, spacing=.10, sizeMin=.55, opacityMin=.15, flow=.8, grain=1, grainStrength=.40, grainScale=.8, tiltSize=1.4, tiltOpacity=.7, stabilizer=5),
  B("Mechanical pencil", size=4, hardness=.75, spacing=.12, sizeMin=.7, opacityMin=.2, flow=.8, grain=1, grainStrength=.38, grainScale=.7, stabilizer=6),
  B("Soft 6B", size=24, tip=3, angleMode=3, spacing=.12, sizeMin=.45, opacityMin=.1, flow=.6, grain=4, grainStrength=.6, tiltSize=1.2, tiltOpacity=.5, stabilizer=4),
  B("Sketch pencil", size=14, tip=13, angleMode=3, spacing=.10, sizeMin=.35, opacityMin=.15, flow=.55, grain=1, grainStrength=.5, stabilizer=4),
  B("Coloured pencil", size=18, hardness=.6, spacing=.10, sizeMin=.6, opacityMin=.15, flow=.55, grain=4, grainStrength=.62, grainScale=1.2, jitterVal=.05, tiltSize=1, stabilizer=4),
  B("Charcoal", size=60, tip=3, angleMode=3, spacing=.08, sizeMin=.5, opacityMin=.2, flow=.45, grain=4, grainStrength=.7, grainScale=1.6, stabilizer=3),
  B("Chalk", size=48, tip=5, angleMode=1, jitterAngle=.03, spacing=.07, sizeMin=.7, opacityMin=.4, flow=.6, grain=3, grainStrength=.6, stabilizer=3),
  B("Crayon", size=34, tip=13, angleMode=3, spacing=.07, sizeMin=.75, opacityMin=.4, flow=.7, grain=3, grainStrength=.62, grainScale=.7, jitterVal=.04, stabilizer=4))
group("Paint", "brush",
  B("Round opaque", size=50, hardness=.88, spacing=.06, sizeMin=.25, flow=.9, stabilizer=6),
  B("Gouache", size=60, hardness=.8, spacing=.05, sizeMin=.45, flow=.7, mix=.32, stretch=.6, grain=2, grainStrength=.18, stabilizer=6),
  B("Flat brush", size=70, tip=1, roundness=.32, angleMode=1, angle=90, spacing=.03, sizeMin=.7, flow=.8, mix=.2, stretch=.5, stabilizer=6),
  B("Oil paint", size=64, tip=2, angleMode=1, spacing=.025, sizeMin=.55, flow=.7, mix=.48, stretch=.82, jitterVal=.04, stabilizer=6),
  B("Oil bristle", size=80, tip=6, angleMode=1, angle=0, spacing=.02, sizeMin=.6, flow=.35, mix=.35, stretch=.85, jitterVal=.05, stabilizer=6),
  B("Dry brush", size=80, tip=2, angleMode=1, spacing=.03, sizeMin=.6, flow=.35, opacityMin=.3, grain=2, grainStrength=.55, stabilizer=5),
  B("Palette knife", size=90, tip=1, roundness=.12, angle=20, spacing=.015, flow=.8, mix=.55, stretch=.92, stabilizer=8),
  B("Impasto dab", size=60, tip=13, angleMode=1, spacing=.12, sizeMin=.6, flow=.9, jitterVal=.10, jitterSat=.06, jitterAngle=.05, stabilizer=4))
group("Watercolour", "drop",
  B("Transparent wash", size=90, hardness=.55, spacing=.05, sizeMin=.4, opacity=.55, flow=.35, flowMin=.3, wetEdge=.55, blend=MULTIPLY, grain=3, grainStrength=.2, grainMode=0, stabilizer=8),
  B("Wet edge", size=70, hardness=.92, spacing=.05, sizeMin=.45, opacity=.6, flow=.5, wetEdge=.95, blend=MULTIPLY, stabilizer=10),
  B("Watery round", size=80, hardness=.35, spacing=.05, sizeMin=.4, opacity=.9, flow=.35, flowMin=.2, mix=.6, stretch=.75, stabilizer=8),
  B("Blooming", size=130, tip=12, angleMode=3, spacing=.10, sizeMin=.6, opacity=.6, flow=.22, wetEdge=.5, blend=MULTIPLY, grain=3, grainStrength=.35, grainMode=0, jitterSize=.3, stabilizer=6),
  B("Dry wash", size=90, tip=6, angleMode=1, spacing=.03, sizeMin=.6, opacity=.55, flow=.3, blend=MULTIPLY, grain=3, grainStrength=.55, stabilizer=6),
  B("Ink wash", size=80, hardness=.45, spacing=.04, sizeMin=.1, sizeCurve=1.4, opacity=.8, flow=.35, flowMin=.15, wetEdge=.35, mix=.3, stretch=.8, stabilizer=12))
group("Airbrush", "spray",
  B("Soft airbrush", size=200, hardness=0, spacing=.06, flow=.12, flowMin=.1, airbrush=1, stabilizer=4),
  B("Medium airbrush", size=120, hardness=.45, spacing=.05, flow=.22, flowMin=.15, airbrush=1, stabilizer=4),
  B("Spray", size=160, tip=11, angleMode=3, spacing=.09, flow=.8, flowMin=.3, airbrush=1, stabilizer=0),
  B("Splatter", size=180, tip=4, angleMode=3, spacing=.45, jitterSize=.6, scatter=.35, flow=.95, stabilizer=0),
  B("Tone noise", size=160, hardness=.1, spacing=.08, flow=.35, flowMin=.2, grain=5, grainStrength=.55, stabilizer=0),
  B("Glow", size=160, hardness=0, spacing=.06, flow=.10, flowMin=.1, blend=ADD_GLOW, airbrush=1, stabilizer=4))
group("Marker", "marker",
  B("Alcohol marker", size=44, hardness=.95, roundness=.75, angle=30, spacing=.04, opacity=.55, maxMode=1, blend=MULTIPLY, stabilizer=8),
  B("Chisel marker", size=48, tip=1, roundness=.3, angle=-45, spacing=.02, opacity=.7, maxMode=1, blend=MULTIPLY, stabilizer=8),
  B("Highlighter", size=50, tip=1, roundness=.45, angle=80, spacing=.03, opacity=.45, maxMode=1, blend=MULTIPLY, stabilizer=14),
  B("Paint marker", size=26, hardness=.97, spacing=.05, sizeMin=.85, stabilizer=10),
  B("Halftone", size=140, hardness=.6, spacing=.05, flow=.5, opacityMin=.25, grain=7, grainStrength=.75, stabilizer=4))
group("Blend", "blend",
  B("Blender", kind=SMUDGE, size=70, hardness=.3, spacing=.03, strength=.62, flowMin=.35, stabilizer=4),
  B("Finger smudge", kind=SMUDGE, size=50, hardness=.55, spacing=.04, strength=.9, flowMin=.4, stabilizer=3),
  B("Bristle blend", kind=SMUDGE, size=80, tip=2, angleMode=1, spacing=.04, strength=.85, flowMin=.4, stabilizer=3),
  B("Water blend", size=90, hardness=.2, spacing=.05, flow=.5, mix=1, stretch=.88, flowMin=.3, stabilizer=5),
  B("Blur", kind=BLUR, size=100, hardness=.2, spacing=.12, strength=.8, flowMin=.3, stabilizer=3))
group("Effects", "sparkle",
  B("Sparkle", size=70, tip=8, angleMode=0, spacing=1.1, jitterSize=.75, scatter=1.3, jitterFlow=.4, blend=ADD_GLOW, stabilizer=0),
  B("Foliage", size=60, tip=7, angleMode=3, spacing=.35, jitterSize=.5, scatter=.8, jitterHue=.05, jitterVal=.22, jitterSub=.35, stabilizer=0),
  B("Grass", size=110, tip=10, angleMode=0, jitterAngle=.05, spacing=.22, jitterSize=.45, jitterVal=.2, jitterHue=.03, stabilizer=4),
  B("Cloud", size=220, tip=9, angleMode=3, spacing=.14, jitterSize=.4, scatter=.25, flow=.16, flowMin=.3, stabilizer=4),
  B("Snow", size=18, hardness=.55, spacing=1.6, jitterSize=.8, scatter=5, count=3, jitterFlow=.5, stabilizer=0),
  B("Confetti", size=26, tip=1, roundness=.5, angleMode=3, spacing=.9, scatter=2.4, count=2, jitterSize=.5, jitterHue=1, stabilizer=0))
group("Liquify", "liquify",
  B("Push", kind=PUSH, size=200, hardness=.1, spacing=.05, strength=.95, stabilizer=0),
  B("Bloat", kind=BLOAT, size=200, hardness=.1, spacing=.06, strength=.6, airbrush=1, stabilizer=0),
  B("Pinch", kind=PINCH, size=200, hardness=.1, spacing=.06, strength=.6, airbrush=1, stabilizer=0),
  B("Twirl", kind=TWIRL, size=200, hardness=.1, spacing=.06, strength=.6, airbrush=1, stabilizer=0))
group("Eraser", "eraser",
  B("Hard eraser", kind=1, size=40, spacing=.05, sizeMin=.4, stabilizer=4),
  B("Soft eraser", kind=1, size=140, hardness=0, spacing=.06, flow=.2, flowMin=.15, stabilizer=4),
  B("Kneaded eraser", kind=1, size=70, tip=3, angleMode=3, spacing=.08, flow=.25, flowMin=.2, grain=1, grainStrength=.35, stabilizer=4),
  B("Pixel eraser", kind=1, size=2, aa=0, spacing=.3, stabilizer=0))

root = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
json.dump(dict(keys=KEYS, defaults=BASE, groups=G), open(os.path.join(root, "app/src/main/assets/brushes.json"), "w"), indent=1)
if len(sys.argv) > 1:      # flat text for the native tests
    with open(sys.argv[1], "w") as f:
        for g in G:
            for b in g["brushes"]:
                p = {**BASE, **b["p"]}
                f.write(b["name"].replace(" ", "_") + " " + " ".join(str(p[k]) for k in KEYS) + "\n")
print(sum(len(g["brushes"]) for g in G), "brushes,", len(KEYS), "parameters")
