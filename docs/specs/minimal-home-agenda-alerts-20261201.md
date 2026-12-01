# Minimal Home, Agenda and alert lifecycle — approved 2026-12-01

Baseline: main 28b6a60a74580d995da7b51f73abf41d8e24f64e. V3 physical feedback blocks stable promotion.

## Home
- Only next prayer name, local scheduled time, countdown and one daily inspiration card; retain essential location/error/permission affordances, no full daily timetable or redundant quick actions. Full timetable remains in Orari.
- Reuse existing offline daily inspiration corpus and deterministic local date selection; preserve Arabic/Italian and explicit source distinctions; do not invent scripture or change Quran assets.

## Agenda
- Permanent bottom navigation entry Agenda replaces Sveglie entry and provides direct access to tasks, reminders, dated alarms and legacy personal alarms. Preserve six destinations, all existing data, editors, schedules and back navigation. No duplicate bulky Home shortcut.

## Alert lifecycle
- Actual personal alarms (single/recurring) and dated Planning alarms: continuous ringtone OR vibration until Interrompi or explicit Snooze (existing 5 minutes); no 60s or other timeout and no duration selector. Keep per-alarm sound/volume settings. Do not silently convert an alarm into a reminder.
- Adhan with audio: close popup at audio completion; retain dismissible silent notification. Preserve existing audio selections including two-takbir and independent volume.
- Adhan vibration: vibration and popup 10 seconds then terminate session and close activity/overlay; no sound. Adhan silent: popup 10 seconds, no vibration/audio. Both retain dismissible notification.
- Other non-alarm popup alerts: 10 seconds, retained notification. Existing quiet Planning reminders stay notification-only (interpretation preserving prior agreed behavior).
- Retained notification must be separate from ongoing foreground ringing lifecycle, not retrigger sound/vibration/fullscreen, and remain until user dismisses; respect Android notification permissions. Cleanup session-scoped, no stale callback closing another alert, no unsolicited snooze/repeat. Handle screen locked/unlocked and navigation safely.

## Acceptance
- Home next prayer/time/countdown and daily sourced inspiration only, location/error handling intact; all times accessible in Orari; Agenda reachable directly from bottom in every Home state; legacy and dated alarm CRUD, task/reminder CRUD and existing data preserved.
- Verify timed silent/vibrating prayer alert closes at 10s; retained silent notification survives service end; audio prayer completion closes UI; personal and dated alarms still active beyond 60s until Stop/Snooze; no duration controls. Test overlapping sessions and existing permission behavior. Add deterministic unit tests and Android regressions, adapt old Home/navigation assertions to approved design.
- No changes to Quran/offline assets, signing key, validated stable or unrelated settings. One candidate commit directly after SPEC; full static/JVM/build, API28 full and API36 regression gates on exact SHA; only green nonforced main promotion, signed prerelease and redownload digest/cert verification, physical S25 PASS before exact-byte stable.
