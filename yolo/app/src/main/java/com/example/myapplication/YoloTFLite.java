package com.example.myapplication;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;

import org.tensorflow.lite.Interpreter;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import static java.lang.Math.max;
import static java.lang.Math.min;

public class YoloTFLite implements AutoCloseable {

    private Interpreter interpreter;
    private final List<String> labels;

    private int inputSize;                 // 640 (可被 input tensor 形狀覆蓋)
    private final float scoreThreshold;
    private final float iouThreshold;

    private static final int NUM_BOXES = 8400;   // YOLOv8n 640 預設
    private static final int NUM_DIMS  = 84;     // 4 + 80

    // 用來自動辨識輸出是 [1, 84, 8400] 還是 [1, 8400, 84]
    private boolean outIs84x8400 = true;

    public YoloTFLite(Context ctx) throws Exception {
        this(ctx, "yolo/model.tflite", "yolo/labels.txt",
                640, 0.25f, 0.45f, Runtime.getRuntime().availableProcessors(), false);
    }

    public YoloTFLite(Context ctx, String modelPath, String labelPath,
                      int inputSize, float scoreThreshold, float iouThreshold,
                      int numThreads, boolean useNNAPI) throws Exception {
        this.inputSize = inputSize;
        this.scoreThreshold = scoreThreshold;
        this.iouThreshold = iouThreshold;

        // 載入模型（支援壓縮資產）
        MappedByteBuffer model = loadModel(ctx, modelPath);

        // 建立 Interpreter（有 XNNPACK/NNAPI fallback）
        this.interpreter = createInterpWithFallback(model, numThreads, useNNAPI);

        // 讀輸入、輸出張量形狀以自動對齊
        int[] inShape  = interpreter.getInputTensor(0).shape();   // 期望 [1,H,W,3] 或 [1,3,H,W]
        int[] outShape = interpreter.getOutputTensor(0).shape();  // 常見 [1,84,8400] 或 [1,8400,84]

        // 自動偵測輸出布局
        if (outShape.length == 3) {
            // [1, X, Y]
            if (outShape[1] == NUM_DIMS && outShape[2] == NUM_BOXES) {
                outIs84x8400 = true;
            } else if (outShape[1] == NUM_BOXES && outShape[2] == NUM_DIMS) {
                outIs84x8400 = false;
            }
        }

        // 若模型輸入非 640，沿用模型的實際 H/W
        if (inShape.length == 4) {
            // 預期 NHWC
            int H = inShape[1];
            int W = inShape[2];
            if (H > 0 && H == W) this.inputSize = H;
        }

        // 載入標籤
        this.labels = loadLabels(ctx, labelPath);
    }

    /** 優先用 openFd（未壓縮），若失敗則複製到暫存檔再 mmap（被壓縮也能讀） */
    private static MappedByteBuffer loadModel(Context ctx, String assetPath) throws Exception {
        try {
            AssetFileDescriptor fd = ctx.getAssets().openFd(assetPath);
            try (FileInputStream fis = new FileInputStream(fd.getFileDescriptor())) {
                FileChannel channel = fis.getChannel();
                long start = fd.getStartOffset();
                long declaredLength = fd.getDeclaredLength();
                return channel.map(FileChannel.MapMode.READ_ONLY, start, declaredLength);
            }
        } catch (Throwable openFdFailed) {
            // 被壓縮：複製到暫存檔
            try (InputStream is = ctx.getAssets().open(assetPath)) {
                File tmp = File.createTempFile("model", ".tflite", ctx.getCacheDir());
                tmp.deleteOnExit();
                try (FileOutputStream os = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[8192];
                    int r;
                    while ((r = is.read(buf)) != -1) os.write(buf, 0, r);
                }
                try (FileInputStream fis = new FileInputStream(tmp)) {
                    FileChannel channel = fis.getChannel();
                    return channel.map(FileChannel.MapMode.READ_ONLY, 0, tmp.length());
                }
            }
        }
    }

    /** 建立 Interpreter，含 XNNPACK/NNAPI 的多層 fallback，避免 emulator 直接崩 */
    private static Interpreter createInterpWithFallback(MappedByteBuffer model, int numThreads, boolean useNNAPI) {
        // 1) 預設
        try {
            Interpreter.Options o = new Interpreter.Options();
            o.setNumThreads(Math.max(2, numThreads));
            if (useNNAPI) o.setUseNNAPI(true);
            return new Interpreter(model, o);
        } catch (Throwable e1) {
            e1.printStackTrace();
        }
        // 2) 關 XNNPACK
        try {
            Interpreter.Options o = new Interpreter.Options();
            o.setNumThreads(Math.max(2, numThreads));
            try { o.setUseXNNPACK(false); } catch (Throwable ignore) {}
            if (useNNAPI) o.setUseNNAPI(true);
            return new Interpreter(model, o);
        } catch (Throwable e2) {
            e2.printStackTrace();
        }
        // 3) 純 CPU（無 XNNPACK/NNAPI）
        Interpreter.Options o = new Interpreter.Options();
        try { o.setUseXNNPACK(false); } catch (Throwable ignore) {}
        o.setUseNNAPI(false);
        o.setNumThreads(1);
        return new Interpreter(model, o);
    }

    private static List<String> loadLabels(Context ctx, String labelPath) throws Exception {
        List<String> list = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(ctx.getAssets().open(labelPath)))) {
            String line;
            while ((line = br.readLine()) != null) list.add(line.trim());
        }
        return list;
    }

    private static class LetterboxResult {
        final Bitmap bitmap;
        final float scale, dx, dy;
        LetterboxResult(Bitmap b, float s, float dx, float dy) { this.bitmap = b; this.scale = s; this.dx = dx; this.dy = dy; }
    }

    private LetterboxResult letterbox(Bitmap src, int dstSize) {
        float w = src.getWidth();
        float h = src.getHeight();
        float r = Math.min(dstSize / w, dstSize / h);
        int nw = Math.round(w * r);
        int nh = Math.round(h * r);

        Bitmap resized = Bitmap.createScaledBitmap(src, nw, nh, true);
        Bitmap out = Bitmap.createBitmap(dstSize, dstSize, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(Color.BLACK);
        float dx = (dstSize - nw) / 2f;
        float dy = (dstSize - nh) / 2f;
        c.drawBitmap(resized, dx, dy, null);
        return new LetterboxResult(out, r, dx, dy);
    }

    private ByteBuffer bitmapToBuffer(Bitmap bm) {
        int H = inputSize, W = inputSize, C = 3;
        ByteBuffer buf = ByteBuffer.allocateDirect(1 * H * W * C * 4);
        buf.order(ByteOrder.nativeOrder());
        int[] pixels = new int[H * W];
        bm.getPixels(pixels, 0, W, 0, 0, W, H);
        int idx = 0;
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                int p = pixels[idx++];
                float r = ((p >> 16) & 0xFF) / 255f;
                float g = ((p >> 8) & 0xFF) / 255f;
                float b = (p & 0xFF) / 255f;
                buf.putFloat(r);
                buf.putFloat(g);
                buf.putFloat(b);
            }
        }
        buf.rewind();
        return buf;
    }

    public List<Detection> detect(Bitmap src) {
        // 前處理
        LetterboxResult lb = letterbox(src, inputSize);
        ByteBuffer input = bitmapToBuffer(lb.bitmap);

        List<Detection> candidates = new ArrayList<>();

        if (outIs84x8400) {
            // 輸出 [1, 84, 8400]
            float[][][] output = new float[1][NUM_DIMS][NUM_BOXES];
            interpreter.run(input, output);

            for (int i = 0; i < NUM_BOXES; i++) {
                float cx = output[0][0][i];
                float cy = output[0][1][i];
                float w  = output[0][2][i];
                float h  = output[0][3][i];

                float bestScore = 0f;
                int bestIdx = -1;
                for (int c = 4; c < NUM_DIMS; c++) {
                    float s = output[0][c][i];
                    if (s > bestScore) { bestScore = s; bestIdx = c - 4; }
                }
                if (bestIdx < 0 || bestScore < scoreThreshold) continue;

                addCandidate(candidates, src, lb, cx, cy, w, h, bestScore, bestIdx);
            }
        } else {
            // 輸出 [1, 8400, 84]
            float[][][] output = new float[1][NUM_BOXES][NUM_DIMS];
            interpreter.run(input, output);

            for (int i = 0; i < NUM_BOXES; i++) {
                float[] bx = output[0][i];
                float cx = bx[0], cy = bx[1], w = bx[2], h = bx[3];

                float bestScore = 0f;
                int bestIdx = -1;
                for (int c = 4; c < NUM_DIMS; c++) {
                    float s = bx[c];
                    if (s > bestScore) { bestScore = s; bestIdx = c - 4; }
                }
                if (bestIdx < 0 || bestScore < scoreThreshold) continue;

                addCandidate(candidates, src, lb, cx, cy, w, h, bestScore, bestIdx);
            }
        }

        return nms(candidates, iouThreshold);
    }

    private void addCandidate(List<Detection> list, Bitmap src, LetterboxResult lb,
                              float cx, float cy, float w, float h, float score, int clsIdx) {

        float x1 = cx - w / 2f, y1 = cy - h / 2f;
        float x2 = cx + w / 2f, y2 = cy + h / 2f;

        float sx = (x1 - lb.dx) / lb.scale;
        float sy = (y1 - lb.dy) / lb.scale;
        float ex = (x2 - lb.dx) / lb.scale;
        float ey = (y2 - lb.dy) / lb.scale;

        float fx1 = clamp(sx, 0f, src.getWidth()  - 1f);
        float fy1 = clamp(sy, 0f, src.getHeight() - 1f);
        float fx2 = clamp(ex, 0f, src.getWidth()  - 1f);
        float fy2 = clamp(ey, 0f, src.getHeight() - 1f);

        String label = (clsIdx >= 0 && clsIdx < labels.size()) ? labels.get(clsIdx) : ("cls" + clsIdx);
        list.add(new Detection(fx1, fy1, fx2, fy2, score, label));
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static float iou(Detection a, Detection b) {
        float x1 = max(a.x1, b.x1), y1 = max(a.y1, b.y1);
        float x2 = min(a.x2, b.x2), y2 = min(a.y2, b.y2);
        float inter = max(0f, x2 - x1) * max(0f, y2 - y1);
        float areaA = (a.x2 - a.x1) * (a.y2 - a.y1);
        float areaB = (b.x2 - b.x1) * (b.y2 - b.y1); // ← 修正這裡
        float denom = areaA + areaB - inter;
        return denom <= 0f ? 0f : inter / denom;
    }

    private static List<Detection> nms(List<Detection> boxes, float iouTh) {
        List<Detection> sorted = new ArrayList<>(boxes);
        Collections.sort(sorted, new Comparator<Detection>() {
            @Override public int compare(Detection o1, Detection o2) {
                return Float.compare(o2.score, o1.score);
            }
        });

        List<Detection> keep = new ArrayList<>();
        while (!sorted.isEmpty()) {
            Detection a = sorted.remove(0);
            keep.add(a);

            List<Detection> remained = new ArrayList<>();
            for (Detection b : sorted) {
                if (a.label.equals(b.label) && iou(a, b) > iouTh) continue;
                remained.add(b);
            }
            sorted = remained;
        }
        return keep;
    }

    public static Bitmap drawDetections(Bitmap src, List<Detection> dets) {
        Bitmap out = src.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(out);

        // 框線
        Paint box = new Paint();
        box.setStyle(Paint.Style.STROKE);
        box.setStrokeWidth(3f);
        box.setColor(Color.GREEN);
        box.setAntiAlias(true);

        // 文字
        Paint txt = new Paint();
        txt.setColor(Color.WHITE);
        txt.setTextSize(32f);
        txt.setAntiAlias(true);

        // 文字背景
        Paint bg = new Paint();
        bg.setColor(Color.argb(180, 0, 0, 0)); // 半透明黑
        bg.setStyle(Paint.Style.FILL);

        final float pad = 6f;   // 文字與背景內距
        final float margin = 4f; // 與邊框距離

        Paint.FontMetrics fm = txt.getFontMetrics();
        float textHeight = fm.descent - fm.ascent; // 文字實際高度

        for (Detection d : dets) {
            // 先畫框
            c.drawRect(d.x1, d.y1, d.x2, d.y2, box);

            String label = d.label + " " + String.format("%.2f", d.score);
            float textWidth = txt.measureText(label);

            // 預設把文字畫在框「外」的左上角（上方）
            float textX = d.x1 + margin;
            float textY = d.y1 - margin; // 基線 y（非頂端）

            // 若頂部空間不足，改畫在框「內」左上角
            if (textY - textHeight - pad < 0) {
                textY = d.y1 + margin + textHeight; // 內部，離上邊距一點點
            }

            // 水平溢出時往左收（避免出畫面）
            if (textX + textWidth + 2 * pad > out.getWidth()) {
                textX = out.getWidth() - (textWidth + 2 * pad);
            }
            if (textX < 0) textX = 0;

            // 背景塊座標（以文字基線換算）
            float bgLeft   = textX - pad;
            float bgRight  = textX + textWidth + pad;
            float bgBottom = textY + pad;
            float bgTop    = bgBottom - (textHeight + 2 * pad);

            // 保障背景不超出畫布
            if (bgTop < 0) {
                float diff = -bgTop;
                bgTop += diff; bgBottom += diff; textY += diff;
            }
            if (bgRight > out.getWidth()) {
                float diff = bgRight - out.getWidth();
                bgLeft -= diff; bgRight -= diff; textX -= diff;
            }

            // 畫背景塊 + 文字
            c.drawRect(bgLeft, bgTop, bgRight, bgBottom, bg);
            c.drawText(label, textX, textY, txt);
        }
        return out;
    }


    @Override
    public void close() {
        if (interpreter != null) interpreter.close();
    }
}
