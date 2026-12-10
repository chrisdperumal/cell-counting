/**
 * Step 1: add a full-image annotation to the current image, for the pkc and cfos projects.
 * Skipped when the image already has an area annotation (point annotations do not count,
 * so training points placed earlier are kept and do not block this step).
 *
 * CLI: bash scripts/shell-scripts/run.sh <pkc|cfos|both> full-image-annotation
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

def name = project.getEntry(imageData)?.getImageName() ?: imageData.getServer().getMetadata().getName()
def hierarchy = imageData.getHierarchy()
if (hierarchy.getAnnotationObjects().any { it.getROI()?.isArea() }) {
    println "${settings.name}/${name}: already has an area annotation; skipped."
    return
}
createFullImageAnnotation(imageData, false)
println "${settings.name}/${name}: full-image annotation created."
