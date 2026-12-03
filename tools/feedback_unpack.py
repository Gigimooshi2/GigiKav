#!/usr/bin/env python3
"""Unpack a Kav Beta "tell Claude" report for the feedback workflow.

    python3 -I tools/feedback_unpack.py report.json OUT_DIR

Writes OUT_DIR/report.md (what was asked, where, the screen and app state, the log), OUT_DIR/frames/
(the last ~15 s of Kav's screen, oldest first, one a second) and OUT_DIR/tapped.jpg (the last frame
with a red ring where the user tapped). Nothing here is ever committed or printed: the repo and its
Actions logs are public.
"""
import base64, json, os, sys, datetime

src, out = sys.argv[1], sys.argv[2]
r = json.load(open(src))
os.makedirs(os.path.join(out, "frames"), exist_ok=True)
frames = r.get("frames") or []
for i, f in enumerate(frames):
    open(os.path.join(out, "frames", f"frame-{i:02d}.jpg"), "wb").write(base64.b64decode(f["jpeg"]))
tap = r.get("tap")
if frames and tap:
    try:
        from PIL import Image, ImageDraw
        im = Image.open(os.path.join(out, "frames", f"frame-{len(frames) - 1:02d}.jpg")).convert("RGB")
        x, y = tap["x"] * im.width, tap["y"] * im.height
        d = ImageDraw.Draw(im)
        for k in range(3):
            rad = 18 + k
            d.ellipse([x - rad, y - rad, x + rad, y + rad], outline=(255, 40, 40))
        im.save(os.path.join(out, "tapped.jpg"), quality=85)
    except Exception as e:  # no Pillow: the tap is still in report.md
        print("tapped.jpg not drawn:", type(e).__name__)

def when(ms):
    return datetime.datetime.fromtimestamp(ms / 1000, datetime.timezone(datetime.timedelta(hours=2))).strftime("%H:%M:%S")

lines = [
    "# What the user asked", "", r.get("text", "").strip(), "",
    "# Where", "",
    (f"Tapped at {tap['x']:.0%} across, {tap['y']:.0%} down the screen (red ring in tapped.jpg)." if tap else "No spot tapped."),
    f"Screen {r.get('screen', {}).get('w')}x{r.get('screen', {}).get('h')} px; frames are a third of that.", "",
    "# App", "",
    f"Version {r.get('app')}; Kav Beta switches: {json.dumps(r.get('flags', {}), ensure_ascii=False)}",
    f"State when sent: {json.dumps(r.get('state', {}), ensure_ascii=False)}", "",
    f"# Frames ({len(frames)}, oldest first)", "",
] + [f"- frames/frame-{i:02d}.jpg at {when(f['t'])}" for i, f in enumerate(frames)] + [
    "", "# Log, last ~15 s (no locations)", "", "```",
] + [l for l in (r.get("log") or [])] + ["```", ""]
open(os.path.join(out, "report.md"), "w").write("\n".join(lines))
print("unpacked", len(frames), "frames")
