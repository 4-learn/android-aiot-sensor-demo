package com.example.myapplication;

public class Detection {
    public final float x1, y1, x2, y2;
    public final float score;
    public final String label;

    public Detection(float x1, float y1, float x2, float y2, float score, String label) {
        this.x1 = x1; this.y1 = y1; this.x2 = x2; this.y2 = y2;
        this.score = score; this.label = label;
    }
}
