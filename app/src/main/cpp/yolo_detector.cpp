/**
 * YOLO Detector Implementation using NCNN
 */

#include "yolo_detector.h"
#include <android/log.h>
#include <algorithm>
#include <cmath>

#define LOG_TAG "YoloDetector"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

YoloDetector::YoloDetector()
    : m_inputSize(640), m_useGpu(false), m_loaded(false) {
}

YoloDetector::~YoloDetector() {
    m_net.clear();
}

bool YoloDetector::load(AAssetManager* mgr, const char* modelName, int inputSize, bool useGpu) {
    m_inputSize = inputSize;
    m_useGpu = useGpu;

    // Configure NCNN options
    m_net.opt.use_vulkan_compute = useGpu && ncnn::get_gpu_count() > 0;
    m_net.opt.use_fp16_packed = true;
    m_net.opt.use_fp16_storage = true;
    m_net.opt.use_fp16_arithmetic = true;
    m_net.opt.use_packing_layout = true;
    m_net.opt.num_threads = 4;  // Snapdragon 865+ has 8 cores

    if (m_net.opt.use_vulkan_compute) {
        LOGI("Using Vulkan GPU acceleration (Adreno 650)");
    } else {
        LOGI("Using CPU inference");
    }

    // Build file paths
    std::string paramPath = std::string(modelName) + ".param";
    std::string binPath = std::string(modelName) + ".bin";

    // Load model from assets
    int ret = m_net.load_param(mgr, paramPath.c_str());
    if (ret != 0) {
        LOGE("Failed to load param file: %s (error %d)", paramPath.c_str(), ret);
        return false;
    }

    ret = m_net.load_model(mgr, binPath.c_str());
    if (ret != 0) {
        LOGE("Failed to load bin file: %s (error %d)", binPath.c_str(), ret);
        return false;
    }

    m_loaded = true;
    LOGI("Model loaded: %s (input size: %d)", modelName, m_inputSize);
    return true;
}

void YoloDetector::detect(const ncnn::Mat& image, std::vector<Detection>& detections,
                          float confThreshold, float nmsThreshold, bool useYoloNms) {
    if (!m_loaded) {
        LOGE("Model not loaded");
        return;
    }

    detections.clear();

    int imgW = image.w;
    int imgH = image.h;

    // Calculate scaling to maintain aspect ratio
    float scale = std::min((float)m_inputSize / imgW, (float)m_inputSize / imgH);
    int newW = static_cast<int>(imgW * scale);
    int newH = static_cast<int>(imgH * scale);

    // Calculate padding
    int padW = (m_inputSize - newW) / 2;
    int padH = (m_inputSize - newH) / 2;

    // Resize image
    ncnn::Mat resized;
    ncnn::resize_bilinear(image, resized, newW, newH);

    // Pad to target size
    ncnn::Mat padded;
    ncnn::copy_make_border(resized, padded, padH, m_inputSize - newH - padH,
                           padW, m_inputSize - newW - padW,
                           ncnn::BORDER_CONSTANT, 114.f);

    // Normalize: YOLO11 expects [0, 1] normalized input
    // Divide by 255 to normalize from [0, 255] to [0, 1]
    const float norm_vals[3] = {1/255.f, 1/255.f, 1/255.f};
    padded.substract_mean_normalize(nullptr, norm_vals);

    // Create extractor (inherits Vulkan setting from Net)
    ncnn::Extractor ex = m_net.create_extractor();

    // Set input - use in0 (matches our exported model)
    int ret = ex.input("in0", padded);
    if (ret != 0) {
        LOGE("Failed to set input 'in0', error: %d", ret);
        return;
    }

    // Get output - use out0 (matches our exported model)
    ncnn::Mat output;
    ret = ex.extract("out0", output);
    if (ret != 0) {
        LOGE("Failed to extract output 'out0', error: %d", ret);
        return;
    }

    LOGI("Output shape: c=%d h=%d w=%d (dims=%d)", output.c, output.h, output.w, output.dims);

    // Debug: print some raw values to understand the actual memory layout
    // NCNN can store [84, 8400] as either:
    //   - c=1, h=84, w=8400 (use row() access)
    //   - c=84, h=1, w=8400 (use channel() access)
    if (output.c > 1 && output.h == 1) {
        // Stored as channels: c=84 channels, each with w=8400 elements
        LOGI("Data stored as channels: %d channels of %d elements", output.c, output.w);
        float maxConf = 0;
        int maxIdx = -1;
        for (int i = 0; i < std::min(100, output.w); i++) {
            for (int ch = 4; ch < output.c; ch++) {  // class scores start at channel 4
                float val = output.channel(ch)[i];
                if (val > maxConf) {
                    maxConf = val;
                    maxIdx = i;
                }
            }
        }
        LOGI("Debug (channel access): max conf in first 100 boxes = %.4f at idx %d", maxConf, maxIdx);

        // Print sample values from first box
        if (output.w > 0) {
            LOGI("Box 0: cx=%.1f cy=%.1f w=%.1f h=%.1f",
                 output.channel(0)[0], output.channel(1)[0],
                 output.channel(2)[0], output.channel(3)[0]);
        }
    } else {
        // Stored as rows: h=84 rows, w=8400 columns
        LOGI("Data stored as rows: %d rows of %d elements", output.h, output.w);
        float maxConf = 0;
        for (int i = 0; i < std::min(100, output.w); i++) {
            for (int r = 4; r < output.h; r++) {
                float val = output.row(r)[i];
                if (val > maxConf) maxConf = val;
            }
        }
        LOGI("Debug (row access): max conf in first 100 boxes = %.4f", maxConf);
    }

    // Decode detections
    decodeOutputs(output, detections, confThreshold, scale, padW, padH);

    // Apply NMS
    nms(detections, nmsThreshold, useYoloNms);
    LOGI("After NMS (%s): %zu detections", useYoloNms ? "class-aware" : "global", detections.size());
}

void YoloDetector::decodeOutputs(const ncnn::Mat& output, std::vector<Detection>& detections,
                                  float confThreshold, float scale, int padW, int padH) {
    // YOLO11/YOLOv8 output format: [4 + num_classes, num_boxes]
    // NCNN can store this as:
    //   - c=84, h=1, w=8400 (channel storage - need channel() access)
    //   - c=1, h=84, w=8400 (row storage - need row() access)

    int numBoxes, numOutputsPerBox;
    bool useChannelAccess = false;

    // Determine storage format and dimensions
    if (output.c > 1 && output.h == 1) {
        // Channel storage: c channels, each with w elements
        numOutputsPerBox = output.c;
        numBoxes = output.w;
        useChannelAccess = true;
        LOGI("Decoding (channel access): boxes=%d, features=%d", numBoxes, numOutputsPerBox);
    } else if (output.w > output.h) {
        // Row storage, transposed: h rows (features), w columns (boxes)
        numBoxes = output.w;
        numOutputsPerBox = output.h;
        useChannelAccess = false;
        LOGI("Decoding (row access, transposed): boxes=%d, features=%d", numBoxes, numOutputsPerBox);
    } else {
        // Row storage, standard: h rows (boxes), w columns (features)
        numBoxes = output.h;
        numOutputsPerBox = output.w;
        useChannelAccess = false;
        LOGI("Decoding (row access, standard): boxes=%d, features=%d", numBoxes, numOutputsPerBox);
    }

    // YOLO11 format: [cx, cy, w, h, class0_score, class1_score, ...]
    // No separate objectness - class scores are direct confidence
    int numClasses = numOutputsPerBox - 4;
    if (numClasses < 1) {
        LOGE("Invalid output format: need at least 5 values per box (got %d)", numOutputsPerBox);
        return;
    }
    LOGI("Number of classes: %d", numClasses);

    for (int i = 0; i < numBoxes; i++) {
        float cx, cy, bw, bh;
        float maxClassScore = 0;
        int maxClassId = 0;

        if (useChannelAccess) {
            // Channel access: output.channel(feature)[box_index]
            cx = output.channel(0)[i];
            cy = output.channel(1)[i];
            bw = output.channel(2)[i];
            bh = output.channel(3)[i];

            // Find max class score
            for (int c = 0; c < numClasses; c++) {
                float score = output.channel(4 + c)[i];
                if (score > maxClassScore) {
                    maxClassScore = score;
                    maxClassId = c;
                }
            }
        } else if (output.w > output.h) {
            // Row access, transposed: output.row(feature)[box_index]
            cx = output.row(0)[i];
            cy = output.row(1)[i];
            bw = output.row(2)[i];
            bh = output.row(3)[i];

            // Find max class score
            for (int c = 0; c < numClasses; c++) {
                float score = output.row(4 + c)[i];
                if (score > maxClassScore) {
                    maxClassScore = score;
                    maxClassId = c;
                }
            }
        } else {
            // Row access, standard: output.row(box_index)[feature]
            const float* rowData = output.row(i);
            cx = rowData[0];
            cy = rowData[1];
            bw = rowData[2];
            bh = rowData[3];

            // Find max class score
            for (int c = 0; c < numClasses; c++) {
                if (rowData[4 + c] > maxClassScore) {
                    maxClassScore = rowData[4 + c];
                    maxClassId = c;
                }
            }
        }

        // In YOLO11, class score IS the confidence (no separate objectness)
        float confidence = maxClassScore;

        if (confidence < confThreshold) {
            continue;
        }

        // Convert to corner format and remove padding/scaling
        float x1 = (cx - bw / 2.0f - padW) / scale;
        float y1 = (cy - bh / 2.0f - padH) / scale;
        float x2 = (cx + bw / 2.0f - padW) / scale;
        float y2 = (cy + bh / 2.0f - padH) / scale;

        // Clamp to image bounds
        x1 = std::max(0.0f, x1);
        y1 = std::max(0.0f, y1);
        x2 = std::max(0.0f, x2);
        y2 = std::max(0.0f, y2);

        // Skip invalid boxes
        if (x2 <= x1 || y2 <= y1) continue;

        Detection det;
        det.bbox.x = x1;
        det.bbox.y = y1;
        det.bbox.width = x2 - x1;
        det.bbox.height = y2 - y1;
        det.confidence = confidence;
        det.classId = maxClassId;

        detections.push_back(det);
    }

    LOGI("Decoded %zu detections above threshold %.2f", detections.size(), confThreshold);
}

void YoloDetector::nms(std::vector<Detection>& detections, float nmsThreshold, bool useYoloNms) {
    if (detections.empty()) return;

    // Sort by confidence (descending)
    std::sort(detections.begin(), detections.end(),
              [](const Detection& a, const Detection& b) {
                  return a.confidence > b.confidence;
              });

    std::vector<bool> suppressed(detections.size(), false);
    std::vector<Detection> result;

    for (size_t i = 0; i < detections.size(); i++) {
        if (suppressed[i]) continue;

        result.push_back(detections[i]);

        for (size_t j = i + 1; j < detections.size(); j++) {
            if (suppressed[j]) continue;

            // YOLO NMS: only suppress boxes of the same class
            // Global NMS: suppress any overlapping box regardless of class
            if (useYoloNms && detections[i].classId != detections[j].classId) {
                continue;  // Different classes don't suppress each other
            }

            float iou = calculateIoU(detections[i].bbox, detections[j].bbox);
            if (iou > nmsThreshold) {
                suppressed[j] = true;
            }
        }
    }

    detections = result;
}

float YoloDetector::calculateIoU(const BBox& a, const BBox& b) {
    float x1 = std::max(a.x, b.x);
    float y1 = std::max(a.y, b.y);
    float x2 = std::min(a.x + a.width, b.x + b.width);
    float y2 = std::min(a.y + a.height, b.y + b.height);

    float intersection = std::max(0.0f, x2 - x1) * std::max(0.0f, y2 - y1);
    float areaA = a.width * a.height;
    float areaB = b.width * b.height;
    float unionArea = areaA + areaB - intersection;

    return unionArea > 0 ? intersection / unionArea : 0;
}
