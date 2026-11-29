"""Source-bound cancellation arithmetic; it is not a universal liveness proof."""
import ast
import math
from pathlib import Path
import re
import shlex
import unittest


ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = (ROOT / '.github/workflows/android.yml').read_text()
SHELL = (ROOT / 'tools/ci_emulator.sh').read_text()
RUNNER = (ROOT / 'tools/run_android_instrumentation.py').read_text()
PHASES = {'Paintroid': 180, 'app': 240, 'app-gallery-draft': 90, 'app-gallery-viewport': 45, 'app-dialog': 300, 'app-page-chooser': 60,
          'app-vertical-english-manchu': 180, 'app-vertical-literary-chinese-emoji': 180,
          'app-credit-restart-seed': 60, 'app-credit-restart-verify': 60}


def one(pattern, text):
    matches = re.findall(pattern, text, re.M)
    if len(matches) != 1:
        raise ValueError(f'Expected one source match for {pattern!r}: {matches!r}')
    return matches[0]


def body(shell, name):
    return shell.split(f'{name}() {{', 1)[1].split('\n}\n', 1)[0]


def shell_timeout(text, command):
    grace, deadline = one(r'timeout --kill-after=(\d+)s (\d+)s [^\n]*' + command, text)
    return int(deadline), int(grace)


def job(workflow, name):
    return one(r'^  ' + name + r':\n([\s\S]*?)(?=^  [a-z][\w-]*:|\Z)', workflow)


def step_minutes(block, name):
    step = one(r'^      - name: ' + re.escape(name) + r'\n([\s\S]*?)(?=^      - |\Z)', block)
    return int(one(r'^        timeout-minutes: (\d+)$', step))


def regression_budget(workflow):
    """Check explicit finite phase caps and six minutes of aggregate headroom."""
    checks = job(workflow, 'checks')
    names = ('Install pinned compiler cache', 'Prepare build tools and notices',
             'Run Python contracts', 'Run JVM regression tests',
             'Prepare lint native dependencies', 'Run Android lint')
    phases = {name: step_minutes(checks, name) for name in names}
    outer = int(one(r'^    timeout-minutes: (\d+)$', checks))
    declared = re.findall(r'^        timeout-minutes: (\d+)$', checks, re.M)
    expected = dict(zip(names, (2, 8, 31, 25, 6, 6)))
    observed = step_minutes(checks, 'Record observed prior-run environment')
    # Its one-minute ceiling is inside the existing six-minute overhead reserve.
    if len(declared) != len(phases) + 1 or phases != expected or observed != 1:
        raise ValueError('Every regression phase must keep one explicit finite cap')
    if outer != sum(phases.values()) + 6 or outer != 84:
        raise ValueError('Regression job must reserve overhead within a finite aggregate cap')
    return phases, outer


def controlled_model(shell, runner):
    """Read configured constants; ordinary local I/O is explicitly outside this sum."""
    joined = shell.replace('\\\n', ' ')
    invocations = re.findall(r'^\s*(?:if ! )?python3 tools/run_android_instrumentation.py ([^\n]+)', joined, re.M)
    ordinary_api30, ordinary_api35 = map(int, one(
        r'local ordinary_timeout=(\d+)\n\s*#[^\n]+\n\s*if \(\( TEST_API == 35 \)\); then ordinary_timeout=(\d+); fi', shell))
    if ordinary_api30 != 210 or ordinary_api35 != 240:
        raise ValueError('Ordinary phase deadline no longer matches the SDK policy')
    phases = {}
    for line in invocations:
        args = shlex.split(line)
        suite = args[args.index('--suite') + 1]
        if suite in phases:
            raise ValueError(f'Duplicate invocation: {suite}')
        seconds = args[args.index('--timeout-seconds') + 1]
        if suite == 'app' and seconds != '$ordinary_timeout':
            raise ValueError('Ordinary phase must use its SDK-specific deadline')
        phases[suite] = ordinary_api35 if suite == 'app' else int(seconds)
    if phases != PHASES:
        raise ValueError(f'Inner phase deadlines or invocation inventory changed: {phases}')

    syntax = ast.parse(runner)
    preparation = {}
    for node in ast.walk(syntax):
        if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
            name = node.targets[0].id
            if name in {'device_sdk', 'installed', 'instrumentation', 'live'} and isinstance(node.value, ast.Call):
                value = next(k.value for k in node.value.keywords if k.arg == 'timeout')
                preparation[name] = ast.literal_eval(value)
    if set(preparation) != {'device_sdk', 'installed', 'instrumentation', 'live'}:
        raise ValueError('Runner preparation inventory changed')
    calls = [node for node in ast.walk(syntax) if isinstance(node, ast.Call)]
    tail = [ast.literal_eval(k.value) for node in calls if ast.unparse(node.func) == 'process.communicate'
            for k in node.keywords if k.arg == 'timeout']
    exceptional_wait = [ast.literal_eval(k.value) for node in calls if ast.unparse(node.func) == 'process.wait'
                        for k in node.keywords if k.arg == 'timeout' and isinstance(k.value, ast.Constant)]
    recovery = [ast.literal_eval(k.value) for node in calls if ast.unparse(node.func) == 'subprocess.run'
                and "'force-stop'" in ast.unparse(node.args[0])
                for k in node.keywords if k.arg == 'timeout']
    if len(tail) != 1 or len(exceptional_wait) != 1 or len(recovery) != 1:
        raise ValueError('Capture tail/recovery structure changed')
    tail, exceptional_wait, recovery = tail[0], exceptional_wait[0], recovery[0]

    main = body(joined, 'main')
    startup = sum(shell_timeout(main, command)[0] for command in ('avdmanager', 'wait-for-device', 'install -r -t'))
    legacy_readiness, current_readiness = one(
        r'if \(\( TEST_API < 30 \)\); then\s+'
        r'readiness_deadline=\$\(\(SECONDS \+ (\d+)\)\)\s+else\s+'
        r'readiness_deadline=\$\(\(SECONDS \+ (\d+)\)\)\s+fi', main)
    startup += int(current_readiness)
    restart = body(joined, 'run_credit_restart_regression')
    pid = int(one(r"credit_restart_command '[^']*' (\d+) shell", body(joined, 'credit_restart_pid')))
    pid_count = len(re.findall(r'^  credit_restart_pid \|\| return$', restart, re.M))
    boundary_commands = [int(n) for n in re.findall(r'credit_restart_command (?:\x27[^\x27]*\x27|"[^"]*") (\d+)', restart)]
    boundary = sum(boundary_commands) + pid_count * pid
    # Before seed: launcher and first outer PID. All later boundary checks stop on failure.
    before_seed = boundary_commands[0] + pid
    boundary_grace = int(one(r'timeout --kill-after=(\d+)s', body(joined, 'credit_restart_command')))
    reset = shell_timeout(body(joined, 'run_vertical_locale_matrix'), r"shell\s+'?rm -rf")[0]
    cleanup = body(joined, 'cleanup')
    collection = sum(sum(shell_timeout(cleanup, command)) for command in ('logcat -d', 'emu kill'))
    pulls = re.findall(r'timeout --kill-after=(\d+)s (\d+)s python3 tools/pull_device_evidence\.py\b', cleanup)
    if pulls != [('3', '15'), ('3', '15')]:
        raise ValueError('Exactly two shared 15s evidence collection envelopes with 3s grace required')
    collection += sum(int(grace) + int(deadline) for grace, deadline in pulls)
    dialog_collection = sum(shell_timeout(cleanup, r'python3 tools/pull_device_evidence\.py[^\n]*--remote /sdcard/Download/anpaint-ci-dialog-evidence'))
    collection += int(one(r'for attempt in \$\(seq 1 (\d+)\)', cleanup)) * int(one(r'^      sleep (\d+)$', cleanup))
    prep = preparation['device_sdk'] + preparation['installed'] + preparation['instrumentation']
    seed = prep + phases['app-credit-restart-seed'] + tail + preparation['live']
    verify = prep + phases['app-credit-restart-verify'] + tail
    success = startup + sum(phases.values()) + len(phases) * (prep + tail) + preparation['live'] + boundary + reset + collection
    # Timeout and exceptional-tail suffixes are alternatives, never accumulated together.
    extra_failure = max(tail + recovery, tail + exceptional_wait) - tail
    paths = {
        'api35_success': success,
        'api35_all_ten_with_four_recoveries': success + 4 * extra_failure,
        'api35_ordinary_gallery_dialog_or_page_failure': success - seed - verify - boundary + 8 * extra_failure,
        'api35_seed_failure': success - verify - (boundary - before_seed) + 4 * extra_failure,
        'api35_last_boundary_failure': success - verify + boundary_grace + 3 * extra_failure,
        'api30_five_with_five_recoveries': success - seed - verify - boundary - sum(prep + phases[phase] + tail for phase in ('app-dialog', 'app-page-chooser', 'app-gallery-viewport')) + 5 * extra_failure - dialog_collection - (ordinary_api35 - ordinary_api30),
    }
    return dict(startup=startup, instrumentation=sum(phases.values()), preparation=prep * len(phases),
                seed_pid=preparation['live'], boundary=boundary, reset=reset, tails=tail * len(phases),
                cleanup=collection, recovery=4 * extra_failure, paths=paths,
                preparation_per_phase=prep, tail_per_phase=tail, recovery_per_phase=extra_failure)


def validate_budget(workflow, shell=SHELL, runner=RUNNER):
    model = controlled_model(shell, runner)
    # Operational reserves, not inner deadlines or an assertion that I/O must finish.
    processing_seconds, job_overhead_minutes = 60, 4
    required_step = math.ceil((max(model['paths'].values()) + processing_seconds) / 60)
    device = job(workflow, 'device')
    step = step_minutes(device, 'Run prebuilt tests with deadlines and live logs')
    image = step_minutes(device, 'Install emulator image')
    outer = int(one(r'^    timeout-minutes: (\d+)$', device))
    if step < required_step or outer < step + image + job_overhead_minutes:
        raise ValueError('Outer cancellation budget does not admit the configured controlled path and allowances')
    return model, (step, image, outer), required_step


class TimeoutBudgetTest(unittest.TestCase):
    def test_actual_source_arithmetic_and_outer_hard_caps(self):
        model, limits, required = validate_budget(WORKFLOW)
        self.assertEqual({k: v for k, v in model.items() if k != 'paths'},
                         dict(startup=270, instrumentation=1395, preparation=900, seed_pid=10,
                              boundary=90, reset=10, tails=50, cleanup=72, recovery=40,
                              preparation_per_phase=90, tail_per_phase=5, recovery_per_phase=10))
        self.assertEqual(limits, (49, 6, 59))
        self.assertEqual(required, 49)

    def test_failure_gates_and_exclusive_tail_paths_are_not_double_counted(self):
        model = controlled_model(SHELL, RUNNER)
        self.assertEqual(model['paths'], {
            'api35_success': 2797, 'api35_all_ten_with_four_recoveries': 2837,
            'api35_ordinary_gallery_dialog_or_page_failure': 2467, 'api35_seed_failure': 2632,
            'api35_last_boundary_failure': 2673, 'api30_five_with_five_recoveries': 1699})
        main = body(SHELL, 'main')
        self.assertIn('if (( editor_failed )); then', main)
        self.assertIn('run_credit_restart_regression || failed=1', main)
        self.assertIn('"${seed_exclude[@]}" || return', SHELL)
        self.assertIn('returncode, timed_out = capture_live(command, log, args.timeout_seconds)', RUNNER)
        self.assertIn('if timed_out and target:', RUNNER)
        self.assertIn('process.wait(timeout=remaining)', RUNNER)

    def test_old_and_near_miss_execution_and_job_caps_fail_closed(self):
        for step in (15, 16, 35, 36, 41, 42, 43, 44, 45, 46, 47, 48):
            with self.subTest(step=step), self.assertRaises(ValueError):
                validate_budget(WORKFLOW.replace('timeout-minutes: 49', f'timeout-minutes: {step}'))
        for outer in (25, 36, 46, 51, 52, 53, 54, 55, 56, 57, 58):
            with self.subTest(job=outer), self.assertRaises(ValueError):
                validate_budget(WORKFLOW.replace('timeout-minutes: 59', f'timeout-minutes: {outer}'))

    def test_phase_deadline_or_invocation_changes_cannot_bypass_model(self):
        for changed in (SHELL.replace('--timeout-seconds 90', '--timeout-seconds 91'),
                        SHELL.replace('--suite app --timeout-seconds', '--suite changed --timeout-seconds'),
                        SHELL.replace('--suite app --timeout-seconds "$ordinary_timeout"', '--suite app --timeout-seconds 180'),
                        SHELL.replace('then ordinary_timeout=240', 'then ordinary_timeout=210')):
            with self.assertRaises(ValueError):
                validate_budget(WORKFLOW, changed)

    def test_source_preparation_growth_requires_rebudgeting(self):
        changed = RUNNER.replace('capture_output=True, text=True, timeout=60)',
                                 'capture_output=True, text=True, timeout=120)')
        self.assertNotEqual(changed, RUNNER)
        with self.assertRaises(ValueError):
            validate_budget(WORKFLOW, runner=changed)
        changed = SHELL.replace('readiness_deadline=$((SECONDS + 120))',
                                'readiness_deadline=$((SECONDS + 300))')
        with self.assertRaises(ValueError):
            validate_budget(WORKFLOW, shell=changed)

    def test_canonical_documentation_matches_the_current_phase_and_outer_caps(self):
        docs = (ROOT / 'CI.md').read_text()
        canonical = docs.split('## Deadlines and evidence', 1)[1].split('## How to conclude work', 1)[0]
        for text in ('59 minutes, including a 49-minute execution step',
                     'API35 dialog phase: 300 seconds',
                     '660 seconds on API30 and 1,215 seconds on API35',
                     '840 / 1,395', 'current 49-minute step'):
            self.assertIn(text, canonical)
        for stale in ('46 minutes', '36-minute', '750 seconds', '810 / 930'):
            self.assertNotIn(stale, canonical)
        self.assertIn('## Historical composed cancellation budgets', docs)
        dialog = docs.split('## Localized dialog evidence and separate phase', 1)[1]
        for text in ('Fourteen installed dialog method/class pairs', 'every SDK-eligible app identity',
                     '`app-dialog` report', '300-second cancellation cap', '45-second interaction limit',
                     'Fourteen individual maxima exceed that aggregate cap', 'timeout remains a failure',
                     '2× cases cover English/Hungarian caption and preview-rail reachability', 'C05 large-font ancestor visibility is still open'):
            self.assertIn(text, dialog)

    def test_checks_job_keeps_finite_caps_with_explicit_aggregate_headroom(self):
        checks = job(WORKFLOW, 'checks')
        phases, outer = regression_budget(WORKFLOW)
        self.assertEqual(phases, {'Install pinned compiler cache': 2,
            'Prepare build tools and notices': 8, 'Run Python contracts': 31,
            'Run JVM regression tests': 25, 'Prepare lint native dependencies': 6,
            'Run Android lint': 6})
        self.assertEqual((sum(phases.values()), outer), (78, 84))
        self.assertNotIn('continue-on-error', checks)
        for command in ('python python3 -m unittest discover', 'jvm ./gradlew',
                        'native ./gradlew', 'lint ./gradlew'):
            self.assertIn('bash tools/ci_run_timed.sh ' + command, checks)
        docs = (ROOT / 'CI.md').read_text()
        for text in ('Regression job: 84 minutes', 'Python contracts: 31 minutes',
                     'JVM regression: 25 minutes', '773.047 seconds',
                     '78 minutes total', '493.350 seconds', 'All tests, assertions, failure propagation'):
            self.assertIn(text, docs)

    def test_regression_budget_rejects_old_tight_unbounded_and_missing_caps(self):
        for outer in (0, 22, 38, 50, 60, 73, 78, 80):
            with self.subTest(outer=outer), self.assertRaises(ValueError):
                regression_budget(WORKFLOW.replace('timeout-minutes: 84', f'timeout-minutes: {outer}'))
        checks = job(WORKFLOW, 'checks')
        for changed in (checks.replace('timeout-minutes: 25', 'timeout-minutes: 0'),
                        checks.replace('timeout-minutes: 25', 'timeout-minutes: 31'),
                        checks.replace('        timeout-minutes: 25\n', '')):
            with self.assertRaises(ValueError):
                regression_budget(WORKFLOW.replace(checks, changed))


if __name__ == '__main__':
    unittest.main()
