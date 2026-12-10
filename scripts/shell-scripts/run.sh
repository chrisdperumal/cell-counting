#!/bin/bash
set -euo pipefail

usage() {
    cat >&2 <<'EOF'
Usage: run.sh <pkc|cfos|both> <step|group> [step|group ...]

Steps (scripts/shared-scripts/<step>.groovy), in the usual order:
  full-image-annotation     1. full-image annotation
  cell-detection-3          2. DAPI cell detection (3 µm expansion) + ROI intensities
  measure-intensities       5. ROI intensities + ring measurements
  point-annotation-create   3. empty training point groups (DAPI + PKC or CFOS)
  classifier-train          4. train DAPI + PKC/CFOS from the training points
  classifier-apply          4. apply DAPI, then PKC/CFOS

Groups:
  prepare   = full-image-annotation cell-detection-3 measure-intensities point-annotation-create
  classify  = classifier-train classifier-apply

Place the training points by hand (in QuPath) between "prepare" and "classify".

Examples:
  run.sh both prepare
  run.sh pkc classify
  run.sh cfos measure-intensities classifier-apply
EOF
    exit 2
}

[[ $# -ge 2 ]] || usage

repo_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
scripts_dir="$repo_dir/scripts/shared-scripts"
qupath="${QUPATH_BIN:-/Applications/QuPath-0.7.1-arm64.app/Contents/MacOS/QuPath-0.7.1-arm64}"

case "$1" in
    pkc|cfos) projects=("$1") ;;
    both) projects=(pkc cfos) ;;
    *) echo "Unknown project: $1 (use pkc, cfos or both)" >&2; usage ;;
esac
shift

steps=()
for arg in "$@"; do
    case "${arg%.groovy}" in
        prepare)  steps+=(full-image-annotation cell-detection-3 measure-intensities point-annotation-create) ;;
        classify) steps+=(classifier-train classifier-apply) ;;
        *)        steps+=("${arg%.groovy}") ;;
    esac
done

# Check everything before running anything.
[[ -x "$qupath" ]] || { echo "QuPath executable not found: $qupath (set QUPATH_BIN)" >&2; exit 1; }
for step in "${steps[@]}"; do
    [[ -f "$scripts_dir/$step.groovy" ]] || { echo "Script not found: $scripts_dir/$step.groovy" >&2; exit 1; }
done
for project in "${projects[@]}"; do
    [[ -f "$repo_dir/projects/$project/project.qpproj" ]] || { echo "Project not found: projects/$project/project.qpproj" >&2; exit 1; }
done

# QuPath runs each script once per image and --save stores each image's data.
for project in "${projects[@]}"; do
    for step in "${steps[@]}"; do
        echo "=== $project: $step"
        "$qupath" script --project "$repo_dir/projects/$project/project.qpproj" \
            --save "$scripts_dir/$step.groovy"
    done
done
echo "Done: ${projects[*]} -> ${steps[*]}"
