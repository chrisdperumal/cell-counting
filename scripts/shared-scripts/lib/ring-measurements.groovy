/**
 * Ring ("local contrast") measurements, shared by add-ring-measurements.groovy and
 * measure-roi-intensity.groovy (ring mode). See add-ring-measurements.groovy for
 * what is measured. Returns [cells: <n measured>, fallbacks: <n region fallback>].
 *
 * Usage: def ring = new GroovyShell(this.class.classLoader).evaluate(file)
 *        ring(imageData)                       // default settings
 *        ring(imageData, [RING_UM: 5.0, ...])  // override any setting below
 *
 * Speed-ups (2026-12-07), same values as the original add-ring-measurements code:
 *   - pixel loops and medians are statically compiled (RingKernel, @CompileStatic);
 *   - medians use quickselect instead of sorting a copy;
 *   - blocks are processed in parallel (QuPath's thread count, or THREADS);
 *   - each block's nuclear mask looks up nearby nuclei in a spatial index
 *     instead of checking every cell; ring buffers are reused within a block.
 */
import groovy.transform.CompileStatic
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.locationtech.jts.awt.ShapeWriter
import org.locationtech.jts.geom.Envelope
import org.locationtech.jts.index.strtree.STRtree
import qupath.lib.common.ThreadTools
import qupath.lib.objects.PathCellObject
import qupath.lib.regions.RegionRequest
import static qupath.lib.scripting.QP.fireHierarchyUpdate

@CompileStatic
class RingKernel {
    /** Median of the first n values; reorders v[0..n). Same result as sorting a copy. */
    static double median(float[] v, int n) {
        if (n <= 0) return Double.NaN
        int k = n.intdiv(2)
        if (n % 2 == 1) return (double) select(v, n, k)
        float lower = select(v, n, k - 1)
        // After select, v[k..n) are all >= lower; the upper middle is their minimum.
        float upper = v[k]
        for (int i = k + 1; i < n; i++) if (v[i] < upper) upper = v[i]
        return ((double) lower + (double) upper) / 2.0d
    }

    /** k-th smallest of v[0..n) (quickselect, median-of-three pivot). */
    static float select(float[] v, int n, int k) {
        int lo = 0, hi = n - 1
        while (hi > lo) {
            int mid = (lo + hi) >>> 1
            if (v[mid] < v[lo]) swap(v, mid, lo)
            if (v[hi] < v[lo]) swap(v, hi, lo)
            if (v[hi] < v[mid]) swap(v, hi, mid)
            float pivot = v[mid]
            int i = lo, j = hi
            while (i <= j) {
                while (v[i] < pivot) i++
                while (v[j] > pivot) j--
                if (i <= j) { swap(v, i, j); i++; j-- }
            }
            if (k <= j) hi = j
            else if (k >= i) lo = i
            else return v[k]
        }
        return v[k]
    }

    private static void swap(float[] v, int a, int b) { float t = v[a]; v[a] = v[b]; v[b] = t }

    private static boolean tissue(float[][] pix, int nC, int i) {
        for (int c = 0; c < nC; c++) if (pix[c][i] != 0f) return true
        return false
    }

    /**
     * Sum nucleus (label 2) and cytoplasm (label 1) pixels and collect ring (label 3)
     * pixels that are tissue and not inside any nucleus. Returns [nRing, nNuc, nCyt].
     */
    static int[] scan(byte[] lb, int bw, int bh, int rowOffset, int colOffset, int rw,
                      float[][] pix, byte[] nucMask, int nC,
                      float[][] ring, double[] nucSum, double[] cytSum) {
        int nRing = 0, nNuc = 0, nCyt = 0
        for (int yy = 0; yy < bh; yy++) {
            int rowR = (rowOffset + yy) * rw + colOffset
            int rowL = yy * bw
            for (int xx = 0; xx < bw; xx++) {
                int l = lb[rowL + xx] & 0xff
                if (l == 0) continue
                int i = rowR + xx
                if (l == 2) { for (int c = 0; c < nC; c++) nucSum[c] += pix[c][i]; nNuc++ }
                else if (l == 1) { for (int c = 0; c < nC; c++) cytSum[c] += pix[c][i]; nCyt++ }
                else if (nucMask[i] == 0 && tissue(pix, nC, i)) {
                    for (int c = 0; c < nC; c++) ring[c][nRing] = pix[c][i]
                    nRing++
                }
            }
        }
        return [nRing, nNuc, nCyt] as int[]
    }

    /** Region fallback: per-channel median of non-nuclear tissue, every 4th pixel. */
    static double[] regionMedian(byte[] nucMask, float[][] pix, int nC, int rw, int rh) {
        double[] out = new double[nC]
        float[] buf = new float[(int) (rw * (long) rh / 4) + 1]
        for (int b = 0; b < nC; b++) {
            int n = 0
            for (int i = 0; i < rw * rh; i += 4) {
                if (nucMask[i] != 0 || !tissue(pix, nC, i)) continue
                buf[n++] = pix[b][i]
            }
            out[b] = median(buf, n)
        }
        return out
    }
}

def DEFAULTS = [
    GAP_UM: 0.0d,          // distance between the cell boundary and the ring start
    RING_UM: 5.0d,         // ring width
    MIN_RING_PIXELS: 50,   // fewer usable pixels than this -> region fallback
    MIN_CYT_PIXELS: 10,    // fewer cytoplasm pixels than this -> Nucleus vs cytoplasm uses the ring median
    TILE_PX: 2048,         // cells are processed in blocks of this size
    THREADS: 0,            // blocks processed at once; 0 = QuPath's parallelism setting
]

return { imageData, Map overrides = [:] ->
    def unknown = overrides.keySet() - DEFAULTS.keySet()
    if (unknown) throw new IllegalArgumentException("Unknown ring settings: ${unknown}")
    def s = DEFAULTS + overrides
    double GAP_UM = s.GAP_UM as double
    double RING_UM = s.RING_UM as double
    int MIN_RING_PIXELS = s.MIN_RING_PIXELS as int
    int MIN_CYT_PIXELS = s.MIN_CYT_PIXELS as int
    int TILE_PX = s.TILE_PX as int
    int threads = (s.THREADS as int) > 0 ? (s.THREADS as int) : Math.max(1, ThreadTools.getParallelism())
    if (imageData == null) throw new IllegalStateException('Open an image first.')
    def server = imageData.getServer()
    def hierarchy = imageData.getHierarchy()
    double px = server.getPixelCalibration().getAveragedPixelSizeMicrons()
    if (!Double.isFinite(px) || px <= 0) throw new IllegalStateException('Image has no pixel size in µm.')
    def channels = server.getMetadata().getChannels()*.getName()
    int nC = channels.size()
    double gapPx = GAP_UM / px
    double outerPx = (GAP_UM + RING_UM) / px

    def cells = hierarchy.getDetectionObjects().findAll { it.getROI() != null && it.getROI().isArea() }
    if (cells.isEmpty()) {
        println "${server.getMetadata().getName()}: no detections; run cell detection first."
        return [cells: 0, fallbacks: 0]
    }
    def nucleusOf = { o -> (o instanceof PathCellObject && o.getNucleusROI() != null) ? o.getNucleusROI() : o.getROI() }

    int W = server.getWidth(), H = server.getHeight()
    int margin = (int) Math.ceil(outerPx) + 2

    // Spatial index of nucleus bounds, so each block only draws the nuclei near it.
    def nucleusIndex = new STRtree()
    cells.each { o ->
        def r = nucleusOf(o)
        nucleusIndex.insert(new Envelope(r.getBoundsX(), r.getBoundsX() + r.getBoundsWidth(),
                                         r.getBoundsY(), r.getBoundsY() + r.getBoundsHeight()), r)
    }
    nucleusIndex.build()   // queries are thread-safe once built

    // Group cells into blocks by centroid.
    def blocks = cells.groupBy { o ->
        [(int) (o.getROI().getCentroidX() / TILE_PX), (int) (o.getROI().getCentroidY() / TILE_PX)]
    }

    def fallbacks = new AtomicInteger()
    def processBlock = { List blockCells ->
        def writer = new ShapeWriter()
        // Region = union of the blocks' cell bounds plus the ring, clamped to the image.
        int x0 = Math.max(0, (int) Math.floor(blockCells.collect { it.getROI().getBoundsX() }.min() - margin))
        int y0 = Math.max(0, (int) Math.floor(blockCells.collect { it.getROI().getBoundsY() }.min() - margin))
        int x1 = Math.min(W, (int) Math.ceil(blockCells.collect { it.getROI().getBoundsX() + it.getROI().getBoundsWidth() }.max() + margin))
        int y1 = Math.min(H, (int) Math.ceil(blockCells.collect { it.getROI().getBoundsY() + it.getROI().getBoundsHeight() }.max() + margin))
        int rw = x1 - x0, rh = y1 - y0
        def img = server.readRegion(RegionRequest.createInstance(server.getPath(), 1.0, x0, y0, rw, rh))
        def raster = img.getRaster()
        float[][] pix = new float[nC][]
        for (int b = 0; b < nC; b++) pix[b] = raster.getSamples(0, 0, rw, rh, b, (float[]) null)

        // Mask of every nucleus in the region (excluded from all rings).
        def nucImg = new BufferedImage(rw, rh, BufferedImage.TYPE_BYTE_GRAY)
        def g = nucImg.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF)
        g.translate(-x0, -y0)
        g.setColor(Color.WHITE)
        nucleusIndex.query(new Envelope(x0, x1, y0, y1)).each { r ->
            if (r.getBoundsX() < x1 && r.getBoundsX() + r.getBoundsWidth() > x0 &&
                    r.getBoundsY() < y1 && r.getBoundsY() + r.getBoundsHeight() > y0)
                g.fill(r.getShape())
        }
        g.dispose()
        byte[] nucMask = ((DataBufferByte) nucImg.getRaster().getDataBuffer()).getData()

        double[] regionMedian = null
        float[][] ring = new float[nC][0]   // reused for every cell in the block, grown as needed

        blockCells.each { o ->
            def cellGeom = o.getROI().getGeometry()
            def outer = cellGeom.buffer(outerPx)
            def env = outer.getEnvelopeInternal()
            int bx0 = Math.max(x0, (int) Math.floor(env.getMinX())), by0 = Math.max(y0, (int) Math.floor(env.getMinY()))
            int bx1 = Math.min(x1, (int) Math.ceil(env.getMaxX()) + 1), by1 = Math.min(y1, (int) Math.ceil(env.getMaxY()) + 1)
            int bw = bx1 - bx0, bh = by1 - by0
            if (bw <= 0 || bh <= 0) return
            // Labels: 3 = ring, 1 = cytoplasm, 2 = nucleus.
            def lab = new BufferedImage(bw, bh, BufferedImage.TYPE_BYTE_GRAY)
            def lg = lab.createGraphics()
            lg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF)
            lg.translate(-bx0, -by0)
            lg.setColor(new Color(3, 3, 3)); lg.fill(writer.toShape(outer))
            if (gapPx > 0) { lg.setColor(Color.BLACK); lg.fill(writer.toShape(cellGeom.buffer(gapPx))) }
            lg.setColor(new Color(1, 1, 1)); lg.fill(o.getROI().getShape())
            lg.setColor(new Color(2, 2, 2)); lg.fill(nucleusOf(o).getShape())
            lg.dispose()
            byte[] lb = ((DataBufferByte) lab.getRaster().getDataBuffer()).getData()

            if (ring[0].length < bw * bh) ring = new float[nC][bw * bh]
            double[] nucSum = new double[nC], cytSum = new double[nC]
            int[] counts = RingKernel.scan(lb, bw, bh, by0 - y0, bx0 - x0, rw, pix, nucMask, nC, ring, nucSum, cytSum)
            int nRing = counts[0], nNuc = counts[1], nCyt = counts[2]
            if (nNuc == 0 && nCyt == 0) return   // too small to rasterize
            boolean fallback = nRing < MIN_RING_PIXELS
            if (fallback) {
                fallbacks.incrementAndGet()
                if (regionMedian == null) regionMedian = RingKernel.regionMedian(nucMask, pix, nC, rw, rh)
            }
            // Too little cytoplasm (expansion clipped by neighbours): compare the nucleus with the ring instead.
            boolean cytFallback = nCyt < MIN_CYT_PIXELS
            def ml = o.getMeasurementList()
            for (int c = 0; c < nC; c++) {
                double ringMed = fallback ? regionMedian[c] : RingKernel.median(ring[c], nRing)
                double nuc = nNuc > 0 ? nucSum[c] / nNuc : cytSum[c] / nCyt
                double cyt = nCyt > 0 ? cytSum[c] / nCyt : nuc
                double cell = (nucSum[c] + cytSum[c]) / (nNuc + nCyt)
                double den = Math.max(ringMed, 1.0d)
                def ch = channels[c]
                ml.put("Local: ${ch}: Ring median".toString(), ringMed)
                ml.put("Local: ${ch}: Nucleus / ring".toString(), nuc / den)
                ml.put("Local: ${ch}: Cell / ring".toString(), cell / den)
                ml.put("Local: ${ch}: Cytoplasm / ring".toString(), cyt / den)
                ml.put("Local: ${ch}: Nucleus - ring".toString(), nuc - ringMed)
                ml.put("Local: ${ch}: Cell - ring".toString(), cell - ringMed)
                // The cell's own cytoplasm (cell minus nucleus) as the reference.
                double cytRef = cytFallback ? ringMed : cytSum[c] / nCyt
                ml.put("Local: ${ch}: Nucleus / cytoplasm".toString(), nuc / Math.max(cytRef, 1.0d))
                ml.put("Local: ${ch}: Nucleus - cytoplasm".toString(), nuc - cytRef)
            }
            ml.put('Local: Ring pixels', nRing)
            ml.put('Local: Ring fallback', fallback ? 1 : 0)
            ml.put('Local: Cytoplasm pixels', nCyt)
            ml.put('Local: Cytoplasm fallback', cytFallback ? 1 : 0)
            ml.close()
        }
    }

    // Each cell belongs to exactly one block, so blocks never write to the same cell.
    def pool = Executors.newFixedThreadPool(Math.min(threads, blocks.size()))
    try {
        def futures = blocks.values().collect { blockCells -> pool.submit({ processBlock(blockCells); null } as Callable) }
        futures.each { it.get() }   // rethrows the first failure
    } finally {
        pool.shutdownNow()
    }
    fireHierarchyUpdate(hierarchy)
    [cells: cells.size(), fallbacks: fallbacks.get()]
}
