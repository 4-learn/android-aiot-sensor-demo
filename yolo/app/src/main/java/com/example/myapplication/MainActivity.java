package com.example.myapplication;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ExperimentalGetImage;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import android.Manifest;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;
import android.widget.Toast;

import com.google.common.util.concurrent.ListenableFuture;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends AppCompatActivity {

    private PreviewView previewView;
    private OverlayView overlay;
    private TextView txtStatus;

    private YoloTFLite yolo;
    private volatile boolean modelReady = false;

    private YuvToRgbConverter yuvConverter;
    private Bitmap rgbBuffer; // 供重用，避免每幀分配

    private ExecutorService cameraExecutor;
    private final AtomicBoolean isRunning = new AtomicBoolean(false); // 節流：同時只跑一個推論

    private final ActivityResultLauncher<String> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) startCamera();
                else Toast.makeText(this, "需要相機權限", Toast.LENGTH_SHORT).show();
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        previewView = findViewById(R.id.previewView);
        overlay     = findViewById(R.id.overlay);
        txtStatus   = findViewById(R.id.txtStatus);

        // 模型初始化（背景）
        new Thread(() -> {
            try {
                yolo = new YoloTFLite(
                        this,
                        "yolo/model.tflite",
                        "yolo/labels.txt",
                        640, 0.25f, 0.45f,
                        Runtime.getRuntime().availableProcessors(),
                        false
                );
                modelReady = true;
                runOnUiThread(() -> txtStatus.setText("YOLO ready"));
            } catch (Exception e) {
                Log.e("YOLO", "模型載入失敗", e);
                runOnUiThread(() -> Toast.makeText(this, "模型載入失敗", Toast.LENGTH_LONG).show());
            }
        }).start();

        yuvConverter = new YuvToRgbConverter(this);
        cameraExecutor = Executors.newSingleThreadExecutor();

        // 申請權限並啟動相機
        permissionLauncher.launch(Manifest.permission.CAMERA);
    }

    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> cameraProviderFuture =
                ProcessCameraProvider.getInstance(this);

        cameraProviderFuture.addListener(() -> {
            try {
                ProcessCameraProvider cameraProvider = cameraProviderFuture.get();

                // Preview
                androidx.camera.core.Preview preview = new androidx.camera.core.Preview.Builder()
                        .build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());

                // ImageAnalysis：只保留最新影格，避免塞車
                ImageAnalysis analysis = new ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                        .build();

                analysis.setAnalyzer(cameraExecutor, this::analyzeFrame);

                CameraSelector selector = new CameraSelector.Builder()
                        .requireLensFacing(CameraSelector.LENS_FACING_BACK)
                        .build();

                cameraProvider.unbindAll();
                cameraProvider.bindToLifecycle(this, selector, preview, analysis);

            } catch (Exception e) {
                Log.e("CAM", "startCamera error", e);
                Toast.makeText(this, "啟動相機失敗", Toast.LENGTH_SHORT).show();
            }
        }, ContextCompat.getMainExecutor(this));
    }

    @OptIn(markerClass = ExperimentalGetImage.class)
    private void analyzeFrame(ImageProxy imageProxy) {
        try {
            if (!modelReady || yolo == null) {
                imageProxy.close();
                return;
            }
            if (isRunning.getAndSet(true)) {
                // 正在推論 → 丟掉這幀（因為已設 KEEP_ONLY_LATEST，不會累積）
                imageProxy.close();
                return;
            }

            // 取得 YUV 影像並轉 RGB Bitmap
            if (imageProxy.getImage() == null) {
                isRunning.set(false);
                imageProxy.close();
                return;
            }

            int w = imageProxy.getWidth();
            int h = imageProxy.getHeight();
            if (rgbBuffer == null || rgbBuffer.getWidth() != w || rgbBuffer.getHeight() != h) {
                rgbBuffer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                overlay.setSourceSize(w, h);
            }

            yuvConverter.yuvToRgb(imageProxy.getImage(), rgbBuffer);

            // 處理方向：CameraX 會給 rotationDegrees，為簡單起見這裡先忽略旋轉，
            // 如需嚴格對齊，可把 rgbBuffer 依 rotationDegrees 旋轉，並同步更新 overlay 的 sourceSize。
            // int rotation = imageProxy.getImageInfo().getRotationDegrees();

            long t0 = System.nanoTime();
            List<Detection> dets = yolo.detect(rgbBuffer); // 你的 YoloTFLite 內部已做 letterbox 與還原座標
            long t1 = System.nanoTime();

            runOnUiThread(() -> {
                overlay.setDetections(dets);
                double ms = (t1 - t0) / 1e6;
                txtStatus.setText(String.format("YOLO: %.1f ms (%.1f fps) | dets=%d",
                        ms, (ms > 0 ? 1000.0 / ms : 0), dets.size()));
            });

        } catch (Throwable t) {
            Log.e("CAM", "analyze error", t);
        } finally {
            isRunning.set(false);
            imageProxy.close();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { if (yolo != null) yolo.close(); } catch (Exception ignore) {}
        if (cameraExecutor != null) cameraExecutor.shutdown();
        if (yuvConverter != null) yuvConverter.close();
    }
}
