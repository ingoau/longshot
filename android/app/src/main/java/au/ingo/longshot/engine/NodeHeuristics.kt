package au.ingo.longshot.engine

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/** Heuristics over the camera app's accessibility tree. */
object NodeHeuristics {

    private val NEGATIVE = Regex("video|record|movie|mode|switch|flip|setting|gallery|thumbnail|timer|flash|zoom|filter|swap|lens|ratio|hdr|menu|more|back|close")

    private val ID_RULES = listOf(
        Regex("shutter") to 10,
        Regex("take_?photo|take_?picture|takepic") to 9,
        Regex("capture") to 8,
        Regex("photo_?button|camera_?button|btn_?camera|btn_?shot") to 5,
    )

    private val DESC_RULES = listOf(
        Regex("shutter") to 10,
        Regex("take (a )?(photo|picture)|take photo|take picture") to 9,
        Regex("capture") to 7,
        Regex("^(photo|camera)$") to 3,
    )

    fun shutterScore(id: String?, desc: String?, text: String?): Int {
        val idPart = id?.substringAfter(":id/")?.lowercase().orEmpty()
        val d = desc?.lowercase().orEmpty()
        val t = text?.lowercase().orEmpty()
        var score = 0
        ID_RULES.forEach { (re, s) -> if (re.containsMatchIn(idPart)) score = maxOf(score, s) }
        DESC_RULES.forEach { (re, s) ->
            if (re.containsMatchIn(d)) score = maxOf(score, s)
            if (re.containsMatchIn(t)) score = maxOf(score, s - 2)
        }
        if (score > 0 && (NEGATIVE.containsMatchIn(idPart) || NEGATIVE.containsMatchIn(d))) score -= 8
        return score
    }

    /** Find the best shutter candidate among [roots]; returns the node to click (a clickable ancestor if needed). */
    fun findShutter(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestScore = 0
        var bestArea = 0
        val r = Rect()
        walk(roots) { node ->
            if (!node.isVisibleToUser) return@walk
            val s = shutterScore(node.viewIdResourceName, node.contentDescription?.toString(), node.text?.toString())
            if (s <= 0) return@walk
            node.getBoundsInScreen(r)
            val area = r.width() * r.height()
            if (s > bestScore || (s == bestScore && area > bestArea)) {
                best = node
                bestScore = s
                bestArea = area
            }
        }
        return best?.let { clickableSelfOrAncestor(it) }
    }

    fun clickableSelfOrAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        var n: AccessibilityNodeInfo? = node
        var depth = 0
        while (n != null && depth < 6) {
            if (n.isClickable) return n
            n = n.parent
            depth++
        }
        return node
    }

    private val PREVIEW_CLASS = Regex("SurfaceView|TextureView|PreviewView|CameraView|GLSurfaceView", RegexOption.IGNORE_CASE)
    private val PREVIEW_ID = Regex("preview|viewfinder|view_finder|surface|texture|camera_?view", RegexOption.IGNORE_CASE)

    /** Bounds of the largest SurfaceView/TextureView-like node, or null. */
    fun findPreviewBounds(roots: List<AccessibilityNodeInfo>): Rect? {
        var best: Rect? = null
        var bestArea = 0
        walk(roots) { node ->
            if (!node.isVisibleToUser) return@walk
            val cls = node.className?.toString().orEmpty()
            val id = node.viewIdResourceName.orEmpty()
            if (!PREVIEW_CLASS.containsMatchIn(cls) && !PREVIEW_ID.containsMatchIn(id.substringAfter(":id/"))) return@walk
            val r = Rect()
            node.getBoundsInScreen(r)
            val area = r.width() * r.height()
            if (area > bestArea && r.width() > 50 && r.height() > 50) {
                best = r
                bestArea = area
            }
        }
        return best
    }

    private fun walk(roots: List<AccessibilityNodeInfo>, visit: (AccessibilityNodeInfo) -> Unit) {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        roots.forEach { stack.addLast(it) }
        var count = 0
        while (stack.isNotEmpty() && count < 3000) {
            val n = stack.removeLast()
            count++
            visit(n)
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.addLast(it) }
        }
    }
}
