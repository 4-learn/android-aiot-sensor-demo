package com.example.myapplication;

import android.os.Bundle;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatActivity;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;

import java.io.InputStream;
import java.util.List;
import android.util.Log;


public class MainActivity extends AppCompatActivity {

    private ImageView imageView;
    private Button btnDetect;
    private YoloTFLite yolo;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        imageView = findViewById(R.id.imageView);
        btnDetect = findViewById(R.id.btnDetect);

        // 顯示原始測試圖
        final Bitmap testBitmap = loadBitmapFromAssets("test.jpg");
        if (testBitmap != null) imageView.setImageBitmap(testBitmap);


        Log.d("YOLO", "Bitmap loaded? " + (testBitmap != null));

        // 初始化 YOLO
        new Thread(() -> {
            try {
                yolo = new YoloTFLite(this);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }).start();

        btnDetect.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (testBitmap == null || yolo == null) return;
                // 背景執行推論，避免阻塞 UI
                new Thread(() -> {
                    List<Detection> dets = yolo.detect(testBitmap);
                    final Bitmap withBoxes = YoloTFLite.drawDetections(testBitmap, dets);
                    runOnUiThread(() -> imageView.setImageBitmap(withBoxes));
                }).start();
            }
        });
    }

    private Bitmap loadBitmapFromAssets(String filename) {
        try (InputStream is = getAssets().open(filename)) {
            return BitmapFactory.decodeStream(is);
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { if (yolo != null) yolo.close(); } catch (Exception ignore) {}
    }
}
