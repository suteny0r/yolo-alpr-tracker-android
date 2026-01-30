# YOLO ALPR Tracker - Android App

Native Android app for Automatic License Plate Recognition (ALPR) with vehicle tracking, optimized for Samsung Galaxy Note20 Ultra 5G (Snapdragon 865+ / Adreno 650).

## Architecture

```
┌─────────────────────────────────────────────────────────────┐
│                      Android App (Kotlin)                    │
│  ┌──────────────┐  ┌──────────────┐  ┌──────────────┐       │
│  │   CameraX    │  │  OverlayView │  │   MainActivity│       │
│  │  (Preview)   │  │  (Drawing)   │  │   (Control)   │       │
│  └──────────────┘  └──────────────┘  └──────────────┘       │
│                           │                                  │
│                    JNI Interface                             │
│                           │                                  │
├───────────────────────────┼─────────────────────────────────┤
│                      Native C++ Layer                        │
│  ┌──────────────┐  ┌──────────────┐  ┌──────────────┐       │
│  │ YoloDetector │  │  ByteTracker │  │ KalmanFilter │       │
│  │   (NCNN)     │  │  (Tracking)  │  │  (Motion)    │       │
│  └──────────────┘  └──────────────┘  └──────────────┘       │
│                           │                                  │
│                    NCNN + Vulkan                             │
│                    (GPU Acceleration)                        │
└─────────────────────────────────────────────────────────────┘
```

## Requirements

- Android Studio Arctic Fox or newer
- Android SDK 34
- NDK r25 or newer
- CMake 3.22.1
- Device: Android 8.0+ (API 26) with camera

## Setup

### 1. Download NCNN

Download the pre-built NCNN library with Vulkan support:

```bash
# Download from: https://github.com/Tencent/ncnn/releases
# Get: ncnn-YYYYMMDD-android-vulkan.zip

# Extract to:
app/src/main/cpp/ncnn-android-vulkan/
├── arm64-v8a/
│   ├── include/
│   └── lib/
│       └── libncnn.a
└── armeabi-v7a/
    ├── include/
    └── lib/
        └── libncnn.a
```

### 2. Export Models from Python

Use the Python project to export YOLO models to NCNN format:

```bash
cd ../yolo-alpr-tracker  # Python project

# Export vehicle detector (YOLO11n)
python scripts/export_models.py --format ncnn --vehicle-imgsz 640 --int8

# Export plate detector (YOLO11s)
python scripts/export_models.py --format ncnn --plate-imgsz 960 --int8
```

### 3. Copy Models to Assets

```bash
# Copy exported models to Android assets
cp models/exported/yolo11n_ncnn_model/* app/src/main/assets/yolo11n.param
cp models/exported/yolo11n_ncnn_model/* app/src/main/assets/yolo11n.bin

cp models/exported/yolo11s_ncnn_model/* app/src/main/assets/yolo11s.param
cp models/exported/yolo11s_ncnn_model/* app/src/main/assets/yolo11s.bin
```

### 4. Build and Run

```bash
# Open in Android Studio
# Or build from command line:
./gradlew assembleDebug

# Install on device
adb install app/build/outputs/apk/debug/app-debug.apk
```

## Project Structure

```
yolo-alpr-tracker-android/
├── app/
│   ├── src/main/
│   │   ├── java/com/alpr/tracker/
│   │   │   ├── MainActivity.kt      # Main activity
│   │   │   ├── NativeLib.kt         # JNI interface
│   │   │   ├── DetectionResult.kt   # Detection data class
│   │   │   └── OverlayView.kt       # Detection overlay
│   │   ├── cpp/
│   │   │   ├── CMakeLists.txt       # Native build config
│   │   │   ├── alpr_jni.cpp         # JNI bridge
│   │   │   ├── yolo_detector.*      # YOLO with NCNN
│   │   │   ├── byte_tracker.*       # ByteTrack impl
│   │   │   └── kalman_filter.*      # Kalman filter
│   │   ├── res/
│   │   │   └── layout/
│   │   │       └── activity_main.xml
│   │   ├── assets/                  # Model files go here
│   │   │   ├── yolo11n.param
│   │   │   ├── yolo11n.bin
│   │   │   ├── yolo11s.param
│   │   │   └── yolo11s.bin
│   │   └── jniLibs/                 # Pre-built libs (if needed)
│   └── build.gradle.kts
├── build.gradle.kts
├── settings.gradle.kts
└── README.md
```

## Performance Optimization

### For Snapdragon 865+ / Adreno 650:

1. **Vulkan GPU Acceleration**: Enabled by default (`USE_GPU = true`)
2. **INT8 Quantization**: Use INT8 models for 2-3x speedup
3. **Input Resolution**:
   - Vehicle: 640x640 (fast, sufficient for large objects)
   - Plate: 960x960 (higher res for small plates at 60ft)

### Expected Performance:

| Component | Resolution | Time (GPU) | Time (CPU) |
|-----------|------------|------------|------------|
| Vehicle (YOLO11n) | 640 | ~15ms | ~45ms |
| Plate (YOLO11s) | 960 | ~25ms | ~80ms |
| ByteTrack | - | ~2ms | ~2ms |
| **Total** | - | **~42ms (24 FPS)** | **~127ms (8 FPS)** |

## Troubleshooting

### "Failed to load models"
- Ensure `.param` and `.bin` files are in `assets/` folder
- Check model names match in `MainActivity.kt`

### Low FPS
- Enable Vulkan: `USE_GPU = true` in MainActivity.kt
- Use INT8 quantized models
- Reduce input resolution

### Detection not working
- Check camera permission is granted
- Verify models were exported correctly
- Test with lower confidence threshold

### Build errors with NCNN
- Ensure NCNN is extracted to correct path
- Check NDK version compatibility
- Verify CMake can find NCNN headers

## License

MIT License

## Credits

- [NCNN](https://github.com/Tencent/ncnn) - High-performance neural network inference
- [Ultralytics YOLO11](https://docs.ultralytics.com/models/yolo11/) - Object detection models
- [ByteTrack](https://github.com/ifzhang/ByteTrack) - Multi-object tracking
