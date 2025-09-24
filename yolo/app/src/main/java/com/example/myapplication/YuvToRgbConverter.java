package com.example.myapplication;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.graphics.PixelFormat;
import android.media.Image;
import android.renderscript.Allocation;
import android.renderscript.Element;
import android.renderscript.RenderScript;
import android.renderscript.ScriptIntrinsicYuvToRGB;
import android.renderscript.Type;

import androidx.annotation.RequiresApi;

import java.nio.ByteBuffer;

/**
 * 簡化用：在大多數裝置可用。
 * 若你的專案 target 很新且不想用 RenderScript，也可改以 ScriptIntrinsic 以外方案。
 */
@SuppressWarnings("deprecation")
public class YuvToRgbConverter {
    private final RenderScript rs;
    private final ScriptIntrinsicYuvToRGB script;
    private Allocation inAlloc, outAlloc;
    private Type.Builder yuvType, rgbaType;

    public YuvToRgbConverter(Context context) {
        rs = RenderScript.create(context);
        script = ScriptIntrinsicYuvToRGB.create(rs, Element.U8_4(rs));
    }

    public void yuvToRgb(Image image, Bitmap out) {
        if (image.getFormat() != ImageFormat.YUV_420_888) {
            throw new IllegalArgumentException("Unsupported format: " + image.getFormat());
        }
        int w = image.getWidth();
        int h = image.getHeight();
        int ySize = image.getPlanes()[0].getBuffer().remaining();
        int uSize = image.getPlanes()[1].getBuffer().remaining();
        int vSize = image.getPlanes()[2].getBuffer().remaining();

        byte[] yuvBytes = new byte[ySize + uSize + vSize];
        imageToByteArray(image, yuvBytes);

        if (yuvType == null) {
            yuvType = new Type.Builder(rs, Element.U8(rs)).setX(yuvBytes.length);
            inAlloc = Allocation.createTyped(rs, yuvType.create(), Allocation.USAGE_SCRIPT);
            rgbaType = new Type.Builder(rs, Element.RGBA_8888(rs)).setX(w).setY(h);
            outAlloc = Allocation.createTyped(rs, rgbaType.create(), Allocation.USAGE_SCRIPT);
        } else if (inAlloc.getBytesSize() != yuvBytes.length) {
            inAlloc.destroy(); outAlloc.destroy();
            yuvType = new Type.Builder(rs, Element.U8(rs)).setX(yuvBytes.length);
            inAlloc = Allocation.createTyped(rs, yuvType.create(), Allocation.USAGE_SCRIPT);
            rgbaType = new Type.Builder(rs, Element.RGBA_8888(rs)).setX(w).setY(h);
            outAlloc = Allocation.createTyped(rs, rgbaType.create(), Allocation.USAGE_SCRIPT);
        }

        inAlloc.copyFrom(yuvBytes);
        script.setInput(inAlloc);
        script.forEach(outAlloc);
        outAlloc.copyTo(out);
    }

    private static void imageToByteArray(Image image, byte[] out) {
        Image.Plane[] planes = image.getPlanes();
        int offset = 0;
        for (int i = 0; i < planes.length; i++) {
            ByteBuffer buffer = planes[i].getBuffer();
            int remaining = buffer.remaining();
            buffer.get(out, offset, remaining);
            offset += remaining;
        }
    }

    public void close() {
        if (inAlloc != null) inAlloc.destroy();
        if (outAlloc != null) outAlloc.destroy();
        script.destroy();
        rs.destroy();
    }
}
