package com.example.myapplication;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import android.Manifest;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Log;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.Toast;

import java.util.List;

public class MainActivity extends AppCompatActivity {

    private ImageView imageView;
    private Button btnDetect;

    private YoloTFLite yolo;
    private volatile boolean modelReady = false;

    private final ActivityResultLauncher<Intent> cameraLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    Bundle extras = result.getData().getExtras();
                    Bitmap thumbnail = (Bitmap) (extras != null ? extras.get("data") : null);
                    if (thumbnail == null) {
                        Toast.makeText(this, "沒有拿到相片縮圖", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    imageView.setImageBitmap(thumbnail);

                    // 背景做 YOLO 推論
                    new Thread(() -> {
                        try {
                            long t0 = System.nanoTime();
                            List<Detection> dets = yolo.detect(thumbnail);
                            long t1 = System.nanoTime();
                            Log.d("YOLO", "Detections=" + dets.size() + " time=" + ((t1 - t0) / 1e6) + " ms");
                            Bitmap withBoxes = YoloTFLite.drawDetections(thumbnail, dets);
                            runOnUiThread(() -> imageView.setImageBitmap(withBoxes));
                        } catch (Throwable e) {
                            Log.e("YOLO", "推論失敗", e);
                            runOnUiThread(() -> Toast.makeText(this, "推論失敗", Toast.LENGTH_SHORT).show());
                        }
                    }).start();
                } else {
                    Toast.makeText(this, "拍照取消", Toast.LENGTH_SHORT).show();
                }
            });

    private final ActivityResultLauncher<String> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) launchCamera();
                else Toast.makeText(this, "需要相機權限才能拍照", Toast.LENGTH_SHORT).show();
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        imageView = findViewById(R.id.imageView);
        btnDetect = findViewById(R.id.btnDetect);

        // 背景初始化 YOLO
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
                Log.d("YOLO", "模型載入完成");
            } catch (Exception e) {
                Log.e("YOLO", "模型載入失敗", e);
                runOnUiThread(() ->
                        Toast.makeText(this, "模型載入失敗，請檢查 assets 與 noCompress", Toast.LENGTH_LONG).show()
                );
            }
        }).start();

        btnDetect.setOnClickListener(v -> {
            if (!modelReady || yolo == null) {
                Toast.makeText(this, "模型載入中…", Toast.LENGTH_SHORT).show();
                return;
            }
            permissionLauncher.launch(Manifest.permission.CAMERA);
        });
    }

    private void launchCamera() {
        try {
            Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            cameraLauncher.launch(intent); // 回傳縮圖（最簡單）
        } catch (Exception e) {
            Log.e("YOLO", "啟動相機失敗", e);
            Toast.makeText(this, "啟動相機失敗", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { if (yolo != null) yolo.close(); } catch (Exception ignore) {}
    }
}