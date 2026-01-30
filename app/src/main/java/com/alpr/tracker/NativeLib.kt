package com.alpr.tracker

import android.content.res.AssetManager
import android.graphics.Bitmap

/**
 * Native library interface for ALPR detection.
 *
 * Bridges Kotlin code with C++ NCNN inference.
 */
object NativeLib {

    init {
        System.loadLibrary("alpr_tracker")
    }

    /**
     * Initialize the ALPR system with model files.
     *
     * @param assetManager Android AssetManager for loading models
     * @param vehicleModelPath Path to vehicle detection model in assets (without extension)
     * @param plateModelPath Path to plate detection model in assets (without extension)
     * @param useGpu Enable Vulkan GPU acceleration (recommended for Adreno 650)
     * @return true if initialization successful
     */
    external fun init(
        assetManager: AssetManager,
        vehicleModelPath: String,
        plateModelPath: String,
        useGpu: Boolean
    ): Boolean

    /**
     * Process a frame and return detection results.
     *
     * @param bitmap Input frame as ARGB_8888 bitmap
     * @param width Frame width
     * @param height Frame height
     * @param rotation Camera rotation (0, 90, 180, 270)
     * @param useYoloNms Use YOLO-style class-aware NMS (true) or global NMS (false)
     * @return Array of detection results
     */
    external fun detect(
        bitmap: Bitmap,
        width: Int,
        height: Int,
        rotation: Int,
        useYoloNms: Boolean = true
    ): Array<DetectionResult>?

    /**
     * Reset tracker state (clear all tracks).
     */
    external fun reset()

    /**
     * Release all native resources.
     */
    external fun release()
}
