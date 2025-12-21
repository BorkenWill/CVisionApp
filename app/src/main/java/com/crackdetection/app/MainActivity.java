package com.crackdetection.app;

import android.Manifest;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;
import android.view.View;
import android.widget.SeekBar;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.crackdetection.app.databinding.ActivityMainBinding;
import com.google.common.util.concurrent.ListenableFuture;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;

public class MainActivity extends AppCompatActivity {
    private static final String TAG = "CrackDetectionApp";
    private static final int REQUEST_CODE_PERMISSIONS = 10;

    private static final String[] REQUIRED_PERMISSIONS;

    static {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            REQUIRED_PERMISSIONS = new String[]{
                    Manifest.permission.CAMERA,
                    Manifest.permission.READ_MEDIA_IMAGES
            };
        } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            REQUIRED_PERMISSIONS = new String[]{
                    Manifest.permission.CAMERA
            };
        } else {
            REQUIRED_PERMISSIONS = new String[]{
                    Manifest.permission.CAMERA,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    Manifest.permission.READ_EXTERNAL_STORAGE
            };
        }
    }

    private ActivityMainBinding binding;
    private ImageCapture imageCapture;
    private CrackDetector crackDetector;
    private float confidenceThreshold = 0.25f;
    private float distanceCm = 50f; // Default 50cm distance
    private Bitmap currentResultBitmap;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        try {
            crackDetector = new CrackDetector(this);
            Log.d(TAG, "Crack detector initialized");
        } catch (IOException e) {
            Log.e(TAG, "Error initializing crack detector", e);
            Toast.makeText(this, "Error loading model", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        setupUI();

        if (allPermissionsGranted()) {
            startCamera();
        } else {
            ActivityCompat.requestPermissions(this, REQUIRED_PERMISSIONS, REQUEST_CODE_PERMISSIONS);
        }
    }

    private void setupUI() {
        // Confidence threshold slider
        binding.confidenceSeekBar.setMax(100);
        binding.confidenceSeekBar.setProgress((int) (confidenceThreshold * 100));
        binding.confidenceValue.setText(String.format(Locale.US, "%.2f", confidenceThreshold));

        binding.confidenceSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                confidenceThreshold = progress / 100.0f;
                binding.confidenceValue.setText(String.format(Locale.US, "%.2f", confidenceThreshold));
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        // Distance calibration slider
        binding.distanceSeekBar.setMax(200);
        binding.distanceSeekBar.setProgress((int) distanceCm);
        binding.distanceValue.setText(String.format(Locale.US, "%.0f cm", distanceCm));

        binding.distanceSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                distanceCm = Math.max(30, progress); // Minimum 30cm
                binding.distanceValue.setText(String.format(Locale.US, "%.0f cm", distanceCm));
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        // Button listeners
        binding.captureButton.setOnClickListener(v -> captureImage());
        binding.saveButton.setOnClickListener(v -> saveResultImage());
        binding.saveButton.setVisibility(View.GONE);
        binding.backToCameraButton.setOnClickListener(v -> backToCamera());
        binding.backToCameraButton.setVisibility(View.GONE);
    }

    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> cameraProviderFuture =
                ProcessCameraProvider.getInstance(this);

        cameraProviderFuture.addListener(() -> {
            try {
                ProcessCameraProvider cameraProvider = cameraProviderFuture.get();

                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(binding.previewView.getSurfaceProvider());

                imageCapture = new ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                        .build();

                CameraSelector cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA;

                cameraProvider.unbindAll();

                cameraProvider.bindToLifecycle(
                        this, cameraSelector, preview, imageCapture);

            } catch (ExecutionException | InterruptedException e) {
                Log.e(TAG, "Error starting camera", e);
                Toast.makeText(this, "Error starting camera", Toast.LENGTH_SHORT).show();
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void captureImage() {
        if (imageCapture == null) {
            Toast.makeText(this, "Camera not ready", Toast.LENGTH_SHORT).show();
            return;
        }

        binding.captureButton.setEnabled(false);
        binding.progressBar.setVisibility(View.VISIBLE);

        File photoFile = new File(getCacheDir(), "temp_capture.jpg");

        ImageCapture.OutputFileOptions outputOptions = new ImageCapture.OutputFileOptions
                .Builder(photoFile)
                .build();

        imageCapture.takePicture(
                outputOptions,
                ContextCompat.getMainExecutor(this),
                new ImageCapture.OnImageSavedCallback() {
                    @Override
                    public void onImageSaved(@NonNull ImageCapture.OutputFileResults output) {
                        processImage(photoFile);
                    }

                    @Override
                    public void onError(@NonNull ImageCaptureException exception) {
                        Log.e(TAG, "Photo capture failed: " + exception.getMessage(), exception);
                        Toast.makeText(MainActivity.this,
                                "Failed to capture image", Toast.LENGTH_SHORT).show();
                        binding.captureButton.setEnabled(true);
                        binding.progressBar.setVisibility(View.GONE);
                    }
                }
        );
    }

    private void processImage(File imageFile) {
        new Thread(() -> {
            try {
                Bitmap bitmap = BitmapFactory.decodeFile(imageFile.getAbsolutePath());

                Log.d(TAG, "Processing image: " + bitmap.getWidth() + "x" + bitmap.getHeight());

                List<CrackDetector.Detection> detections =
                        crackDetector.detect(bitmap, confidenceThreshold);

                Bitmap resultBitmap = drawSegmentationMasks(bitmap, detections);

                runOnUiThread(() -> {
                    displayResult(resultBitmap, detections);
                    binding.progressBar.setVisibility(View.GONE);
                });

            } catch (Exception e) {
                Log.e(TAG, "Error processing image", e);
                runOnUiThread(() -> {
                    Toast.makeText(MainActivity.this,
                            "Error processing image: " + e.getMessage(), Toast.LENGTH_LONG).show();
                    binding.captureButton.setEnabled(true);
                    binding.progressBar.setVisibility(View.GONE);
                });
            }
        }).start();
    }

    private Bitmap drawSegmentationMasks(Bitmap original, List<CrackDetector.Detection> detections) {
        Bitmap result = original.copy(Bitmap.Config.ARGB_8888, true);
        Canvas canvas = new Canvas(result);

        Paint boxPaint = new Paint();
        boxPaint.setStyle(Paint.Style.STROKE);
        boxPaint.setStrokeWidth(8);

        Paint textPaint = new Paint();
        textPaint.setColor(Color.WHITE);
        textPaint.setTextSize(50);
        textPaint.setAntiAlias(true);
        textPaint.setShadowLayer(4, 2, 2, Color.BLACK);

        Paint textBgPaint = new Paint();
        textBgPaint.setColor(Color.BLACK);
        textBgPaint.setAlpha(200);

        // Samsung Galaxy S22 Ultra camera parameters
        float sensorWidthMm = 9.8f;  // Sensor width in mm
        float focalLengthMm = 6.4f;  // Actual focal length in mm
        float imageWidthPx = original.getWidth();

        // Calculate field of view at given distance
        float fieldOfViewMm = (distanceCm * 10 * sensorWidthMm) / focalLengthMm;
        float mmPerPixel = fieldOfViewMm / imageWidthPx;

        for (CrackDetector.Detection detection : detections) {
            int color = getColorForClass(detection.classIndex);
            boxPaint.setColor(color);

            // Calculate crack width in mm
            float crackWidthMm = detection.width * mmPerPixel;

            // Draw bounding box
            float left = detection.centerX - detection.width / 2;
            float top = detection.centerY - detection.height / 2;
            float right = detection.centerX + detection.width / 2;
            float bottom = detection.centerY + detection.height / 2;

            canvas.drawRect(left, top, right, bottom, boxPaint);

            Log.d(TAG, "Drawing: " + detection.className + " width=" + crackWidthMm + "mm at [" +
                    left + "," + top + "," + right + "," + bottom + "]");

            // Draw mask
            if (detection.mask != null && detection.mask.length > 0 && detection.mask[0].length > 0) {
                Bitmap maskBitmap = createMaskBitmap(detection.mask, color);
                canvas.drawBitmap(maskBitmap, detection.maskX, detection.maskY, null);
            }

            // Draw label with width measurement
            String label = String.format(Locale.US, "%s (%.0f%%)\nWidth: %.1f mm (%.1f cm)",
                    detection.className,
                    detection.confidence * 100,
                    crackWidthMm,
                    crackWidthMm / 10);

            float labelX = detection.centerX - detection.width / 2;
            float labelY = detection.centerY - detection.height / 2 - 10;

            // Keep label on screen
            labelX = Math.max(10, Math.min(labelX, result.getWidth() - 400));
            labelY = Math.max(100, labelY);

            // Draw multi-line text
            String[] lines = label.split("\n");
            float lineHeight = 60;

            for (int i = 0; i < lines.length; i++) {
                float textWidth = textPaint.measureText(lines[i]);
                float currentY = labelY + (i * lineHeight);

                // Draw background
                canvas.drawRect(labelX - 10, currentY - 50, labelX + textWidth + 10,
                        currentY + 5, textBgPaint);

                // Draw text
                canvas.drawText(lines[i], labelX, currentY, textPaint);
            }
        }

        return result;
    }

    private Bitmap createMaskBitmap(float[][] mask, int color) {
        int maskHeight = mask.length;
        int maskWidth = mask[0].length;

        Bitmap maskBitmap = Bitmap.createBitmap(maskWidth, maskHeight, Bitmap.Config.ARGB_8888);

        int alpha = 200;
        int red = Color.red(color);
        int green = Color.green(color);
        int blue = Color.blue(color);

        for (int y = 0; y < maskHeight; y++) {
            for (int x = 0; x < maskWidth; x++) {
                float maskValue = mask[y][x];
                if (maskValue > 0.3f) {
                    int pixelAlpha = (int) (alpha * maskValue);
                    maskBitmap.setPixel(x, y, Color.argb(pixelAlpha, red, green, blue));
                }
            }
        }

        return maskBitmap;
    }

    private int getColorForClass(int classIndex) {
        switch (classIndex) {
            case 0: return Color.argb(255, 255, 0, 0);    // Red - crack
            case 1: return Color.argb(255, 0, 0, 255);    // Blue - horizontal
            case 2: return Color.argb(255, 0, 255, 0);    // Green - vertical
            case 3: return Color.argb(255, 255, 255, 0);  // Yellow - slanted
            default: return Color.argb(255, 255, 0, 255); // Magenta
        }
    }

    private void displayResult(Bitmap resultBitmap, List<CrackDetector.Detection> detections) {
        currentResultBitmap = resultBitmap;

        // Hide camera view and controls
        binding.previewView.setVisibility(View.GONE);
        binding.captureButton.setVisibility(View.GONE);
        binding.confidenceLayout.setVisibility(View.GONE);
        binding.calibrationLayout.setVisibility(View.GONE);

        // Show result
        binding.resultImageView.setImageBitmap(resultBitmap);
        binding.resultImageView.setVisibility(View.VISIBLE);
        binding.saveButton.setVisibility(View.VISIBLE);
        binding.backToCameraButton.setVisibility(View.VISIBLE);

        // Show detection summary
        if (detections.isEmpty()) {
            binding.detectionSummary.setText("No cracks detected");
        } else {
            StringBuilder summary = new StringBuilder("Detected " + detections.size() + " crack(s): ");
            for (int i = 0; i < detections.size(); i++) {
                CrackDetector.Detection detection = detections.get(i);
                summary.append(detection.className);
                if (i < detections.size() - 1) {
                    summary.append(", ");
                }
            }
            binding.detectionSummary.setText(summary.toString());
        }
        binding.detectionSummary.setVisibility(View.VISIBLE);
    }

    private void backToCamera() {
        currentResultBitmap = null;

        // Show camera view and controls
        binding.previewView.setVisibility(View.VISIBLE);
        binding.captureButton.setVisibility(View.VISIBLE);
        binding.captureButton.setEnabled(true);
        binding.confidenceLayout.setVisibility(View.VISIBLE);
        binding.calibrationLayout.setVisibility(View.VISIBLE);

        // Hide result view
        binding.resultImageView.setVisibility(View.GONE);
        binding.saveButton.setVisibility(View.GONE);
        binding.backToCameraButton.setVisibility(View.GONE);
        binding.detectionSummary.setVisibility(View.GONE);
    }

    private void saveResultImage() {
        if (currentResultBitmap == null) {
            Toast.makeText(this, "No image to save", Toast.LENGTH_SHORT).show();
            return;
        }

        String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .format(new Date());
        String filename = "crack_detection_" + timestamp + ".jpg";

        OutputStream fos;
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, filename);
                values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                values.put(MediaStore.Images.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/CrackDetection");

                Uri imageUri = getContentResolver().insert(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);

                if (imageUri != null) {
                    fos = getContentResolver().openOutputStream(imageUri);
                    currentResultBitmap.compress(Bitmap.CompressFormat.JPEG, 95, fos);
                    if (fos != null) {
                        fos.close();
                    }
                    Toast.makeText(this, "Image saved to gallery", Toast.LENGTH_SHORT).show();
                }
            } else {
                File imagesDir = Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_PICTURES);
                File crackDetectionDir = new File(imagesDir, "CrackDetection");
                if (!crackDetectionDir.exists()) {
                    crackDetectionDir.mkdirs();
                }

                File image = new File(crackDetectionDir, filename);
                fos = new FileOutputStream(image);
                currentResultBitmap.compress(Bitmap.CompressFormat.JPEG, 95, fos);
                fos.close();

                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DATA, image.getAbsolutePath());
                getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);

                Toast.makeText(this, "Image saved to gallery", Toast.LENGTH_SHORT).show();
            }
        } catch (IOException e) {
            Log.e(TAG, "Error saving image", e);
            Toast.makeText(this, "Failed to save image", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean allPermissionsGranted() {
        for (String permission : REQUIRED_PERMISSIONS) {
            if (ContextCompat.checkSelfPermission(this, permission)
                    != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_CODE_PERMISSIONS) {
            if (allPermissionsGranted()) {
                startCamera();
            } else {
                Toast.makeText(this,
                        "Permissions not granted",
                        Toast.LENGTH_LONG).show();
                finish();
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (crackDetector != null) {
            crackDetector.close();
        }
    }
}
