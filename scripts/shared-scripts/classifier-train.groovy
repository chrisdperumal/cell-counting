/**
 * Step 4a: train this project's classifiers from its own training points.
 *   pkc project : DAPI (DAPI vs DAPI Ignore) and PKC  (DAPI: PKC+  vs DAPI: PKC-)
 *   cfos project: DAPI (DAPI vs DAPI Ignore) and CFOS (DAPI: CFOS+ vs DAPI: CFOS-)
 * Saved to <project>/classifiers/object_classifiers/<MARKER>.json, the names
 * classifier-apply.groovy loads. Every project image is used for training.
 * Needs at least 10 cells under points for every class.
 *
 * CLI: bash scripts/shell-scripts/run.sh <pkc|cfos|both> classifier-train
 *      (runs once, on the first image; the other images print "skipping").
 * GUI: Run once, on any image. Do not use "Run for project".
 * No classifications are changed.
 */
import static qupath.lib.scripting.QP.*

def project = getProject()
def scripts = project?.getPath()?.getParent()?.resolve('../../scripts/shared-scripts')?.normalize()
if (scripts == null)
    throw new IllegalStateException('Open a project first, or run via scripts/shell-scripts/run.sh.')
def settings = new GroovyShell(this.class.classLoader).evaluate(scripts.resolve('lib/project-config.groovy').toFile())(project)
def training = new GroovyShell(this.class.classLoader).evaluate(scripts.resolve('lib/classifier-training.groovy').toFile())

def imageData = getCurrentImageData()
if (!training.isTrainingRun.call(project, imageData)) return
training.trainAndSave.call(project, settings, imageData)
