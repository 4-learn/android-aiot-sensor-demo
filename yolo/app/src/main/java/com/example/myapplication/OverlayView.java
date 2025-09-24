package com.example.myapplication;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

import java.util.Collections;
import java.util.List;

public class OverlayView extends View {

    private final Paint box = new Paint();
    private final Paint txt = new Paint();
    private final Paint bg  = new Paint();

    private volatile List<Detection> dets = Collections.emptyList();

    // 相機原始 frame 的寬高（用來做 letterbox 對齊到本 View）
    private volatile int srcW = 0, srcH = 0;

    public OverlayView(Context c, AttributeSet a) {
        super(c, a);
        box.setStyle(Paint.Style.STROKE);
        box.setColor(Color.GREEN);
        box.setStrokeWidth(3f);
        box.setAntiAlias(true);

        txt.setColor(Color.WHITE);
        txt.setTextSize(32f);
        txt.setAntiAlias(true);

        bg.setColor(Color.argb(180, 0, 0, 0));
        bg.setStyle(Paint.Style.FILL);
    }

    public void setSourceSize(int w, int h) {
        this.srcW = w; this.srcH = h;
        postInvalidateOnAnimation();
    }

    public void setDetections(List<Detection> list) {
        this.dets = list != null ? list : Collections.emptyList();
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (srcW <= 0 || srcH <= 0) return;

        float vw = getWidth();
        float vh = getHeight();

        // 與 YoloTFLite 的 letterbox 一致：等比縮放、置中
        float r = Math.min(vw / srcW, vh / srcH);
        float dw = srcW * r;
        float dh = srcH * r;
        float dx = (vw - dw) / 2f;
        float dy = (vh - dh) / 2f;

        for (Detection d : dets) {
            float x1 = dx + d.x1 * r;
            float y1 = dy + d.y1 * r;
            float x2 = dx + d.x2 * r;
            float y2 = dy + d.y2 * r;

            // 框
            c.drawRect(x1, y1, x2, y2, box);

            // 文字 + 背景
            String label = d.label + " " + String.format("%.2f", d.score);
            float pad = 6f, margin = 4f;
            float textW = txt.measureText(label);
            Paint.FontMetrics fm = txt.getFontMetrics();
            float textH = fm.descent - fm.ascent;

            float textX = x1 + margin;
            float textY = y1 - margin;

            if (textY - textH - pad < 0) {
                textY = y1 + margin + textH;
            }
            if (textX + textW + 2 * pad > vw) {
                textX = vw - (textW + 2 * pad);
            }
            if (textX < 0) textX = 0;

            float bgLeft   = textX - pad;
            float bgRight  = textX + textW + pad;
            float bgBottom = textY + pad;
            float bgTop    = bgBottom - (textH + 2 * pad);

            c.drawRect(bgLeft, bgTop, bgRight, bgBottom, bg);
            c.drawText(label, textX, textY, txt);
        }
    }
}
