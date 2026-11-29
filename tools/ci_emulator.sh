#!/usr/bin/env bash
set -euo pipefail

progress() {
  printf '[+%ss] %s\n' "$SECONDS" "$*" | tee -a "$report/startup.log"
}

# All readiness probes share one deadline. A service that is still starting may
# fail or stall briefly after sys.boot_completed; that is not a failed app test.
# Never retry instrumentation or an APK installation through this function.
wait_until_ready() {
  local label="$1" expected="$2" remaining probe status
  shift 2
  phase="$label"
  progress "$phase"
  while true; do
    if ! kill -0 "$emulator_pid" 2>/dev/null; then
      progress "FAILED: emulator exited during $phase" >&2
      return 1
    fi
    remaining=$((readiness_deadline - SECONDS))
    if (( remaining <= 0 )); then
      progress "FAILED: startup deadline reached during $phase" >&2
      return 124
    fi
    probe=10
    if (( remaining < probe )); then probe="$remaining"; fi
    if ready_output=$(timeout --kill-after=1s "${probe}s" "$adb" "$@" 2> "$report/last-probe-error.txt"); then
      ready_output="${ready_output//$'\r'/}"
      if [[ "$ready_output" == $expected ]]; then
        progress "Ready: $phase"
        return 0
      fi
      status=0
    else
      status=$?
    fi
    progress "Waiting: $phase (probe exit $status; $((readiness_deadline - SECONDS))s remain)"
    cat "$report/last-probe-error.txt" >> "$report/startup.log"
    # Keep the shared budget even when the last probe used its remaining time.
    if (( SECONDS < readiness_deadline )); then sleep 1; fi
  done
}

# This boundary is API35-only. Every command is bounded and every unexpected
# response fails; an absent process is never mistaken for an ADB transport error.
credit_restart_command() {
  local label="$1" seconds="$2" status
  shift 2
  printf '[+%ss] %s (maximum %ss)\n' "$SECONDS" "$label" "$seconds" >> "$boundary_log"
  if boundary_output=$(timeout --kill-after=1s "${seconds}s" "$adb" "$@" 2>&1); then status=0; else status=$?; fi
  printf '%s\nexit=%s\n' "$boundary_output" "$status" >> "$boundary_log"
  return "$status"
}

credit_restart_pid() {
  credit_restart_command 'Read app PID with explicit absence protocol' 10 shell \
    'p=$(pidof paint.anpaint.android); s=$?; if [ "$s" = 0 ]; then printf "alive:%s\n" "$p"; elif [ "$s" = 1 ]; then echo absent; else exit "$s"; fi' || return
  boundary_output="${boundary_output//$'\r'/}"
  if [[ "$boundary_output" == absent || "$boundary_output" =~ ^alive:[1-9][0-9]*$ ]]; then return 0; fi
  printf 'FAILED: malformed PID response\n' >> "$boundary_log"
  return 1
}

run_credit_restart_regression() {
  local seed_class=paint.anpaint.android.AcceptedCreditRestartSeedTest
  local verify_class=paint.anpaint.android.AcceptedCreditRestartVerifyTest
  local phase_root="$report/app/accepted-credit-restart" classes owner seed_pid
  local -a seed_exclude=(--exclude-class "$verify_class") verify_exclude=(--exclude-class "$seed_class")
  rm -rf "$phase_root/seed" "$phase_root/verify"
  mkdir -p "$phase_root"
  boundary_log="$phase_root/boundary.log"
  : > "$boundary_log"
  # Initialize before doing anything: a failed seed/boundary never inherits a
  # stale successful verify summary from an earlier invocation.
  printf 'NOT RUN: seed and external live-process boundary have not passed\n' > "$phase_root/verify-status.txt"
  rm -f "$phase_root/coverage.json" "$phase_root/seed/summary.json" "$phase_root/verify/summary.json"
  classes=$(python3 - <<'INVENTORY'
import sys
from pathlib import Path
sys.path.insert(0, 'tools')
from run_android_instrumentation import declared_tests, restart_partition
ordinary, _, _ = restart_partition(declared_tests(Path('app/src/androidTest')))
print('\n'.join(sorted({owner for owner, _ in ordinary})))
INVENTORY
  ) || return
  while IFS= read -r owner; do
    seed_exclude+=(--exclude-class "$owner")
    verify_exclude+=(--exclude-class "$owner")
  done <<< "$classes"
  phase='Accepted-credit restart: bootstrap live app'
  progress "$phase"
  credit_restart_command 'Start ordinary launcher' 30 shell am start -W -n \
    paint.anpaint.android/org.catrobat.paintroid.classic.ClassicPaintActivity || return
  credit_restart_pid || return
  [[ "$boundary_output" =~ ^alive:[1-9][0-9]*$ ]] || { echo 'FAILED: no live seed process' >> "$boundary_log"; return 1; }
  seed_pid="${boundary_output#alive:}"
  phase='Accepted-credit restart: complete seed without activity cleanup'
  progress "$phase"
  python3 tools/run_android_instrumentation.py --adb "$adb" \
    --apk "build/prebuilt/app/build/outputs/apk/androidTest/$variant/app-$variant-androidTest.apk" \
    --component paint.anpaint.android.test/androidx.test.runner.AndroidJUnitRunner \
    --source-tests app/src/androidTest --output "$phase_root/seed" \
    --suite app-credit-restart-seed --timeout-seconds 60 --leave-target-running "${seed_exclude[@]}" || return
  # Do not trust exit=0 alone, including a wrapper accidentally changed later.
  python3 - "$phase_root/seed/summary.json" "$seed_pid" <<'SEED_REPORT' || return
import json, sys
from runpy import run_path
runner = run_path('tools/run_android_instrumentation.py')
report = json.load(open(sys.argv[1]))
seed = runner['restart_partition'](runner['declared_tests'](runner['Path']('app/src/androidTest')))[1]
actual = [(c['classname'], c['name']) for c in report['cases'] if c['status'] == 'passed']
if (report.get('success') is not True or report.get('leave_target_running') is not True
        or report.get('target_pid_before_instrumentation') != int(sys.argv[2])
        or report.get('expected_tests') != 1 or report.get('completed_tests') != 1
        or len(report['cases']) != 1 or len(actual) != 1 or set(actual) != seed):
    raise SystemExit('Seed report does not prove complete success in the original live process')
SEED_REPORT
  printf '[+%ss] Complete successful seed report verified; PID=%s\n' "$SECONDS" "$seed_pid" >> "$boundary_log"
  credit_restart_pid || return
  [[ "$boundary_output" == "alive:$seed_pid" ]] || { echo 'FAILED: seed process changed or died before force-stop' >> "$boundary_log"; return 1; }
  credit_restart_command 'Gallery must still be the resumed activity' 10 shell dumpsys activity activities || return
  grep -Eq '(topResumedActivity|mResumedActivity).*paint\.anpaint\.android/org\.catrobat\.paintroid\.classic\.MediaGalleryActivity' <<< "$boundary_output" || {
    echo 'FAILED: Gallery is no longer resumed' >> "$boundary_log"; return 1;
  }
  # Check again after dumpsys: only a currently live original PID may be killed.
  credit_restart_pid || return
  [[ "$boundary_output" == "alive:$seed_pid" ]] || { echo 'FAILED: seed process vanished before force-stop' >> "$boundary_log"; return 1; }
  phase='Accepted-credit restart: external force-stop of live seed'
  progress "$phase"
  credit_restart_command "Force-stop verified live PID $seed_pid" 10 shell am force-stop paint.anpaint.android || return
  credit_restart_pid || return
  [[ "$boundary_output" == absent ]] || { echo 'FAILED: process remains after force-stop' >> "$boundary_log"; return 1; }
  printf '[+%ss] Verified target PID absent before normal verify instrumentation\n' "$SECONDS" >> "$boundary_log"
  phase='Accepted-credit restart: fresh-process verification'
  progress "$phase"
  printf 'RUNNING: complete seed and external live-process boundary passed\n' > "$phase_root/verify-status.txt"
  if ! python3 tools/run_android_instrumentation.py --adb "$adb" \
    --apk "build/prebuilt/app/build/outputs/apk/androidTest/$variant/app-$variant-androidTest.apk" \
    --component paint.anpaint.android.test/androidx.test.runner.AndroidJUnitRunner \
    --source-tests app/src/androidTest --output "$phase_root/verify" \
    --suite app-credit-restart-verify --timeout-seconds 60 "${verify_exclude[@]}"; then
    printf 'FAILED: see verify summary and raw instrumentation log\n' > "$phase_root/verify-status.txt"
    return 1
  fi
  printf 'COMPLETED: see strict verify summary\n' > "$phase_root/verify-status.txt"
  # The main driver checks the disjoint ordinary/gallery/vertical-shards/seed/verify union only
  # after every selected invocation. The process boundary itself is unchanged.
}

run_vertical_locale_matrix() {
  local vertical_class=paint.anpaint.android.VerticalLocaleDeviceTest
  local failed=0
  # Never reuse screenshots or a successful summary from a previous invocation.
  rm -rf "$report/app-vertical" "$report/app/vertical-locale-evidence" "$report/vertical-locale-export"
  rm -f "$report/vertical-locale-screenshots.json" "$report/vertical-control-reachability.json" "$report/vertical-locale-export.json"
  timeout --kill-after=3s 10s "$adb" shell \
    'rm -rf /sdcard/Download/anpaint-ci-vertical-evidence && test ! -e /sdcard/Download/anpaint-ci-vertical-evidence' || return
  vertical_started=1
  # Two disjoint invocations provision 360s aggregate vertical time (formerly
  # 180s). Each keeps the existing 180s ceiling; CI.md models the enclosing budget.
  # Each original method runs once, with its native input and both orientations.
  phase='Vertical locale native-input matrix: English + Manchu'
  progress "$phase"
  python3 tools/run_android_instrumentation.py --adb "$adb" \
    --apk "build/prebuilt/app/build/outputs/apk/androidTest/$variant/app-$variant-androidTest.apk" \
    --component paint.anpaint.android.test/androidx.test.runner.AndroidJUnitRunner \
    --source-tests app/src/androidTest --output "$report/app-vertical/english-manchu/androidTest-results" \
    --suite app-vertical-english-manchu --timeout-seconds 180 \
    --include-test "$vertical_class#verticalEnglishPickerRibbonToolsAndJpegUseNativeInputInBothOrientations" \
    --include-test "$vertical_class#manchuPickerRibbonToolsAndJpegUseNativeInputInBothOrientations" || failed=1
  # A failed first shard remains failed; the second is distinct coverage, never
  # a retry. Preserve all partial evidence for the existing EXIT collector.
  phase='Vertical locale native-input matrix: Literary Chinese + emoji'
  progress "$phase"
  python3 tools/run_android_instrumentation.py --adb "$adb" \
    --apk "build/prebuilt/app/build/outputs/apk/androidTest/$variant/app-$variant-androidTest.apk" \
    --component paint.anpaint.android.test/androidx.test.runner.AndroidJUnitRunner \
    --source-tests app/src/androidTest --output "$report/app-vertical/literary-chinese-emoji/androidTest-results" \
    --suite app-vertical-literary-chinese-emoji --timeout-seconds 180 \
    --include-test "$vertical_class#literaryChinesePickerRibbonToolsAndJpegUseNativeInputInBothOrientations" \
    --include-test "$vertical_class#verticalEmojiPickerRibbonToolsAndJpegUseNativeInputInBothOrientations" || failed=1
  return "$failed"
}

# Keep the existing gallery draft and credit coverage under its original cap.
# The viewport proof has a separate, shorter cap and exact receipt on API35.
run_gallery_draft_regression() {
  local gallery_class=paint.anpaint.android.GalleryDraftDeviceTest
  local -a api35_gallery=()
  # API35 also verifies that an accepted credit survives vertical English.
  if test "$TEST_API" = 35; then
    api35_gallery+=(--include-test "paint.anpaint.android.EditorDeviceTest#insertedCreditsRemainOriginalAndCopyableAfterChoosingVerticalEnglish")
  fi
  phase='Gallery-draft instrumentation (90s maximum)'
  progress "$phase"
  python3 tools/run_android_instrumentation.py --adb "$adb" \
    --apk "build/prebuilt/app/build/outputs/apk/androidTest/$variant/app-$variant-androidTest.apk" \
    --component paint.anpaint.android.test/androidx.test.runner.AndroidJUnitRunner \
    --source-tests app/src/androidTest --output "$report/app-gallery-draft/androidTest-results" \
    --suite app-gallery-draft --timeout-seconds 90 \
    --include-test "$gallery_class#cancelledRecreatedGalleryDraftKeepsTheOriginalDocumentAndCredits" \
    --include-test "$gallery_class#confirmedRecreatedGalleryDraftReturnsToTheCoveredRecreatedEditor" \
    --include-test "$gallery_class#savedFirstCreditSurvivesRecreationAndCancellationOfAnEmptySecondDraft" "${api35_gallery[@]}"
}

run_gallery_viewport_regression() {
  local test_id=paint.anpaint.android.GalleryViewportDeviceTest#realBrowserKeepsItsViewportAtLargeTextAcrossGalleryRotation
  phase='Gallery viewport instrumentation (45s maximum)'
  progress "$phase"
  python3 tools/run_android_instrumentation.py --adb "$adb" \
    --apk "build/prebuilt/app/build/outputs/apk/androidTest/$variant/app-$variant-androidTest.apk" \
    --component paint.anpaint.android.test/androidx.test.runner.AndroidJUnitRunner \
    --source-tests app/src/androidTest --output "$report/app-gallery-viewport/androidTest-results" \
    --suite app-gallery-viewport --timeout-seconds 45 --include-test "$test_id"
}

# Explicit API35 dialog workload; the ordinary runner has its own independent cap.
# Three normal-font colour cases replace the archived limitation identity.
run_dialog_regression() {
  local dialog_class=paint.anpaint.android.LocalizedDialogDeviceTest
  local colour_class=paint.anpaint.android.ColourViewportDeviceTest
  phase='Installed dialog phase (300s maximum)'
  progress "$phase"
  dialog_started=1
  python3 tools/run_android_instrumentation.py --adb "$adb" \
    --apk "build/prebuilt/app/build/outputs/apk/androidTest/$variant/app-$variant-androidTest.apk" \
    --component paint.anpaint.android.test/androidx.test.runner.AndroidJUnitRunner \
    --source-tests app/src/androidTest --output "$report/app-dialog/androidTest-results" \
    --suite app-dialog --timeout-seconds 300 \
    --include-test "$dialog_class#northKoreanAttributionAndConditionalCropUseRealConsumers" \
    --include-test "$dialog_class#southKoreanAttributionAndConditionalCropUseRealConsumers" \
    --include-test "$dialog_class#mixedKoreanAttributionAndConditionalCropUseRealConsumers" \
    --include-test "$dialog_class#aboutThirdPartyNoticeRetainsRotationAndNativeFooterFlow" \
    --include-test "$dialog_class#aboutArtworkNoticeCompletesNativeFooterFlow" \
    --include-test "$dialog_class#aboutGimpTranslationNoticeCompletesNativeFooterFlow" \
    --include-test "$dialog_class#retainedCreditDialogKeepsDraftSelectionAndNativeListenersAcrossRotation" \
    --include-test "$colour_class#normalAdvancedColourKeepsFiniteViewportAndFixedControls" \
    --include-test "$colour_class#retainedColourStateSurvivesRotationImeCancelAndReopen" \
    --include-test "$colour_class#hungarianColourCaptionsFitPortraitAndLandscape" \
    --include-test "$colour_class#largeEnglishColourCaptionsAndPreviewRemainReachable" \
    --include-test "$colour_class#largeHungarianColourCaptionsAndPreviewRemainReachable" \
    --include-test "$colour_class#largeEnglishColourImeBackAndFooterLifecycle" \
    --include-test "$colour_class#largeHungarianColourImeBackAndFooterLifecycle" \
    --include-test "paint.anpaint.android.EditorDeviceTest#hakkaTaggedDibWarningKeepsTheEditingCanvasAndAllowsOpeningSrgbPng" \
    --include-test "paint.anpaint.android.EditorDeviceTest#jpegQualityChangesOutputAndEveryAdditionalFormatReachesTheCorrectFilePicker" \
    --include-test "paint.anpaint.android.CzechSaveAsViewportDeviceTest#czechSaveAsRetainsDraftAtDoubleTextAcrossRotation"
}

# Keep the PDF/TIFF consumer in the required union, but don't let earlier
# dialog paths spend the page chooser's entire cancellation budget.
run_page_chooser_regression() {
  local page_class=paint.anpaint.android.PageCountWordingDeviceTest
  phase='Installed PDF/TIFF page chooser (60s maximum)'
  progress "$phase"
  python3 tools/run_android_instrumentation.py --adb "$adb" \
    --apk "build/prebuilt/app/build/outputs/apk/androidTest/$variant/app-$variant-androidTest.apk" \
    --component paint.anpaint.android.test/androidx.test.runner.AndroidJUnitRunner \
    --source-tests app/src/androidTest --output "$report/app-page-chooser/androidTest-results" \
    --suite app-page-chooser --timeout-seconds 60 \
    --include-test "$page_class#oneAndTwoPagePdfAndTiffRetainCountsNamesControlsAndSelectionInEnglishAndFrench"
}

cleanup() {
  local status=$? pull_status logcat_status adb_server_log
  trap - ERR
  set +e
  progress "Collecting logs and stopping emulator (result $status, phase: $phase)"
  # Mandatory app-owned exports come before the best-effort bulk diagnostic.
  # A logcat transport failure must not prevent an otherwise available capture.
  # Dialog starts with a shell archive; an isolated sync pull may follow within the same deadline.
  # Passive same-boot recovery never reruns tests/captures or relaxes validation.
  : > "$report/collection-status.log"
  if (( ${dialog_started:-0} )); then
    if timeout --kill-after=3s 15s python3 tools/pull_device_evidence.py \
        --adb "$adb" --serial "$ANDROID_SERIAL" --boot-id "${emulator_boot_id:-}" \
        --sdk "$TEST_API" --abi "$emulator_abi" --emulator-pid "${emulator_pid:-0}" \
        --remote /sdcard/Download/anpaint-ci-dialog-evidence \
        --output "$report/dialog-export" > "$report/dialog-pull.log" 2>&1; then
      pull_status=0
    else
      pull_status=$?
    fi
    printf 'dialog_pull_exit=%s\n' "$pull_status" >> "$report/collection-status.log"
    if (( pull_status != 0 )); then
      progress 'FAILED: could not collect installed dialog evidence' >&2
      if (( status == 0 )); then status=1; fi
    elif ! python3 tools/dialog_evidence_transport.py "$report/dialog-export" \
        --dialog-summary "$report/app-dialog/androidTest-results/summary.json" \
        --output "$report/app/dialog-evidence" --receipt "$report/dialog-evidence.json" \
        > "$report/dialog-export.log" 2>&1; then
      progress 'FAILED: incomplete or corrupt installed dialog evidence' >&2
      if (( status == 0 )); then status=1; fi
    fi
  fi
  if (( ${vertical_started:-0} )); then
    mkdir -p "$report/app"
    if timeout --kill-after=3s 15s python3 tools/pull_device_evidence.py \
        --adb "$adb" --serial "$ANDROID_SERIAL" --boot-id "${emulator_boot_id:-}" \
        --sdk "$TEST_API" --abi "$emulator_abi" --emulator-pid "${emulator_pid:-0}" \
        --remote /sdcard/Download/anpaint-ci-vertical-evidence \
        --output "$report/vertical-locale-export" > "$report/vertical-locale-pull.log" 2>&1; then
      pull_status=0
    else
      pull_status=$?
    fi
    printf 'vertical_pull_exit=%s\n' "$pull_status" >> "$report/collection-status.log"
    if (( pull_status != 0 )); then
      progress 'FAILED: could not collect vertical locale screenshots' >&2
      if (( status == 0 )); then status=1; fi
    elif ! python3 tools/vertical_evidence_transport.py "$report/vertical-locale-export" \
        --sdk "$TEST_API" --output "$report/app/vertical-locale-evidence" \
        --receipt "$report/vertical-locale-export.json" > "$report/vertical-locale-export.log" 2>&1; then
      progress 'FAILED: incomplete or corrupt app-owned vertical evidence export' >&2
      if (( status == 0 )); then status=1; fi
    elif ! python3 tools/vertical_locale_matrix.py verify-screenshots \
        "$report/app/vertical-locale-evidence" --output "$report/vertical-locale-screenshots.json" \
        > "$report/vertical-locale-inventory.log" 2>&1; then
      progress 'FAILED: incomplete vertical locale screenshot matrix' >&2
      if (( status == 0 )); then status=1; fi
    elif ! python3 tools/vertical_control_reachability.py \
        "$report/app/vertical-locale-evidence/reachability" --sdk "$TEST_API" --output "$report/vertical-control-reachability.json" \
        > "$report/vertical-control-reachability.log" 2>&1; then
      progress 'FAILED: incomplete native control-reachability evidence' >&2
      if (( status == 0 )); then status=1; fi
    fi
  fi
  progress 'Collecting best-effort logcat after mandatory evidence'
  if timeout --kill-after=3s 10s "$adb" logcat -d > "$report/logcat.txt" 2>&1; then
    logcat_status=0
  else
    logcat_status=$?
  fi
  printf 'logcat_exit=%s\n' "$logcat_status" >> "$report/collection-status.log"
  # Retain a bounded tail of the existing runner-owned server log when present.
  # Do not start/restart ADB or add another device command during cleanup.
  adb_server_log="${TMPDIR:-/tmp}/adb.$UID.log"
  if [[ -f "$adb_server_log" && ! -L "$adb_server_log" ]]; then
    tail -c 65536 "$adb_server_log" > "$report/adb-server-tail.log" 2>&1
  fi
  printf 'result=%s\n' "$status" >> "$report/collection-status.log"
  timeout --kill-after=3s 10s "$adb" emu kill
  if test -n "$emulator_pid"; then
    kill "$emulator_pid" 2>/dev/null
    for attempt in $(seq 1 10); do
      kill -0 "$emulator_pid" 2>/dev/null || break
      sleep 1
    done
    kill -KILL "$emulator_pid" 2>/dev/null || true
  fi
  exit "$status"
}

main() {
  : "${TEST_API:?Set TEST_API to 21, 24, 30, or 35}"
  case "$TEST_API" in 21|24|30|35) ;; *) exit 2;; esac
  emulator_abi="${EMULATOR_ABI:-x86_64}"
  case "$emulator_abi" in x86|x86_64) ;; *) exit 2;; esac
  app_group="${APP_TEST_GROUP:-core}"
  if (( TEST_API < 30 )); then app_group=all; fi
  case "$app_group" in all|core) ;; position) (( TEST_API >= 30 )) || exit 2;; *) exit 2;; esac
  variant="${BUILD_VARIANT:-debug}"
  case "$variant" in debug|release) ;; *) exit 2;; esac
  export ANDROID_SERIAL=emulator-5554
  adb="$ANDROID_HOME/platform-tools/adb"
  report="build/reports/android-api-$TEST_API"
  mkdir -p "$report"
  emulator_pid=''
  vertical_started=0
  dialog_started=0
  rm -rf "$report/dialog-export" "$report/app/dialog-evidence"
  rm -rf "$report/dialog-export-attempts" "$report/vertical-locale-export-attempts"
  rm -f "$report/dialog-export-transfer.json" "$report/vertical-locale-export-transfer.json"
  rm -f "$report/dialog-evidence.json"
  rm -f "$report/app/coverage.json" "$report/app/ordinary-gallery-coverage.json" \
    "$report/app/vertical-coverage.json" "$report/app/accepted-credit-restart/coverage.json"
  phase='Create virtual device'
  trap cleanup EXIT
  trap 'progress "Interrupted during $phase"; exit 124' TERM INT
  trap 'status=$?; progress "FAILED: $phase (exit $status): $BASH_COMMAND" >&2; exit "$status"' ERR
  progress "$phase (API $TEST_API, $emulator_abi)"
  timeout --kill-after=5s 30s "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" create avd \
    --force --name "codec$TEST_API" --package "system-images;android-$TEST_API;google_apis;$emulator_abi" <<< no
  phase='Launch emulator'
  progress "$phase"
  "$ANDROID_HOME/emulator/emulator" -avd "codec$TEST_API" -port 5554 \
    -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics -gpu swiftshader_indirect \
    -memory 2048 -cores 2 > "$report/emulator.log" 2>&1 &
  emulator_pid=$!
  phase='Discover ADB device (60s maximum)'
  progress "$phase"
  timeout --kill-after=5s 60s "$adb" wait-for-device
  # Legacy system images need more time to finish first-boot services.
  if (( TEST_API < 30 )); then
    readiness_deadline=$((SECONDS + 180))
  else
    readiness_deadline=$((SECONDS + 120))
  fi
  wait_until_ready 'Android boot' 1 shell getprop sys.boot_completed
  wait_until_ready 'Verify Android API' '*' shell getprop ro.build.version.sdk
  if [[ "$ready_output" != "$TEST_API" ]]; then
    progress "FAILED: expected API $TEST_API, received $ready_output" >&2
    exit 1
  fi
  wait_until_ready 'Verify native ABI' '*' shell getprop ro.product.cpu.abi
  if [[ "$ready_output" != "$emulator_abi" ]]; then
    progress "FAILED: expected emulator ABI $emulator_abi, received $ready_output" >&2
    exit 1
  fi
  if (( TEST_API >= 30 )); then
    # Same startup deadline; bind later read-only transport recovery to this boot.
    wait_until_ready 'Record emulator boot identity' '*' shell cat /proc/sys/kernel/random/boot_id
    if [[ ! "$ready_output" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ ]]; then
      progress 'FAILED: malformed emulator boot identity' >&2
      exit 1
    fi
    emulator_boot_id="$ready_output"
  fi
  if (( TEST_API < 30 )); then
    # Android 5/7 predates some modern `cmd package` entry points.
    wait_until_ready 'Package manager' 'package:*' shell pm path android
  else
    wait_until_ready 'Package manager' 'package:*' shell cmd package path android
  fi
  for setting in window_animation_scale transition_animation_scale animator_duration_scale; do
    wait_until_ready "Disable $setting" '*' shell settings put global "$setting" 0
  done
  # A synthetic MENU key can wait for a launcher window that has not appeared
  # yet, triggering an input-dispatch ANR during first boot. Dismiss directly.
  if (( TEST_API >= 23 )); then
    wait_until_ready 'Dismiss keyguard' '*' shell wm dismiss-keyguard
  else
    # Android 5 predates `wm dismiss-keyguard`; the fresh emulator has no secure lock.
    # Do not send MENU during boot: it can stall waiting for input dispatch.
    progress 'Android 5: no wm dismiss-keyguard; proceeding on unprotected emulator'
  fi
  phase='Install main APK (60s maximum)'
  progress "$phase"
  timeout --kill-after=5s 60s "$adb" install -r -t "build/prebuilt/app/build/outputs/apk/$variant/app-$variant.apk"
  # Separate job, same bounded startup/cleanup and exact prebuilt APKs. It does
  # not add invocations to the already-budgeted 49-minute core execution step.
  if [[ "$app_group" == position ]]; then
    source tools/ci_position.sh
    run_position_regression
    exit "$?"
  fi
  failed=0
  extra=()
  if (( TEST_API < 35 )); then
    # Gain-map decoding needs API 34; the API35 run remains responsible for it.
    extra+=(--exclude-class org.catrobat.paintroid.classic.UltraHdrImportTest)
  fi
  phase='Native/import instrumentation'
  progress "$phase"
  python3 tools/run_android_instrumentation.py --adb "$adb" \
    --apk "build/prebuilt/Paintroid/build/outputs/apk/androidTest/$variant/Paintroid-$variant-androidTest.apk" \
    --component org.catrobat.paintroid.test/androidx.test.runner.AndroidJUnitRunner \
    --source-tests Paintroid/src/androidTest --output "$report/Paintroid/androidTest-results" \
    --suite Paintroid --timeout-seconds 180 "${extra[@]}" || failed=1
  rm -rf "$report/app" "$report/app-gallery-draft" "$report/app-gallery-viewport" \
    "$report/app-dialog" "$report/app-page-chooser" "$report/app-vertical"
  editor_failed=0
  local ordinary_timeout=210
  # The API 35 ordinary suite has additional installed UI cases.
  if (( TEST_API == 35 )); then ordinary_timeout=240; fi
  if (( TEST_API >= 26 )); then
    # API35 moves existing gallery-credit and export-picker methods into their
    # bounded gallery, dialog and position invocations; API30 keeps its own inventory.
    local -a ordinary_extra=()
    if test "$TEST_API" = 35; then
      ordinary_extra+=(--exclude-class paint.anpaint.android.PageCountWordingDeviceTest
        --exclude-class paint.anpaint.android.GalleryViewportDeviceTest \
        --exclude-test "paint.anpaint.android.EditorDeviceTest#insertedCreditsRemainOriginalAndCopyableAfterChoosingVerticalEnglish" \
        --exclude-test "paint.anpaint.android.EditorDeviceTest#hakkaTaggedDibWarningKeepsTheEditingCanvasAndAllowsOpeningSrgbPng" \
        --exclude-test "paint.anpaint.android.EditorDeviceTest#jpegQualityChangesOutputAndEveryAdditionalFormatReachesTheCorrectFilePicker" \
        --exclude-test "paint.anpaint.android.EditorDeviceTest#czechAssemblyKeepsTraySortSeparateFromCanvasAndExportOrder" \
        --exclude-test "paint.anpaint.android.EditorDeviceTest#correctedLocalesOpenCanonicalAssemblyHelpThroughTheNativePicker" \
        --exclude-test "paint.anpaint.android.EditorDeviceTest#bretonPickerShowsAndActivatesBothVisibleFitCommands")
    fi
    phase='Editor instrumentation'
    progress "$phase"
    python3 tools/run_android_instrumentation.py --adb "$adb" \
      --apk "build/prebuilt/app/build/outputs/apk/androidTest/$variant/app-$variant-androidTest.apk" \
      --component paint.anpaint.android.test/androidx.test.runner.AndroidJUnitRunner \
      --source-tests app/src/androidTest --output "$report/app/androidTest-results" \
      --suite app --timeout-seconds "$ordinary_timeout" "${ordinary_extra[@]}" \
      --exclude-class paint.anpaint.android.AcceptedCreditRestartSeedTest \
      --exclude-class paint.anpaint.android.AcceptedCreditRestartVerifyTest \
      --exclude-class paint.anpaint.android.VerticalLocaleDeviceTest \
      --exclude-class paint.anpaint.android.GalleryDraftDeviceTest \
      --exclude-class paint.anpaint.android.LocalizedDialogDeviceTest \
    --exclude-class paint.anpaint.android.CzechSaveAsViewportDeviceTest \
      --exclude-class paint.anpaint.android.AssemblyPositionDeviceTest \
      --exclude-class paint.anpaint.android.ColourViewportDeviceTest || editor_failed=1
  else
    mkdir -p "$report/app"
    printf 'NOT RUN: ordinary editor classes require API 26 or later; actual API %s\n' "$TEST_API" \
      > "$report/app/status.txt"
  fi
  if (( TEST_API >= 30 )); then
    run_gallery_draft_regression || editor_failed=1
  else
    mkdir -p "$report/app-gallery-draft"
    printf 'NOT RUN: gallery-draft class requires API 30; actual API %s\n' "$TEST_API" \
      > "$report/app-gallery-draft/status.txt"
  fi
  if test "$TEST_API" = 35; then
    run_gallery_viewport_regression || editor_failed=1
    run_dialog_regression || editor_failed=1
    run_page_chooser_regression || editor_failed=1
  fi
  if (( editor_failed )); then failed=1; fi
  phase='Vertical locale native-input matrix'
  progress "$phase"
  if (( TEST_API >= 29 )); then
    run_vertical_locale_matrix || failed=1
  else
    mkdir -p "$report/app-vertical"
    printf 'NOT RUN: vertical-locale class requires API 29; actual API %s\n' "$TEST_API" \
      > "$report/app-vertical/status.txt"
  fi
  if test "$TEST_API" = 35; then
    if (( editor_failed )); then
      mkdir -p "$report/app/accepted-credit-restart"
      printf 'NOT RUN: ordinary editor, gallery draft/viewport or dialog suite failed\n' > "$report/app/accepted-credit-restart/verify-status.txt"
    else
      run_credit_restart_regression || failed=1
    fi
  else
    mkdir -p "$report/app/accepted-credit-restart"
    printf 'NOT RUN: accepted-credit abrupt-process-stop regression is API35-only; both phase classes excluded on API %s\n' "$TEST_API" \
      > "$report/app/accepted-credit-restart/verify-status.txt"
  fi
  phase='Verify core SDK-specific app phase inventory (position job required separately)'
  progress "$phase"
  python3 tools/app_instrumentation_matrix.py --source-tests app/src/androidTest \
    --sdk "$TEST_API" --root "$report" --group "$app_group" || failed=1
  phase='Instrumentation complete'
  progress "$phase (result $failed)"
  exit "$failed"
}

if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then main "$@"; fi

