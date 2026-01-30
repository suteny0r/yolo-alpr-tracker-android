/**
 * ALPR Tracker JNI Interface
 *
 * Bridges Kotlin/Java code with native NCNN inference.
 * Optimized for Snapdragon 865+ / Adreno 650.
 */

#include <jni.h>
#include <android/log.h>
#include <android/bitmap.h>
#include <string>
#include <vector>

#include "yolo_detector.h"
#include "byte_tracker.h"

#define LOG_TAG "ALPR_JNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Global detector and tracker instances
static YoloDetector* g_vehicleDetector = nullptr;
static YoloDetector* g_plateDetector = nullptr;
static ByteTracker* g_tracker = nullptr;

extern "C" {

/**
 * Initialize the ALPR system with model paths
 */
JNIEXPORT jboolean JNICALL
Java_com_alpr_tracker_NativeLib_init(
    JNIEnv* env,
    jobject /* this */,
    jobject assetManager,
    jstring vehicleModelPath,
    jstring plateModelPath,
    jboolean useGpu
) {
    LOGI("Initializing ALPR system...");

    // Get asset manager
    AAssetManager* mgr = AAssetManager_fromJava(env, assetManager);
    if (!mgr) {
        LOGE("Failed to get AssetManager");
        return JNI_FALSE;
    }

    // Convert paths
    const char* vehiclePath = env->GetStringUTFChars(vehicleModelPath, nullptr);
    const char* platePath = env->GetStringUTFChars(plateModelPath, nullptr);

    try {
        // Initialize vehicle detector (YOLO11n, 640 input)
        g_vehicleDetector = new YoloDetector();
        if (!g_vehicleDetector->load(mgr, vehiclePath, 640, useGpu)) {
            LOGE("Failed to load vehicle model: %s", vehiclePath);
            return JNI_FALSE;
        }
        LOGI("Vehicle detector loaded: %s", vehiclePath);

        // Initialize plate detector (YOLO11s, 960 input)
        g_plateDetector = new YoloDetector();
        if (!g_plateDetector->load(mgr, platePath, 960, useGpu)) {
            LOGE("Failed to load plate model: %s", platePath);
            return JNI_FALSE;
        }
        LOGI("Plate detector loaded: %s", platePath);

        // Initialize ByteTracker
        // Parameters: maxAge, highThresh, lowThresh, matchThresh (IoU cost threshold)
        // matchThresh=0.7 means accept IoU > 0.3 (more lenient matching)
        // maxAge=15 gives tracks time to re-associate after brief occlusions
        g_tracker = new ByteTracker(15, 0.4f, 0.1f, 0.7f);
        LOGI("ByteTracker initialized");

    } catch (const std::exception& e) {
        LOGE("Exception during init: %s", e.what());
        return JNI_FALSE;
    }

    env->ReleaseStringUTFChars(vehicleModelPath, vehiclePath);
    env->ReleaseStringUTFChars(plateModelPath, platePath);

    LOGI("ALPR system initialized successfully");
    return JNI_TRUE;
}

/**
 * Process a camera frame and return detection results
 */
JNIEXPORT jobjectArray JNICALL
Java_com_alpr_tracker_NativeLib_detect(
    JNIEnv* env,
    jobject /* this */,
    jobject bitmap,
    jint width,
    jint height,
    jint rotation,
    jboolean useYoloNms
) {
    if (!g_vehicleDetector || !g_plateDetector || !g_tracker) {
        LOGE("ALPR system not initialized");
        return nullptr;
    }

    // Lock bitmap pixels
    AndroidBitmapInfo bitmapInfo;
    void* pixels = nullptr;

    if (AndroidBitmap_getInfo(env, bitmap, &bitmapInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        LOGE("Failed to get bitmap info");
        return nullptr;
    }

    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        LOGE("Failed to lock bitmap pixels");
        return nullptr;
    }

    // Log bitmap format for debugging
    LOGI("Bitmap: %dx%d format=%d", bitmapInfo.width, bitmapInfo.height, bitmapInfo.format);

    // Convert bitmap to NCNN Mat
    ncnn::Mat rgbMat = ncnn::Mat::from_pixels(
        (const unsigned char*)pixels,
        ncnn::Mat::PIXEL_BGRA2RGB,
        bitmapInfo.width, bitmapInfo.height
    );

    ncnn::Mat inputMat;

    // Only rotate if rotation parameter is non-zero
    if (rotation != 0) {
        // Rotate 90 degrees clockwise for upright phone usage
        // Input: WxH, Output: HxW
        int srcW = rgbMat.w;
        int srcH = rgbMat.h;
        inputMat.create(srcH, srcW, 3);  // Note: swapped dimensions

        for (int c = 0; c < 3; c++) {
            const float* srcChannel = rgbMat.channel(c);
            float* dstChannel = inputMat.channel(c);
            for (int y = 0; y < srcH; y++) {
                for (int x = 0; x < srcW; x++) {
                    // 90 CW: dst(srcH-1-y, x) = src(x, y)
                    // Or equivalently: dst[x][srcH-1-y] = src[y][x]
                    int srcIdx = y * srcW + x;
                    int dstIdx = x * srcH + (srcH - 1 - y);
                    dstChannel[dstIdx] = srcChannel[srcIdx];
                }
            }
        }
        LOGI("After rotation: %dx%d", inputMat.w, inputMat.h);
    } else {
        // No rotation - use image as-is
        inputMat = rgbMat;
        LOGI("No rotation: %dx%d", inputMat.w, inputMat.h);
    }

    (void)width;
    (void)height;

    // Detect ALL objects - no class filtering for debugging
    std::vector<Detection> allDetections;
    // confThreshold=0.35, nmsThreshold=0.35 (aggressive NMS to avoid duplicate boxes)
    g_vehicleDetector->detect(inputMat, allDetections, 0.35f, 0.35f, useYoloNms);

    LOGI("Total detections: %zu", allDetections.size());
    for (const auto& det : allDetections) {
        LOGI("Detection: classId=%d conf=%.3f bbox=(%.1f,%.1f,%.1f,%.1f)",
             det.classId, det.confidence, det.bbox.x, det.bbox.y, det.bbox.width, det.bbox.height);
    }

    // Track ALL detections (no vehicle filtering)
    std::vector<TrackedObject> trackedObjects = g_tracker->update(allDetections);

    // Return all tracked objects without plate detection for now
    std::vector<TrackedObject> results;
    for (auto& obj : trackedObjects) {
        results.push_back(obj);
    }

    AndroidBitmap_unlockPixels(env, bitmap);

    // Convert results to Java array
    jclass resultClass = env->FindClass("com/alpr/tracker/DetectionResult");
    // Constructor signature: (int trackId, int classId, float confidence, float vx, vy, vw, vh, px, py, pw, ph)
    jmethodID constructor = env->GetMethodID(resultClass, "<init>", "(IIFFFFFFFFF)V");

    jobjectArray resultArray = env->NewObjectArray(results.size(), resultClass, nullptr);

    for (size_t i = 0; i < results.size(); i++) {
        const TrackedObject& obj = results[i];
        jobject resultObj = env->NewObject(
            resultClass, constructor,
            obj.trackId,
            obj.classId,
            obj.confidence,
            obj.bbox.x, obj.bbox.y, obj.bbox.width, obj.bbox.height,
            obj.hasPlate ? obj.plateBox.x : -1.0f,
            obj.hasPlate ? obj.plateBox.y : -1.0f,
            obj.hasPlate ? obj.plateBox.width : -1.0f,
            obj.hasPlate ? obj.plateBox.height : -1.0f
        );
        env->SetObjectArrayElement(resultArray, i, resultObj);
        env->DeleteLocalRef(resultObj);
    }

    return resultArray;
}

/**
 * Reset tracker state
 */
JNIEXPORT void JNICALL
Java_com_alpr_tracker_NativeLib_reset(JNIEnv* env, jobject /* this */) {
    if (g_tracker) {
        g_tracker->reset();
        LOGI("Tracker reset");
    }
}

/**
 * Release all resources
 */
JNIEXPORT void JNICALL
Java_com_alpr_tracker_NativeLib_release(JNIEnv* env, jobject /* this */) {
    if (g_vehicleDetector) {
        delete g_vehicleDetector;
        g_vehicleDetector = nullptr;
    }
    if (g_plateDetector) {
        delete g_plateDetector;
        g_plateDetector = nullptr;
    }
    if (g_tracker) {
        delete g_tracker;
        g_tracker = nullptr;
    }
    LOGI("ALPR system released");
}

} // extern "C"
