#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "Usage: $0 /path/to/Shekh\ Mohamad\ Faizal.ltproj" >&2
  exit 2
fi
ARCHIVE=$1
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
DECODER="$PROJECT_ROOT/app/src/main/java/com/smartnotes/documentworkspace/importer/LtprojInkStrokeDecoder.kt"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

python3 - "$ARCHIVE" "$WORK/ids.txt" "$WORK/links.txt" <<'PY'
import json, sys, zipfile
archive, ids_path, links_path = sys.argv[1:]
with zipfile.ZipFile(archive) as z:
    entities = json.loads(z.read('Entities.json'))
with open(ids_path, 'w', encoding='utf-8') as f:
    f.write('\n'.join(item['ObjUID'].lower() for item in entities['InkSubArchives']))
with open(links_path, 'w', encoding='utf-8') as f:
    f.write('\n'.join(item.get('InkStrokeList', '') for item in entities.get('InkLinks', [])))
PY

kotlinc \
  "$SCRIPT_DIR/AndroidBase64JvmStub.kt" \
  "$DECODER" \
  "$SCRIPT_DIR/LtprojInkDecoderVerification.kt" \
  -include-runtime -d "$WORK/verification.jar"
java -jar "$WORK/verification.jar" "$ARCHIVE" "$WORK/ids.txt" "$WORK/links.txt"
