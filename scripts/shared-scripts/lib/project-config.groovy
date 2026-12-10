/**
 * Per-project settings, chosen from the project folder name:
 *   projects/pkc  -> marker PKC  (FITC channel)
 *   projects/cfos -> marker CFOS (TRITC channel)
 * Both projects also train and apply the DAPI classifier first.
 *
 * Usage (from a script in shared-scripts):
 *   def scripts = getProject().getPath().getParent().resolve('../../scripts/shared-scripts').normalize()
 *   def config = new GroovyShell(this.class.classLoader).evaluate(scripts.resolve('lib/project-config.groovy').toFile())
 *   def settings = config(getProject())
 */
def MARKERS = [
    pkc : [marker: 'PKC',  channel: 'FITC',  classes: ['DAPI: PKC+',  'DAPI: PKC-']],
    cfos: [marker: 'CFOS', channel: 'TRITC', classes: ['DAPI: CFOS+', 'DAPI: CFOS-']],
]
def DAPI = [marker: 'DAPI', channel: 'DAPI', classes: ['DAPI', 'DAPI Ignore']]

return { project ->
    if (project == null)
        throw new IllegalStateException('Open a project first, or run via scripts/shell-scripts/run.sh.')
    def projectDir = project.getPath().getParent()
    def name = projectDir.getFileName().toString().toLowerCase()
    def marker = MARKERS[name]
    if (marker == null)
        throw new IllegalStateException("Unknown project '${name}': expected one of ${MARKERS.keySet()}.")
    [
        name      : name,
        projectDir: projectDir,
        scripts   : projectDir.resolve('../../scripts/shared-scripts').normalize(),
        dapi      : DAPI,
        marker    : marker,
        // Models in the order they are trained and applied.
        models    : [DAPI, marker],
        channels  : ['DAPI', 'FITC', 'TRITC'],
    ]
}
