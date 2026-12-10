/**
 * Step 4b: apply this project's classifiers to every cell in the current image.
 *   1. DAPI classifier on all detections        -> DAPI or DAPI Ignore
 *   2. marker classifier on cells that are DAPI -> pkc: DAPI: PKC+ / DAPI: PKC-
 *                                                  cfos: DAPI: CFOS+ / DAPI: CFOS-
 * The DAPI step reclassifies every cell, so re-running gives fresh labels.
 * Needs the models from classifier-train.groovy. If they were trained with ring
 * features, run measure-intensities on every image first.
 *
 * CLI: bash scripts/shell-scripts/run.sh <pkc|cfos|both> classifier-apply
 * GUI: Run for project.
 */
import static qupath.lib.scripting.QP.*

def imageData = getCurrentImageData()
if (imageData == null)
    throw new IllegalStateException('No image available.')
def project = getProject()
def scripts = project?.getPath()?.getParent()?.resolve('../../scripts/shared-scripts')?.normalize()
if (scripts == null)
    throw new IllegalStateException('Open a project first, or run via scripts/shell-scripts/run.sh.')
def settings = new GroovyShell(this.class.classLoader).evaluate(scripts.resolve('lib/project-config.groovy').toFile())(project)
def measure = new GroovyShell(this.class.classLoader).evaluate(scripts.resolve('lib/roi-intensity.groovy').toFile())
def name = "${settings.name}/${project.getEntry(imageData)?.getImageName()}"

def normalize = { String s -> s.split(':').collect { it.trim() }.join(':') }
def hierarchy = imageData.getHierarchy()
if (hierarchy.getDetectionObjects().isEmpty()) {
    println "${name}: no detections; run cell-detection-3 first. Skipped."
    return
}

def counts = [:]
settings.models.each { model ->
    def file = settings.projectDir.resolve("classifiers/object_classifiers/${model.marker}.json")
    if (!file.toFile().isFile())
        throw new IllegalStateException("Missing classifier ${file}. Run classifier-train first.")
    def classifier = loadObjectClassifier(model.marker)
    def outputs = classifier.getPathClasses().collect { normalize(it.toString()) }.toSet()
    if (outputs != model.classes.collect { normalize(it) }.toSet())
        throw new IllegalStateException("${model.marker} classifier must output ${model.classes}; found ${outputs}. Run classifier-train again.")

    // DAPI runs on every cell; the marker model only on cells the DAPI model kept.
    def targets = model.is(settings.dapi) ?
        hierarchy.getDetectionObjects().toList() :
        hierarchy.getDetectionObjects().findAll { it.getPathClass() != null && normalize(it.getPathClass().toString()) == 'DAPI' }
    if (targets.isEmpty()) {
        println "${name}: no cells for the ${model.marker} classifier."
        return
    }

    // Add any ROI intensity features the model needs but the cells lack.
    def missing = classifier.getMissingFeatures(imageData, targets)
    def roi = missing.keySet().collect { it =~ /^ROI: ([0-9]+[.,][0-9]{2}) µm per pixel: (DAPI|FITC|TRITC): / }
        .findAll { it.find() }.groupBy { it.group(1) }
    roi.each { size, matches ->
        measure(imageData, targets, matches.collect { it.group(2) }.unique(), size.replace(',', '.').toDouble())
    }
    missing = classifier.getMissingFeatures(imageData, targets)
    if (!missing.isEmpty())
        throw new IllegalStateException("${name}: missing ${model.marker} classifier measurements ${missing.keySet()}. " +
            'Run measure-intensities on this image (the model was trained with ring features).')

    classifier.classifyObjects(imageData, targets, true)
    hierarchy.fireObjectClassificationsChangedEvent(this, targets)
    counts[model.marker] = targets.countBy { it.getPathClass()?.toString() }
}
println "${name}: ${counts}"
