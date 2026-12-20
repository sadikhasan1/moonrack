@file:Suppress("UNUSED_PARAMETER")

package android.graphics

// The browser's canvas, reached through small pieces of JavaScript. Everything the game draws goes
// through these, so the stand-in Android classes in this package stay plain Kotlin.

external interface JsCanvas : JsAny
external interface Ctx2D : JsAny
external interface JsPath : JsAny
external interface JsGrad : JsAny
external interface JsPixels : JsAny

internal fun jsNewCanvas(w: Int, h: Int): JsCanvas =
    js("{ const c = document.createElement('canvas'); c.width = Math.max(1, w); c.height = Math.max(1, h); return c; }")
internal fun jsCtx(c: JsCanvas): Ctx2D = js("c.getContext('2d', { willReadFrequently: false })")
internal fun jsSize(c: JsCanvas, w: Int, h: Int) { js("{ c.width = Math.max(1, w); c.height = Math.max(1, h); }") }

internal fun jsSave(x: Ctx2D) { js("x.save()") }
internal fun jsRestore(x: Ctx2D) { js("x.restore()") }
internal fun jsTranslate(x: Ctx2D, dx: Double, dy: Double) { js("x.translate(dx, dy)") }
internal fun jsScale(x: Ctx2D, sx: Double, sy: Double) { js("x.scale(sx, sy)") }
internal fun jsRotate(x: Ctx2D, rad: Double) { js("x.rotate(rad)") }
internal fun jsCopyTransform(from: Ctx2D, to: Ctx2D) { js("to.setTransform(from.getTransform())") }
internal fun jsIdentity(x: Ctx2D) { js("x.setTransform(1, 0, 0, 1, 0, 0)") }
internal fun jsClear(x: Ctx2D, w: Int, h: Int) { js("{ x.save(); x.setTransform(1, 0, 0, 1, 0, 0); x.clearRect(0, 0, w, h); x.restore(); }") }
internal fun jsDrawLayer(x: Ctx2D, c: JsCanvas, a: Double) {
    js("{ x.save(); x.setTransform(1, 0, 0, 1, 0, 0); x.globalAlpha = a; x.drawImage(c, 0, 0); x.restore(); }")
}

internal fun jsClipRect(x: Ctx2D, l: Double, t: Double, w: Double, h: Double) { js("{ x.beginPath(); x.rect(l, t, w, h); x.clip(); }") }
internal fun jsClipPath(x: Ctx2D, p: JsPath, evenOdd: Boolean) { js("x.clip(p, evenOdd ? 'evenodd' : 'nonzero')") }

/** Sets the fill and stroke to a colour, or to a gradient when [g] is given; [a] is the alpha for a gradient. */
internal fun jsPaint(x: Ctx2D, css: String, g: JsGrad?, a: Double, lw: Double, cap: String, join: String) {
    js("""{
        const s = g ? g : css; x.fillStyle = s; x.strokeStyle = s; x.globalAlpha = g ? a : 1;
        x.lineWidth = lw; x.lineCap = cap; x.lineJoin = join;
    }""")
}
internal fun jsDash(x: Ctx2D, on: Double, off: Double, phase: Double) { js("{ x.setLineDash(on > 0 ? [on, off] : []); x.lineDashOffset = phase; }") }

internal fun jsCircle(x: Ctx2D, cx: Double, cy: Double, r: Double, fill: Boolean, stroke: Boolean) {
    js("{ x.beginPath(); x.arc(cx, cy, Math.max(0, r), 0, Math.PI * 2); if (fill) x.fill(); if (stroke) x.stroke(); }")
}
internal fun jsRect(x: Ctx2D, l: Double, t: Double, w: Double, h: Double, fill: Boolean, stroke: Boolean) {
    js("{ x.beginPath(); x.rect(l, t, w, h); if (fill) x.fill(); if (stroke) x.stroke(); }")
}
internal fun jsRoundRect(x: Ctx2D, l: Double, t: Double, w: Double, h: Double, rx: Double, ry: Double, fill: Boolean, stroke: Boolean) {
    js("""{
        x.beginPath();
        const ax = Math.max(0, Math.min(rx, Math.abs(w) / 2)), ay = Math.max(0, Math.min(ry, Math.abs(h) / 2));
        x.roundRect(l, t, w, h, [{ x: ax, y: ay }]);
        if (fill) x.fill(); if (stroke) x.stroke();
    }""")
}
internal fun jsOval(x: Ctx2D, cx: Double, cy: Double, rx: Double, ry: Double, fill: Boolean, stroke: Boolean) {
    js("{ x.beginPath(); x.ellipse(cx, cy, Math.max(0, rx), Math.max(0, ry), 0, 0, Math.PI * 2); if (fill) x.fill(); if (stroke) x.stroke(); }")
}
internal fun jsArc(x: Ctx2D, cx: Double, cy: Double, rx: Double, ry: Double, a0: Double, a1: Double, center: Boolean, fill: Boolean, stroke: Boolean) {
    js("""{
        x.beginPath();
        if (center) x.moveTo(cx, cy);
        x.ellipse(cx, cy, Math.max(0, rx), Math.max(0, ry), 0, a0, a1, a1 < a0);
        if (center) x.closePath();
        if (fill) x.fill(); if (stroke) x.stroke();
    }""")
}
internal fun jsLine(x: Ctx2D, x0: Double, y0: Double, x1: Double, y1: Double) {
    js("{ x.beginPath(); x.moveTo(x0, y0); x.lineTo(x1, y1); x.stroke(); }")
}
internal fun jsPathDraw(x: Ctx2D, p: JsPath, evenOdd: Boolean, fill: Boolean, stroke: Boolean) {
    js("{ if (fill) x.fill(p, evenOdd ? 'evenodd' : 'nonzero'); if (stroke) x.stroke(p); }")
}
internal fun jsText(x: Ctx2D, s: String, px: Double, py: Double, font: String, align: String, sx: Double, fill: Boolean, stroke: Boolean) {
    js("""{
        x.font = font; x.textAlign = align; x.textBaseline = 'alphabetic';
        if (sx !== 1) { x.save(); x.translate(px, py); x.scale(sx, 1); if (fill) x.fillText(s, 0, 0); if (stroke) x.strokeText(s, 0, 0); x.restore(); }
        else { if (fill) x.fillText(s, px, py); if (stroke) x.strokeText(s, px, py); }
    }""")
}
internal fun jsMeasure(x: Ctx2D, s: String, font: String): Double = js("{ x.font = font; return x.measureText(s).width; }")
internal fun jsImage(x: Ctx2D, c: JsAny, sx: Double, sy: Double, sw: Double, sh: Double, dx: Double, dy: Double, dw: Double, dh: Double, a: Double, smooth: Boolean) {
    js("{ x.globalAlpha = a; x.imageSmoothingEnabled = smooth; x.imageSmoothingQuality = 'high'; x.drawImage(c, sx, sy, sw, sh, dx, dy, dw, dh); x.globalAlpha = 1; }")
}
internal fun jsFillAll(x: Ctx2D, css: String, w: Int, h: Int) { js("{ x.save(); x.setTransform(1, 0, 0, 1, 0, 0); x.fillStyle = css; x.fillRect(0, 0, w, h); x.restore(); }") }

internal fun jsNewPath(): JsPath = js("new Path2D()")
internal fun jsMoveTo(p: JsPath, x: Double, y: Double) { js("p.moveTo(x, y)") }
internal fun jsLineTo(p: JsPath, x: Double, y: Double) { js("p.lineTo(x, y)") }
internal fun jsQuadTo(p: JsPath, x1: Double, y1: Double, x2: Double, y2: Double) { js("p.quadraticCurveTo(x1, y1, x2, y2)") }
internal fun jsCubicTo(p: JsPath, x1: Double, y1: Double, x2: Double, y2: Double, x3: Double, y3: Double) { js("p.bezierCurveTo(x1, y1, x2, y2, x3, y3)") }
internal fun jsClose(p: JsPath) { js("p.closePath()") }
internal fun jsAddCircle(p: JsPath, x: Double, y: Double, r: Double, ccw: Boolean) { js("{ p.moveTo(x + r, y); p.arc(x, y, r, 0, Math.PI * 2, ccw); p.closePath(); }") }
internal fun jsAddOval(p: JsPath, cx: Double, cy: Double, rx: Double, ry: Double, ccw: Boolean) { js("{ p.moveTo(cx + rx, cy); p.ellipse(cx, cy, rx, ry, 0, 0, Math.PI * 2, ccw); p.closePath(); }") }
internal fun jsAddRect(p: JsPath, l: Double, t: Double, w: Double, h: Double) { js("p.rect(l, t, w, h)") }
internal fun jsAddRoundRect(p: JsPath, l: Double, t: Double, w: Double, h: Double, rx: Double, ry: Double) {
    js("{ const ax = Math.max(0, Math.min(rx, Math.abs(w) / 2)), ay = Math.max(0, Math.min(ry, Math.abs(h) / 2)); p.roundRect(l, t, w, h, [{ x: ax, y: ay }]); }")
}
internal fun jsArcTo(p: JsPath, cx: Double, cy: Double, rx: Double, ry: Double, a0: Double, a1: Double, move: Boolean) {
    js("""{
        const sx = cx + rx * Math.cos(a0), sy = cy + ry * Math.sin(a0);
        if (move) p.moveTo(sx, sy); else p.lineTo(sx, sy);
        p.ellipse(cx, cy, Math.max(0, rx), Math.max(0, ry), 0, a0, a1, a1 < a0);
    }""")
}
internal fun jsAddPath(p: JsPath, q: JsPath, dx: Double, dy: Double) { js("p.addPath(q, new DOMMatrix([1, 0, 0, 1, dx, dy]))") }

internal fun jsLinear(x: Ctx2D, x0: Double, y0: Double, x1: Double, y1: Double): JsGrad = js("x.createLinearGradient(x0, y0, x1, y1)")
internal fun jsRadial(x: Ctx2D, cx: Double, cy: Double, r: Double): JsGrad = js("x.createRadialGradient(cx, cy, 0, cx, cy, Math.max(1e-6, r))")
internal fun jsStop(g: JsGrad, at: Double, css: String) { js("g.addColorStop(Math.min(1, Math.max(0, at)), css)") }

internal fun jsPixels(x: Ctx2D, w: Int, h: Int): JsPixels = js("x.createImageData(w, h)")
internal fun jsPixelWords(d: JsPixels): JsAny = js("new Uint32Array(d.data.buffer)")
internal fun jsPut(x: Ctx2D, d: JsPixels, px: Int, py: Int) { js("x.putImageData(d, px, py)") }
internal fun jsGetPixels(x: Ctx2D, px: Int, py: Int, w: Int, h: Int): JsPixels = js("x.getImageData(px, py, w, h)")
internal fun jsSetWord(a: JsAny, i: Int, v: Int) { js("a[i] = v") }
internal fun jsGetWord(a: JsAny, i: Int): Int = js("a[i] | 0")
internal fun jsComposite(x: Ctx2D, op: String) { js("x.globalCompositeOperation = op") }
