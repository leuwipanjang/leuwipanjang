package id.biz.id.leuwipanjang.ui.files

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

/**
 * An image fitted to the view that can be pinched to zoom (up to [MAX_ZOOM]), dragged
 * while zoomed in, and double-tapped to zoom in or back out.
 */
class ZoomImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : AppCompatImageView(context, attrs) {

    private val matrixNow = Matrix()
    /** Zoom relative to "fit in view". */
    private var zoom = 1f

    init {
        scaleType = ScaleType.MATRIX
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        fit()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fit()
    }

    /** Shows the whole image, centred. */
    fun fit() {
        val d = drawable ?: return
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        if (dw <= 0 || dh <= 0 || width == 0 || height == 0) return
        val scale = minOf(width / dw, height / dh)
        zoom = 1f
        matrixNow.setScale(scale, scale)
        matrixNow.postTranslate((width - dw * scale) / 2, (height - dh * scale) / 2)
        imageMatrix = matrixNow
    }

    private fun zoomBy(factor: Float, x: Float, y: Float) {
        val target = (zoom * factor).coerceIn(1f, MAX_ZOOM)
        val applied = target / zoom
        zoom = target
        matrixNow.postScale(applied, applied, x, y)
        keepInView()
    }

    /** Centres the image on an axis where it is smaller than the view, else keeps its edges out of it. */
    private fun keepInView() {
        val d = drawable ?: return
        val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        matrixNow.mapRect(r)
        fun shift(start: Float, end: Float, size: Float): Float = when {
            end - start <= size -> (size - (end - start)) / 2 - start
            start > 0 -> -start
            end < size -> size - end
            else -> 0f
        }
        matrixNow.postTranslate(shift(r.left, r.right, width.toFloat()), shift(r.top, r.bottom, height.toFloat()))
        imageMatrix = matrixNow
    }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomBy(detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }
    })

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (zoom <= 1f) return false
            matrixNow.postTranslate(-dx, -dy)
            keepInView()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (zoom > 1f) fit() else zoomBy(DOUBLE_TAP_ZOOM, e.x, e.y)
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean = performClick()
    })

    @SuppressLint("ClickableViewAccessibility") // taps go through performClick() above
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestures.onTouchEvent(event)
        // While zoomed in, drags move the image, not a parent list.
        parent?.requestDisallowInterceptTouchEvent(zoom > 1f || event.pointerCount > 1)
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private companion object {
        const val MAX_ZOOM = 8f
        const val DOUBLE_TAP_ZOOM = 2.5f
    }
}
