package com.midilan.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * Multi-touch interactive 1.5-octave piano keyboard view for testing & playing over Wi-Fi.
 */
class PianoKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onNoteOn: ((Int) -> Unit)? = null
    var onNoteOff: ((Int) -> Unit)? = null

    var baseOctave: Int = 4
        set(value) {
            releaseAll()
            field = value.coerceIn(1, 6)
            invalidate()
        }

    private val whiteOffsets = intArrayOf(0, 2, 4, 5, 7, 9, 11, 12, 14, 16, 17)
    private val blackSpecs = listOf(
        1 to 0.65f, 3 to 1.65f, 6 to 3.65f, 8 to 4.65f, 10 to 5.65f,
        13 to 7.65f, 15 to 8.65f
    )

    private val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF8FAFC.toInt() }
    private val whiteActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF38BDF8.toInt() }
    private val blackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0F172A.toInt() }
    private val blackActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF34D399.toInt() }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF334155.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF334155.toInt()
        textSize = 26f
        textAlign = Paint.Align.CENTER
    }

    private val whiteRects = mutableListOf<Pair<Int, RectF>>()
    private val blackRects = mutableListOf<Pair<Int, RectF>>()
    private val pointerToNote = mutableMapOf<Int, Int>()
    private val activeNotes = mutableSetOf<Int>()

    private fun baseMidi(): Int = (baseOctave + 1) * 12

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        whiteRects.clear()
        blackRects.clear()

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val kw = w / whiteOffsets.size
        val base = baseMidi()

        for (i in whiteOffsets.indices) {
            val note = base + whiteOffsets[i]
            val rect = RectF(i * kw + 2f, 2f, (i + 1) * kw - 2f, h - 2f)
            whiteRects.add(note to rect)
            val paint = if (activeNotes.contains(note)) whiteActivePaint else whitePaint
            canvas.drawRoundRect(rect, 10f, 10f, paint)
            canvas.drawRoundRect(rect, 10f, 10f, borderPaint)
            if (whiteOffsets[i] % 12 == 0) {
                val oct = (note / 12) - 1
                canvas.drawText("C$oct", rect.centerX(), h - 18f, labelPaint)
            }
        }

        val bw = kw * 0.62f
        val bh = h * 0.60f
        for ((offset, pos) in blackSpecs) {
            val note = base + offset
            val left = pos * kw
            val rect = RectF(left, 2f, left + bw, bh)
            blackRects.add(note to rect)
            val paint = if (activeNotes.contains(note)) blackActivePaint else blackPaint
            canvas.drawRoundRect(rect, 8f, 8f, paint)
            canvas.drawRoundRect(rect, 8f, 8f, borderPaint)
        }
    }

    private fun noteAt(x: Float, y: Float): Int? {
        for ((note, rect) in blackRects) {
            if (rect.contains(x, y)) return note
        }
        for ((note, rect) in whiteRects) {
            if (rect.contains(x, y)) return note
        }
        return null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                val pid = event.getPointerId(idx)
                val note = noteAt(event.getX(idx), event.getY(idx))
                if (note != null) {
                    pointerToNote[pid] = note
                    if (activeNotes.add(note)) {
                        onNoteOn?.invoke(note)
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val pid = event.getPointerId(i)
                    val newNote = noteAt(event.getX(i), event.getY(i))
                    val oldNote = pointerToNote[pid]
                    if (newNote != oldNote) {
                        if (oldNote != null) {
                            pointerToNote.remove(pid)
                            if (!pointerToNote.values.contains(oldNote) && activeNotes.remove(oldNote)) {
                                onNoteOff?.invoke(oldNote)
                            }
                        }
                        if (newNote != null) {
                            pointerToNote[pid] = newNote
                            if (activeNotes.add(newNote)) {
                                onNoteOn?.invoke(newNote)
                            }
                        }
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                val pid = event.getPointerId(idx)
                val oldNote = pointerToNote.remove(pid)
                if (oldNote != null && !pointerToNote.values.contains(oldNote)) {
                    if (activeNotes.remove(oldNote)) {
                        onNoteOff?.invoke(oldNote)
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> releaseAll()
        }
        return true
    }

    fun releaseAll() {
        val toRelease = activeNotes.toList()
        pointerToNote.clear()
        activeNotes.clear()
        toRelease.forEach { onNoteOff?.invoke(it) }
        invalidate()
    }
}
