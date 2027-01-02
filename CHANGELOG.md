# Changelog

## 6.27 — 2027-01-02
- Theme switching now reveals the **actual new-theme UI** inside a growing circle: a snapshot of the old settings screen covers the rebuilt activity and a circular hole expands from the tapped theme option, so labels stay readable throughout. The previous scroll position is restored and the system bars switch with the reveal.
- Builds on the card-based settings UI and the deep-blue / near-black palette introduced in 6.26.

## 6.26 — 2027-01-02
- Reworked the settings screen into cards (master switch, status, reading, reminders, appearance, notes) with clearer type hierarchy and new `colors.xml` / `styles.xml` resources.
- Deepened the blue and black colours and added the first circular theme transition.

## 6.25 — 2027-01-02
- Capsule subtitle refresh increased to ~200 ms and the currently spoken character is pinned to the left edge.

## 6.24 — 2027-01-02
- Added subtitle follow: during speech the Super Island capsule shows a 7-character window tracking the spoken sentence, and the expanded answer card turns pages as the answer is read (`auto_scroll_pages`, default on).

## 6.22 — 2027-01-02
- Fixed reply/TTS URL query joining after the local-token change (`?token=…?after=` → `?token=…&after=` and the same for `voice=`), which had caused 403 responses, missing answers, no speech, and the work-status capsule being masked by the waiting state.
- Verified the APK contains the `assets/channel-token` baked at build time.
