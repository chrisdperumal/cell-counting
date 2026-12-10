/**
 * Shared by classifier-train.groovy. Adapted from binary-classifier-training.groovy
 * in the QuPath Cell Counting shared-scripts.
 *
 * Trains binary Random Trees object classifiers from the project's own point
 * annotations, on every image in the project, and saves them into the project:
 *   DAPI : DAPI        vs DAPI Ignore   (DAPI features)   both projects
 *   PKC  : DAPI: PKC+  vs DAPI: PKC-    (FITC features)   pkc project
 *   CFOS : DAPI: CFOS+ vs DAPI: CFOS-   (TRITC features)  cfos project
 *
 * Features: classifier-features.json, set "cell-features" (override with
 * CELLCOUNT_FEATURE_SET). The "optional-features" (ring measurements from
 * measure-intensities.groovy) are added for a marker only if EVERY training cell
 * has a finite value for them; the log says which were used.
 *
 * Each point trains the detection(s) under it, as QuPath's "Points only" trainer does.
 * All models are trained and checked before any file is replaced; replaced
 * models are copied to <project>/exports/classifier-backups/<time>/.
 */
import com.google.gson.Gson
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import org.bytedeco.opencv.opencv_core.Mat
import org.bytedeco.opencv.opencv_ml.RTrees
import qupath.lib.classifiers.object.ObjectClassifiers
import qupath.lib.objects.PathObjectFilter
import qupath.lib.objects.PathObjectTools
import qupath.lib.objects.classes.PathClass
import qupath.opencv.ml.OpenCVClassifiers
import qupath.opencv.ml.objects.OpenCVMLClassifier
import qupath.opencv.ml.objects.features.FeatureExtractors
import static org.bytedeco.opencv.global.opencv_core.CV_32F
import static org.bytedeco.opencv.global.opencv_core.CV_32S

int MIN_CELLS_PER_CLASS = 10
def FILTER = PathObjectFilter.DETECTIONS_ALL
def ROI_FEATURE = ~/^ROI: ([0-9]+[.,][0-9]{2}) µm per pixel: (DAPI|FITC|TRITC): /

def normalize = { String name -> name.split(':').collect { it.trim() }.join(':') }

def loadFeatures = { scripts, String marker ->
    def set = System.getenv('CELLCOUNT_FEATURE_SET') ?: 'cell-features'
    def config = new Gson().fromJson(Files.readString(scripts.resolve('classifier-features.json')), Map)
    def features = config[set]?.get(marker)
    if (!(features instanceof List) || features.isEmpty() ||
            features.any { !(it instanceof String) || it.isBlank() } || features.toSet().size() != features.size())
        throw new IllegalArgumentException("Invalid or missing feature list ${set}/${marker} in classifier-features.json")
    def optional = config['optional-features']?.get(marker) ?: []
    [set, features.collect { it.toString() }, optional.collect { it.toString() }.findAll { !(it in features) }.unique()]
}

// One labelled feature row per detection under a training point.
def collect = { project, scripts, List models, Map featuresByMarker, Map optionalByMarker, currentImageData ->
    def measure = new GroovyShell(this.class.classLoader).evaluate(scripts.resolve('lib/roi-intensity.groovy').toFile())
    def currentId = currentImageData == null ? null : project.getEntry(currentImageData)?.getID()
    def data = models.collectEntries { [(it.marker): [rows: [], perImage: [:], unmatched: [:]]] }
    def failures = []
    project.getImageList().each { entry ->
        def imageData = (currentId != null && entry.getID() == currentId) ? currentImageData : entry.readImageData()
        boolean owned = !imageData.is(currentImageData)
        try {
            def hierarchy = imageData.getHierarchy()
            def points = hierarchy.getAllPointAnnotations()
            models.each { model ->
                def marker = model.marker
                def classNames = model.classes.collect { normalize(it) }
                def features = featuresByMarker[marker]
                def assigned = [:]
                int unmatched = 0
                points.findAll { it.getPathClass() != null && normalize(it.getPathClass().toString()) in classNames }.each { annotation ->
                    int label = classNames.indexOf(normalize(annotation.getPathClass().toString()))
                    def roi = annotation.getROI()
                    roi.getAllPoints().each { point ->
                        def hits = PathObjectTools.getObjectsForLocation(
                            hierarchy, point.getX(), point.getY(), roi.getZ(), roi.getT(), -1d
                        ).findAll { FILTER.test(it) }
                        if (hits.isEmpty()) unmatched++
                        hits.each { object ->
                            def previous = assigned.putIfAbsent(object, label)
                            if (previous != null && previous != label)
                                failures << "${marker} ${entry.getImageName()}: detection ${object.getID()} has points for both ${model.classes[previous]} and ${model.classes[label]}"
                        }
                    }
                }
                data[marker].unmatched[entry.getImageName()] = unmatched
                if (assigned.isEmpty()) {
                    data[marker].perImage[entry.getImageName()] = model.classes.collect { 0 }
                    return
                }
                // Make sure the ROI intensity features the model needs exist.
                features.collect { ROI_FEATURE.matcher(it) }.findAll { it.find() }
                    .groupBy { it.group(1) }
                    .each { size, matches ->
                        measure(imageData, assigned.keySet().toList(), matches.collect { it.group(2) }.unique(),
                                size.replace(',', '.').toDouble())
                    }
                def counts = model.classes.collect { 0 }
                assigned.each { object, label ->
                    def measurements = object.getMeasurementList()
                    def missing = features.findAll { !Double.isFinite(measurements.get(it)) }
                    if (missing) {
                        failures << "${marker} ${entry.getImageName()}: detection ${object.getID()} missing or non-finite features: ${missing}"
                        return
                    }
                    counts[label]++
                    data[marker].rows << [label: label, image: entry.getImageName(),
                                          values: features.collect { measurements.get(it) },
                                          optional: optionalByMarker[marker].collect { measurements.get(it) }]
                }
                data[marker].perImage[entry.getImageName()] = counts
            }
        } finally {
            if (owned) imageData.getServer().close()
        }
    }
    [data: data, failures: failures]
}

def train = { List features, List classes, List rows ->
    def samples = new Mat(rows.size(), features.size(), CV_32F)
    def responses = new Mat(rows.size(), 1, CV_32S)
    try {
        def sampleIndex = samples.createIndexer()
        def responseIndex = responses.createIndexer()
        try {
            rows.eachWithIndex { row, i ->
                row.values.eachWithIndex { value, j -> sampleIndex.put((long) i, (long) j, (float) value) }
                responseIndex.put((long) i, 0L, (int) row.label)
            }
        } finally {
            sampleIndex.release()
            responseIndex.release()
        }
        // QuPath's Random Trees defaults, as in the QuPath Cell Counting models.
        def forest = OpenCVClassifiers.createStatModel(RTrees)
        def training = forest.createTrainData(samples, responses, null, false)
        try { forest.train(training) }
        finally { training.close() }
        if (!forest.isTrained()) throw new IllegalStateException('Random Trees training failed.')
        OpenCVMLClassifier.create(forest, FILTER,
            FeatureExtractors.createMeasurementListFeatureExtractor(features), classes)
    } finally {
        responses.close()
        samples.close()
    }
}

def isGui = {
    try { return qupath.lib.gui.QuPathGUI.getInstance() != null }
    catch (Throwable ignored) { return false }
}

/**
 * The QuPath command line runs a script once per image. Training uses the whole
 * project, so on the command line it runs only on the first image.
 */
def isTrainingRun = { project, imageData ->
    if (imageData == null || isGui()) return true
    def first = project.getImageList().find()
    def entry = project.getEntry(imageData)
    if (first != null && entry != null && entry.getID() != first.getID()) {
        println "${entry.getImageName()}: training already done on the first project image; skipping."
        return false
    }
    true
}

def trainAndSave = { project, Map settings, currentImageData ->
    def projectDir = settings.projectDir
    def scripts = settings.scripts
    def models = settings.models
    def featureSet = null
    def optionalByMarker = [:]
    def featuresByMarker = models.collectEntries { model ->
        def (set, features, optional) = loadFeatures(scripts, model.marker)
        featureSet = set
        optionalByMarker[model.marker] = optional
        [(model.marker): features]
    }
    def log = []
    def say = { line -> println line; log << line.toString() }
    say("Project: ${settings.name}  models: ${models*.marker}  feature set: ${featureSet}")
    say("Training images: ${project.getImageList()*.getImageName()}")

    def collected = collect(project, scripts, models, featuresByMarker, optionalByMarker, currentImageData)
    def failures = collected.failures
    models.each { model ->
        def marker = model.marker
        def rows = collected.data[marker].rows
        // Optional (ring) features: only when every training cell has them.
        def used = [], skipped = []
        optionalByMarker[marker].eachWithIndex { name, j ->
            if (!rows.isEmpty() && rows.every { Double.isFinite(it.optional[j]) }) used << j
            else skipped << name
        }
        featuresByMarker[marker] = featuresByMarker[marker] + used.collect { optionalByMarker[marker][it] }
        rows.each { row -> row.values = row.values + used.collect { row.optional[it] } }
        if (optionalByMarker[marker])
            say("${marker}: ring features used ${used.size()} of ${optionalByMarker[marker].size()}" +
                (skipped ? " (run measure-intensities before training to use them)" : ''))

        say("--- ${marker}: ${model.classes.join(' vs ')} (${featuresByMarker[marker].size()} features)")
        collected.data[marker].perImage.each { image, counts ->
            def unmatched = collected.data[marker].unmatched[image]
            say("  ${image}: " + model.classes.withIndex().collect { name, i -> "${name}=${counts[i]}" }.join(', ') +
                (unmatched ? "  (${unmatched} points not on a detection)" : ''))
        }
        model.classes.eachWithIndex { name, i ->
            int total = rows.count { it.label == i }
            say("  total ${name}: ${total} cells")
            if (total < MIN_CELLS_PER_CLASS)
                failures << "${marker}: only ${total} training cells for ${name} (need at least ${MIN_CELLS_PER_CLASS})"
        }
    }
    if (failures) {
        failures.unique().each { System.err.println(it) }
        throw new IllegalStateException('Training data check failed; no classifiers were changed. See messages above.')
    }

    def dir = Files.createDirectories(projectDir.resolve('classifiers/object_classifiers'))
    def staged = [:]
    try {
        models.each { model ->
            def marker = model.marker
            def classifier = train(featuresByMarker[marker], model.classes.collect { PathClass.fromString(it) }, collected.data[marker].rows)
            def temp = dir.resolve(".${marker}.training.json")
            ObjectClassifiers.writeClassifier(classifier, temp)
            def reloaded = ObjectClassifiers.readClassifier(temp)
            if (reloaded.getPathClasses().collect { normalize(it.toString()) } != model.classes.collect { normalize(it) })
                throw new IllegalStateException("Reload check failed for ${marker}; no classifiers were changed.")
            staged[marker] = temp
        }
        def stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern('yyyyMMdd-HHmmss'))
        def backups = projectDir.resolve("exports/classifier-backups/${stamp}")
        staged.each { marker, temp ->
            def target = dir.resolve("${marker}.json")
            if (Files.exists(target)) {
                Files.createDirectories(backups)
                Files.copy(target, backups.resolve("${marker}.json"), StandardCopyOption.REPLACE_EXISTING)
                say("Backed up previous ${marker}.json to exports/classifier-backups/${stamp}/")
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
            say("Saved classifier '${marker}' (classifiers/object_classifiers/${marker}.json)")
        }
        def logFile = Files.createDirectories(projectDir.resolve('exports/classifier-training'))
            .resolve("${stamp}-${models*.marker.join('-')}.txt")
        Files.writeString(logFile, log.join('\n') + '\n')
        println "Training summary: ${settings.name}/exports/classifier-training/${logFile.getFileName()}"
    } finally {
        staged.values().each { Files.deleteIfExists(it) }
    }
}

return [trainAndSave: trainAndSave, isTrainingRun: isTrainingRun]
