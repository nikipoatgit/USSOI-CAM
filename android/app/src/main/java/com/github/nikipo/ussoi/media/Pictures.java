package com.github.nikipo.ussoi.media;

import android.graphics.Bitmap;
import android.graphics.Matrix;

import java.io.ByteArrayOutputStream;

/** Makes the pictures that are sent to an AI agent. */
public final class Pictures {
    private static final int QUALITY = 85;

    private Pictures() {
    }

    /**
     * Turns a picture, makes it smaller if it is larger than asked, and gives it as a JPEG.
     *
     * @param bitmap  used up
     * @param degrees clockwise
     */
    public static byte[] upright(Bitmap bitmap, int degrees, int longSide) {
        Matrix matrix = new Matrix();
        float scale = Math.min(1, longSide / (float) Math.max(bitmap.getWidth(), bitmap.getHeight()));
        matrix.postScale(scale, scale);
        matrix.postRotate(degrees);
        Bitmap turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), matrix, true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        turned.compress(Bitmap.CompressFormat.JPEG, QUALITY, out);
        if (turned != bitmap) bitmap.recycle();
        turned.recycle();
        return out.toByteArray();
    }
}
