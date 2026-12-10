#!/bin/bash
set -euo pipefail
# Open projects/<pkc|cfos> in the QuPath GUI (e.g. to place training points).

if [[ $# -ne 1 || ( "$1" != pkc && "$1" != cfos ) ]]; then
    echo "Usage: $0 <pkc|cfos>" >&2
    exit 2
fi
repo_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
qupath_app="${QUPATH_APP:-/Applications/QuPath-0.7.1-arm64.app}"
project_file="$repo_dir/projects/$1/project.qpproj"
[[ -f "$project_file" ]] || { echo "Project not found: $project_file" >&2; exit 1; }
[[ -d "$qupath_app" ]] || { echo "QuPath application not found: $qupath_app" >&2; exit 1; }
exec /usr/bin/open -n -a "$qupath_app" --args --project "$project_file"
