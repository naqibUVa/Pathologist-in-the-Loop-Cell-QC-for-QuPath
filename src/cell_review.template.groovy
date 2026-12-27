/*
 * Pathologist-in-the-Loop Cell QC for QuPath
 * Cell Review page: check and correct cell labels, linked live to the viewer.
 *
 * HOW TO USE
 *   1. Open an image in QuPath. If it has no cells yet, they are read from
 *      <image name>_cells.geojson (or _histoplus_cells.geojson) in the same folder.
 *   2. Automate > Script editor > open this file > Run. The review page opens in your browser.
 *   To get a permanent menu item, save this file in QuPath's user "scripts" folder
 *   (Automate > User scripts > Open script directory).
 *
 * HOW IT WORKS
 *   The script runs INSIDE QuPath and answers a few web addresses on this computer only:
 *     GET  /api/state   what is open in QuPath      GET  /api/batch   next cells to review
 *     GET  /api/tile    picture of one cell         POST /api/goto    zoom QuPath to a cell
 *     POST /api/label   write a label               POST /api/undo    restore the model label
 *     POST /api/save    save the .qpdata file
 *   Needs no extra software. Tested with QuPath 0.7.0.
 */
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import javafx.application.Platform
import qupath.lib.gui.QuPathGUI
import qupath.lib.objects.PathObject
import qupath.lib.io.GsonTools
import qupath.lib.objects.PathObjectTools
import qupath.lib.objects.PathObjects
import qupath.lib.objects.classes.PathClass
import qupath.lib.regions.ImageRegion
import qupath.lib.regions.RegionRequest

import javax.imageio.ImageIO
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

// ---------------------------------------------------------------- SETTINGS
class Cfg {
    static int PORT = 8765               // another free port is used if this one is taken
    // Measurement that holds the confidence of the current label (0 to 1)
    static List<String> CONFIDENCE = ['Confidence', 'HistoPLUS probability']   // the first one found is used
    // If the open image has no cells yet, they are read from a file next to it: <image name> + this ending
    static List<String> CELL_FILES = ['_cells.geojson', '_histoplus_cells.geojson']
    static String REGION_FILE = '_annotation.geojson'
    static String PROB_PREFIX = 'P: '    // measurements such as "P: Fibroblast" = 0.31 become ranked suggestions
    static int TILE_PX = 440             // size of each tile picture, in pixels
}

// ---------------------------------------------------------------- APP
class HttpError extends RuntimeException {
    int code
    HttpError(int code, String msg) { super(msg); this.code = code }
}

class CellReview {
    static final JSON = new GsonBuilder().serializeNulls().create()
    final QuPathGUI qupath = QuPathGUI.getInstance()
    final String token = UUID.randomUUID().toString().replace('-', '')
    final ServerSocket socket
    final String html
    private final pool = Executors.newFixedThreadPool(8, { r -> def t = new Thread(r, 'cell-review'); t.daemon = true; t } as java.util.concurrent.ThreadFactory)
    private Map<String, PathObject> index = [:]
    private Object indexedFor = null
    private List<String> queue = []
    private Object tried = null

    CellReview(String html) {
        this.html = html
        def local = InetAddress.getByName('127.0.0.1')   // reachable from this computer only
        ServerSocket s
        try { s = new ServerSocket(Cfg.PORT, 50, local) } catch (BindException e) { s = new ServerSocket(0, 50, local) }
        socket = s
    }

    String url() { "http://127.0.0.1:${socket.localPort}/?t=${token}".toString() }

    void start() {
        def t = new Thread({
            while (!socket.closed) {
                try { def c = socket.accept(); pool.submit({ handle(c) } as Runnable) }
                catch (IOException e) { if (!socket.closed) e.printStackTrace() }
            }
        } as Runnable, 'cell-review-accept')
        t.daemon = true
        t.start()
    }

    void stop() { socket.close(); pool.shutdownNow() }

    // ---- minimal HTTP (QuPath's bundled Java has no jdk.httpserver)
    private static String readLine(InputStream is) {
        def b = new ByteArrayOutputStream()
        int c
        while ((c = is.read()) != -1 && c != 10) { if (c != 13) b.write(c); if (b.size() > 16384) throw new IOException('Header too long') }
        return b.toString('UTF-8')
    }

    private void handle(Socket client) {
        client.withCloseable {
            client.soTimeout = 15000
            def is = new BufferedInputStream(client.inputStream)
            def first = readLine(is).split(' ')
            if (first.length < 2) return
            def headers = [:]
            String line
            while ((line = readLine(is))) { int i = line.indexOf(':'); if (i > 0) headers[line.substring(0, i).toLowerCase()] = line.substring(i + 1).trim() }
            int code = 200
            String type = 'application/json; charset=utf-8'
            byte[] out
            try {
                def uri = first[1].split('[?]', 2)
                def q = [:]
                if (uri.length > 1) uri[1].split('&').each { def kv = it.split('=', 2); q[kv[0]] = kv.length > 1 ? URLDecoder.decode(kv[1], 'UTF-8') : '' }
                // Only this page, on this computer, may talk to QuPath
                if (!(headers['host'] in ["127.0.0.1:${socket.localPort}".toString(), "localhost:${socket.localPort}".toString()])) throw new HttpError(403, 'Wrong host')
                if (q.t != token) throw new HttpError(403, 'This page is from an earlier run. Run the script in QuPath again.')
                def body = [:]
                if (first[0] == 'POST') {
                    int n = (headers['content-length'] ?: '0') as int
                    if (n > 1000000) throw new HttpError(413, 'Too large')
                    if (n > 0) body = JSON.fromJson(new String(is.readNBytes(n), StandardCharsets.UTF_8), Map)
                }
                def r = route(first[0] + ' ' + uri[0], q, body)
                if (r instanceof byte[]) { out = r; type = 'image/png' }
                else if (r instanceof String) { out = r.getBytes('UTF-8'); type = 'text/html; charset=utf-8' }
                else out = JSON.toJson(r).getBytes('UTF-8')
            } catch (HttpError e) {
                code = e.code; out = JSON.toJson([error: e.message]).getBytes('UTF-8')
            } catch (Throwable e) {
                e.printStackTrace()
                code = 500; out = JSON.toJson([error: e.toString()]).getBytes('UTF-8')
            }
            def os = client.outputStream
            os.write(("HTTP/1.1 ${code} X\r\nContent-Type: ${type}\r\nContent-Length: ${out.length}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n").getBytes('UTF-8'))
            os.write(out)
            os.flush()
        }
    }

    private Object route(String what, Map q, Map body) {
        switch (what) {
            case 'GET /': return html
            case 'GET /api/state': return state()
            case 'GET /api/batch': return batch(q)
            case 'GET /api/cell': need(q.image); return cellInfo(find(q.id))
            case 'GET /api/tile': return tile(q)
            case 'POST /api/goto': need(body.image); return go(body)
            case 'POST /api/label': need(body.image); return label(body)
            case 'POST /api/undo': need(body.image); return undo(body)
            case 'POST /api/save': need(body.image); return save()
        }
        throw new HttpError(404, 'Unknown address')
    }

    // ---- helpers
    /** Anything that changes QuPath must run on its user-interface thread. */
    private static Object fx(Closure c) {
        if (Platform.isFxApplicationThread()) return c.call()
        def f = new FutureTask(c as java.util.concurrent.Callable)
        Platform.runLater(f)
        try { return f.get(60, TimeUnit.SECONDS) }
        catch (java.util.concurrent.ExecutionException e) { throw e.cause }
    }

    private getData() {
        def d = qupath.viewer?.imageData
        if (d == null) throw new HttpError(409, 'No image is open in QuPath.')
        return d
    }

    private String imageKey() { Integer.toHexString(System.identityHashCode(data)) }

    /** Refuse commands meant for an image that is no longer the open one. */
    private void need(key) { if (key != imageKey()) throw new HttpError(409, 'A different image is now open in QuPath.') }

    private String imageName() { qupath.project?.getEntry(data)?.imageName ?: data.server.metadata.name }

    private Collection<PathObject> cells() {
        def h = data.hierarchy
        def c = h.cellObjects ?: h.detectionObjects.findAll { !it.isTile() && it.ROI?.isArea() }
        // Cells dragged in by hand can arrive as annotations; they can be reviewed too
        return c ?: h.annotationObjects.findAll { confidenceKey(it) != null }
    }

    /** If the image has no cells, read them from the GeoJSON next to it. The file itself is never changed. */
    String importCells() {
        def d = qupath.viewer?.imageData
        if (d == null || cells()) return null
        def uri = d.server.URIs.find { it.scheme == 'file' }
        if (uri == null) return null
        def img = new File(uri)
        def stem = img.name.replaceFirst('(?i)[.](ome[.])?(tiff?|svs|ndpi|png|jpe?g)$', '')
        def file = Cfg.CELL_FILES.collect { new File(img.parentFile, stem + it) }.find { it.exists() }
        if (file == null) return null
        def gson = GsonTools.getInstance()
        def read = { File f -> def j = JsonParser.parseString(f.getText('UTF-8')); (j.isJsonArray() ? j.asJsonArray : j.asJsonObject.getAsJsonArray('features')) as List }
        def objects = read(file).collect { feature ->
            def source = feature.asJsonObject.get('id')?.asString
            def o = gson.fromJson(feature, PathObject)
            def det = PathObjects.createDetectionObject(o.ROI, o.pathClass, o.measurementList)
            if (source) {
                det.metadata['source_id'] = source
                det.setID(UUID.nameUUIDFromBytes(source.getBytes('UTF-8')))
            }
            return det
        }
        def regions = new File(img.parentFile, stem + Cfg.REGION_FILE)
        if (regions.exists() && !d.hierarchy.annotationObjects) objects.addAll(read(regions).collect { gson.fromJson(it, PathObject) }.each { it.setLocked(true) })
        fx { d.hierarchy.addObjects(objects) }
        return "Read ${objects.count { it.isDetection() }} cells from ${file.name}".toString()
    }

    private synchronized PathObject find(id) {
        if (!indexedFor.is(data) || !index.containsKey(id)) {
            index = cells().collectEntries { [(it.ID.toString()): it] }
            indexedFor = data
        }
        def o = index[id]
        if (o == null) throw new HttpError(404, 'That cell no longer exists in QuPath.')
        return o
    }

    private static String name(PathClass c) { (c == null || c == PathClass.NULL_CLASS) ? null : c.toString() }
    private static Double num(x) { x == null || Double.isNaN(x as double) || Double.isInfinite(x as double) ? null : x as double }

    private static Map<String, Double> probs(PathObject o) {
        def r = [:]
        o.measurements.each { k, v -> if (k.startsWith(Cfg.PROB_PREFIX) && num(v) != null) r[k.substring(Cfg.PROB_PREFIX.length())] = num(v) }
        return r.sort { -it.value }
    }

    private static boolean reviewed(PathObject o) { o.metadata.containsKey('review') }
    private static String modelLabel(PathObject o) { reviewed(o) ? (o.metadata['review_model_label'] ?: null) : name(o.pathClass) }
    private static String confidenceKey(PathObject o) { Cfg.CONFIDENCE.find { o.measurementList.containsKey(it) } }
    private Double confidence(PathObject o) {
        def p = probs(o)[modelLabel(o)]
        if (p != null) return p
        def key = confidenceKey(o)
        if (key != null) return num(o.measurementList.get(key))
        def s = o.metadata['review_model_confidence']
        return reviewed(o) ? (s ? s as Double : null) : num(o.classProbability)
    }

    private Map cellInfo(PathObject o) {
        def roi = PathObjectTools.getNucleusROI(o) ?: o.ROI
        [id: o.ID.toString(), label: name(o.pathClass), model: modelLabel(o), confidence: confidence(o), probs: probs(o),
         review: o.metadata['review'], x: roi.centroidX as int, y: roi.centroidY as int]
    }

    /** Field of view in image pixels. Without a pixel size, 0.5 um per pixel is assumed. */
    private double fovPx(fov) {
        double um = Math.max(5d, Math.min(500d, (fov ?: 60) as double))
        double px = data.server.pixelCalibration.averagedPixelSizeMicrons as double
        return um / (Double.isNaN(px) || px <= 0 ? 0.5d : px)
    }

    // ---- commands
    private synchronized Map state() {
        def d = data
        if (!tried.is(d)) { tried = d; def msg = importCells(); if (msg) println msg }
        def all = cells()
        def sel = d.hierarchy.selectionModel.selectedObject
        def done = all.findAll { reviewed(it) }
        [image: imageKey(), name: imageName(), total: all.size(), reviewed: done.size(),
         changed: done.count { it.metadata['review'] == 'changed' }, calibrated: d.server.pixelCalibration.hasPixelSizeMicrons(),
         // Most common model labels first, so the suggestions suit this image
         classes: (all.countBy { modelLabel(it) }.sort { -it.value }.keySet() + all.collect { name(it.pathClass) } + qupath.availablePathClasses.collect { name(it) }).findAll { it }.unique(),
         selected: sel != null && all.contains(sel) ? sel.ID.toString() : null,
         display: qupath.viewer.imageDisplay.toJSON(false).hashCode()]
    }

    private synchronized Map batch(Map q) {
        if (q.rebuild == '1') {
            def list = cells().findAll { (q.status == 'all' || reviewed(it) == (q.status == 'done')) && (!q.cls || (name(it.pathClass) ?: 'Unclassified') == q.cls) } as List
            if (q.order == 'random') Collections.shuffle(list, new Random(1))
            else {
                def conf = list.collectEntries { [(it.ID): confidence(it)] }
                double sign = q.order == 'confident' ? -1 : 1
                list.sort { conf[it.ID] == null ? 9d : sign * conf[it.ID] }
            }
            queue = list.collect { it.ID.toString() }
        }
        int start = Math.max(0, (q.start ?: 0) as int), n = Math.max(1, Math.min(60, (q.n ?: 10) as int))
        def out = []
        queue.drop(start).take(n).each { id -> try { out << cellInfo(find(id)) } catch (HttpError ignored) { } }
        [image: imageKey(), start: start, length: queue.size(), cells: out]
    }

    /** One cell plus context, drawn with the channels, colours and contrast currently set in QuPath. */
    private byte[] tile(Map q) {
        need(q.image)
        def d = data, server = d.server, o = find(q.id)
        def roi = PathObjectTools.getNucleusROI(o) ?: o.ROI
        int size = Cfg.TILE_PX
        double side = fovPx(q.fov), scale = size / side
        double x0 = roi.centroidX - side / 2, y0 = roi.centroidY - side / 2
        def img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
        def g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.color = new Color(40, 42, 46); g.fillRect(0, 0, size, size)
        int x1 = Math.max(0, Math.floor(x0) as int), y1 = Math.max(0, Math.floor(y0) as int)
        int x2 = Math.min(server.width, Math.ceil(x0 + side) as int), y2 = Math.min(server.height, Math.ceil(y0 + side) as int)
        double ds = Math.max(1d, 1d / scale)
        def raw = server.readRegion(RegionRequest.createInstance(server.path, ds, x1, y1, x2 - x1, y2 - y1, roi.imagePlane))
        def rgb = qupath.viewer.imageDisplay.applyTransforms(raw, null)
        def at = AffineTransform.getScaleInstance(scale, scale); at.translate(-x0, -y0)
        def place = new AffineTransform(at); place.translate(x1, y1); place.scale((x2 - x1) / (double) rgb.width, (y2 - y1) / (double) rgb.height)
        g.drawImage(rgb, place, null)
        if (q.outline != '0') {
            def region = ImageRegion.createInstance(x1, y1, x2 - x1, y2 - y1, roi.z, roi.t)
            g.stroke = new BasicStroke(1.3f)
            d.hierarchy.getAllObjectsForRegion(region).each { PathObject p ->
                if (p.is(o) || p.ROI == null || !p.ROI.isArea() || p.isTile() || !(p.isDetection() || confidenceKey(p) != null)) return
                def c = p.pathClass?.color
                g.color = q.blind == '1' || c == null ? new Color(200, 200, 200, 150) : new Color((c >> 16) & 255, (c >> 8) & 255, c & 255, 190)
                g.draw(at.createTransformedShape((PathObjectTools.getNucleusROI(p) ?: p.ROI).shape))
            }
            // Target: dark halo under a white line, so it shows on H&E and on fluorescence
            [o.ROI, PathObjectTools.getNucleusROI(o)].findAll { it != null }.unique().each { r ->
                def s = at.createTransformedShape(r.shape)
                g.stroke = new BasicStroke(5f); g.color = new Color(0, 0, 0, 170); g.draw(s)
                g.stroke = new BasicStroke(2.4f); g.color = Color.WHITE; g.draw(s)
            }
        }
        g.dispose()
        def b = new ByteArrayOutputStream()
        ImageIO.write(img, 'png', b)
        return b.toByteArray()
    }

    /** App -> QuPath: select the cell, centre it and zoom in. */
    private Map go(Map b) {
        def o = find(b.id)
        fx {
            def v = qupath.viewer, roi = PathObjectTools.getNucleusROI(o) ?: o.ROI
            v.setZPosition(roi.z); v.setTPosition(roi.t)
            v.setDownsampleFactor(1.5d * fovPx(b.fov) / Math.max(100d, Math.min(v.view.width, v.view.height)))
            v.setCenterPixelLocation(roi.centroidX, roi.centroidY)
            v.hierarchy.selectionModel.setSelectedObject(o)
            qupath.stage.setIconified(false)
            qupath.stage.toFront()
        }
        return [ok: true]
    }

    private synchronized Map label(Map b) {
        def o = find(b.id)
        String cls = (b.label ?: '').toString().trim()
        boolean unsure = b.unsure == true
        if (!unsure && !cls) throw new HttpError(400, 'No label given')
        fx {
            def m = o.metadata
            if (!reviewed(o)) {
                def c = confidence(o)
                m['review_model_label'] = name(o.pathClass) ?: ''
                m['review_model_confidence'] = c == null ? '' : c.toString()
            }
            if (unsure) { restore(o); m['review'] = 'unsure' }
            else {
                if (cls == modelLabel(o)) { restore(o); m['review'] = 'confirmed' }
                else {
                    def pc = PathClass.fromString(cls)
                    if (!qupath.availablePathClasses.contains(pc)) qupath.availablePathClasses.add(pc)
                    o.setPathClass(pc)
                    m['review'] = 'changed'
                }
            }
            m['reviewer'] = (b.reviewer ?: '').toString()
            m['review_time'] = java.time.OffsetDateTime.now().withNano(0).toString()
            changed(o)
        }
        log(o, o.metadata['review'], b.reviewer)
        return cellInfo(o)
    }

    private synchronized Map undo(Map b) {
        def o = find(b.id)
        if (!reviewed(o)) return cellInfo(o)
        fx {
            restore(o)
            ['review', 'reviewer', 'review_time', 'review_model_label', 'review_model_confidence'].each { o.metadata.remove(it) }
            changed(o)
        }
        log(o, 'undone', b.reviewer)
        return cellInfo(o)
    }

    private static void restore(PathObject o) {
        def l = o.metadata['review_model_label'], p = o.metadata['review_model_confidence']
        if (!l) o.resetPathClass()
        else if (p) o.setPathClass(PathClass.fromString(l), p as double)
        else o.setPathClass(PathClass.fromString(l))
    }

    private void changed(PathObject o) {
        data.hierarchy.fireObjectClassificationsChangedEvent(this, [o])
        data.setChanged(true)
    }

    private File logFile() {
        def dir = qupath.project?.path?.parent?.toFile() ?: new File(System.getProperty('user.home'))
        return new File(dir, 'cell_review_log.csv')
    }

    /** Every click is also appended to a CSV, so nothing is lost if QuPath closes unsaved. */
    private synchronized void log(PathObject o, action, reviewer) {
        def f = logFile(), d = cellInfo(o)
        if (!f.exists()) f.append('time,reviewer,image,cell_id,source_id,x_px,y_px,model_label,model_confidence,final_label,action\n', 'UTF-8')
        def row = [java.time.OffsetDateTime.now().withNano(0), reviewer ?: '', imageName(), d.id, o.metadata['source_id'] ?: '', d.x, d.y, d.model ?: '', d.confidence == null ? '' : d.confidence, d.label ?: '', action]
        f.append(row.collect { '"' + it.toString().replace('"', '""') + '"' }.join(',') + '\n', 'UTF-8')
    }

    private Map save() {
        def entry = qupath.project?.getEntry(data)
        if (entry == null) throw new HttpError(409, 'This image is not in a QuPath project. Use File > Save in QuPath. Your labels are also in ' + logFile())
        fx { entry.saveImageData(data); qupath.project.syncChanges() }
        return [ok: true, log: logFile().toString()]
    }
}

// ---------------------------------------------------------------- PAGE
String page = '''@@HTML@@'''

// ---------------------------------------------------------------- START (running again replaces the previous one)
def old = System.getProperties().get('cell.review.stop')
if (old instanceof Runnable) old.run()
def app = new CellReview(page)
System.getProperties().put('cell.review.stop', { app.stop() } as Runnable)
app.start()
println 'Cell Review is running at ' + app.url()
if (!Boolean.getBoolean('cell.review.nobrowser')) Platform.runLater { QuPathGUI.openInBrowser(app.url()) }
