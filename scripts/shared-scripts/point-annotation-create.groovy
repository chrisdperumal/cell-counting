/**
 * Step 3: create the empty training point groups on the current image.
 *   both projects: DAPI, DAPI Ignore
 *   pkc project  : DAPI: PKC+,  DAPI: PKC-   (display C2 / FITC)
 *   cfos project : DAPI: CFOS+, DAPI: CFOS-  (display C3 / TRITC)
 * Every image in these projects is a training image, so all images get the groups.
 * Then place points by hand at nucleus centres inside detected cells.
 *
 * Existing groups (matched by class or name) and their points are kept, so
 * re-running adds no duplicates. Detections are not changed.
 *
 * CLI: bash scripts/shell-scripts/run.sh <pkc|cfos|both> point-annotation-create
 * GUI: Run for project.
 */
import static qupath.lib.scripting.QP.*
import qupath.lib.objects.PathObjects
import qupath.lib.objects.classes.PathClass
import qupath.lib.regions.ImagePlane
import qupath.lib.roi.ROIs

def imageData = getCurrentImageData()
if (imageData == null)
    throw new IllegalStateException('No image available.')
def project = getProject()
def scripts = project?.getPath()?.getParent()?.resolve('../../scripts/shared-scripts')?.normalize()
if (scripts == null)
    throw new IllegalStateException('Open a project first, or run via scripts/shell-scripts/run.sh.')
def settings = new GroovyShell(this.class.classLoader).evaluate(scripts.resolve('lib/project-config.groovy').toFile())(project)
def name = "${settings.name}/${project.getEntry(imageData)?.getImageName()}"

def normalize = { String s -> s == null ? null : s.split(':').collect { it.trim() }.join(':') }
def hierarchy = imageData.getHierarchy()
def projectClasses = project.getPathClasses()
def additions = []
settings.models.collectMany { it.classes }.each { className ->
    def key = normalize(className)
    def existing = hierarchy.getAnnotationObjects().findAll {
        it.getROI()?.isPoint() && (normalize(it.getPathClass()?.toString()) == key || normalize(it.getName()) == key)
    }
    if (!existing.isEmpty()) {
        println "${name}: keeping existing ${className} points."
        return
    }
    def pathClass = projectClasses.find { normalize(it.toString()) == key } ?: PathClass.fromString(className)
    def annotation = PathObjects.createAnnotationObject(ROIs.createPointsROI(ImagePlane.getDefaultPlane()), pathClass)
    annotation.setName(className)
    additions << annotation
}
if (!additions.isEmpty()) hierarchy.addObjects(additions)
println "${name}: created ${additions.size()} point group(s): ${additions*.getName()}"
