package com.alpr.tracker

import android.graphics.RectF

/**
 * Detection result from native ALPR processing.
 *
 * Contains tracked vehicle with optional plate detection.
 */
data class DetectionResult(
    val trackId: Int,
    val classId: Int,
    val confidence: Float,
    val vehicleX: Float,
    val vehicleY: Float,
    val vehicleWidth: Float,
    val vehicleHeight: Float,
    val plateX: Float,
    val plateY: Float,
    val plateWidth: Float,
    val plateHeight: Float
) {
    /**
     * Get COCO class name.
     */
    val className: String
        get() = COCO_CLASSES.getOrElse(classId) { "class$classId" }

    /**
     * Get vehicle bounding box as RectF.
     */
    val vehicleRect: RectF
        get() = RectF(
            vehicleX,
            vehicleY,
            vehicleX + vehicleWidth,
            vehicleY + vehicleHeight
        )

    /**
     * Check if plate was detected.
     */
    val hasPlate: Boolean
        get() = plateX >= 0

    /**
     * Get plate bounding box as RectF (if detected).
     */
    val plateRect: RectF?
        get() = if (hasPlate) {
            RectF(
                plateX,
                plateY,
                plateX + plateWidth,
                plateY + plateHeight
            )
        } else null

    companion object {
        private val COCO_CLASSES = arrayOf(
            "person", "bicycle", "car", "motorcycle", "airplane", "bus", "train", "truck", "boat",
            "traffic light", "fire hydrant", "stop sign", "parking meter", "bench", "bird", "cat",
            "dog", "horse", "sheep", "cow", "elephant", "bear", "zebra", "giraffe", "backpack",
            "umbrella", "handbag", "tie", "suitcase", "frisbee", "skis", "snowboard", "sports ball",
            "kite", "baseball bat", "baseball glove", "skateboard", "surfboard", "tennis racket",
            "bottle", "wine glass", "cup", "fork", "knife", "spoon", "bowl", "banana", "apple",
            "sandwich", "orange", "broccoli", "carrot", "hot dog", "pizza", "donut", "cake",
            "chair", "couch", "potted plant", "bed", "dining table", "toilet", "tv", "laptop",
            "mouse", "remote", "keyboard", "cell phone", "microwave", "oven", "toaster", "sink",
            "refrigerator", "book", "clock", "vase", "scissors", "teddy bear", "hair drier", "toothbrush"
        )

        /**
         * Create from JNI constructor.
         * Called from native code.
         */
        @JvmStatic
        @Suppress("unused")
        fun create(
            trackId: Int,
            classId: Int,
            confidence: Float,
            vx: Float, vy: Float, vw: Float, vh: Float,
            px: Float, py: Float, pw: Float, ph: Float
        ): DetectionResult {
            return DetectionResult(trackId, classId, confidence, vx, vy, vw, vh, px, py, pw, ph)
        }
    }
}
