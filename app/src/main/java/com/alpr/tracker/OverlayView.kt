package com.alpr.tracker

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View

/**
 * Custom view for drawing detection overlays on camera preview.
 */
class OverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var detections: List<DetectionResult> = emptyList()
    private var imageWidth: Int = 0
    private var imageHeight: Int = 0
    private var imageRotation: Int = 0

    // Vehicle box paint (green)
    private val vehiclePaint = Paint().apply {
        color = Color.GREEN
        style = Paint.Style.STROKE
        strokeWidth = 4f
        isAntiAlias = true
    }

    // Plate box paint (red)
    private val platePaint = Paint().apply {
        color = Color.RED
        style = Paint.Style.STROKE
        strokeWidth = 3f
        isAntiAlias = true
    }

    // Label background paint
    private val labelBgPaint = Paint().apply {
        color = Color.argb(180, 0, 0, 0)
        style = Paint.Style.FILL
    }

    // Label text paint
    private val labelTextPaint = Paint().apply {
        color = Color.WHITE
        textSize = 36f
        isAntiAlias = true
        typeface = Typeface.DEFAULT_BOLD
    }

    // Plate label paint
    private val plateLabelPaint = Paint().apply {
        color = Color.WHITE
        textSize = 28f
        isAntiAlias = true
    }

    /**
     * Update detections to display.
     */
    fun setDetections(
        results: List<DetectionResult>,
        imgWidth: Int,
        imgHeight: Int,
        rotation: Int
    ) {
        detections = results
        imageWidth = imgWidth
        imageHeight = imgHeight
        imageRotation = rotation
        invalidate()
    }

    /**
     * Clear all detections.
     */
    fun clear() {
        detections = emptyList()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (detections.isEmpty() || imageWidth == 0 || imageHeight == 0) {
            return
        }

        // Calculate scale factors
        val scaleX: Float
        val scaleY: Float

        when (imageRotation) {
            90, 270 -> {
                scaleX = width.toFloat() / imageHeight
                scaleY = height.toFloat() / imageWidth
            }
            else -> {
                scaleX = width.toFloat() / imageWidth
                scaleY = height.toFloat() / imageHeight
            }
        }

        for (detection in detections) {
            // Transform coordinates based on rotation and scale
            val vehicleRect = transformRect(
                detection.vehicleRect,
                scaleX, scaleY,
                imageRotation
            )

            // Draw vehicle bounding box
            canvas.drawRect(vehicleRect, vehiclePaint)

            // Draw class name and confidence label
            val label = "${detection.className} ${(detection.confidence * 100).toInt()}%"
            val labelBounds = Rect()
            labelTextPaint.getTextBounds(label, 0, label.length, labelBounds)

            val labelWidth = labelBounds.width() + 20
            val labelHeight = labelBounds.height() + 16

            // Position label above box by default, but move inside if it would clip
            var labelLeft = vehicleRect.left
            var labelTop = vehicleRect.top - labelHeight - 4

            // If label would be off top of screen, put it inside the box at top
            if (labelTop < 0) {
                labelTop = vehicleRect.top + 4
            }

            // If label would be off left edge, align to left edge
            if (labelLeft < 0) {
                labelLeft = 4f
            }

            // If label would be off right edge, align to right edge
            if (labelLeft + labelWidth > width) {
                labelLeft = width - labelWidth - 4f
            }

            val labelRight = labelLeft + labelWidth
            val labelBottom = labelTop + labelHeight

            canvas.drawRect(labelLeft, labelTop, labelRight, labelBottom, labelBgPaint)
            canvas.drawText(label, labelLeft + 10, labelBottom - 8, labelTextPaint)

            // Draw plate bounding box if detected
            detection.plateRect?.let { plateRect ->
                val transformedPlate = transformRect(
                    plateRect,
                    scaleX, scaleY,
                    imageRotation
                )

                canvas.drawRect(transformedPlate, platePaint)

                // Plate label
                val plateLabel = "PLATE"
                val plateBounds = Rect()
                plateLabelPaint.getTextBounds(plateLabel, 0, plateLabel.length, plateBounds)

                canvas.drawRect(
                    transformedPlate.left,
                    transformedPlate.bottom + 4,
                    transformedPlate.left + plateBounds.width() + 16,
                    transformedPlate.bottom + plateBounds.height() + 12,
                    Paint().apply { color = Color.RED }
                )
                canvas.drawText(
                    plateLabel,
                    transformedPlate.left + 8,
                    transformedPlate.bottom + plateBounds.height() + 8,
                    plateLabelPaint
                )
            }
        }
    }

    /**
     * Transform rectangle coordinates based on rotation and scale.
     *
     * Landscape sensor (1280x720) to portrait display transformation:
     * - 90° CW: landscape point (x,y) -> portrait point (imageHeight-y, x)
     */
    private fun transformRect(
        rect: RectF,
        scaleX: Float,
        scaleY: Float,
        rotation: Int
    ): RectF {
        val result = RectF()

        when (rotation) {
            90 -> {
                // Rotate 90 degrees clockwise
                // Landscape (x,y) -> Portrait (H-y, x) where H=imageHeight
                result.left = (imageHeight - rect.bottom) * scaleX
                result.top = rect.left * scaleY
                result.right = (imageHeight - rect.top) * scaleX
                result.bottom = rect.right * scaleY
            }
            180 -> {
                // Rotate 180 degrees
                result.left = (imageWidth - rect.right) * scaleX
                result.top = (imageHeight - rect.bottom) * scaleY
                result.right = (imageWidth - rect.left) * scaleX
                result.bottom = (imageHeight - rect.top) * scaleY
            }
            270 -> {
                // Rotate 270 degrees clockwise (90 counter-clockwise)
                // Landscape (x,y) -> Portrait (y, W-x) where W=imageWidth
                result.left = rect.top * scaleX
                result.top = (imageWidth - rect.right) * scaleY
                result.right = rect.bottom * scaleX
                result.bottom = (imageWidth - rect.left) * scaleY
            }
            else -> {
                // No rotation
                result.left = rect.left * scaleX
                result.top = rect.top * scaleY
                result.right = rect.right * scaleX
                result.bottom = rect.bottom * scaleY
            }
        }

        return result
    }
}
