# Foldable layouts

The layout follows the window size and hinge posture (`FoldPosture.kt`, `WindowInfoTracker`). Tested mainly on a Galaxy Z Fold; ordinary phones use the single-pane layouts.

| Layout | When | What shows |
|---|---|---|
| **Single** | Cover screen or phone, portrait | One pane at a time, chosen from the ☰ menu |
| **Compact landscape** | Cover/phone in landscape (< 480 dp tall) | PFD fixed left, chosen MFD pane right, rail on the left |
| **Side by side** | Unfolded or book posture | PFD left, MFD right; either pane can go full screen |
| **Quad** | Unfolded, quad option on | Four panes (`QuadDeck`), saved as `pane_0..3` |
| **Tabletop** | Half-folded, horizontal hinge | Top half: instruments; bottom half: CONTROLS tiles + a fourth pane |

Rules:

- Navigation is a ☰ menu, not swipes, so pane gestures never clash: one finger pans panes, two fingers pan/zoom maps.
- Only one OpenGL view (3D spot or scenery) runs at a time; the newest 3D pick wins.
- Pane choices persist per layout.
- Every layout is tested in portrait and landscape.
