# Target basis — a percentage of max, or of critical force (2026-10-31)

Support request (Android 1.4.0, WH-C06): "Choose target load based on Critical Force as well
as MVC", for the aerobic protocols at strengthclimbing.com/protocols/force-measured-protocols/,
which prescribe submaximal work as a fraction of CF. CF is roughly 40 % of max
([CRITICAL_FORCE.md](CRITICAL_FORCE.md)), so "80 %" is two very different loads depending on
one word. This file is the spec the Android port builds from; the iOS engine is the
reference and `Fixtures/target-basis/` is the contract.

## 1. The model

`enum TargetBasis: String { case max, criticalForce }` (`Shared/Engine/SessionPlan.swift`).

| Where | Swift property | JSON key | Type | Absent / default |
| --- | --- | --- | --- | --- |
| `SetPlan` (a set's OWN percentage) | `targetBasisRaw` | `targetBasis` | String, optional | nil → `.max` |
| `SessionPlan` (the routine's percentage) | `targetBasisRaw` | `targetBasis` | String, optional | nil → `.max` |

**No stored column, on either platform.** iOS `SessionTemplate` has NO basis column (no
CloudKit schema change) and the Android Room routine entity gets NO new column either (no
migration). The routine-level basis lives only in a draft and a share envelope; the set-level
basis rides inside the sets JSON. See §3.

Raw values: exactly `"max"` and `"criticalForce"`.

**Decoding** (lenient, like every other field):
- key absent → nil (reads `.max`);
- a string → kept VERBATIM, including one this build does not know (`"wPrime"`), so a newer
  build's basis survives a round trip; an unknown raw READS as `.max`;
- the empty string → nil;
- a non-string (number, bool, object) → nil.

**Encoding**: the raw is written whenever it is non-nil — including `"max"` once a user
chose it — and omitted when nil. A plan nobody chose a basis for therefore encodes byte for
byte as it did before the field existed (pinned by `testAnOldPlanEncodesExactlyAsItDidBefore`
and by every pre-existing share/runner/planmath fixture staying unchanged).

The computed `targetBasis` getter is `TargetBasis(rawValue: raw) ?? .max`; the setter writes
`newValue.rawValue` (so setting `.max` writes `"max"`).

### `RoutineDraft.normalized` (every save)

In this order, per set:
1. A set with no percentage of its own, or with a kg band, drops `targetBasisRaw` (and
   `targetMaxSeconds`) — a basis with no percentage says nothing.
2. A set whose basis is `.criticalForce` drops `targetMaxSeconds` — a CF has no length.

Then the routine-level band is DEMOTED onto every set with neither a kg nor a percentage
band of its own, **carrying the routine's `targetBasisRaw` with it** (and the routine's
`targetMaxSeconds` only when that basis is not `.criticalForce`). The routine's band, length
and basis are then cleared — UNCONDITIONALLY, so no routine-level basis ever reaches storage
and the stored routine needs no column for it. After any save the basis lives per set, inside
`setsData`. A band still sitting in the legacy routine-level percentage columns predates the
basis and is read as a percentage of MAX, which is correct for it. iOS asserts this in
`SessionTemplate.apply`; Android's save path must run the same normalisation.

`RoutineDraft.normalized` is what share import, the builder's Save and `SessionTemplate.apply`
all run; `RoutineShare` itself carries the plan VERBATIM (routine-level basis included).

## 2. Resolution

`PlanMath` (`Shared/Engine/PlanMath.swift`). Precedence is unchanged:

1. kilograms typed on the set (basis ignored entirely);
2. the set's own percentage, **of the set's own basis**;
3. the routine's **kilograms** (2026-12-22), for a set with no target of its own;
4. the routine's percentage, **of the routine's basis**;
5. nothing.

The routine's kilograms are `SessionPlan.targetLoKg` / `targetHiKg` (JSON keys of the same
names, optional, decoded through `SetPlan.kilograms`). Like the basis they are **not stored**:
`RoutineDraft.normalized` writes them onto every set without a target of its own before the
percentage is demoted, and clears them, so an older build reads ordinary per-set kilograms.
The builder folds a band every set shares back up when it opens
(`BuilderDraftPreparation.promotingUniformBand`). `PlanMath.targetKilograms` is the one
reader; `PlanMath.targetPercent` is nil for a set that takes the routine's kilograms.

`PlanMath.targetBasis(set, in: plan)` = the set's basis when the set has its own percentage
band, else the routine's — the basis always travels with the band it belongs to (a set with
its own band and no basis is `.max` even under a CF routine).

`PlanMath.referenceKg(set, in:, side:, maxes:, criticalForces:)`:
- `.max` → `MaxTable.max(grip:side:seconds:)` with `PlanMath.maxSeconds` (peak or timed);
- `.criticalForce` → `CriticalForceTable.criticalForce(grip:side:)`.

**Neither table ever stands in for the other**: no CF on file is no target, never "80 % of
the max instead". `PlanMath.maxSeconds` returns nil for a CF set so a stray length can never
send it to a timed max.

Band: `lo = round½(ref × pctLo)`, `hi = round½(ref × pctHi)`, normalized lo ≤ hi, where
`round½(x) = (x·2).rounded() / 2` — Swift's `.rounded()` is half AWAY from zero (all values
here are positive, so plain half-up). A lone endpoint is a line (`lo…lo`).

### `CriticalForceTable` (`Shared/Engine/CriticalForceTable.swift`)

A `MaxTable` inside (peak slots only), so the hand rules are literally `MaxTable`'s:
- key `gripKey|side` (`side` raw `left|right|both`);
- `.left`/`.right` use that hand, falling back to `both`;
- `.both` resolves ONLY against `both` (never the hands summed, never one hand);
- `exact(grip:side:)` has no fallback;
- zero, negative and non-finite values are dropped.

**The fold** `CriticalForceTable.folding(entries, asOf:)`, over raw tests
`{gripKey, side, protocolKey, criticalForceKg, recordedAt}`:
1. skip any test whose `protocolKey != "7:3x24"` (`CriticalForceProtocol.standard.key`);
2. skip any test whose CF is not finite and > 0 — BEFORE choosing the newest, so a bad test
   never masks an older good one;
3. with `asOf`, skip tests recorded after it (`recordedAt <= asOf` counts);
4. per `gripKey|side`, keep the newest by `recordedAt`; an exact tie goes to the LATER entry
   in input order.

The store (`TemplateStore.currentCriticalForces`), the watch runner
(`[CriticalForceRecord].criticalForceTable()`) and the export (`asOf` = session start) all
fold with this one function.

### Where it is threaded

- **Runner**: `SessionRunner(plan:maxes:criticalForces:…)` and `RunnerSession(…criticalForces:)`
  resolve every rep once at construction, from tables captured at session start
  (`templates.maxTable`, `templates.currentCriticalForces`). `RepSummary.targetLoKg/HiKg` keeps
  freezing the resolved band — unchanged. The band gates the clock exactly as before.
- **Counts**: `untargetedGripCount` and `missingBenchmarkGripCount` take the CF table; a CF set
  counts a hand with no CF, never a hand with no max. `PlanMath.missingReferences` lists each
  `(grip, hand, basis, maxSeconds)` a percentage set needs and cannot resolve, in plan order,
  deduped, hands in `handSequence` order.
- **Intensity (the EdgeMark rung)**: `peakIntensity(of:maxes:criticalForces:)`. A CF set is
  restated against the PEAK max of each hand it trains, `pctHi × CF / peakMax`, and
  contributes ONLY when both are on file; otherwise it contributes nothing, so a CF routine
  with no tests is `unknown` → the bleu rung, as before. **Decision**: colouring the raw
  "80 %" as 80 % of max would paint a moderate aerobic routine red. The import preview passes
  empty tables (it always has), so a shared CF routine previews `unknown`.
- **Max receipt** (`MaxReceiptMath`): CF sets are skipped — a new max never moves them.

## 3. Storage and sync

- iOS: **no new SwiftData column, no CloudKit schema deploy.** The set-level basis is inside
  the `setsData` blob (Codable forward-compatible), so routine delete + Undo restores it with
  the blob. `RoutineDraft.normalized` guarantees nothing routine-level needs storing.
- Watch: `CriticalForceRecord` joined the watch's SwiftData schema (additive entity, already
  deployed for the phone).
- **Android: the Room routine entity gets NO new column and NO migration.** The set-level
  basis is one more optional key inside the sets JSON; the routine-level basis exists only on
  the in-memory plan, the draft and the share envelope, and normalisation demotes it onto the
  sets before every save. See §7.
- **Older builds ignore the key and read a CF band as % of MAX** — about twice the load. Ship
  both platforms together.

## 4. Export (CSV v5, Markdown)

See [CSV_EXPORT.md](CSV_EXPORT.md) §v5. Summary: appended columns `target_basis`
(`critical_force`|`max`, pull and set rows), `cf_at_start_kg`, `cf_reference`
(`hand_specific`|`both_hands`|`both_hands_fallback`|`no_recorded_cf_at_start`). On a CF row the
three max columns are blank; on a max row the CF columns are blank. The pull's basis comes
from the plan frozen in the workout (`AnalysisExport.targetBasis(of:in:)`; a missing plan or
out-of-range set index reads `max`). The CF table is folded per session with `asOf` = the
session's `startedAt`. Markdown rep table: `| … | Target kg | % max | % CF | Outcome |`, `% CF`
= `peak / CF` rounded to a whole percent, `—` when blank.

## 5. UI (iOS) and copy

**Set row** (`TargetBandRow`): the old two-way segmented "% of max | kg" picker inside Custom
became a UNIT row — **"% of max" · "% of critical force" · "kg"/"lb"** — shown under Custom,
and beside a preset once CF is a choice. The CF chip appears only when a CF is on file for the
grip (any hand) or the target already uses it. Presets keep the current basis. Choosing "% of critical force" keeps
the percentage numbers (the kilograms on screen move) and clears any timed length; choosing kg
seeds from the kilograms on screen; clearing the target clears the basis. The timed-max chips
("Peak max · 10 s max") show only under "% of max".

**Routine row** (`RoutineTargetRow`, Rhythm page): two chips under the presets, "% of max" ·
"% of critical force" (kilograms stay per set), shown only when some grip in the routine has a
CF on file or the band already uses it. Under a CF band the page names every grip and
hand with no test, two at most.

| Where | English | French |
| --- | --- | --- |
| unit chip | % of critical force | % de la force critique |
| header subtitle | of your critical force | de ta force critique |
| spoken header | {value}, of your critical force | {value}, de ta force critique |
| trimmer unit (VoiceOver) | percent of critical force | pour cent de la force critique |
| chip row label (VoiceOver) | Target load unit | Unité de la charge cible |
| no CF, either hand | No critical force for this grip yet. Test it in Benchmarks. | Pas encore de force critique pour cette prise. Teste-la dans Tests. |
| no CF, one hand | No critical force for your {left} hand yet. Test it in Benchmarks. | Pas encore de force critique pour ta main {gauche}. Teste-la dans Tests. |
| hands differ | {20–30 %} of each hand's critical force · L … · R … kg | {…} de la force critique de chaque main · … |
| shut set row | {70–80 %} of critical force | {…} de la force critique |
| inherited, resolves | Routine target: {range} of critical force, so {load}. | Cible de la routine : {…} de la force critique, soit {…}. |
| inherited, no CF | Routine target: {range} of critical force. No critical force for this grip yet. | Cible de la routine : {…} de la force critique. Pas encore de force critique pour cette prise. |
| routine page | Some grips have no critical force test yet, so their sets have no target. | Certaines prises n'ont pas encore de test de force critique, leurs séries n'ont donc pas de cible. |
| import / overview | {lo}–{hi} % of critical force · {hi} % of critical force | {…} % de la force critique |
| import note | Some targets use your critical force. Sets on a grip you haven't tested have no target. | Certaines cibles utilisent ta force critique. Les séries sur une prise que tu n'as pas testée n'ont pas de cible. |
| spoken set override | target {lo} to {hi} percent of your critical force | cible de {lo} à {hi} pour cent de ta force critique |

The runner, Live Activity and summary are unchanged: they show the resolved kilograms.

## 6. Fixtures

`Fixtures/target-basis/` (written and verified by `oracle target-basis generate|verify`):

- `plan.json` — (a) `{description, plan}`: one canonical `SessionPlan` JSON string using both
  bases at routine AND set level (a CF routine band inherited by two sets, an explicit-max set,
  a CF set, a set with its own band and no basis, a kg set carrying a stray CF basis, an
  unknown raw, a timed-max set). Execute it AS WRITTEN with `PlanMath.sequence`.
- `tables.json` — (b) `{description, maxes:[{grip, side, kg, seconds?}], criticalForces:[{grip, side, kg}]}`.
- `expected.json` — (c) `{slots:[{setIndex, repIndex, side, grip, basis, targetLo|null,
  targetHi|null}], untargetedGripCount, missing:[{grip, side, basis, maxSeconds|null}],
  peakIntensity|null}`. `peakIntensity` is a double — compare with a tolerance (1e-9).
- `cases.json` — `fold` (raw tests → lookups with and without fallback, four `asOf`
  variants), `codable` (input → canonical re-encode + what the basis reads as), and
  `resolution` (more plans in the `plan/tables/expected` shape: both-hands rules, a
  one-handed CF, nothing on file).

Also regenerated: `Fixtures/share/*` (new `criticalForceBasis` round trip) and every
`Fixtures/export/*` output, plus the new `critical-force-target-basis` scenario.

## 7. Android (2026-10-31)

The Kotlin port mirrors §1–§5 rule for rule; where Kotlin differs it is a translation, not a
rule change.

- **Engine** (`android/engine`): `TargetBasis` (`rawValue`, `fromRaw`, `fallback`,
  `rawFromJson` — a non-string or empty raw is null, any other string kept verbatim) and
  `targetBasisRaw` on `SetPlan`/`SessionPlan` with a computed `targetBasis` and a
  `withTargetBasis(_)` copier (Kotlin values are immutable, so the Swift setter is a copy that
  always writes the raw). `CriticalForceTable.kt` wraps `MaxTable` exactly as Swift does,
  `folding(entries, asOf)` included (`Instant`, inclusive). `PlanMath.targetBasis`,
  `referenceKg`, `MissingReference`/`missingReferences`, the CF branch of `peakIntensity`, the
  CF-aware `maxSeconds`, and a `criticalForces` parameter (defaulted empty) on `sequence`,
  `targetBand`, `targetText`, `targetDiffersByHand`, `untargetedGripCount`,
  `missingBenchmarkGripCount` and `resolvingTargets`. `SessionRunner(criticalForces =)`.
  `MaxReceiptMath` skips CF sets. `AnalysisExport` writes CSV v5 and the `% CF` column.
- **Tests**: `TargetBasisFixtureTests` reads all four `Fixtures/target-basis/*` files (plan
  executed as written, every resolution case, the fold with its four `asOf` variants, the
  codable cases re-encoded byte for byte); `TargetBasisTests` ports the iOS unit tests.
- **App**: `TemplateStore.currentCriticalForces` is folded from `CriticalForceRecordEntity`
  (`List<CriticalForceRecordEntity>.criticalForceTable()`) on the same pass that publishes
  `criticalForceRecords`, so every CF save, delete and Undo refolds it; the Today summary's
  rung reads it. `RunnerSession(criticalForces =)` captures it at start. History's export
  always passes the tests: a single-workout export prints none but still looks them up
  (`criticalForceLookupOnly` skips their pull blobs), exactly like iOS.
- **Builder**: `TargetBandRow`'s segmented "% of max | kg" became three chips ("% of max",
  "% of critical force", "Kilograms"/"Pounds"), under the same conditions as on iOS
  (`CriticalForceTable.hasAny`); the timed-max chips only under "% of max". `RoutineTargetRow` gained the two basis chips;
  under a CF band the Rhythm page names up to two grip/hand pairs with no test, then
  "and N more…", then the footer. `BuilderDraft.editable`/`promotingUniformBand`/
  `withRoutineBand` carry or clear the basis with the band; `withRoutineTargetBasis` clears a
  timed length when CF is chosen.
- **Not supported**, as on iOS: "Create with AI" builds max-based targets only.
- **DEBUG extras** (headless screenshots): `--ez seedCriticalForceRoutine true` (with
  `--ez seedHistory true` for the CF tests), `--es builderTargetBasis routine|set`,
  `--ez builderOpenTarget true`.
