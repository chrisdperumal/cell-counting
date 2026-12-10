/**
 * Step 5: ROI intensities and ring ("local contrast") measurements for every cell.
 *   ROI: 0.33 µm per pixel: <ch>: Mean / Std.dev. / Min / Max / Median   (DAPI, FITC, TRITC)
 *   Local: <ch>: Ring median, Nucleus / ring, Cell / ring, Cytoplasm / ring,
 *                Nucleus - ring, Cell - ring, Nucleus / cytoplasm, Nucleus - cytoplasm
 *   Local: Ring pixels, Ring fallback, Cytoplasm pixels, Cytoplasm fallback
 * Same code as measure-roi-intensity / add-ring-measurements in the QuPath Cell
 * Counting shared-scripts (lib/roi-intensity.groovy, lib/ring-measurements.groovy).
 *
 * Run after cell-detection-3 (detection replaces the cells and their measurements).
 * Run it BEFORE classifier-train if the classifiers should use the ring features.
 * Set CELLCOUNT_RING_MODE=0 to skip the ring part.
 *
 * CLI: bash scripts/shell-scripts/run.sh <pkc|cfos|both> measure-intensities
 * GUI: Run for project.
 * Changes measurements only; classifications and annotations are untouched.
 */
import static qupath.lib.scripting.QP.*

// --- Ring settings -------------------------------------------------------------
double GAP_UM = 0.0        // distance between the cell boundary and the ring start
double RING_UM = 5.0       // ring width
int MIN_RING_PIXELS = 50   // fewer usable pixels than this -> region fallback
int MIN_CYT_PIXELS = 10    // fewer cytoplasm pixels -> Nucleus vs cytoplasm uses the ring
int TILE_PX = 2048         // cells are processed in blocks of this size
// -------------------------------------------------------------------------------

def imageData = getCurrentImageData()
if (imageData == null)
    throw new IllegalStateException('No image available.')
def project = getProject()
def scripts = project?.getPath()?.getParent()?.resolve('../../scripts/shared-scripts')?.normalize()
if (scripts == null)
    throw new IllegalStateException('Open a project first, or run via scripts/shell-scripts/run.sh.')
def settings = new GroovyShell(this.class.classLoader).evaluate(scripts.resolve('lib/project-config.groovy').toFile())(project)
def name = "${settings.name}/${project.getEntry(imageData)?.getImageName()}"
boolean ringMode = !((System.getenv('CELLCOUNT_RING_MODE') ?: '1').trim().toLowerCase() in ['0', 'false', 'no', 'off'])

def detections = imageData.getHierarchy().getDetectionObjects()
if (detections.isEmpty()) {
    println "${name}: no detections; run cell-detection-3 first. Skipped."
    return
}

def roi = new GroovyShell(this.class.classLoader).evaluate(scripts.resolve('lib/roi-intensity.groovy').toFile())
roi(imageData, detections, settings.channels)
println "${name}: ROI intensities measured on ${detections.size()} cells."

if (ringMode) {
    def ring = new GroovyShell(this.class.classLoader).evaluate(scripts.resolve('lib/ring-measurements.groovy').toFile())
    def result = ring(imageData, [GAP_UM: GAP_UM, RING_UM: RING_UM, MIN_RING_PIXELS: MIN_RING_PIXELS,
                                  MIN_CYT_PIXELS: MIN_CYT_PIXELS, TILE_PX: TILE_PX])
    println "${name}: ring measurements added to ${result.cells} cells " +
            "(ring ${RING_UM} µm, gap ${GAP_UM} µm; ${result.fallbacks} used the region fallback)."
}
