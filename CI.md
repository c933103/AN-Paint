# Android build and test workflow

## Working policy

Keep the application tree focused on code, meaningful tests, compact current
product fixtures, licence inputs and current instructions. Historical raw logs,
images, source inventories and one-time preservation audits belong in CI
artifacts or an immutable evidence ref linked from [the archive index](verification/README.md).
Normal CI does not reconstruct old source snapshots or require inverse adapters.
Current source/test discovery and per-run APK/source binding remain required.

Localization status remains scoped: earlier withdrawn review conclusions are
not restored by cleanup. Canonical resources, generic structural/formatting
checks and actual consumer regressions replace retired catalogue approval
mirrors. Direct source-key coverage and runtime fallback checks do not certify
fluency or complete linguistic review; see the current inventory in
[the verification index](verification/README.md).

## What runs

- Code push to `develop` or a PR targeting any branch: independent host/JVM/lint,
  universal APK/corresponding source, exact-script generation and API35 jobs.
- Workflow dispatch `device_tests`: `current` (API35), `full` (API30+35), or `none`
  (explicitly not run). Release selects full coverage.
- PR label `ci:full-android` selects API30+35 on its next normal source event.
  `ci:release-android` additionally selects release-configured host/APK/tests.
  Label changes alone do not trigger or cancel a run.
- A develop commit subject starting `Release `, or manual `build_type: release`,
  selects the release variant and API30+35. CI release configuration uses the
  temporary CI key, not the private upgrade key, and does not publish a release.
- Markdown/historical-verification-only changes do not automatically rebuild.

Test APKs compile once after delivery artifacts are available. Device jobs use
those prebuilt binaries through `adb shell am instrument -w -r`, without Gradle
or native-codec rebuilds. SDK-aware source discovery determines the expected
identities and explicit exclusions; never freeze a past test count as a source
oracle. API30 omits SDK-ineligible tests and the explicitly API35 restart pair.
API35 includes ordinary, gallery draft, gallery viewport, dialog, page chooser,
two vertical shards, two position shards and the external force-stop seed/verify
phases. A missing or excluded test is not a pass.

The exact-script job tests clean debug/release resource merges, release-first,
producer-before-consumer order, identical generated XML, an unchanged up-to-date
run, input-change regeneration and stale-output removal in a disposable worktree.
Both the mixed-script Korean and emoji-English mirrors are checked independently.
Only `:Paintroid:bundleCorrespondingSource` is excluded there; the normal build
verifies that native-source/bundling graph. Production translations are not edited.

Before preparation, the exact-script job restores the APK build's existing
dependency/source cache using the identical path list and exact Gradle/wrapper/
native-fetch-script key. It does not save that cache or restore a broader prefix.
No compiled application outputs or compiler-object cache are restored. Preparation
and all clean/incremental probes still run on both hits and misses, with unchanged
deadlines. Source revision markers, official URLs, archive hashes and the notice
comparison remain unchanged. A missing cache uses the existing downloader and can
still fail if the official source is unavailable; warm-cache resilience is not a
cold-download fix or proof of upstream availability.

The same resource probe now verifies the generated canonical fallback catalogue
and its ordering/clean/incremental behavior. See [translation runtime boundaries](TRANSLATION_RUNTIME.md).

## Immediate-merge translation-resource evidence reuse (bounded policy)

The separate **Verify recent same-tree PR evidence** preflight never skips PR
qualification. PRs, releases, dispatches, reruns and unsupported cases still execute
all normal jobs. Only an ordinary same-repository two-parent develop merge
changing existing `Paintroid/src/main/res/values*/strings.xml` bytes may accept its already executed, successful debug/API35 PR run: exact parent pair and
source tree, attempt one, completed within 24 hours before merge, and verified
within one hour after merge. The original tested checkout/run identities remain
unchanged. Skipped jobs are **not** reported as newly executed successes.

Before accepting that prior experiment, preflight independently checks GitHub PR,
commit/tree, workflow/job and artifact records; every tracked path/mode and every
other blob unchanged (including code, scripts, other resources and Markdown); exact-head Codex app/bot review and editor provenance;
API archive digests; matching corresponding-source/APK/test APK bytes; and the
existing complete core/position composition validator. It rechecks mutable
metadata before accepting. Missing, ambiguous, expired, changed or inaccessible
facts choose normal full execution. Initial eligibility also requires an explicitly
unprotected develop branch and empty repository/inherited ruleset inventory,
rechecked before acceptance; any added policy selects full fallback, not a guessed
interpretation. There is no chain of reused evidence. A stale security marker
also makes reuse ineligible even when its gate is disabled; do not request more
reviews merely to make this optimization eligible.

Review-list and singleton-comment representations are independently validated
against the same GraphQL body/author/editor, trusted app/bot and exact-head marker.
Their validated identity and timestamps must agree; each endpoint is then
race-rechecked against its own initial response. Incidental list/singleton schema
differences are not treated as edits, but real trust-field changes still reject.
PR263's full post-merge fallback remains recorded as executed, not reused.

If GitHub's run `pull_requests` is exactly empty, the alternative proof requires
both independently fetched exact-head and actual-merge commit associations to
contain only the same immutable PR ID/number, repository, head SHA/ref and develop
base; the run's head branch must match. Both lists are race-rechecked. This proves
unique-head-plus-merge association, **not** a historical direct run-to-PR link.
Nonempty conflicting run associations never use this alternative. The same
independently fetched tested ordered parents/tree and original artifact-byte
checks remain mandatory, so a run tested against another base cannot qualify.
Missing or ambiguous associations still select full fallback. PR261 exposed the
empty-run-list limitation and correctly executed its complete post-merge jobs;
that historical execution is not retroactively described as reuse.

Only the preflight job gains `actions: read`, alongside its `contents: read`,
matching the existing composition job's same-repository read capability. Global
permissions stay `contents: read`: no new credential, writes, secrets, external
repository access, protected-setting changes or release reuse. The introducing
policy change necessarily runs the full fallback because its producers differ
from its first parent. This is not general same-tree code-PR reuse; any non-translation
change takes the full path. The exception is limited to existing picker-backed
canonical catalogues and the default strings source, using the unchanged resolver
and picker as
trusted producers. Regional spellings such as `values-fa-rIR` and BCP-47
`values-b+` catalogues follow the same path rule. Noncanonical resource folders,
non-picker catalogues, added/deleted paths and mode changes still fall back.
GraphQL review-editor access is not assumed: if the
existing token cannot establish it, reuse stays ineligible. No artificial PR or
extra benchmark run is needed merely to demonstrate reuse.

Observed runner image, Java, Android package revisions/checksums, cached dependency
artifact hashes for resolved coordinates (not unique selected-file proof), native
revision markers and wrapper input are retained with the original evidence. This is a
bounded acceptance of that **prior environment**, not proof a new runner or mutable
SDK/Maven inputs would reproduce it today. Content-pinned definitions remain
unchanged; this policy adds no supply-chain pinning retrofit. Missing provenance
also selects full fallback. Native source ZIP bytes are preserved by the verified
artifact/source hashes and unchanged native fetch/build producers; upstream native
archives are not independently reconstructed. Optional observation failures or
its internal 45-second timeout remove its record without changing original test
or build exit behavior. The one-minute observation step fits within the
existing regression overhead reserve; original phase and job caps are unchanged.
The linkage receipt points to original run/artifact IDs and distinguishes reuse
from execution; existing release consumers still require their original exact
push/commit/variant evidence and cannot use this receipt.

## Local commands

Run affected host modules locally, then rely on the existing exact-source CI
for the full host/JVM/lint and current-platform checks. For example:

```sh
PYTHONPATH=tools python3 -m unittest test_translations -v
```

Choose modules affected by the change; this example is not an additional gate.
Do not routinely repeat the whole host suite in both normal and optimized Python.
Use an optimized-mode focused check only when the change specifically affects
assertion-independent validation. Do not add benchmark or duplicate review runs
merely to restate an existing passing exact-source result.

Use the repository Gradle wrapper with the installed SDK/toolchain for
`:Paintroid:testDebugUnitTest`, lint and APK compilation. The workflow is the
canonical command/variant source. If Android tools are absent locally, report
compile/native/device stages as unrun and use the exact-source hosted results.
Focused checks do not turn an incomplete aggregate into a pass.

## Deadlines and evidence

- Regression job: 84 minutes; Python contracts: 31 minutes (30-minute owned-process execution deadline); JVM regression: 25 minutes (24-minute owned-process execution deadline);
  build job: 45 minutes;
  universal assembly: 30 minutes; emulator jobs: 59 minutes, including a 49-minute execution step.
- SDK install: 5 minutes; device discovery: 60 seconds; boot/service readiness:
  shared 120 seconds, each transient probe at most 10 seconds within that budget.
  Main and each test APK installation: 60 seconds; runner discovery: 15 seconds.
- API35 page-chooser wording has its own required 60-second phase. API30
  retains it in ordinary. This keeps the PDF/TIFF selection test from inheriting
  the time remaining after preceding UI tests. Composition still requires every
  eligible method exactly once.
- Native phase: 180 seconds; ordinary app phase: 210 seconds on API30 and 240 seconds on API35; gallery-draft: 90 seconds
  (API35 includes the vertical-English credit test); API35 Gallery viewport/rotation: 45 seconds,
  in a separate exact-report phase;
  API35 dialog phase: 300 seconds (includes format/quality picker coverage); each vertical shard: 180 seconds; seed and
  verify: 60 seconds each. Core app ceilings total 660 seconds on API30 and 1,215 seconds on API35.
  Including native gives 840 / 1,395 seconds before setup/collection.
- Separate position job: two 180-second invocations on API30, plus an independent
  180-second Assembly Help invocation on API35. Its controlled API35 path is
  270 seconds startup + 540 instrumentation + 270 preparation + 15 capture tails
  + 30 failure recovery + 36 cleanup = 1,161 seconds. A 60-second allowance rounds
  up to the shared 21-minute execution step; the image step is 6 minutes and
  the job cap is 31 minutes. API30 still runs only the two original shards.
  These are cancellation budgets, not proven runtime bounds. Across both jobs,
  app ceilings total 1,020 / 1,755 seconds on API30 / API35. The Help case selects
  each of de, fr, it, pt-PT, pt-BR and id from the real picker and opens File >
  Assembly > Help; it verifies the full native text against the active locale’s
  canonical resource, final-line reachability and dismissal. Wording review
  remains separate from installed consumer verification.
- The current 49-minute step includes separately bounded setup, processing and
  cleanup allowances. The ordinary phase budget accommodates the unchanged
  installed workload: run 45481036963 completed all 25 methods in 153.518 seconds;
  post-merge run 45484955752 reached the former 180-second deadline in its last
  method. A timeout still fails the phase and cannot satisfy the composed gate.
  More recent API35 runs 46213686327, 46219695122 and 46221584559 completed
  all 31 methods in about 197–200 seconds. Post-merge run 46219661472
  reached the former 210-second limit during the last method. API35 gets
  30 additional seconds without changing selection, assertions or failure
  propagation. The modeled 2,837-second path plus the 60-second processing
  allowance fits the 49-minute step. Other instrumentation caps are unchanged.

The expanded regression suite exceeded its former 4-minute Python and 12-minute
JVM caps in [run 39427728235](https://github.com/c933103/AN-Paint/actions/runs/39427728235):
the command receipts exited zero after 250.311 and 773.047 seconds, respectively,
but Actions explicitly timed out both steps. The artifact contains 1,066 Python
tests (two skipped) and 1,186 successful JVM tests; those results do not turn the
timed-out workflow into a pass. The job's terminal conclusion was cancelled;
the available log proves the step timeouts, not the separate source of that
aggregate conclusion. Nearby successful [run 39427218699](https://github.com/c933103/AN-Paint/actions/runs/39427218699)
took 232 seconds for Python and 614 seconds for JVM by step timestamps.

Those earlier caps left about 92% and 55% margin over the slower hosted command
measurements. That earlier regression policy's explicit phase maxima were 2 minutes for
compiler-cache installation, 8 for preparation, 8 for Python, 20 for JVM, 6 for
native lint dependencies and 6 for lint: 50 minutes total. Its 55-minute hard
stop additionally reserves 5 minutes for checkout, cache and evidence overhead.
That was an explicit cancellation policy, not a universal runtime guarantee.
The expanded 1,774-test Python suite in [run 40604314909](https://github.com/c933103/AN-Paint/actions/runs/40604314909)
completed with two optional-image skips and command exit zero in 493.350 seconds,
but Actions explicitly timed out `Run Python contracts` after eight minutes.
That workflow failure remains a failure; it is not converted into a pass by the
command receipt. The then-current Python cap was 12 minutes, about 46% above that
observed command time. The other phase caps are unchanged: 2 + 8 + 12 + 20 + 6 + 6
is 54 minutes total, within the 60-minute regression job cap with six minutes for
checkout, cache and evidence overhead. JVM, build, device, installation and inner
interaction deadlines are unchanged. This bounded host-suite allowance does not
retry failures, omit tests or guarantee that every future run will finish.


The second-train 1,877-test run completed 1,875 passes and two optional-image skips
in 1251.472 seconds, but its 12-minute Actions step had already failed. The Python
process continued into the JVM phase; its eventual zero exit does not clear the
workflow failure. Current Python execution is bounded at 30 minutes (1800 seconds),
about 44% above that measured duration. A signal-aware Linux process owner starts
an isolated child session, preserves live and raw output and timing, and on a
deadline or cancellation sends TERM, allows 15 seconds, then sends KILL with a five-second reap bound and a two-second output-pump bound.
A strict atomic lifecycle receipt distinguishes verified cleanup from failure.
If cleanup is not established, later phase wrappers fail before launching their
commands; missing or malformed receipts also fail closed, never reporting omitted
execution as a pass. Clean Python failures still allow the other required phases. Deadline exit124 and
signal exits remain failures even if a child exits zero after cancellation.
The Python outer step is 31 minutes for cleanup/reporting. Current phase caps
are 2 + 8 + 31 + 25 + 6 + 6: 78 minutes total, within the 84-minute
regression job with the same six-minute checkout/cache/evidence overhead.
Device, installation and interaction deadlines are unchanged. This is measured
headroom and explicit process ownership, not a universal liveness guarantee.

JVM uses that same process owner and phase-specific lifecycle receipts.
Its 24-minute execution deadline reserves one minute within the 25-minute
Actions cap for the existing TERM/KILL, reap and output cleanup.
Native/lint cannot start after an unverified Python or JVM cleanup. This repairs
the JVM overlap observed in [run 40915200093](https://github.com/c933103/AN-Paint/actions/runs/40915200093),
not its runtime: the roughly 22.5-minute workload exceeded the former 19-minute deadline.
Cleanup is not a speedup, and the broader slowdown remains unexplained.

The two attempts of [run 40953915017](https://github.com/c933103/AN-Paint/actions/runs/40953915017)
both hit that 1140-second execution deadline and exited 124 after verified cleanup,
without finalized JVM method results. Both remain failures. Existing complete
command receipts for the same 1,937 JVM identities took 1345.410 and 1350.386 seconds;
[the artifact diagnosis](https://github.com/c933103/AN-Paint/pull/233#issuecomment-6510090818)
records the distinction between those completed workloads and the truncated attempts.
The current 1440-second execution allowance is 89.614 seconds (about 6.6%) above
the slower complete observation. It is a bounded robustness calibration, not a
speedup or a guarantee against hangs or slower runners. The unchanged 15-second
TERM allowance, five-second reap bound and two-second output bound total 22 seconds,
leaving 38 seconds inside the 25-minute outer cap for owner/reporting overhead.
New heads require their own exact-source review and CI; earlier passes do not
automatically transfer and deadline failures cannot be reclassified as successes.

All tests, assertions, failure propagation and existing device/interaction caps
remain unchanged. A future timeout still fails; it must be diagnosed, not
silently retried or counted as success.

The runner retains live raw output, JUnit XML and summaries, including partial
failures. Success requires the final protocol plus every selected identity,
without unexpected, missing, ignored, failed or aborted methods. A zero ADB exit
alone is insufficient. Artifact upload runs even on failure, but cancellation
can leave partial evidence. Keep passed, failed, timed out and unrun distinct.
Mandatory dialog and vertical exports are pulled and fully validated before
best-effort bulk logcat collection. Each export retains one outer 15-second
collection deadline plus 3-second kill grace; logcat keeps 10 seconds plus 3 seconds.
Dialog evidence starts with a non-PTY shell archive; the ordinary ADB sync
pull is its fallback. Vertical evidence keeps sync pulls. A failed transfer may
passively await the same emulator and collect once more into a fresh isolated
directory, using only the original remaining monotonic deadline.
An initially offline identity query can instead consume that same single recovery
allowance; it does not permit another recovery after a later transfer failure.
Serial, original live emulator PID, boot UUID, SDK and ABI must still match;
startup records the boot UUID within its existing readiness deadline. Both raw
attempts and command statuses are retained, and failed bytes are never merged
into the accepted export. The existing ZIP, digest, screenshot and reachability
validators still run once; a validation failure is never retried. APK/source/run
identity and composition checks remain unchanged. An earlier instrumentation
failure remains failed even if evidence collection recovers.
There is no screenshot recapture, instrumentation retry, explicit ADB server
restart/reconnect command, privilege change or larger collection budget. The
standard SDK client may auto-start an absent server on the isolated runner;
server-process continuity is not promised, and emulator/session identity is
revalidated before accepting any export. This handles an
observed transient read-only transfer interruption, not its underlying ADB cause.
Collection exit codes and the existing runner ADB server log's last 64 KiB are
retained when available before shutdown; logcat failure remains diagnostic only.

Actions artifacts expire after 14 days; preserve needed final evidence on a
separate durable ref before expiration. Never include keys, credentials or
unrelated private data.

## How to conclude work

Publish the concrete reviewed change and report the exact asynchronous run.
Continue useful work while it runs. Development delivery requires a built APK,
matching source and correct signature, with pending checks clearly stated.
A verified release requires its complete exact-source gates. Inspect a failure
before retrying; use the affected scope, not a repeated full matrix by default.

## Localized dialog evidence and separate phase

Fourteen installed dialog method/class pairs run in the `app-dialog` report: four
current notice/credit cases, three Korean attribution/crop consumer cases, three normal-font colour cases, two 2× short-landscape preview-rail cases and two separate 2× IME/Back/footer lifecycle cases (en-US/hu, 640×320, density 1). Source discovery
still requires every SDK-eligible app identity, without duplication or omission.
The colour cases replace the old zero-height limitation characterization; its
original failed positive and measured negative results remain historical evidence,
not claims about the repaired source. See [PR51's accepted bounded baseline](https://github.com/c933103/AN-Paint/pull/51).

The dialog 300-second cancellation cap and each 45-second interaction limit stay
unchanged. Fourteen individual maxima exceed that aggregate cap; fresh actual combined
execution must fit, and a timeout remains a failure. Neither historical timings
nor synthetic transport fixtures prove the combined runtime. The existing
2× cases cover English/Hungarian caption and preview-rail reachability only.
In horizontal landscape columns, enlarged text (`fontScale > 1`) places the
existing top tab row inside the editor scroll body; normal-font, stacked and
vertical-script layouts retain their existing tab placement. API30/35 model
checks cover 1.3× and 2× full caption lines at the measured short allocations and
repeated column/stack remeasurement without replacing field or tab identities.
Those model checks do not establish installed gesture, rotation or IME outcomes.
The separate 2× lifecycle cases use explicitly labelled synthetic field focus and
`showSoftInput` fixture activation; initial native field activation and initial full
hex visibility are untested/unaccepted. They require the configured native IME
window stable for 250 ms (including fullscreen
extract with zero app inset), one Back retaining the exact draft/selection/dialog,
sequential full-caption/footer reachability, native Cancel, reopened Back and
invalid/valid commit outcomes. Footer caption receipts retain the raw resource text,
actual framework transformation method/output, Layout text and accessibility text;
the transformed strings must match exactly, not by case-insensitive comparison.
IME-open raw field/footer bounds, ancestor clipping
and actual IME overlap are observations, not a simultaneous-fit acceptance gate.
The complete success inventory is 14 dialog methods/51 PNGs and 49 API35 app methods;
API30 eligibility is unchanged. New source is not installed evidence until exact-source
CI and all six PNGs per lifecycle case are inspected. Failed/partial captures never
count as successful inventory. Simultaneous IME/field/footer fit, physical-device,
TalkBack and universal 2× acceptance remain unaccepted;
C05 large-font ancestor visibility is still open.

The three Korean cases select `ko-KP`, `ko-KR` and `ko-Kore-KR` through the real
picker and require their public/platform/resource identities. They open the
actual image-credit editor from the About row with a synthetic document credit,
then the production crop dialog with synthetic pixels and placed/linked image
metadata. Exact complete title/Copy text, accessible text and native layout-line
coverage are bound to source-checked fixtures. Four screenshots per case show
the attribution title, Copy control and conditional crop status for one/two
selected images after a real text-watcher margin update and native checkbox tap.
Native Back/Cancel must preserve the fixture credit and never apply the crop.
Copy is displayed and measured, not executed in these Korean cases; assembly
movement, the assembly toolbar launch route, expanded fonts, full catalogues,
pixel-level glyph clipping and native-language acceptance are not claimed.
No provider is opened and no user image is read. Existing immutable Mongolian,
PR56 and Hakka holds and historical evidence remain unchanged. New test code is
not installed evidence until its exact-source API35 run and captures are checked.

The dialog collector checks a bounded native-screenshot PNG profile: noninterlaced
RGB8/RGBA8, with IHDR, optional single sRGB/sBIT before consecutive IDAT chunks,
and final IEND. It checks CRCs, small metadata fields, size limits and the exact
zlib/scanline envelope. Other encodings or chunks fail as **unsupported profile**;
this is not a general PNG decoder or conformance claim. UiDevice promises PNG,
not this exact encoding, so a future producer change needs explicit review.
The current API30/API35 capture corpus fits this profile. Actual images still
need standard-decoder and visual/input review; source/hash checks alone cannot
establish rendered correctness. No new image-decoder dependency is installed.

## Historical composed cancellation budgets

Older budgets, timings, raw captures and source-preservation checks are in the
[immutable pre-migration CI history](https://github.com/c933103/AN-Paint/blob/04b128889a4ff9159f199d1737bd07d41e22162d/CI.md).
They do not set current caps. Current workflow and phase-budget tests are authoritative.

## Rendering requirements and diagnostics

Hard requirements include full text and UTF-16 line coverage, no ellipsis,
accessible text, reachable controls/scroll endpoints, and correct natural
same-height status updates. Native capture must use a complete independently
bounded reference, with unsupported drawing state and unsafe allocation rejected.
Keep unmasked exact ARGB/alpha comparisons and genuine native overflow/clipping
controls. A completely missing ink component or opaque stroke sample is a hard
failure; components are not glyph segmentation. Other pixel differences require
explicit review, including partial marks/strokes. A reviewed antialias fringe is
not a universal tolerance, and a diagnostic difference is never labelled exact-pixel pass.
The proportional positive-frame policy currently applies to the M04 JVM captures.
The two installed Arabic helper/decoder profiles retain their exact zero-difference
gate; both passed in the archived04 run. A future installed fringe difference
still needs explicit severity review before adding a production workaround.
Installed software-raster evidence is not a hardware screenshot or network-route proof.

## Locale UI font inventory check

The Nôm asset is a subset for catalogue and picker text, so it has the
`ui_only` role and is excluded from the drawing-font selector.
Default Nôm text still uses its glyph coverage, while an explicit drawing font
keeps the user's selected face. Complete Mongolian remains a drawing choice.
Font regressions compare selectable entries with the inventory's drawing roles
instead of freezing catalogue size. The Android test additionally opens, hashes
and loads every declared asset, including UI-only subsets; hiding a subset from
the selector does not remove its font-load coverage.


AN Paint Nom UI is a renamed subset of Nom Na Tong (MIT) and Gothic Nguyen
(SIL OFL 1.1), distributed under SIL OFL 1.1 with the original MIT notice retained.
AN Paint Wu Fallback is a glyph-only subset of Nom Na Tong under MIT.
Keep actual asset/notice/inventory consistency, bundled cmap coverage, current
glyph metrics and upstream input provenance. Historical binary reconstruction
is an archived one-time check, not a normal CI dependency.

API30–33 font-setting synchronization uses bounded shell work and a private
virtual-display acknowledgement. Under normal FIFO ordering this orders relevant
ATMS messages; a synchronization barrier prevents a portable queue-drain guarantee.
Do not describe it as a universal synchronization proof.

## Cache and corresponding-source rules

Cache downloaded dependencies, pinned native source trees and content-checked
ccache objects only. Compiler identity/content, flags, preprocessed inputs and
strict headers remain checked; direct/depend modes are disabled, sloppiness empty.
Do not restore Java/Kotlin classes, APKs, linked libraries or CMake build output.
Build corresponding source from the same checkout and required pinned native
inputs, retaining licences, font attribution and build scripts. Verify the
embedded source ZIP equals the separately delivered ZIP and matches current source.

## Release publication

The separate publisher consumes `verification/releases/request.json`, its
selected version's public signing patch and release notes. Preserve these
operational inputs during evidence cleanup. Private upgrade signing happens
outside GitHub; never publish the key or private backup. Publication requires
successful exact-develop regression/build/API30/API35 jobs, release manifest,
existing certificate, unchanged non-signature payload, four ABIs, 16KB alignment
and matching embedded source. A normal PR update does not authorize a release.

## Android 5.0 and 7.0 compatibility

`.github/workflows/android-legacy.yml` is manual-only (`workflow_dispatch`).
Choose API21, API24 or both and x86, x86_64 or both. It builds one universal debug
APK and reuses strict SDK-aware native/app inventory checks. SDK-ineligible app
phases are explicitly NOT RUN; no fake empty passing report is produced. This
workflow does not expand ordinary API35/full API30+35 or implicit release gates.
Emulator results do not establish physical ARM-device or vendor-picker coverage.

## Exact-position dialog coverage

Seven installed `AssemblyPositionDeviceTest` methods are source-discovered in
two explicit position shards on API30/API35: Ainu Kana/Latin, Manchu, Tibetan,
Dzongkha, Jeju and Nôm. They exercise the actual production position dialog
with explicit locale/image-metadata fixtures, full caption and accessibility
text, line/vertical-column extent and native scroll reachability in portrait
and landscape. Native focus/input, invalid-value rejection, Apply, saved-project
reload, Cancel and Back are separate assertions. Manchu must mount the
left-to-right vertical shell and retain its complete vertical caption spans.

The separate position shards do not use the ordinary app phase budget. The seven position methods
run once in a separate emulator job: Ainu Kana/Latin + Manchu (three), and
Tibetan/Dzongkha + Jeju + Nôm (four), each capped at 180 seconds. Each method keeps
its 45-second interaction bound. Native Back dismisses a previous field's IME
before revealing/tapping the next field; view clipping alone does not account
for keyboard occlusion. Native focus/input and all persistence assertions remain.
Caption reveal visits the same 64dp tiles column-first, avoiding a repeated
horizontal sweep for every row of a wide vertical caption. Host checks execute
the device helper and compare the exact tile set/area with the former row order;
their scroll model is not an Android runtime measurement. Timeout diagnostics
distinguish the shared 45-second budget from the individual 8-second wait bound.
Neither deadline nor any text/input/persistence assertion is relaxed.

Core and position jobs use the same API selection and prebuilt artifacts. Their
partial receipts cannot stand in for the complete union. The final `Emulator API`
gate requires both jobs to succeed, identical checkout/run/variant,
main/test APK and corresponding-source hashes, and the exact disjoint source-bound
app report union. Exact-identity groups from earlier attempts of the same run may
be reused; both positive attempt numbers are recorded and cannot be in the future.
Missing/failed/duplicate methods, wrong selectors/deadlines,
stale artifacts and SDK mismatches fail closed. Every source-declared method is
required according to its SDK eligibility and the explicit suite partition.
Count/selector contracts and synthetic receipts do not prove Android execution
or runtime. These
checks cover native layout boxes and input, not pixel-level glyph clipping,
linguistic acceptance, picker/import/export, forced IME visibility, enlarged-font
layouts, physical devices or all catalogue languages. The production dialog is
opened as a fixture; the assembly toolbar launch route retains its separate JVM
coverage. The existing glyph/font checks remain complementary.

## Selecting artifacts after a partial retry

The final emulator gate resolves each exact core/position artifact name to an
explicit ID before download. It paginates current-run artifacts and jobs, requires
the latest matching job to have succeeded, and requires exactly one nonexpired
artifact created/updated inside that job's recorded start/end interval. Repository,
run, workflow head, exact checkout in the name, SDK and positive/nonfuture attempt
identities must match. Duplicate names from earlier attempts are retained; numeric
artifact IDs and API list order are not chronological selection rules. Ambiguous
or incomplete metadata fails closed.

On a partial rerun, GitHub may carry a successful earlier job into the current
attempt's job metadata with its original execution interval. That interval selects
the existing successful core artifact, while the rerun position job selects its
new artifact. The unchanged composer still checks complete successful inventories,
exact prebuilt/source hashes and each artifact's declared original attempt. The
selection receipt does not replace those content checks. PR workflow head and
synthetic merge checkout are distinct identities and are checked separately.

Only the final composition job receives read-only Actions metadata permission;
no write permission or persistent credential is added. The selector has a one-minute
step cap inside the unchanged eight-minute composition-job cap. Existing device,
interaction, setup, report and composition deadlines remain unchanged.

The pinned download action re-lists with `latest: true` even for explicit IDs; its
SDK filters duplicate names by highest ID. The final gate therefore uses the
runner's existing GitHub CLI to GET each selected REST artifact ID directly, then
checks the selected SHA-256 before safe report extraction. Each transfer has a
90-second deadline; the two-transfer step is capped at four minutes within the
unchanged eight-minute job. Report archives are limited to 128 MiB compressed,
512 MiB expanded and 10,000 members. Unsafe paths, symlinks, duplicate members,
unsupported encodings and attempts to overwrite existing evidence are rejected.
No downloaded artifact can replace the saved selection receipt. The normal
content/inventory composer still runs after extraction.

## Pinned native source transport

The libjpeg-turbo 3.2.0 downloader switches from the official GitHub release URL
to that release's immutable asset API endpoint after a transient 502/503/504 or
socket timeout. The API requests archive bytes with `Accept: application/octet-stream`;
it is not the generated tag/codeload archive. Both routes require the unchanged
pinned SHA-256 before extraction. Permanent HTTP errors, certificate/other transport
errors and hash mismatches fail closed without trying replacement contents.
There are at most three requests total, with the existing 120-second socket timeout
and two/four-second backoffs; workflow preparation caps remain unchanged. Socket
timeouts are not a whole-transfer wall-clock guarantee. Stable attempted URLs are
logged, not signed redirect URLs. `sources.json` lists configured download routes,
not proof that every route was contacted. Existing source-cache markers and staged
installation remain unchanged. The fallback avoids repeated attempts against one
release-URL path; it does not claim independence from GitHub's asset hosting.
