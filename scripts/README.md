# Automated QuPath scripts (pkc and cfos projects)

These follow the same pattern as `shared-scripts/` and `shell-scripts/` in the QuPath Cell Counting folder on Box. Each Groovy script handles only the current image. The shell runner calls QuPath with `--project ... --save`, so QuPath runs the script on every image and saves each one.

Each script checks the project folder name to choose the marker:

| project | point groups | classifiers |
|---|---|---|
| `projects/pkc` | DAPI, DAPI Ignore, DAPI: PKC+, DAPI: PKC- | DAPI, then PKC (FITC) |
| `projects/cfos` | DAPI, DAPI Ignore, DAPI: CFOS+, DAPI: CFOS- | DAPI, then CFOS (TRITC) |

All images in these projects are used for training (there is no pair/first5 mode).

## Scripts (`shared-scripts/`)
| # | script | what it does |
|---|---|---|
| 1 | `full-image-annotation` | Adds a full-image annotation. It is skipped if the image already has an area annotation. |
| 2 | `cell-detection-3` | Runs DAPI watershed detection with 3 µm cell expansion (same settings as the Box version), then ROI intensities. Training points are kept. |
| 3 | `point-annotation-create` | Creates the empty point groups for the project. Existing groups are kept. |
| 4 | `classifier-train` | Trains DAPI plus PKC or CFOS (Random Trees) from the points and saves them to `<project>/classifiers/object_classifiers/`. The previous models are backed up to `<project>/exports/classifier-backups/`, and a log is written to `<project>/exports/classifier-training/`. |
| 4 | `classifier-apply` | Applies DAPI to all cells, then PKC or CFOS to the cells classed DAPI. |
| 5 | `measure-intensities` | Adds ROI intensities (DAPI/FITC/TRITC) and ring ("local contrast") measurements. Set `CELLCOUNT_RING_MODE=0` to skip the rings. |

The `lib/` folder contains `roi-intensity.groovy` and `ring-measurements.groovy`, copied unchanged from Box. It also has `classifier-training.groovy` (adapted from `binary-classifier-training.groovy`) and `project-config.groovy`. `classifier-features.json` holds the `cell-features` set plus the ring `optional-features`.

## Running
```bash
bash scripts/shell-scripts/run.sh both prepare      # 1, 2, 5, 3 on pkc and cfos
bash scripts/shell-scripts/open.sh pkc              # place training points by hand, save
bash scripts/shell-scripts/run.sh both classify     # 4: train, then apply
```
You can also run any single step: `run.sh pkc measure-intensities`, `run.sh cfos classifier-apply`, etc. Set `QUPATH_BIN` if QuPath is not at `/Applications/QuPath-0.7.1-arm64.app`.

In the GUI, use **Run for project** for every script except `classifier-train`. Use **Run** once for that one.

## Normalization
Images must be normalized with `normalize_bg_anchored.py --rule mixed` (on Box, in `QuPath Cell Counting/shell-scripts/`) before they are added to a project. In that rule, DAPI and FITC map the 99.5th percentile to 10,000, and TRITC maps the tissue median to 1,000. The training images use this rule, and so must any project the models are applied to. The script defaults to `--rule uniform`, so always pass `--rule mixed`:
```bash
python3 normalize_bg_anchored.py --rule mixed "<...>/QuPath Cell Counting/OMETIFF Data"
```

## Order matters
- Cell detection replaces the cells, which removes their measurements and classes. After a detection, run `measure-intensities` and `classify` again.
- Run `measure-intensities` before `classifier-train` if you want the ring features. Training adds them only when every training cell has them, and the log says whether they were used. A model trained with ring features needs them on every image it is applied to. Otherwise `classifier-apply` stops with "missing ... measurements".
- Training needs at least 10 cells under points for each class, summed over all images.
