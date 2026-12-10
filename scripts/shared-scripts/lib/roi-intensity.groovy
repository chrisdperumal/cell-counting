import qupath.lib.algorithms.IntensityFeaturesPlugin
import static qupath.lib.scripting.QP.runPlugin

// QuPath formats the preferred pixel size to two decimal places in feature names.
double preferredPixelSize = 0.325
return { imageData, Collection detections, Collection channels, Double modelPixelSize = null ->
    if (detections.isEmpty() || channels.isEmpty()) return

    def server = imageData.getServer()
    if (server.isRGB() || !server.getPixelCalibration().hasPixelSizeMicrons())
        throw new IllegalStateException('ROI intensity requires calibrated fluorescence channels.')

    double pixelSize = modelPixelSize == null ||
        String.format(Locale.ROOT, '%.2f', preferredPixelSize) == String.format(Locale.ROOT, '%.2f', modelPixelSize)
        ? preferredPixelSize : modelPixelSize
    def params = [region: 'ROI', pixelSizeMicrons: pixelSize, doMean: true,
                  doStdDev: true, doMinMax: true, doHaralick: false]
    def plugin = new IntensityFeaturesPlugin()
    def medianSupported = plugin.getDefaultParameterList(imageData).containsKey('doMedian')
    if (medianSupported) params.doMedian = true

    def channelNames = server.getMetadata().getChannels()*.getName()
    channels.each { channel ->
        int index = channelNames.indexOf(channel)
        if (index < 0)
            throw new IllegalStateException("Missing fluorescence channel ${channel}; found ${channelNames}")
        params["channel${index + 1}".toString()] = true
    }

    def featureNames = { double resolution ->
        def prefix = String.format('ROI: %.2f µm per pixel', resolution)
        def stats = ['Mean', 'Std.dev.', 'Min', 'Max']
        if (medianSupported) stats << 'Median'
        channels.collectMany { channel ->
            stats.collect { stat -> "${prefix}: ${channel}: ${stat}".toString() }
        }
    }
    def names = featureNames(pixelSize)
    def hasNonFinite = { object ->
        names.any { !Double.isFinite(object.getMeasurementList().get(it)) }
    }
    def selection = imageData.getHierarchy().getSelectionModel()
    def previous = new ArrayList(selection.getSelectedObjects())
    def primary = selection.getSelectedObject()
    try {
        def run = { objects, settings ->
            selection.setSelectedObjects(objects, null)
            if (!runPlugin(IntensityFeaturesPlugin.name, imageData, settings))
                throw new IllegalStateException('ROI intensity feature computation failed.')
        }
        run(detections, params)

        // A small ROI may cover fewer than two sampled pixels at the preferred
        // resolution. Recompute its complete feature vector at native resolution.
        def retry = detections.findAll(hasNonFinite)
        if (!retry.isEmpty()) {
            double nativeSize = server.getPixelCalibration().getAveragedPixelSizeMicrons()
            def nativeNames = featureNames(nativeSize)
            run(retry, params + [pixelSizeMicrons: nativeSize])
            retry.each { object ->
                def measurements = object.getMeasurementList()
                nativeNames.eachWithIndex { name, index ->
                    double value = measurements.get(name)
                    // QuPath reports sample standard deviation as NaN for one pixel.
                    if (Double.isNaN(value) && name.endsWith(': Std.dev.') &&
                            Double.isFinite(measurements.get(name.replace(': Std.dev.', ': Mean'))))
                        value = 0.0
                    measurements.put(names[index], value)
                }
                if (nativeNames != names) measurements.removeAll(nativeNames as String[])
                measurements.close()
            }
            def invalid = retry.find(hasNonFinite)
            if (invalid != null)
                throw new IllegalStateException("Non-finite ROI intensities for detection ${invalid.getID()} in ${server.getMetadata().getName()}")
        }
    } finally {
        selection.setSelectedObjects(previous, primary)
    }
}
