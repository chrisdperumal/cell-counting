/**
 * Step 2: DAPI watershed cell detection (same settings as cell-detection-3 in the
 * QuPath Cell Counting shared-scripts: 3 µm cell expansion), then ROI intensities
 * for DAPI, FITC and TRITC.
 *
 * Runs inside every area annotation (run full-image-annotation first).
 * Detection replaces existing cells, so re-run measure-intensities and the
 * classifiers afterwards. Point annotations (training points) are kept.
 *
 * CLI: bash scripts/shell-scripts/run.sh <pkc|cfos|both> cell-detection-3
 * GUI: Run for project.
 */
import static qupath.lib.scripting.QP.*

def params = [
    detectionImage: 'DAPI',
    requestedPixelSizeMicrons: 0.325,
    backgroundRadiusMicrons: 8.0,
    backgroundByReconstruction: true,
    medianRadiusMicrons: 0.0,
    sigmaMicrons: 1.5,
    minAreaMicrons: 10.0,
    maxAreaMicrons: 400.0,
    threshold: 100.0,
    watershedPostProcess: true,
    cellExpansionMicrons: 3.0,
    includeNuclei: true,
    smoothBoundaries: true,
    makeMeasurements: true
]
def plugin = 'qupath.imagej.detect.cells.WatershedCellDetection'

def imageData = getCurrentImageData()
if (imageData == null)
    throw new IllegalStateException('No image available.')
def project = getProject()
def scripts = project?.getPath()?.getParent()?.resolve('../../scripts/shared-scripts')?.normalize()
if (scripts == null)
    throw new IllegalStateException('Open a project first, or run via scripts/shell-scripts/run.sh.')
def settings = new GroovyShell(this.class.classLoader).evaluate(scripts.resolve('lib/project-config.groovy').toFile())(project)
def name = "${settings.name}/${project.getEntry(imageData)?.getImageName()}"

def hierarchy = imageData.getHierarchy()
def areas = hierarchy.getAnnotationObjects().findAll { it.getROI()?.isArea() }
if (areas.isEmpty()) {
    println "${name}: no area annotation; run full-image-annotation first. Skipped."
    return
}

// Keep training points even if detection clears the annotation's children.
def points = hierarchy.getAnnotationObjects().findAll { it.getROI()?.isPoint() }

hierarchy.getSelectionModel().setSelectedObjects(areas, null)
if (!runPlugin(plugin, imageData, params))
    throw new IllegalStateException('Cell detection failed.')

def lost = points.findAll { it.getParent() == null }
if (!lost.isEmpty()) {
    hierarchy.addObjects(lost)
    println "${name}: restored ${lost.size()} point annotation group(s) after detection."
}

def detections = hierarchy.getDetectionObjects()
if (detections.isEmpty()) {
    println "${name}: no detections found."
    return
}
def measure = new GroovyShell(this.class.classLoader).evaluate(scripts.resolve('lib/roi-intensity.groovy').toFile())
measure(imageData, detections, settings.channels)
println "${name}: ${detections.size()} cells detected and ROI intensities measured."
