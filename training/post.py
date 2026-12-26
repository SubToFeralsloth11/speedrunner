#!/usr/bin/env python3
"""Puts a clip on the "What he is learning" tab of the site, newest first.

post.py <clip.mp4> <name> <worked|failed|trying> <title> <text> [second of the picture]"""
import datetime, html, pathlib, subprocess, sys

SITE = pathlib.Path.home() / "Code/speedrunner-clips"
MARK = "    <!-- newest first -->\n"
RESULTS = {"worked": "It worked", "failed": "It failed", "trying": "Still trying"}

clip, name, result, title, text = sys.argv[1:6]
second = sys.argv[6] if len(sys.argv) > 6 else "1"
subprocess.run(["git", "-C", SITE, "pull", "-q"], check=True)
page = SITE / "index.html"
site = page.read_text()
if MARK not in site or f"clips/learn-{name}.mp4" in site:
    sys.exit("no place for it, or that name is taken")
out = SITE / f"clips/learn-{name}.mp4"
subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", clip, "-c:v", "libx264", "-preset", "medium", "-crf", "26", "-pix_fmt", "yuv420p", "-movflags", "+faststart", "-an", out], check=True)
subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-ss", second, "-i", out, "-frames:v", "1", "-q:v", "4", out.with_suffix(".jpg")], check=True)
today = datetime.date.today()
entry = f'''    <figure class="clip"><video src="clips/learn-{name}.mp4" poster="clips/learn-{name}.jpg" muted loop playsinline controls preload="none"></video>
      <figcaption><b>{html.escape(title)}</b><em class="{result}">{RESULTS[result]}, {today.day} {today:%B}</em><span>{html.escape(text)}</span></figcaption></figure>
'''
page.write_text(site.replace(MARK, MARK + entry, 1))
subprocess.run(["git", "-C", SITE, "add", "-A"], check=True)
subprocess.run(["git", "-C", SITE, "commit", "-qm", f"Add a learning clip: {title}"], check=True)
subprocess.run(["git", "-C", SITE, "push", "-q"], check=True)
print("posted", name)
