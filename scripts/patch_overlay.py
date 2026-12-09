#!/usr/bin/env python3
from pathlib import Path

p = Path("app/src/main/java/com/chessnow/app/OverlayService.kt")
t = p.read_text()

if "ShizukuCapture.init" not in t:
    t = t.replace(
        "super.onCreate()\n        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager",
        "super.onCreate()\n        ShizukuCapture.init(this)\n        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager",
        1,
    )
    print("added ShizukuCapture.init")

needle = (
    "        if (ShizukuCapture.isAvailable()) {\n"
    "            val viaShizuku = try { ShizukuCapture.capture() } catch (e: Exception) {\n"
    "                e.printStackTrace(); null\n"
    "            }\n"
    "            if (viaShizuku != null) return viaShizuku\n"
    "        }"
)
repl = (
    "        if (ShizukuCapture.isAvailable()) {\n"
    "            val viaShizuku = try {\n"
    "                ShizukuCapture.capture()\n"
    "            } catch (e: Exception) {\n"
    "                e.printStackTrace()\n"
    "                null\n"
    "            }\n"
    "            if (viaShizuku != null && !isMostlyBlack(viaShizuku)) {\n"
    "                return viaShizuku\n"
    "            }\n"
    "            if (viaShizuku != null) {\n"
    "                try { viaShizuku.recycle() } catch (_: Exception) {}\n"
    "            }\n"
    "            return null\n"
    "        }"
)
if needle in t:
    t = t.replace(needle, repl)
    print("patched captureScreen")
elif "isMostlyBlack(viaShizuku)" in t:
    print("captureScreen already patched")
else:
    print("WARNING: captureScreen pattern not found")

t = t.replace(
    'if (ShizukuCapture.isAvailable()) "Shizuku still black - restart Shizuku"',
    'if (ShizukuCapture.isAvailable()) ShizukuCapture.lastError.ifBlank { "secure still black" }',
)
t = t.replace(
    'if (ShizukuCapture.isAvailable()) "Shizuku still black"',
    'if (ShizukuCapture.isAvailable()) ShizukuCapture.lastError.ifBlank { "secure still black" }',
)

p.write_text(t)
assert "ShizukuCapture.init" in t, "ShizukuCapture.init missing after patch"
print("OverlayService OK", len(t))
