#!/usr/bin/env bash
# Host regressions for the packaged module shell scripts. Android commands are
# replaced by recorders; every suite works in its own temporary directory.
#   tests/ci_module_shell.sh            # control.sh suites under dash and bash
#   SHELLS="bash" tests/ci_module_shell.sh
set -u
cd "$(dirname "$0")/.."
shells=${SHELLS:-dash bash}
passed=0
failed=()

check() {
    local label=$1 output
    shift
    if output=$("$@" 2>&1); then
        passed=$((passed + 1))
        echo "ok   $label: $(printf '%s\n' "$output" | tail -n 1 | cut -c1-140)"
    else
        failed+=("$label")
        echo "FAIL $label"
        echo "::group::$label output"
        printf '%s\n' "$output" | tail -n 60
        echo "::endgroup::"
    fi
}

for shell in $shells; do
    command -v "$shell" >/dev/null || { echo "::error::$shell is not installed"; exit 2; }
    for suite in profile-replacement protection-lifecycle tcp-keepalive hotspot-forwarding \
        game-compat hotspot-guard; do
        check "$suite ($shell)" "$shell" "tests/$suite-check.sh" module/control.sh
    done
    # Split bootstrap uninstaller: only its control calls, against a stub.
    check "uninstall-cleanup ($shell)" "$shell" tests/uninstall-cleanup-check.sh
done
# Split bootstrap dispatcher and session transitions (bash fixtures).
for suite in split-dispatch split-session split-watch split-service; do
    check "$suite (bash)" bash "tests/$suite-check.sh"
done

echo "$passed/$((passed + ${#failed[@]})) module shell suites passed"
if [ "${#failed[@]}" -gt 0 ]; then
    echo "::error::Module shell suites failed: ${failed[*]}"
    exit 1
fi
