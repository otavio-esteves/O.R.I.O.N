package network.orion.feature.home

import android.content.Context
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import android.view.View

/**
 * The window composites a transparent texture. Projecting its 5,841 points and
 * recording the strokes happen on the producer thread. BufferQueue supplies the
 * buffers and the acquire/release GPU fences for each presented frame.
 */
internal class OrionFilmSurface(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
    private val thread = HandlerThread("OrionFilm").apply { start() }
    private val worker = Handler(thread.looper)
    private val pending = OrionFilmMotion(OrionPresencePosture.IDLE)
    private val drawing = OrionFilmMotion(OrionPresencePosture.IDLE)
    private val lock = Any()
    private var posted = false
    private var closed = false
    private var available = false
    private var latestInk: OrionPresenceInk? = null
    private var requestedFit = 0f
    private var surface: Surface? = null                 // worker
    private var drawnInk: OrionPresenceInk? = null        // worker
    private var painter: OrionFilmPainter? = null         // worker

    init {
        isOpaque = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        surfaceTextureListener = this
    }

    fun offer(motion: OrionFilmMotion, ink: OrionPresenceInk, fit: Float) {
        synchronized(lock) {
            if (closed) return
            pending.copyFrameFrom(motion)
            latestInk = ink
            requestedFit = fit
            queueIfReady()
        }
    }

    private fun queueIfReady() {
        if (available && !posted && !closed && latestInk != null && requestedFit > 0f) {
            posted = true
            worker.post(drawFrame)
        }
    }

    private val drawFrame = Runnable {
        val ink: OrionPresenceInk
        val fit: Float
        synchronized(lock) {
            posted = false
            if (closed || !available) return@Runnable
            ink = latestInk ?: return@Runnable
            fit = requestedFit
            drawing.copyFrameFrom(pending)
        }
        val target = surface ?: return@Runnable
        if (!target.isValid) return@Runnable
        if (ink != drawnInk) {
            painter = OrionFilmPainter(ink)
            drawnInk = ink
        }
        val canvas = try {
            target.lockHardwareCanvas()
        } catch (_: IllegalStateException) {
            return@Runnable
        } catch (_: IllegalArgumentException) {
            return@Runnable
        }
        try {
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            canvas.translate(canvas.width*.5f, canvas.height*.5f)
            val scale = fit*drawing.breathingScale
            canvas.scale(scale,scale)
            painter?.draw(canvas,drawing,scale)
        } finally {
            // BufferQueue may already be disconnected by the compositor during
            // window teardown. Only the Surface post is allowed to fail here.
            try {
                target.unlockCanvasAndPost(canvas)
            } catch (_: IllegalStateException) {
                // The locked buffer was discarded with its Surface.
            } catch (_: IllegalArgumentException) {
                // The producer no longer has a matching native window.
            }
        }
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        synchronized(lock) {
            if (closed) return
            worker.post {
                surface = Surface(texture)
                synchronized(lock) { queueIfReady() }
            }
            available = true
            queueIfReady()
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        synchronized(lock) { queueIfReady() }
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        synchronized(lock) {
            available = false
            // Returning false transfers release to us. This stays ordered after
            // the last unlock even when onRelease and detach arrive in opposite orders.
            val scheduled = worker.post {
                surface?.release()
                surface = null
                texture.release()
            }
            if (!scheduled) texture.release()
        }
        return false
    }

    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            worker.post {
                surface?.release()
                surface = null
                thread.quitSafely()
            }
        }
    }
}
