# ChessNow

**Minimalist floating chess analysis overlay for Android.**

Helps you analyze positions from chess.com (or any chess app) with a clean floating panel. Paste a FEN, get a suggested move offline.

> **Fair Play notice**  
> This app is for **learning and post-game analysis**. Using any engine assistance during rated or competitive online games violates chess.com (and most platforms') Fair Play rules and can lead to account restrictions or bans. Use responsibly.

## Features

- Floating bubble that stays on top of other apps
- Expandable minimalist analysis panel
- Paste FEN (from chess.com analysis board → share / copy FEN)
- Pure-Kotlin move generator + simple evaluation (no internet, no native binaries required)
- Dark/light neutral minimalist theme
- Built entirely via GitHub Actions — no Android Studio needed

## How to use

1. Install the APK (download from Actions artifacts or Releases)
2. Open ChessNow → grant **Display over other apps** permission
3. Tap **Start Overlay**
4. A black bubble appears — drag it anywhere, tap to open the panel
5. On chess.com: open Analysis board of a position, copy the FEN, paste into ChessNow, tap **Analyze**
6. Suggested move and rough evaluation appear

## Build APK yourself

1. Go to the **Actions** tab of this repository
2. Select **Build APK** workflow
3. Click **Run workflow**
4. When finished, download the artifact `ChessNow-debug`
5. Install the APK on your device (enable "Install from unknown sources" if needed)

## Project structure

```
app/
  src/main/
    java/com/chessnow/app/
      MainActivity.kt      # Permission + start/stop UI
      OverlayService.kt    # Floating bubble + panel
      ChessEngine.kt       # FEN parser, legal moves, simple scoring
    res/                   # Minimalist layouts & theme
.github/workflows/
  build-apk.yml            # Builds debug APK on every push / manual run
```

## Limitations (honest)

- The engine is **not** Stockfish. It uses material + basic heuristics. Good for beginners / quick checks, not master-level play.
- No automatic screen reading / board detection yet (that requires MediaProjection + computer vision and is much heavier).
- Castling / en-passant / check detection are implemented but simplified; edge cases may exist.

## Future ideas

- Optional Stockfish native binary (arm64) for stronger analysis
- Screen-capture board recognition for chess.com
- Arrow overlay on the board itself
- Save recent FENs

---

MIT License · Built for learning
