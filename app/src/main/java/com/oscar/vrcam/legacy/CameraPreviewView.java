package com.oscar.vrcam.legacy;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.util.AttributeSet;
import android.view.TextureView;

/**
 * API 19-compatible replacement for CameraX PreviewView.
 *
 * <p>A TextureView gives us both a SurfaceTexture for Camera1 and getBitmap()
 * for the frozen-frame trick in MainActivity, with no androidx dependency.
 * Display rotation is applied through setTransform() rather than
 * Camera.setDisplayOrientation() so preview and JPEG orientation share one
 * source of truth on every HAL.
 */
final class CameraPreviewView extends TextureView {

    enum ScaleType {
        FIT_CENTER, FILL_CENTER
    }

    interface SurfaceListener {
        void onSurfaceAvailable(SurfaceTexture surface);

        void onSurfaceDestroyed();
    }

    private ScaleType scaleType = ScaleType.FILL_CENTER;
    private SurfaceListener listener;
    private int previewW;
    private int previewH;
    private int rotationDeg;

    CameraPreviewView(Context ctx) {
        super(ctx);
        init();
    }

    CameraPreviewView(Context ctx, AttributeSet attrs) {
        super(ctx, attrs);
        init();
    }

    private void init() {
        setSurfaceTextureListener(new SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                if (listener != null) {
                    listener.onSurfaceAvailable(surface);
                }
                applyTransform();
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
                applyTransform();
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                if (listener != null) {
                    listener.onSurfaceDestroyed();
                }
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) {
            }
        });
    }

    void setSurfaceListener(SurfaceListener l) {
        listener = l;
    }

    void setScaleType(ScaleType st) {
        scaleType = st;
        applyTransform();
    }

    void setPreviewSize(int w, int h) {
        previewW = w;
        previewH = h;
        applyTransform();
    }

    void setRotationDegrees(int deg) {
        rotationDeg = ((deg % 360) + 360) % 360;
        applyTransform();
    }

    int getRotationDegrees() {
        return rotationDeg;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        applyTransform();
    }

    private void applyTransform() {
        int vw = getWidth();
        int vh = getHeight();
        if (previewW <= 0 || previewH <= 0 || vw <= 0 || vh <= 0) {
            return;
        }
        boolean swapped = (rotationDeg % 180) != 0;
        float rw = swapped ? previewH : previewW;
        float rh = swapped ? previewW : previewH;
        float sx = scaleType == ScaleType.FILL_CENTER
                ? Math.max(vw / rw, vh / rh)
                : Math.min(vw / rw, vh / rh);
        Matrix m = new Matrix();
        m.postTranslate(-previewW / 2f, -previewH / 2f);
        m.postRotate(rotationDeg);
        m.postScale(sx, sx);
        m.postTranslate(vw / 2f, vh / 2f);
        setTransform(m);
    }
}
