package com.kiktor.v2whitelist.ui.theme.view

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.ui.theme.ThemeBackdropRenderer

/**
 * Hosts a [ThemeBackdropRenderer] with a real-delta-time [Choreographer] loop
 * that automatically pauses when hidden, detached, or paused by the host Activity.
 */
class ThemeBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var renderer: ThemeBackdropRenderer? = null
    private var currentState: ConnectVisualState = ConnectVisualState.DISCONNECTED
    private var isHostPaused: Boolean = false
    private var isRunningLoop: Boolean = false
    private var lastFrameNanos: Long = 0L

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!shouldAnimate()) {
                stopLoop()
                return
            }
            val dtSec = if (lastFrameNanos == 0L) {
                0f
            } else {
                ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, MAX_DT_SEC)
            }
            lastFrameNanos = frameTimeNanos
            renderer?.update(dtSec)
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setRenderer(newRenderer: ThemeBackdropRenderer?) {
        renderer = newRenderer
        if (width > 0 && height > 0) {
            newRenderer?.onSizeChanged(width, height)
        }
        newRenderer?.setState(currentState)
        updateLoopState()
        invalidate()
    }

    fun setConnectState(state: ConnectVisualState) {
        currentState = state
        renderer?.setState(state)
        invalidate()
    }

    fun setPaused(paused: Boolean) {
        if (isHostPaused == paused) return
        isHostPaused = paused
        updateLoopState()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            renderer?.onSizeChanged(w, h)
        }
        updateLoopState()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateLoopState()
    }

    override fun onDetachedFromWindow() {
        stopLoop()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateLoopState()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateLoopState()
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        renderer?.draw(canvas, width.toFloat(), height.toFloat())
    }

    private fun shouldAnimate(): Boolean {
        val activeRenderer = renderer ?: return false
        return activeRenderer.isAnimated &&
            isAttachedToWindow &&
            windowVisibility == VISIBLE &&
            isShown &&
            !isHostPaused &&
            width > 0 &&
            height > 0
    }

    private fun updateLoopState() {
        if (shouldAnimate()) {
            startLoop()
        } else {
            stopLoop()
        }
    }

    private fun startLoop() {
        if (isRunningLoop) return
        isRunningLoop = true
        lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopLoop() {
        if (!isRunningLoop) return
        isRunningLoop = false
        lastFrameNanos = 0L
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    private companion object {
        const val MAX_DT_SEC = 0.05f
    }
}
