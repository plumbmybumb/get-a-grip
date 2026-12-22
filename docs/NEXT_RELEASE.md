# Release record and the queue behind it

## iOS 1.6.0 (33) and Android 1.6.0 (21) — asked for by the people who use it (submitted 22 Dec 2026)

Everything here answers a support mail or a GitHub issue, plus one speed pass. Both platforms
ship together: the shared cases are in `Fixtures/`, and a routine made on one opens on the other.

**What changed, both platforms unless noted.**

- **Rest per hand** (GitHub issue 8). `HandMode.alternateRounds`: each hand has a rest timer of its
  own. It starts when that hand lets go and runs on whatever the other one does; only Pause stops
  it. The next pull waits for what its hand still has to rest and for nothing else: 10 s pulls with
  20 s of rest are left, right, 10 s, left, and a longer right pull makes that wait shorter, down to
  none. A set break is never shorter than the coming hand's own rest. Skip set owes no rest. Without
  a gauge the pulls start themselves, so there are always 5 s to swap hands. Chosen from the title of
  "Rest between pulls"; existing routines are never converted. The runner draws both hands at the top
  of its panel, and none under the island or camera: a hand empties when it lets go and refills over
  its own rest, and both show the coming grip during a rest.
- **The set break includes the lead-in** (GitHub issue 18, pull request 19). A 60 s break with a
  5 s lead-in lasts 60 s and plays one countdown. **Older routines with a lead-in get breaks that
  are shorter by it.** The screen's bar runs down with the number.
- **Holding on across a change of hand** asks to let go first. Before, a rest of 0 s could credit
  the second hand with the first one's pull.
- **REP n/m in the current set** (GitHub issue 6) instead of the pull of the whole session, on the
  phone, the watch, the Live Activity and the Android notification.
- **Profiles.** Each extra person is a folder (iOS) or a database (Android) of their own with
  routines, history, maxes and settings. Extras stay on the device: no iCloud, no watch, no
  reminders. The owner's store keeps its name, path and sync. "Copy from a profile"
  sits with the other small options on the empty Today and on the New routine card: tick the
  routines to copy from everybody else's. New ids, reminders off, maxes and history left behind.
- **Own exercises.** `GripPosition` holds a typed name. An exercise has its own max, targets and
  trend, and never borrows a grip's. Drawn as a pull handle wherever a hand is drawn. "Other
  exercise…" is the last choice under GRIP, which now comes first on New max and critical force.
- **Backup file** (`docs/BACKUP_FORMAT.md`): one person to one file, merged by id on import, in one
  save. iPhone and Android read each other's files.
- **Left and right**: a card after a session and in History, and a line per hand in the max chart,
  which can be dragged to read a day.
- **Vibration switch**, **Don't save** on the max review, planned counts on the finish screen, a
  **What's new** sheet once after an update.
- **One target in kilograms or pounds for a whole routine**, on the builder's first page beside the
  percentages (`docs/TARGET_BASIS.md`). A set's own target still wins, and nothing new is stored:
  saving writes the load onto the sets.
- **Set-up kept short:** targets as a percentage of critical force appear only once there is one on
  file, "Pause the clock" only with a target, and New max keeps its two buttons in view.
- **Small touches**, each played once and still at rest: a grey Save leads to what is missing and
  shakes it, the day's tick pops when the last session is done, Copy turns into a tick, and saving
  the calendar picture shows its wait.
- **Speed.** Scrolling on the iPhone Duo no longer redraws the glass and the background on every
  frame; screens that are not showing no longer work. A session costs the main thread about half
  of what it did (Duo simulator 208 to 109 ms/s closed, 202 to 129 unfolded; Android emulator 359
  to 211 ms/s). History with 4,000 sessions returns in 0.8 s instead of 1.5.
- **Said more clearly:** LET GO reads 0 s instead of the whole hold, a gauge lost in a pull is named
  on the iPhone too, and amber words are dark enough to read in light mode.
- **Safe with other people's files and full devices**, from an audit of everything new. A backup is
  bounded as a whole (`docs/BACKUP_FORMAT.md`), so a small file cannot fill the memory or freeze a
  screen, and a load too small to measure no longer ends the app in a chart. An import checks for
  room first and says which routines it updates, when a newer app wrote the file and when iCloud
  will carry it to other devices. No copy of a backup stays behind. Android reads long histories a
  few sessions at a time and starts with fresh settings when their file is damaged.
- **Privacy policy and terms of 22 December 2026** name profiles, backup files, typed exercise names
  and Apple Health (`Legal/`).

## iOS 1.5.2 (32) and Android 1.5.1 (20) — the hardening pass (released 13 and 14 Nov 2026)

An audit of the repository, both apps and both engines, followed by fuzzing the share-link,
AI-import and gauge decoders. It shipped as its own release before the branch was pushed,
because the diff states what the earlier builds accept.

**What changed, both platforms unless noted.** The cross-platform cases are in
`Fixtures/share/urls.json` (22 new) and `Fixtures/codec/motherboard.json` (4 new).

- **Kilogram targets are clamped where a set is decoded** (`SetPlan.kgRange`, 0–1000 kg;
  non-finite reads as absent). They were the only numbers in a routine taken on trust, and
  the clamp sits in the plan decoder so a stored routine heals on its next read.
- **Every `Double` that becomes an `Int` on screen saturates** (`Int(saturating:)` in
  `Shared/Engine/Leniency.swift`, 48 call sites on iOS and the watch).
- **A routine code carries words, not text.** A grip position and a target basis must
  match `^[A-Za-z][A-Za-z0-9]{0,31}$` (an unknown word such as `sloper` still imports);
  the name loses bidi controls, has controls and line breaks turned into spaces, and is
  capped at 60 Unicode scalars; nesting deeper than 64 and an inflated payload over
  32 KiB (was 256 KiB) are refused; the whole link is length-checked in bytes before its
  fragment is read. The encoder refuses what the decoder would.
- **A pasted AI reply longer than 131,072 UTF-16 units is refused before it is read**, and
  its name takes the same cleaning.
- **Motherboard:** a 1000 kg ceiling like its sibling codecs, non-finite calibration rows
  refused, 64 rows per sensor. **Every reading** now passes one plausibility check where
  it becomes app state (`DeviceStore`, finite and within ±1500 kg).
- **Frez request:** the device-supplied serial must look like a serial
  (`^[A-Za-z0-9._:-]{1,64}$`) before it touches the cache or the network, one lookup per
  connection, redirects refused, the response read up to 16 KiB.
- **CSV:** the formula test reads the first Unicode scalar, cells containing `;` or TAB
  are quoted, and a plain number is no longer prefixed into text.
- **Android only:** a routine link is read once (not on a recreated Activity, not on a
  relaunch from Recents), export copies in `cache/shared` are purged before each new
  export and after a day, the clipboard is read as text only, and deep JSON nesting
  fails closed inside the engine.
- **watchOS:** the watch target ships a privacy manifest.
- **Repository:** actions pinned to commits, `.github/dependabot.yml`, a workflow
  concurrency group and timeouts; rulesets protect `main` and the release tags.

**Verified on 12 Nov 2026.** iOS unit suite 1,032 tests (24 new in
`Tests/SecurityHardeningTests.swift`); `UITests/ShareLinkImportUITests.swift` passes on
this branch and ends in "run.nuri.doigt crashed" on `main` at ecfbb44; watch and iOS
Release builds; Android `:engine:test` 578 and `:app:testDebugUnitTest` 874, debug and R8
release builds; `oracle` share (120 links), export, agent, runner and target-basis all
verify. The fuzz corpus that found the gaps (2,904 hostile links, 5,369 pasted texts,
mutated frames for every codec) runs clean through both engines.

**Owed before release.**

- [ ] A real Frez Dyno: the lookup still succeeds through the new transport (redirect
      refusal and the streamed, capped read cannot be exercised in the Simulator), and
      its serial matches the accepted shape.
- [ ] Android on a phone: open a routine link, background the app with the preview up,
      return; rotate with the preview up.
- [ ] Import a routine code and an AI reply on each platform.

**Deliberately not done.** Binding a gauge to a remembered identifier (changes which
peripheral is adopted, and needs hardware to verify); an export flag on the three
Bluetooth-state receivers (they hear one protected system broadcast, the case the platform
says to register without a flag, and a not-exported receiver that missed "Bluetooth off"
on some phone would be a regression bought for nothing); Gradle dependency verification
metadata (platform-specific artifacts make it fail on CI unless generated there); signed
commits and tags (needs the owner's key); moving the Frez key behind a relay.

## Feedback queue — not started (a support mail, 31 Oct 2026)

1. **Open a past workout from History.** Rows export but do not open. Build: tapping a row
   shows the finish summary read-only from the frozen `WorkoutLog` reps (pulls, under
   tension, peak, per-rep bars, new maxes), both platforms.
2. **Trend "average" counts the warm-up pulls** (his sets at 60–70 % of max before the
   hard ones). Recommendation: the Load-per-grip series reads a TIME-WEIGHTED TOP-5 % LOAD
   ("what you held for your hardest 5 % of time") instead of the session mean — works for
   routines with no targets and ignores warm-ups without knowing which set is which. Spell
   it on the chart. **Decided 31 Oct (Nuri): ADD the time-weighted top-5 % load as a second
   graph beside the average — the average stays.** Rationale:
   the peak rewards a snatch, the mean rewards nothing, and "what you held for your hardest
   5 % of time" is what the fingers sustained; it ignores warm-ups unasked and still means
   something for an all-easy no-hang session. Both platforms, one engine function with a
   fixture; the export keeps its existing columns. **Built 31 Oct:**
   `TrainingLoad.topLoadKg` (Swift + Kotlin, `Fixtures/trend/top-load.json`), per grip per
   session. Owner's correction the same day: it is a SECOND chart IN ADDITION to the
   average, never instead — each grip card now stacks "Average load" (unchanged) over
   "Hardest 5 % of time", same session axis, each with its own one-line verdict.
3. **"Wake" on the live gauge and max gauge is a button nobody wants to press.** Make the
   gauge screens re-kick a silent connected stream themselves (the runner's silence
   watchdog, same rule), so the control stays Tare; keep Wake only as the accessibility
   fallback if the stream refuses.
4. **Reset on the live gauge** for the max and average readouts. Small.
5. **Demo mode showed "demo device active" on a real Progressor** — he fell into "Try demo
   mode" and could not see the way out. **Decided 31 Oct (Nuri): demo mode is REMOVED from
   the shipping app**; the mock gauge survives only behind the DEBUG `-mockDevice` launch
   argument for our own testing. Gauge-less users have "Start without a gauge". The App
   Review notes in `appstore/SUBMISSION.md` were rewritten around it the same day.

## Feature request — target load as % of CRITICAL FORCE (support mail, 31 Oct 2026; Android 1.4.0, Pixel 7a, WH-C06, en-AU)

"Choose target load based on Critical Force as well as MVC" — for the aerobic-capacity
protocols at strengthclimbing.com/protocols/force-measured-protocols/ (submaximal work
prescribed as a fraction of CF). Nobody ships this yet.

**iOS BUILT and Android BUILT (31 Oct 2026, both on `main`)** — Android ported from
`docs/TARGET_BASIS.md` and `Fixtures/target-basis/` (read by `TargetBasisFixtureTests.kt`; the
export and share fixtures pass on Kotlin again). What shipped, and what the release owes:
- **No CloudKit schema deploy is owed for this feature, and no Room migration.** The
  routine-level basis column was built and then dropped (decided 31 Oct): it was always
  written nil, because `RoutineDraft.normalized` demotes a routine band, basis and all, onto
  the sets before every save. The set-level basis rides inside `setsData` / the sets JSON.
- **The watch schema now includes `CriticalForceRecord`** so a CF routine resolves on the
  wrist; an additive entity in the same container the phone already syncs.
- **CSV v5**: `target_basis`, `cf_at_start_kg`, `cf_reference` appended; the Markdown rep
  table gained `% CF`. Every export fixture was regenerated deliberately for that (no rows
  changed meaning); Kotlin must emit the same columns before Android's export fixtures
  pass again. Same for `share/` (one new `criticalForceBasis` round-trip case).
- **Older builds read a CF routine as % of MAX** (they ignore the unknown key), which on
  a synced older phone or watch prescribes roughly twice the load. Ship both platforms in
  one release and say so in What's New.

The original sketch:
- **Model:** a target BASIS beside the existing precedence (kg → set % → routine %): `.max`
  (today) or `.criticalForce`. One field on the routine's percentage and on a set's own
  percentage; defaults to `.max`, optional in the share envelope so old apps read it as max.
  (Superseded: no stored column on either platform — see above.)
- **Resolution:** `PlanMath.targetBand` resolves `.criticalForce` against the newest
  `CriticalForceRecord` per grip AND hand (the `MaxTable` rules verbatim: specific beats
  general, a one-handed value never leaks, both-hands only against a both-hands test, no
  value → no target, never a guess). The band freezes on the rep like today.
- **Builder:** the load unit picker grows one option, "% of critical force"; the untargeted
  count names grips with no CF test; the Benchmarks CF card already exists.
- **Runner/export:** unchanged display; the CSV's `% max` column gets a sibling `% CF` (blank
  when the basis is max), per `docs/CSV_EXPORT.md` rules (blank is never zero).
- Both platforms, shared replay fixture for the resolver.

## Queue — on `main`, unreleased (31 Oct 2026)

Next builds: iOS ≥ 30 (version ≥ 1.4.1), Android versionCode ≥ 19. No SwiftData/Room
schema change in this batch (the two sound settings are per-device UserDefaults), so no
CloudKit deploy is owed.

- **Body weight field always has a way out** (user report, Thomas): an inline Done beside
  the unit on both platforms, scroll-to-dismiss on iOS, tap-outside on Android; a field
  still focused when the screen closes saves its number. Not reproduced in the Simulator —
  Thomas's phone is the real check.
- **Benchmarks at large text** (user report): the card picks its layout by fit
  (`ViewThatFits` on iOS, a `TextMeasurer` on Android); "Shared max 29.4 kg" never breaks
  mid-digit again. Android had the same break at the DEFAULT font scale.
- **Dynamic Type / font-scale sweep, both platforms**: builder grip token and steppers,
  the glass buttons' icon+title, gauge readouts and dock, critical force result and setup,
  Settings device card and gauge caption contrast, Today header and routine card, History
  rows, runner dock and summary stat cards (iOS); units kept with their numbers via
  no-break spaces (`DisplayText.kt`), History rows and chart axes, duration dial, tab bar,
  share image at font scale 1, weight-unit chips, segmented rows, pinned runner dock,
  summary stats, chip grids, menus (Android). Fine tuning no longer states two titles twice.
  **Decided (Nuri, 31 Oct): keep** the Android runner dock's new default — two rows plus a
  full-width Hold to end on a Pixel 8 (one-line capsule rule measured against "Keep holding…").
- **GitHub issue 7** (sound): Settings › Sound card — cue tones on/off and a level, haptics
  untouched, releasing the slider plays a tick. **Issue 9** (holds): every hold-to-confirm
  is 0.6 s (was 0.9) on iPhone, watch and Android; both holds kept. **Issues 6 and 8
  declined** (per-set rep counting with both hands as one rep; pulling during the other
  hand's rest — the per-hand timers were built and killed on 2 Oct).
- **iPhone Duo** ([IPHONE_DUO.md](IPHONE_DUO.md) "Unfolded layouts",
  [IPHONE_DUO_NIGHTSTAND.md](IPHONE_DUO_NIGHTSTAND.md)): rails clear of the vertical tab
  bar; two-column Today/Benchmarks and two-pane History at the 669 pt inner display (also
  changes iPad: strip as a grid cell, two panes in portrait); grip picker as a safe-area
  card where there is no top cutout (Duo, home-button phones, iPad); the LIVE runner may
  rotate on iPhone and, on its side (nightstand/tent), draws the wide layout at a phone's scale; regular-width
  portrait runner at 560 pt and the wide scale; Split View half survives. **Owed on Nuri's
  Duo**: tent pose keeps the foreground app or StandBy takes it; a turn reaching the app;
  Live Activity on the vertical island; a Progressor session through a fold.

## iOS 1.2.0 (24) and Android 1.2.0 (14) — critical force, Benchmarks, fewer words

Status: **prepared on branch `release/next`, not yet uploaded.** What's New:
[docs/releases/1.2.0/](releases/1.2.0/) (iOS, English and French) and
[ANDROID_1.2.0_WHATS_NEW.txt](releases/notes/ANDROID_1.2.0_WHATS_NEW.txt).

- **Critical force** (see [CRITICAL_FORCE.md](CRITICAL_FORCE.md)): the 24 × 7:3 all-out
  test on the runner's screen, one hand at a time / both hands / one hand, tare before each
  hand, Start before the second; results per grip with W′, % of max and % of body weight;
  in Export. New CloudKit record type `CriticalForceRecord` — schema **deployed to
  Production 26 Sep**, together with two fields earlier builds had shipped without
  deploying (see the release record).
- **Maxes → Benchmarks**; measuring a max is a visit (every pull an attempt, review sheet).
- **Runner:** the stacked set/pull rows are the one design; the progress-style picker and
  the other seven styles are gone.
- **No tutorials:** the first-run tour and the builder's coach cards are removed; an
  app-wide copy pass shortened ~125 strings on both platforms. The premade routines that
  were being tested ("known protocols") were dropped before release.
- **French:** ~150 strings that command-line builds never wrote into the catalogs now have
  French; the watch app had none at all and now has its own catalog.
- **Android parity:** the runner, gauge, critical-force and max screens share the iPhone's
  anatomy (trace full-screen, one tinted panel, one dock); lit trace; Benchmarks chart with
  axes and monotone curve; History trend deck; rating row + one-time ask; the missing
  `VIBRATE` permission (session haptics were silently failing).

Owed before upload: Android signing (Nuri's script),
hardware checks — critical force timing on a real Progressor, Android haptics on a phone,
the new Android session screen on a small phone. (The baseline profile, stale at the time, was
recorded again for 1.6.0.)

**iOS 1.1.2 (12)** and **Android 1.1.0 (13)** were submitted on **23 September 2026** and are
**both live** since 24 September (App Store; Google Play production, the first public
Android release) ([iOS record](releases/notes/RELEASE_2026-09-23_IOS_1.1.2.md),
[Android record](releases/notes/RELEASE_2026-09-23_ANDROID_13.md)). They must be live before **30 September 2026
00:00 UTC**, when Frez retires the old Dyno coefficient endpoint the released builds call.

The released builds are **iOS 1.1.1 (11)** (App Store) and **Android 1.0.2 (12)** (Closed
testing - Alpha), both approved. Android production access was applied for after the
two-week closed test and is awaiting Google's decision. The development plan is kept in
[history/RELEASE_1.1.0_PLAN.md](history/RELEASE_1.1.0_PLAN.md).

## iOS 1.1.2 (12) and Android 1.1.0 (13) — the Frez endpoint, reliability, speed

Status: **released on both stores, 24 September 2026.** What's New: [docs/releases/1.1.2/](releases/1.1.2/) (iOS,
English and French) and [ANDROID_1.1.0_WHATS_NEW.txt](releases/notes/ANDROID_1.1.0_WHATS_NEW.txt).

- **Frez Dyno calibration moves to `/functions/v1/dyno-coefficient`.** Frez retires
  `/v1/dyno/coefficient` on 30 September 2026 00:00 UTC; the key, header, query and
  response are unchanged. A unit calibrated before the cutoff keeps its stored
  coefficient, so on an old build only a Dyno connecting for the FIRST time fails.
- **A finished session survives the app dying on its summary.** It is written to disk at
  the finish and offered back on the next launch (both platforms).
- **The session lets go at the finish** — stream, heartbeat, idle-timer lock, cue output —
  instead of when the summary is dismissed.
- **The 04:00 training day, finished properly:** reminders suppress by training day (a
  session finished at 00:30 no longer silenced the next day), sessions are stamped by the
  day they started, and the repair runs once per device rather than on every launch.
- **Android cues match the iPhone's:** the output is kept fed between cues (it slept during
  rests and clipped the next tick), and haptics use the vibrator's own tuned primitives.
- **Speed:** saves no longer re-render every tab; History and Export stop decoding the
  whole history on the main thread; the Android builder redraws only the row you edit;
  Android ships a baseline profile.
- **Reliability:** Progressor reconnect after a Bluetooth power cycle (iOS); direct
  reconnect with the screen off and a shared scan budget (Android); rotation keeps open
  work and a double tap cannot save twice (Android); the Live Activity stops counting
  while the hold clock is stopped and goes stale if the app dies.
- **Audio diagnostics:** whether other audio was playing when a session started, and
  whether it still was two seconds later — evidence for the "a session paused my podcast"
  report, which the code does not explain.

Owed on hardware before release: a Frez Dyno first-time calibration against the new
endpoint; Bluetooth off/on with a Progressor (iOS); screen-locked reconnect (Android);
the recovery prompt after killing the app on a summary; Android cues on speaker and
Bluetooth.

## iOS 1.1.1 (11) and Android 1.0.2 (12) — the training day, deleted routines, the gauge as a screen

Status: **approved and released.** iOS **1.1.1 (11)** is on the App Store, with What's New
from [docs/releases/1.1.1/](releases/1.1.1/). Android **1.0.2 (12)** is live on Closed
testing - Alpha at 100%.
The previous iOS 1.1.0 (10) was approved and released, so 1.1.1 is its own version.
Android carries the day rule, the cascading delete, the odometer in History, the rimmed
gauge picker and the gauge button on Today; its working screens (runner and gauge) keep
their current look by Nuri's call.

- **A training day turns at 04:00, not midnight.** A hang started at 23:47 and finished
  44 seconds past midnight was filed under the morning after, so one evening scored as
  two days (Nuri's own history, 2026-09-20). `DayStamp.today()` is the training day,
  `DayClock` wakes itself at the rollover, and `SessionLedger.repairTrainingDays` re-files
  every session the app timed under the day it started in, once, on launch. History dates
  every row by that day, so the row, the grid and the tally agree.
- **Deleting a routine deletes its sessions**, restorable together from the same ten-second
  Undo, and the bar says how many went. A "Load per grip" card no longer outlives its
  routine; sessions of a routine deleted before this rule still list under the frozen
  name, but get no trend card.
- **The live gauge is the runner's screen without a routine** — the trace as the screen,
  the numbers on one glass panel, the actions on one glass dock — and it is one tap from
  Today through the gauge button on the bar, which replaces the Settings row. The watch
  got the same door: the gauge row on its list opens a live gauge screen. Android keeps
  its gauge as it is.
- **History gets the odometer**, between the trend deck and the sessions: sessions, pulls,
  time under tension, volume (load × pulls), days trained, climbing days and the heaviest
  pull, all time, with the date they count from.
- **Settings opens on the gauge picker**, rimmed in bleu with a line saying it is where you
  choose among the gauges the app drives.

## 1.1.0 — the session screen

Status: iOS **1.1.0 (10)** approved and released on the App Store. The Android side
ships with **1.0.1 (11)**; see [its release record](releases/notes/RELEASE_2026-09-18_ANDROID_11.md).

- The force trace fills the whole screen, and the numbers sit on one Liquid Glass panel
  that takes the colour of the moment: blue while the clock runs, amber when it is
  waiting on you. During a rest the countdown fills the screen, big enough to read from
  the wall.
- iPad: in landscape the graph takes the whole display, with the grip, the next pull and
  the controls in one column beside it.
- Apple Watch: the whole face is the colour of the state — blue to pull, green while the
  clock runs, red to re-grip, orange before a different grip.
- Low Power Mode on either device stops the clocks rolling.
- A gauge that delivers its readings in bursts no longer empties the graph.

## App-wide weight units — iOS and Android

Status: implemented and submitted for iOS **1.0.2 (6)** and Android **1.0.1 (8)**.
See [release verification and submission status](releases/notes/RELEASE_2026-09-08_UNITS_AND_BORDERS.md).

- [x] Add a persistent **Weight units: kg / lb** preference in Settings, keeping
  kilograms as the existing default. Switching should update the app immediately.
- [x] Apply the chosen unit to every weight display: live readings, graph axes,
  target bands, routine cards, maxes, workout summaries, history, charts, tare and
  warning messages, iOS Live Activities, and Android workout notifications.
- [x] Apply the same preference to all weight entry fields and sliders, including
  typed targets and manual maxes. Labels, precision, presets and slider steps must
  make sense in the selected unit.
- [x] Review exports and share surfaces for consistent, explicit units. Preserve
  existing machine-readable contracts and cross-platform routine compatibility;
  never put pound values into fields labeled kilograms.
- [x] Keep stored measurements, gauge decoding and engine calculations in their
  canonical kilograms. Convert at display/input boundaries so toggling units does
  not rewrite history, alter targets, change thresholds or accumulate rounding
  drift. The app preference is independent of the scale's own display setting.
- [x] Verify existing workouts and per-hand maxes, kg/lb entry round trips,
  repeated toggling, relaunch persistence, English/French formatting, and routine
  sharing between users with different preferences on both platforms.

This setting affects weights; grip edge sizes remain in millimeters and percentage
targets retain their existing meaning.

## Countdown rounding — iOS and Android

Status: fixed, verified and included in the submitted iOS **1.0.2 (6)** and Android
**1.0.1 (8)** builds.

- [x] Fix countdown-to-whole-seconds rounding in both engines without changing
  actual countdown deadlines or measured pull-time accumulation.
- [x] Use consistent rounding for displayed seconds and countdown cues, including
  lead-in, rest, set breaks, and pause/resume.
- [x] Verify the iOS Live Activity deadline does not inherit an extra second.
- [x] Add deterministic floating-point boundary regression tests on both
  platforms; retain the existing exact 30-second expectation.

The calculation `ceil((start + duration) - start)` can display one extra second
because of floating-point rounding. For example, with `start = 226.004` and
`duration = 30`, the subtraction gives `30.00000000000003`, which rounds up to 31.
The main display corrects on the next tick, but the iOS Live Activity can retain
the extra second because its deadline is anchored at the phase change. The actual
30-second rest still ends at its scheduled deadline; measured force timing is
unaffected.

Evidence: [failed CI run 34232722184](https://github.com/plumbmybumb/get-a-grip/actions/runs/34232722184),
`RunnerTrainingGuidanceTests.testSetBoundaryShowsActualNextSetHandAndKeepsSetBreakCountdown`
(31 displayed, 30 expected). The failure occurred on a documentation-only commit
after the release source passed CI. The same arithmetic exists in both engines.

Implementation entry points:

- `Shared/Engine/SessionRunner.swift`: `tick(at:)`, `secondsRemaining(at:)`, and
  countdown adjustment on resume.
- `android/engine/src/main/kotlin/run/nuri/getagrip/engine/SessionRunner.kt`:
  corresponding countdown paths.
- `Sources/Runner/RunnerSession.swift`: Live Activity deadline construction.

Do not fix this by loosening the assertion or repeatedly rerunning a failing test.
Cover both initial countdown rounding and integer boundaries after pause/resume.


## Screen borders and rest layout

- [x] Reconcile Android's native display outline with logical window dimensions,
  including resolution changes, rotation and window offsets. Contradictory shape
  dimensions fall back to window-relative rounded corners.
- [x] Move the rest / set-break label below the hero numbers, centered between set
  and pull counts, with more legible typography on both platforms.
- [x] Add a steady, quieter gray screen border during active rest. Blue pulling,
  orange release and red warning cues retain their meaning; paused states have no
  active border. Keep the graph's available height stable across these phases.

The countdown fixture update changes one expected rest tick at
`4.400000000000001` seconds. Inputs, timestamps, recorded reps and final state are
unchanged. The Swift oracle verifies all 39 scenarios / 4,130 steps, plus 70 routine
share URLs and 18 export scenarios. Bluetooth transport code is unchanged.


## WH-C06 set to pounds read 2.2× too heavy — iOS and Android

Status: fixed, unreleased. Field report 2026-09-18 (Android 1.0.1 (9), Pixel 8): every
reading from a WH-C06 crane scale arrived "doubled".

- The scale broadcasts hundredths of whatever unit its display is set to, and the low
  nibble of its status byte names that unit. Both codecs divided by 100 and called the
  result kilograms, so a scale switched to pounds was read as kilograms — 2.2× too
  heavy, and 2.2× again on a phone showing pounds.
- Two firmwares are known and agree on kilograms. The maker's own reference
  (`ScaleWatcher.java`, Weiheng's SDK): 1 kg, 2 lb, 3 st, 4 jin. TheLastKiwi/Dyna,
  written against a US unit: 1 in kilograms, **0 in pounds**. `WHC06Codec` now reads
  1 as kilograms, 0 and 2 as pounds, 3 as stone, 4 as jin, and anything else — a code
  neither firmware uses, or a frame too short to carry the byte — as kilograms, exactly
  as before. The capacity window applies after conversion.
- Both broadcast clients name the unit and the raw count in Diagnostics once per link
  and on unit change ("scale unit: pounds (raw count 3500)"), with no payload bytes in
  the report. A second number from the same reporter — 7.2 lb shown for a 35 lb
  dumbbell with the scale in kg — is not explained by any code path in the build he
  runs; that diagnostic line is what will explain it.
- The cross-platform codec fixture gains the pounds, stone, jin, unknown-code and
  capacity cases; unit tests on both platforms pin the same table.

## Start an alternating routine on the right hand — iOS and Android

Status: implemented on the Frez Dyno branch, unreleased.

- [x] A routine-level **starting hand** (`SessionPlan.startingHand`, left by default)
  mirrors both alternating modes: L R L R becomes R L R L, and L L L R R R becomes
  R R R L L L. Alternation still resets at every set boundary, to that hand. Both
  hands ignore it.
- [x] One control writes it: a small **Swap** button on the hand-order strip in the
  builder's REST & HANDS card, hidden under Both hands. The strip and its spoken
  sentence flip with it, and the routine overview says which hand leads.
- [x] Persisted as a raw column beside the hand mode (`startingHandRaw`; Room schema
  version 2 by auto-migration), carried by the undo snapshot, the share link and the
  workout log's frozen plan. Every blob written before the field reads as left; `both`
  and unknown raws read as left too, never as a failure.
- [x] Cross-engine fixtures: the blob, sequence and share fixtures carry the field,
  and a right-first runner trace (`hands-alternate-right-first`) is recorded by the
  Kotlin engine and replayed by the Swift oracle.

## Builder lag while editing during an animation — iOS first

Status: implemented on iOS, unreleased. Android to follow.

A tester on an iPhone 13 mini reported the UI "lagging a bit" whenever they were
editing something while an animation played. Counted on the pinned simulator with
`_printChanges()` in the builder, editing the seeded six-set routine:

| Edit | Views re-evaluated before | after |
| --- | --- | --- |
| One keystroke in the routine name | 15 | 3 |
| One detent of the set-break dial | 14 | 7 |
| One frame of a target-band drag (the trimmer writes every frame) | 25 | 14 |
| Expanding a set | 28, all six rows | 12, that row only |

What remains per edit is the document body (it owns the draft), the child whose value
changed, and that child's own controls. A keystroke also re-runs each value row on
screen once, through its focus state, which is the keyboard's doing rather than the
draft's.

- [x] **Rows and sections compare themselves on values.** Every child of the builder
  used to take the whole draft or plan as a binding, so any edit re-ran all of them.
  `SetRowView`, `RhythmSection`, `FineTuningSection` and `EveryDaySection` now take
  one binding to write through and values for everything they draw
  (`SessionPlan.routineLevel`, `RoutineDraft.schedule` — `BuilderInputs.swift`), are
  `Equatable` on those values and are wrapped in `.equatable()`. The set actions are
  keyed on the set's id rather than a captured index, because a row whose neighbour
  was removed keeps its old closures.
- [x] **The builder's cards are flat fills, not materials.** Nine `.regularMaterial`
  cards sat on one scrolling screen over a static, low-frequency background, each a
  live blur re-rendered every frame it moved or resized. `CardSurface.flat` is a
  translucent fill fitted from screenshot pixels to the material's rendered colour
  in both schemes (`CardFill.swift`), opaque under Reduce Transparency. Real glass
  stays on chrome that content scrolls under. Verified by sampling the same six
  patches of the edit screen before and after in each scheme: every card patch is
  within 1.3 RGB units of the material, and the margins are unchanged.
- [ ] Android: the Compose builder has the same shape; port both changes.
- [ ] Ask the tester to retry on the next TestFlight build, and, if any lag remains,
  to try Reduce Transparency, which separates blur cost from layout cost.

## Ask for a rating once, after the fifth session — iOS first

Status: implemented on iOS for 1.0.4, unreleased. Android to follow.

What Apple allows, from the Human Interface Guidelines (Ratings and reviews), the
StoreKit `RequestReviewAction` reference and App Store Review Guidelines 1.1.7 and
3.2.2:

- Only the system prompt. Custom rating UI is disallowed and the prompt's wording is
  Apple's. A persistent link to the write-a-review page is allowed on a settings
  screen.
- Ask after demonstrated engagement, such as a completed task, never on first launch
  or during onboarding, at a natural stopping point, and never in response to a tap,
  because the prompt may not appear at all.
- The system shows it at most three times per 365 days per device, not at all to
  people who opted out, always in development builds and never in TestFlight.
- No incentives, no gating of features on a rating, no manipulation.

- [x] `ReviewRequestPolicy`: once per device, from the fifth saved runner session.
  Today notices, from the store's save counter, that the runner cover it just closed
  saved a session, checks the policy and calls `requestReview` a second later, on the
  settled screen. Climbs and hand-logged hangs do not count; only sessions the app
  ran. A discarded session never triggers it.
- [x] Settings › Support: "Rate on the App Store" opens the write-review page directly,
  under the line "Get a Grip is free and open source. A rating helps other climbers
  find it." The open-source framing lives here because the system prompt cannot
  carry it.
- [x] Android (1.2.0): the same policy, but as the app's own one-time dialog ("Rate on
  Google Play" / "Not now") plus a Settings › Support row, both opening the Play listing.
  Google's in-app review API was not used: it is proprietary Play Core and pulls in Play
  services, which `scripts/generate-notices.py` refuses as non-FOSS runtime.
