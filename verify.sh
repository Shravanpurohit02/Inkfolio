#!/data/data/com.termux/files/usr/bin/bash

set -u
set -o pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

java_major_version() {
    local java_path="$1"
    local version

    version="$("$java_path" -version 2>&1 | sed -n 's/.*version "\([^"]*\)".*/\1/p' | head -n 1)"
    case "$version" in
        1.*) version="${version#1.}" ;;
    esac
    version="${version%%.*}"

    case "$version" in
        ''|*[!0-9]*) return 1 ;;
    esac
    printf '%s\n' "$version"
}

is_supported_gradle_java() {
    local major
    major="$(java_major_version "$1")" || return 1
    [ "$major" -ge 17 ] && [ "$major" -le 21 ]
}

GRADLE_JAVA_HOME=""
GRADLE_JAVA_CANDIDATES=()
if [ -n "${JAVA_HOME:-}" ]; then
    GRADLE_JAVA_CANDIDATES+=("$JAVA_HOME")
fi
GRADLE_JAVA_CANDIDATES+=(/usr/lib/jvm/* /usr/local/sdkman/candidates/java/* "$HOME"/.sdkman/candidates/java/*)

for candidate in "${GRADLE_JAVA_CANDIDATES[@]}"; do
    if [ -x "$candidate/bin/java" ] && is_supported_gradle_java "$candidate/bin/java"; then
        GRADLE_JAVA_HOME="$candidate"
        break
    fi
done

GRADLE_JAVA_SUPPORTED=0
if [ -n "$GRADLE_JAVA_HOME" ]; then
    export JAVA_HOME="$GRADLE_JAVA_HOME"
    export PATH="$JAVA_HOME/bin:$PATH"
    GRADLE_JAVA_SUPPORTED=1
fi

FAIL=0
WARN=0

PASS_COUNT=0
FAIL_COUNT=0
WARN_COUNT=0

section() {
    printf '\n============================================================\n'
    printf '%s\n' "$1"
    printf '============================================================\n'
}

pass() {
    printf 'PASS  %s\n' "$1"
    PASS_COUNT=$((PASS_COUNT + 1))
}

fail() {
    printf 'FAIL  %s\n' "$1"
    FAIL_COUNT=$((FAIL_COUNT + 1))
    FAIL=1
}

warn() {
    printf 'WARN  %s\n' "$1"
    WARN_COUNT=$((WARN_COUNT + 1))
    WARN=1
}

run_check() {
    local label="$1"
    shift

    if "$@"; then
        pass "$label"
    else
        fail "$label"
    fi
}

section "SMARTNOTES / DOCUMENTWORKSPACE VERIFICATION"

printf 'Project: %s\n' "$ROOT"
printf 'Date:    %s\n' "$(date '+%Y-%m-%d %H:%M:%S %Z')"

section "ENVIRONMENT"

if command -v java >/dev/null 2>&1; then
    JAVA_VERSION="$(java -version 2>&1 | head -n 1)"
    printf 'Java:    %s\n' "$JAVA_VERSION"
    if [ "$GRADLE_JAVA_SUPPORTED" -eq 1 ]; then
        printf 'Gradle:  using supported JDK at %s\n' "$GRADLE_JAVA_HOME"
    else
        fail "Gradle requires JDK 17 through 21; no supported installation was found"
    fi
else
    fail "Java is not installed or not available on PATH"
fi

if [ -f "$ROOT/gradlew" ]; then
    pass "Gradle wrapper exists"
else
    fail "Gradle wrapper ./gradlew is missing"
fi

if command -v python >/dev/null 2>&1; then
    pass "Python available for repository integrity checks"
else
    fail "Python is required for repository integrity checks"
fi

section "REPOSITORY STRUCTURE"

run_check \
    "settings.gradle/settings.gradle.kts exists" \
    test -f "$ROOT/settings.gradle" -o -f "$ROOT/settings.gradle.kts"

run_check \
    "Gradle project contains an app module" \
    test -d "$ROOT/app"

run_check \
    "Core model module exists" \
    test -d "$ROOT/core/model"

run_check \
    "Kotlin source tree exists" \
    test -d "$ROOT/app/src/main"

section "SOURCE DISCOVERY"

MODEL_FILES="$(find "$ROOT" \
    -type f \
    \( -name '*.kt' -o -name '*.kts' \) \
    -not -path '*/build/*' \
    -not -path '*/.gradle/*' \
    | sort)"

if [ -n "$MODEL_FILES" ]; then
    pass "Kotlin source files discovered"
else
    fail "No Kotlin source files found"
fi

find_first() {
    local pattern="$1"

    grep -RIl \
        --exclude-dir=build \
        --exclude-dir=.gradle \
        --include='*.kt' \
        --include='*.kts' \
        "$pattern" \
        "$ROOT" 2>/dev/null | head -n 1
}

WORKSPACE_CONNECTION_FILE="$(find_first 'data class WorkspaceConnection')"
ENDPOINT_FILE="$(find_first 'sealed interface WorkspaceConnectionEndpoint')"
CONNECTION_TYPE_FILE="$(find_first 'enum class ConnectionType')"
STROKE_FILE="$(find_first 'data class Stroke')"
SOURCE_ANCHOR_FILE="$(find_first 'data class SourceAnchor')"
PERSISTENCE_FILE="$(find_first 'class WorkspacePersistence')"

[ -n "$WORKSPACE_CONNECTION_FILE" ] \
    && pass "WorkspaceConnection model found: ${WORKSPACE_CONNECTION_FILE#$ROOT/}" \
    || fail "WorkspaceConnection model not found"

[ -n "$ENDPOINT_FILE" ] \
    && pass "WorkspaceConnectionEndpoint model found: ${ENDPOINT_FILE#$ROOT/}" \
    || fail "WorkspaceConnectionEndpoint model not found"

[ -n "$CONNECTION_TYPE_FILE" ] \
    && pass "ConnectionType model found: ${CONNECTION_TYPE_FILE#$ROOT/}" \
    || fail "ConnectionType model not found"

[ -n "$STROKE_FILE" ] \
    && pass "Stroke model found: ${STROKE_FILE#$ROOT/}" \
    || fail "Stroke model not found"

[ -n "$SOURCE_ANCHOR_FILE" ] \
    && pass "SourceAnchor model found: ${SOURCE_ANCHOR_FILE#$ROOT/}" \
    || fail "SourceAnchor model not found"

[ -n "$PERSISTENCE_FILE" ] \
    && pass "WorkspacePersistence found: ${PERSISTENCE_FILE#$ROOT/}" \
    || fail "WorkspacePersistence not found"

section "M5 CONNECTION MODEL CHECKS"

if [ -n "$ENDPOINT_FILE" ]; then
    for endpoint in DocumentSource WorkspaceObject WorkspaceInk; do
        if grep -q "data class $endpoint" "$ENDPOINT_FILE"; then
            pass "Endpoint type exists: $endpoint"
        else
            fail "Endpoint type missing: $endpoint"
        fi
    done
fi

if [ -n "$CONNECTION_TYPE_FILE" ]; then
    for type in RELATED SUPPORTS CONTRADICTS DERIVED; do
        if grep -Eq "(^|[[:space:]])$type([,[:space:]]|$)" "$CONNECTION_TYPE_FILE"; then
            pass "Connection type exists: $type"
        else
            fail "Connection type missing: $type"
        fi
    done
fi

if [ -n "$WORKSPACE_CONNECTION_FILE" ]; then
    if grep -q "data class WorkspaceConnection" "$WORKSPACE_CONNECTION_FILE"; then
        pass "WorkspaceConnection is a data class"
    else
        fail "WorkspaceConnection declaration invalid"
    fi

    if grep -q "ConnectionId" "$WORKSPACE_CONNECTION_FILE"; then
        pass "Connections have stable ConnectionId"
    else
        fail "WorkspaceConnection does not contain ConnectionId"
    fi

    if grep -q "ProjectId" "$WORKSPACE_CONNECTION_FILE"; then
        pass "Connections contain ProjectId"
    else
        fail "WorkspaceConnection does not contain ProjectId"
    fi

    if grep -q "from:" "$WORKSPACE_CONNECTION_FILE" &&
       grep -q "to:" "$WORKSPACE_CONNECTION_FILE"; then
        pass "Connections have from/to endpoints"
    else
        fail "WorkspaceConnection does not contain both endpoints"
    fi

    if grep -q "from != to" "$WORKSPACE_CONNECTION_FILE"; then
        pass "Self-connections are rejected by the domain model"
    else
        fail "Self-connection invariant is missing from WorkspaceConnection"
    fi
fi

section "M4 / M5 IDENTITY CHECKS"

if [ -n "$STROKE_FILE" ]; then
    if grep -q "StrokeId" "$STROKE_FILE"; then
        pass "Stroke has stable StrokeId"
    else
        fail "Stroke does not contain StrokeId"
    fi
fi

if [ -n "$ENDPOINT_FILE" ]; then
    if grep -A12 "data class WorkspaceInk" "$ENDPOINT_FILE" |
        grep -q "StrokeId"; then
        pass "WorkspaceInk endpoint is identified by StrokeId"
    else
        fail "WorkspaceInk endpoint does not reference StrokeId"
    fi

    if grep -A12 "data class WorkspaceObject" "$ENDPOINT_FILE" |
        grep -q "WorkspaceObjectId"; then
        pass "WorkspaceObject endpoint is identified by WorkspaceObjectId"
    else
        fail "WorkspaceObject endpoint does not reference WorkspaceObjectId"
    fi

    if grep -A16 "data class DocumentSource" "$ENDPOINT_FILE" |
        grep -q "SourceAnchor"; then
        pass "DocumentSource endpoint contains SourceAnchor"
    else
        fail "DocumentSource endpoint does not contain SourceAnchor"
    fi
fi

section "SOURCE ANCHOR INTEGRITY"

if [ -n "$SOURCE_ANCHOR_FILE" ]; then
    for field in documentId pageIndex range selectedText rectangles; do
        if grep -q "$field" "$SOURCE_ANCHOR_FILE"; then
            pass "SourceAnchor contains $field"
        else
            fail "SourceAnchor missing $field"
        fi
    done

    if grep -q "sourceAnchor.documentId == documentId" "$ENDPOINT_FILE" 2>/dev/null; then
        pass "DocumentSource enforces document/source-anchor identity"
    else
        fail "DocumentSource does not visibly enforce document/source-anchor identity"
    fi
fi

section "PERSISTENCE COMPATIBILITY"

if [ -n "$PERSISTENCE_FILE" ]; then
    VERSION_LINE="$(grep -E 'VERSION[[:space:]]*=' "$PERSISTENCE_FILE" | head -n 1 || true)"

    if printf '%s\n' "$VERSION_LINE" | grep -q '8'; then
        pass "WorkspacePersistence version is 8"
    else
        warn "WorkspacePersistence version could not be confirmed as 8"
    fi

    for token in \
        connectionFromObjectIdV7 \
        connectionToObjectIdV7 \
        ConnectionType \
        DocumentSource \
        WorkspaceInk \
        WorkspaceObject; do

        if grep -q "$token" "$PERSISTENCE_FILE"; then
            pass "Persistence contains $token"
        else
            fail "Persistence does not contain expected token: $token"
        fi
    done
fi

section "DANGLING CONNECTION REFERENCE PATTERNS"

python - "$ROOT" <<'PY'
import pathlib
import re
import sys

root = pathlib.Path(sys.argv[1])

files = [
    p for p in root.rglob("*.kt")
    if "build" not in p.parts
    and ".gradle" not in p.parts
]

connection_files = []
stroke_files = []
object_files = []

for path in files:
    try:
        text = path.read_text(encoding="utf-8")
    except Exception:
        continue

    if "WorkspaceConnection" in text:
        connection_files.append(path)

    if "StrokeId" in text and "data class Stroke" in text:
        stroke_files.append(path)

    if "WorkspaceObjectId" in text:
        object_files.append(path)

print(f"Kotlin files inspected: {len(files)}")
print(f"Connection-related files: {len(connection_files)}")
print(f"Stroke model files: {len(stroke_files)}")
print(f"Workspace-object-related files: {len(object_files)}")

if not connection_files:
    print("ERROR: no connection-related Kotlin source found")
    sys.exit(1)

# This is deliberately structural rather than pretending static text analysis
# can prove runtime referential integrity.
connection_endpoint_seen = False

for path in connection_files:
    text = path.read_text(encoding="utf-8", errors="ignore")

    if "WorkspaceConnectionEndpoint" in text:
        connection_endpoint_seen = True

    # Detect old object-only connection fields that may indicate incomplete
    # migration from the v6 model.
    if re.search(r'\bfromObjectId\s*:', text):
        if "PersistedWorkspaceConnection" in text:
            print(f"NOTICE: legacy fromObjectId remains in {path.relative_to(root)}")

if not connection_endpoint_seen:
    print("ERROR: WorkspaceConnectionEndpoint is not referenced by connection code")
    sys.exit(1)

print("Structural connection-reference checks passed.")
PY

if [ $? -eq 0 ]; then
    pass "Connection reference structure is internally represented"
else
    fail "Connection reference structure is inconsistent"
fi

section "DUPLICATE / SELF CONNECTION SOURCE CHECK"

python - "$ROOT" <<'PY'
import pathlib
import re
import sys

root = pathlib.Path(sys.argv[1])

files = [
    p for p in root.rglob("*.kt")
    if "build" not in p.parts and ".gradle" not in p.parts
]

self_checks = 0
duplicate_checks = 0

for path in files:
    text = path.read_text(encoding="utf-8", errors="ignore")

    if re.search(r'from\s*==\s*to|from\s*!=\s*to', text):
        self_checks += 1

    if re.search(
        r'duplicate|already.*connection|connection.*exists|bidirectional',
        text,
        re.IGNORECASE
    ):
        duplicate_checks += 1

print(f"Self-connection checks found: {self_checks}")
print(f"Duplicate-connection protection references found: {duplicate_checks}")

if self_checks == 0:
    print("ERROR: no explicit self-connection protection found")
    sys.exit(1)

if duplicate_checks == 0:
    print("WARNING: duplicate/bidirectional connection protection was not detected")
    sys.exit(2)

print("Connection creation safeguards detected.")
PY

case $? in
    0) pass "Connection creation safeguards detected" ;;
    2) warn "Duplicate/bidirectional connection protection was not detected statically" ;;
    *) fail "Connection creation safeguard check failed" ;;
esac

section "KOTLIN COMPILATION"

if [ "${SKIP_GRADLE:-0}" = "1" ]; then
    warn "Kotlin Compilation skipped because SKIP_GRADLE=1"
elif [ "$GRADLE_JAVA_SUPPORTED" -ne 1 ]; then
    warn "Kotlin Compilation skipped because no supported Gradle JDK is available"
elif [ -f "$ROOT/gradlew" ]; then
    if bash "$ROOT/gradlew" \
        :core:model:compileDebugKotlin \
        :app:compileDebugKotlin \
        --no-daemon; then
        pass "Core model and app Kotlin compilation"
    else
        fail "Kotlin compilation"
    fi
fi

section "ANDROID LINT"

if [ "${SKIP_GRADLE:-0}" = "1" ]; then
    warn "Android Lint skipped because SKIP_GRADLE=1"
elif [ "$GRADLE_JAVA_SUPPORTED" -ne 1 ]; then
    warn "Android Lint skipped because no supported Gradle JDK is available"
elif [ -f "$ROOT/gradlew" ]; then
    if bash "$ROOT/gradlew" \
        :app:lintDebug \
        --no-daemon; then
        pass "Android Lint"
    else
        fail "Android Lint"
    fi
fi

section "OPTIONAL STATIC ANALYZERS"

if command -v detekt >/dev/null 2>&1; then
    if detekt --version >/dev/null 2>&1; then
        if detekt --input "$ROOT/app/src/main" --report txt:stdout; then
            pass "Detekt"
        else
            fail "Detekt"
        fi
    else
        warn "Detekt command exists but could not be executed"
    fi
else
    warn "Detekt is not installed; run Gradle compilation and Android Lint where the Android build environment is available"
fi

if command -v ktlint >/dev/null 2>&1; then
    if ktlint "$ROOT/app/src/main/**/*.kt" >/dev/null 2>&1; then
        pass "Ktlint"
    else
        warn "Ktlint reported formatting/style findings"
    fi
else
    warn "Ktlint is not installed"
fi

if command -v semgrep >/dev/null 2>&1; then
    if semgrep \
        --config p/kotlin \
        --config p/security-audit \
        "$ROOT/app/src/main" \
        --error; then
        pass "Semgrep"
    else
        fail "Semgrep"
    fi
else
    warn "Semgrep is not installed"
fi

section "TESTS"

if [ "${SKIP_GRADLE:-0}" = "1" ]; then
    warn "Tests skipped because SKIP_GRADLE=1"
elif [ "$GRADLE_JAVA_SUPPORTED" -ne 1 ]; then
    warn "Tests skipped because no supported Gradle JDK is available"
elif [ -f "$ROOT/gradlew" ]; then
    if bash "$ROOT/gradlew" \
        :app:testDebugUnitTest \
        --no-daemon; then
        pass "Debug unit tests"
    else
        fail "Debug unit tests"
    fi
fi

section "BUILD VALIDATION"

if [ "${SKIP_GRADLE:-0}" = "1" ]; then
    warn "Build Validation skipped because SKIP_GRADLE=1"
elif [ "$GRADLE_JAVA_SUPPORTED" -ne 1 ]; then
    warn "Build Validation skipped because no supported Gradle JDK is available"
elif [ -f "$ROOT/gradlew" ]; then
    if bash "$ROOT/gradlew" \
        :app:assembleDebug \
        --no-daemon; then
        pass "Debug APK build"
    else
        fail "Debug APK build"
    fi
fi

section "RESULT"

printf '\n'
printf 'PASS: %d\n' "$PASS_COUNT"
printf 'FAIL: %d\n' "$FAIL_COUNT"
printf 'WARN: %d\n' "$WARN_COUNT"
printf '\n'

if [ "$FAIL" -ne 0 ]; then
    printf 'VERIFICATION RESULT: FAILED\n'
    exit 1
fi

printf 'VERIFICATION RESULT: PASSED\n'

if [ "$WARN" -ne 0 ]; then
    printf 'There are warnings that should be addressed before production release.\n'
fi

exit 0
