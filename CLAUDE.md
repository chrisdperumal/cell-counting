# cell-counting

This repo trains QuPath object classifiers that count cells in fluorescence microscopy images of mouse brain sections. The trained models are meant to be **applied to new, unseen QuPath projects**, not only the training projects.

It is a smaller, version-controlled counterpart to the **QuPath Cell Counting** folder on Box. That folder holds the full set of scripts, the raw and normalized data, and the experiment projects:
`/Users/chrisperumal/Library/CloudStorage/Box-Box/Amygdala ABM/QuPath Cell Counting/`
- `shared-scripts/`: the original Groovy scripts and `lib/`. The scripts here are adapted from these.
- `shell-scripts/`: the CLI runners and `normalize_bg_anchored.py` (image normalization).
- `OMETIFF Data/`: `Cropped <mouse>` (raw), `Normalized-BgAnchored <mouse>`, `Normalized-Uniform <mouse>`.

## Channels and classes
Each image is a 3-channel OME-TIFF at 20x, with a pixel size of about 0.325 µm:
- **DAPI**: nuclei. Every cell is first classed `DAPI` or `DAPI Ignore`.
- **FITC**: PKCδ. Labels are `DAPI: PKC+` / `DAPI: PKC-`.
- **TRITC**: cFos. Labels are `DAPI: CFOS+` / `DAPI: CFOS-`.

Each classifier is a binary Random Trees model, saved as `DAPI.json`, `PKC.json` or `CFOS.json` in `<project>/classifiers/object_classifiers/`.

## Layout
- `training-images/`: the 4 training images. They are the **BgAnchored ("mixed" rule, the standard)** output of `normalize_bg_anchored.py`: DAPI and FITC map the 99.5th percentile to 10,000, and TRITC maps the tissue median to 1,000.
- `projects/pkc`, `projects/cfos`: QuPath 0.7 projects containing the same 4 images.
  - `pkc` trains the DAPI and PKC models.
  - `cfos` trains the DAPI and CFOS models.
- `scripts/shared-scripts/`: Groovy scripts, one per step. They load helpers from `lib/`. `classifier-features.json` lists the features each model uses.
- `scripts/shell-scripts/`:
  - `run.sh <pkc|cfos|both> <step|prepare|classify>...` runs the steps.
  - `open.sh <pkc|cfos>` opens a project in the QuPath GUI.
- `scripts/README.md`: describes every step and the order to run them in.

## Pipeline
`prepare` runs four steps:
1. `full-image-annotation`
2. `cell-detection-3`: DAPI watershed detection with 3 µm cell expansion, then ROI intensities.
3. `measure-intensities`: ROI intensities and ring measurements.
4. `point-annotation-create`

Then place the training points by hand in the GUI. Then `classify` runs `classifier-train` followed by `classifier-apply`.

## Conventions for the scripts
- **One image at a time:** each Groovy script handles only the current image. `run.sh` calls `QuPath script --project <qpproj> --save <script>`, and QuPath loops over the images. Don't add a project loop. The exception is `classifier-train`: it reads every image itself and runs only on the first one.
- **Paths:** scripts find their helpers with `project.getPath().getParent().resolve('../../scripts/shared-scripts')`. This assumes projects sit at `projects/<name>/`.
- **Marker choice:** `lib/project-config.groovy` picks the marker from the project folder name (`pkc` or `cfos`). Any other name is an error.
- **Matching the Box versions:** keep the detection settings, feature names and class names identical to the Box `shared-scripts`, so models and results can be compared. `lib/roi-intensity.groovy` and `lib/ring-measurements.groovy` are unchanged copies.
- **Order:** cell detection replaces cells along with their measurements. Run `measure-intensities` before training, because the ring features are used only when every training cell has them. A model trained with ring features also needs them on every image it is applied to.
- **QuPath location:** `/Applications/QuPath-0.7.1-arm64.app`. Override it with `QUPATH_BIN`.

## Working here
- **Testing:** test pipeline changes on a copy of `projects/` and `scripts/` in the scratchpad, not on the tracked projects. The `.qpdata` files and the training points in them are committed.
- **Normalization: `--rule mixed` is the standard.** It generalizes better from image to image. Every image, both for training and for any new project, must go through `normalize_bg_anchored.py --rule mixed` (output folders are `Normalized-BgAnchored <mouse>`). The script's own default is `--rule uniform`, so always pass `--rule mixed` explicitly. Never mix Uniform images into these projects.
- **Not built yet:** there is no script that applies these models to a project outside `projects/`. It would need to:
  - load DAPI and PKC from `projects/pkc`, and CFOS from `projects/cfos`;
  - run the same detection and measurements;
  - produce the combined `DAPI: PKC±: CFOS±` labels, like the Box `apply-all-classifiers`.
