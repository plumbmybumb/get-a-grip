# Training export v5 — 2026-10-31

v5 adds targets set as a PERCENTAGE OF CRITICAL FORCE (see [TARGET_BASIS.md](TARGET_BASIS.md)).
Three columns are appended, so every v4 column keeps its position: `target_basis`,
`cf_at_start_kg`, `cf_reference`.

- **`target_basis`** (pull and set rows only): `critical_force` when the pull's percentage
  target was a percentage of critical force, read from the plan frozen into the workout;
  `max` otherwise — a percentage of max, a kg band, no target, or a plan that did not
  survive. Blank on every other record.
- **On a `critical_force` row** the max columns go BLANK (`max_at_start_kg`,
  `max_reference`, `max_basis`): the target was not set against a max. `cf_at_start_kg` is
  the critical force on file AT OR BEFORE the session's start for that grip and hand — the
  newest valid test on the standard `7:3x24` protocol, with `MaxTable`'s hand rules — and
  `cf_reference` is `hand_specific`, `both_hands`, `both_hands_fallback` or
  `no_recorded_cf_at_start`. A test recorded after the start never counts.
- **On a `max` row** the CF columns are blank and the max columns are unchanged.
- **Single-workout exports** still print no `cf_test` rows, but look the tests up for
  `cf_at_start_kg`, exactly as they look up maxes.
- The Markdown document's rep table gains **`% CF`** beside **`% max`**: the pull's peak over
  that CF. `% max` is blank on a CF pull and `% CF` on every other pull — one prescription,
  one reference.
- Fixture: `Fixtures/export/critical-force-target-basis.*`. Every other export fixture was
  regenerated for the new columns and the `% CF` column only. **Kotlin must emit the same
  columns** before the Android export fixtures pass again.

# Training export v4 — 2026-10-01

v4 adds timed maxes: one column, `max_basis`, appended so every v3 column keeps its position.

- **`max_basis`** is `peak` (the hardest single reading) or `Ns` — a timed max, the average
  force held over N seconds (see `MaxAttempt`).
- **`record=max`** rows now include timed maxes, each naming its own basis.
- **Pull and set rows** name the max their percentage target was set against, read from the
  plan frozen into the workout. `max_at_start_kg` and `max_reference` describe THAT max, so a
  set at "90 % of your 10 s max" reports the 10 s max, never the peak beside it. A kg band,
  no target, or a plan that did not survive reads as `peak`.
- The Markdown document stays peak-only: its max lines and "% max" mean the peak.
- Fixture: `Fixtures/export/timed-max-basis.*`. **Kotlin must emit the same column** before
  the Android export fixtures pass again.

# Training export v3 — 2026-09-25

v3 adds critical force (see [CRITICAL_FORCE.md](CRITICAL_FORCE.md)).

- **New columns**, appended so every v2 column keeps its position: `critical_force_kg`,
  `w_prime_kg_s`, `end_force_kg`, `body_mass_kg`, `rests_kept`, `rest_on_edge_s`,
  `protocol`.
- **`record=cf_test`** is one row per test. `workout` carries the test's UUID,
  `completed`/`planned` are the pulls run/protocol, and `max_at_start_kg`/`body_mass_kg`
  are the values frozen at the test.
- **`record=cf_pull`** rows appear in Every pull detail only. `avg_kg` is the mean inside
  that pull's 7 s window, and `rest_on_edge_s` is the time still on the edge after its
  bell.
- **Scope:** tests follow the range like maxes and are excluded from single-workout
  exports.

# Training export v2 — 2026-09-05

Both apps default to **Summary**, with **Every pull** available for detailed analysis. The range remains Last 8 weeks (56 inclusive calendar days) or All history. The leading Share swipe on a history row opens the same choices for one workout, including older workouts. Share creates an immutable UTF-8 CSV attachment; Copy remains available. Column names and the guide stay English; the surrounding interface is localized.

## Stable references and context

`workout` is the stored workout UUID, lowercased, independent of sort order, range, or subsequent workouts. `(workout, pull)` identifies a pull by its position in the immutable saved results. Detail rows include local date, routine name, grip and hand. A workout's routine display name can reflect a later rename; its UUID remains stable.

Summary groups recorded results by set, exact grip, hand, target hold duration and exact frozen target band, before display rounding. `recorded` includes every outcome, `completed` counts completed outcomes, `outcome` preserves counts for completed, earlyRelease, skipped and aborted. Planned/held seconds are sums. Peak is the largest measured peak, and average is weighted by credited held seconds among measured non-skipped pulls. Timer-only and skipped force is blank; real measured zero remains zero. Unattempted pulls remain represented in the workout's planned count, without inventing result rows.

Workouts, set/pull rows and max rows remain in one self-describing file. Do not add set/pull totals to workout totals. Single-workout exports exclude unrelated max rows, while lookup still considers every historical max at or before session start, including records outside the selected range. `max_reference` distinguishes hand_specific, both_hands, both_hands_fallback and no_recorded_max_at_start. Missing does not prove the grip was never benchmarked.

## Time and saved prescription

New RepSummary blobs optionally store `startedElapsedSeconds` and `endedElapsedSeconds`. These are host-monotonic observations from RunnerSession.begin, including connection waiting and pauses; start records entry into working, and end records the outcome. End is not necessarily physical release. BLE packet batching limits their onset precision. They never participate in force-credit, countdown, or device timestamp ordering decisions. Unstarted skipped pulls have an end observation but no invented start. Old blobs decode with absent timing.

The CSV exposes start/end elapsed seconds and gap_before_s (including pauses and waiting, not a pure rest measurement). Unknown historical timing stays blank with not_recorded; known unstarted outcomes say not_started. Summary spans are included only when every performed pull in a group has timing. Frozen SessionPlan slots supply planned_rest_s (including set breaks) and planned_lead_in_s; these are sums on summary rows. With a rest per hand, planned_rest_s is what the next hand still has to rest if every pull takes exactly its hold. Missing saved plans remain unknown.

RunnerSession freezes finishedAt on the first finished event, derived from the start date plus monotonic elapsed time. iOS passes this to SessionSummaryView and storage; waiting before Save no longer inflates new workout duration. ended_utc on older workouts is labeled legacy_save_or_end because historical iOS records may include that wait. Manual duration logs do not claim a known end instant. No old timing is reconstructed.

## Format and verification

Formatting and byte counting run off the UI thread from a frozen model snapshot. The sheet shows range, detail, counts and actual file size. Formula-like text is apostrophe-protected; Unicode, commas, quotes and LF/CR/CRLF are preserved. No raw sensor trace is included. File names distinguish summary and pulls. The old Markdown formatter remains a tested reference with no UI entry point.

The attached 43-workout history reduces from 1,028 pull rows to 340 summary rows. A temporary size evaluation using placeholder UUIDs (the old CSV omitted real IDs), retaining only available historical fields, produced about 72 KB for v2 Summary versus 91 KB for the original CSV and 198 KB for v2 Every pull. Actual new exports also carry stored finish times and saved prescriptions. This measures bytes, not model tokens; the evaluation was not imported into either app.

Validation covers stable references, weighted summaries, distinct prescriptions including rounding collisions, historical max provenance, frozen rest, absent legacy timing, monotonic pause accounting and completion frozen before delayed Save. Shared fixtures compare 18 histories × 3 ranges × 2 detail modes (108 CSVs) byte for byte; an independent CSV parser checks every row width. All 39 runner scenarios / 4,130 steps retain their original decisions and force measurements; fixture changes contain only new timing metadata. iOS and Android simulator export controls were visually checked. Third-party AI ingestion is not automated by these checks.
