/**
 * YOLO Detector using NCNN
 *
 * Supports YOLO11 models exported to NCNN format.
 * Optimized for Snapdragon 865+ with Vulkan GPU acceleration.
 */

#ifndef YOLO_DETECTOR_H
#define YOLO_DETECTOR_H

#include <vector>
#include <string>
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>

#include "net.h"
#include "gpu.h"

// Bounding box structure
struct BBox {
    float x;       // Top-left x
    float y;       // Top-left y
    float width;
    float height;

    BBox() : x(0), y(0), width(0), height(0) {}
    BBox(float x_, float y_, float w_, float h_) : x(x_), y(y_), width(w_), height(h_) {}
};

// Detection result
struct Detection {
    BBox bbox;
    float confidence;
    int classId;

    Detection() : confidence(0), classId(0) {}
};

// Tracked object (vehicle with optional plate)
struct TrackedObject {
    int trackId;
    BBox bbox;
    float confidence;
    int classId;
    int framesSinceUpdate;

    // Plate information
    bool hasPlate;
    BBox plateBox;
    float plateConfidence;

    TrackedObject()
        : trackId(-1), confidence(0), classId(0), framesSinceUpdate(0),
          hasPlate(false), plateConfidence(0) {}
};

class YoloDetector {
public:
    YoloDetector();
    ~YoloDetector();

    /**
     * Load NCNN model from assets
     *
     * @param mgr Android asset manager
     * @param modelName Model name (without extension) - expects .param and .bin files
     * @param inputSize Input image size (640 for vehicle, 960 for plate)
     * @param useGpu Enable Vulkan GPU acceleration
     * @return true if loaded successfully
     */
    bool load(AAssetManager* mgr, const char* modelName, int inputSize, bool useGpu);

    /**
     * Run detection on an image
     *
     * @param image Input image as NCNN Mat (RGB)
     * @param detections Output vector of detections
     * @param confThreshold Confidence threshold
     * @param nmsThreshold NMS IoU threshold
     * @param useYoloNms Use YOLO-style class-aware NMS (true) or global NMS (false)
     */
    void detect(const ncnn::Mat& image, std::vector<Detection>& detections,
                float confThreshold = 0.4f, float nmsThreshold = 0.5f, bool useYoloNms = true);

    /**
     * Get input size
     */
    int getInputSize() const { return m_inputSize; }

private:
    ncnn::Net m_net;
    int m_inputSize;
    bool m_useGpu;
    bool m_loaded;

    // YOLO output processing
    void decodeOutputs(const ncnn::Mat& output, std::vector<Detection>& detections,
                       float confThreshold, float scale, int padW, int padH);

    // Non-maximum suppression
    // useYoloNms=true: class-aware NMS (YOLO style, boxes of different classes don't suppress each other)
    // useYoloNms=false: global NMS (all boxes compete regardless of class)
    void nms(std::vector<Detection>& detections, float nmsThreshold, bool useYoloNms);

    // Calculate IoU for NMS
    float calculateIoU(const BBox& a, const BBox& b);
};

#endif // YOLO_DETECTOR_H
