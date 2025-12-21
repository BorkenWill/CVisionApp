package com.crackdetection.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Log;

import org.tensorflow.lite.Interpreter;
import org.tensorflow.lite.support.common.FileUtil;
import org.tensorflow.lite.support.common.ops.NormalizeOp;
import org.tensorflow.lite.support.image.ImageProcessor;
import org.tensorflow.lite.support.image.TensorImage;
import org.tensorflow.lite.support.image.ops.ResizeOp;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class CrackDetector {
    private static final String TAG = "CrackDetector";
    private static final String MODEL_PATH = "crack_detection_model.tflite";
    private static final int INPUT_SIZE = 640;

    private static final String[] CLASS_NAMES = {
            "crack",
            "horizontal crack",
            "vertical crack",
            "slanted"
    };

    private Interpreter interpreter;
    private ImageProcessor imageProcessor;

    public CrackDetector(Context context) throws IOException {
        ByteBuffer model = FileUtil.loadMappedFile(context, MODEL_PATH);

        Interpreter.Options options = new Interpreter.Options();
        options.setNumThreads(4);

        interpreter = new Interpreter(model, options);

        imageProcessor = new ImageProcessor.Builder()
                .add(new ResizeOp(INPUT_SIZE, INPUT_SIZE, ResizeOp.ResizeMethod.BILINEAR))
                .add(new NormalizeOp(0f, 255f))
                .build();

        Log.d(TAG, "Model loaded successfully");
    }

    public List<Detection> detect(Bitmap bitmap, float confidenceThreshold) {
        List<Detection> detections = new ArrayList<>();

        try {
            TensorImage tensorImage = new TensorImage();
            tensorImage.load(bitmap);
            tensorImage = imageProcessor.process(tensorImage);

            ByteBuffer inputBuffer = tensorImage.getBuffer();

            float[][][] output0 = new float[1][40][8400];
            float[][][][] output1 = new float[1][160][160][32];

            Map<Integer, Object> outputs = new HashMap<>();
            outputs.put(0, output0);
            outputs.put(1, output1);

            Object[] inputs = {inputBuffer};
            interpreter.runForMultipleInputsOutputs(inputs, outputs);

            Log.d(TAG, "Inference completed");

            detections = parseDetections(output0, output1, bitmap.getWidth(),
                    bitmap.getHeight(), confidenceThreshold);

            Log.d(TAG, "Detected " + detections.size() + " cracks");

        } catch (Exception e) {
            Log.e(TAG, "Error during detection", e);
        }

        return detections;
    }

    private List<Detection> parseDetections(float[][][] output0, float[][][][] output1,
                                            int originalWidth, int originalHeight,
                                            float confidenceThreshold) {
        List<Detection> detections = new ArrayList<>();

        int numDetections = output0[0][0].length;
        int numClasses = CLASS_NAMES.length;
        int numMaskCoeffs = 32;

        // Scale from 640x640 to original image size
        float scaleX = originalWidth / (float) INPUT_SIZE;
        float scaleY = originalHeight / (float) INPUT_SIZE;

        for (int i = 0; i < numDetections; i++) {
            // Box coordinates in 640x640 space
            float centerX = output0[0][0][i];
            float centerY = output0[0][1][i];
            float width = output0[0][2][i];
            float height = output0[0][3][i];

            Log.d(TAG, "RAW model output: centerX=" + centerX + " centerY=" + centerY + " width=" + width + " height=" + height);

            // Get class scores
            float maxScore = -1;
            int maxClassIndex = -1;

            for (int c = 0; c < numClasses; c++) {
                float score = output0[0][4 + c][i];
                if (score > maxScore) {
                    maxScore = score;
                    maxClassIndex = c;
                }
            }

            if (maxScore < confidenceThreshold) {
                continue;
            }

            // Get mask coefficients
            float[] maskCoeffs = new float[numMaskCoeffs];
            for (int m = 0; m < numMaskCoeffs; m++) {
                maskCoeffs[m] = output0[0][4 + numClasses + m][i];
            }

            // Scale coordinates to original image size
            float centerXScaled = centerX * originalWidth;
            float centerYScaled = centerY * originalHeight;
            float widthScaled = width * originalWidth;
            float heightScaled = height * originalHeight;

            Log.d(TAG, "Detection: " + CLASS_NAMES[maxClassIndex] +
                    " conf=" + maxScore +
                    " center=(" + centerXScaled + "," + centerYScaled + ")" +
                    " size=(" + widthScaled + "x" + heightScaled + ")");

            // Calculate mask position
            int maskX = Math.max(0, (int) (centerXScaled - widthScaled / 2));
            int maskY = Math.max(0, (int) (centerYScaled - heightScaled / 2));

            // Generate mask with scaled coordinates
            float[][] mask = generateMask(output1[0], maskCoeffs,
                    centerXScaled, centerYScaled, widthScaled, heightScaled,
                    originalWidth, originalHeight);

            Detection detection = new Detection();
            detection.classIndex = maxClassIndex;
            detection.className = CLASS_NAMES[maxClassIndex];
            detection.confidence = maxScore;
            detection.centerX = centerXScaled;  // SCALED coordinates
            detection.centerY = centerYScaled;
            detection.width = widthScaled;
            detection.height = heightScaled;
            detection.mask = mask;
            detection.maskX = maskX;
            detection.maskY = maskY;

            detections.add(detection);
        }

        detections = applyNMS(detections, 0.45f);

        return detections;
    }

    private float[][] generateMask(float[][][] prototypes, float[] coefficients,
                                   float centerX, float centerY, float width, float height,
                                   int originalWidth, int originalHeight) {
        int protoHeight = prototypes.length;
        int protoWidth = prototypes[0].length;

        // Coordinates are already scaled to image size
        int x1 = Math.max(0, (int) (centerX - width / 2));
        int y1 = Math.max(0, (int) (centerY - height / 2));
        int x2 = Math.min(originalWidth - 1, (int) (centerX + width / 2));
        int y2 = Math.min(originalHeight - 1, (int) (centerY + height / 2));

        int boxWidth = x2 - x1;
        int boxHeight = y2 - y1;

        Log.d(TAG, "Mask BBox: [" + x1 + "," + y1 + "," + x2 + "," + y2 + "] = " + boxWidth + "x" + boxHeight);

        if (boxWidth <= 0 || boxHeight <= 0) {
            Log.w(TAG, "Invalid box size!");
            return new float[1][1];
        }

        // Generate prototype mask
        float[][] protoMask = new float[protoHeight][protoWidth];
        for (int y = 0; y < protoHeight; y++) {
            for (int x = 0; x < protoWidth; x++) {
                float value = 0;
                for (int c = 0; c < coefficients.length; c++) {
                    value += prototypes[y][x][c] * coefficients[c];
                }
                protoMask[y][x] = sigmoid(value);
            }
        }

        // Upscale to bounding box size
        float[][] boxMask = new float[boxHeight][boxWidth];

        float scaleToProtoX = (float) protoWidth / INPUT_SIZE;
        float scaleToProtoY = (float) protoHeight / INPUT_SIZE;
        float scaleImgTo640X = (float) INPUT_SIZE / originalWidth;
        float scaleImgTo640Y = (float) INPUT_SIZE / originalHeight;

        for (int y = 0; y < boxHeight; y++) {
            for (int x = 0; x < boxWidth; x++) {
                float imgX = x1 + x;
                float imgY = y1 + y;

                float x640 = imgX * scaleImgTo640X;
                float y640 = imgY * scaleImgTo640Y;

                int px = Math.min((int)(x640 * scaleToProtoX), protoWidth - 1);
                int py = Math.min((int)(y640 * scaleToProtoY), protoHeight - 1);

                boxMask[y][x] = protoMask[py][px];
            }
        }

        return boxMask;
    }

    private List<Detection> applyNMS(List<Detection> detections, float iouThreshold) {
        if (detections.isEmpty()) return detections;

        detections.sort((a, b) -> Float.compare(b.confidence, a.confidence));

        List<Detection> result = new ArrayList<>();
        boolean[] suppressed = new boolean[detections.size()];

        for (int i = 0; i < detections.size(); i++) {
            if (suppressed[i]) continue;

            Detection detA = detections.get(i);
            result.add(detA);

            for (int j = i + 1; j < detections.size(); j++) {
                if (suppressed[j]) continue;

                Detection detB = detections.get(j);
                float iou = calculateIoU(detA, detB);

                if (iou > iouThreshold) {
                    suppressed[j] = true;
                }
            }
        }

        return result;
    }

    private float calculateIoU(Detection a, Detection b) {
        float x1_a = a.centerX - a.width / 2;
        float y1_a = a.centerY - a.height / 2;
        float x2_a = a.centerX + a.width / 2;
        float y2_a = a.centerY + a.height / 2;

        float x1_b = b.centerX - b.width / 2;
        float y1_b = b.centerY - b.height / 2;
        float x2_b = b.centerX + b.width / 2;
        float y2_b = b.centerY + b.height / 2;

        float x1_inter = Math.max(x1_a, x1_b);
        float y1_inter = Math.max(y1_a, y1_b);
        float x2_inter = Math.min(x2_a, x2_b);
        float y2_inter = Math.min(y2_a, y2_b);

        float interArea = Math.max(0, x2_inter - x1_inter) *
                Math.max(0, y2_inter - y1_inter);

        float areaA = (x2_a - x1_a) * (y2_a - y1_a);
        float areaB = (x2_b - x1_b) * (y2_b - y1_b);

        float unionArea = areaA + areaB - interArea;

        return interArea / unionArea;
    }

    private float sigmoid(float x) {
        return (float) (1.0 / (1.0 + Math.exp(-x)));
    }

    public void close() {
        if (interpreter != null) {
            interpreter.close();
            interpreter = null;
        }
    }

    public static class Detection {
        public int classIndex;
        public String className;
        public float confidence;
        public float centerX;  // In pixels (scaled)
        public float centerY;  // In pixels (scaled)
        public float width;    // In pixels (scaled)
        public float height;   // In pixels (scaled)
        public float[][] mask;
        public int maskX;
        public int maskY;
    }
}