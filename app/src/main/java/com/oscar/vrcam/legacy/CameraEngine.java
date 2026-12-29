package com.oscar.vrcam.legacy;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;
import android.view.Surface;
import android.view.WindowManager;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pure Android SDK (API 19+) camera backend: android.hardware.Camera + MediaRecorder.
 *
 * <p>Keeps the same public surface as the original CameraX engine so the
 * hand-drawn HUD and MainActivity interaction logic stay untouched. Because
 * Camera1 can only drive one preview SurfaceTexture at a time, dualPreview is
 * false and the HUD's transparent viewfinder shows the full-screen background
 * preview through it — visually identical to the original layout.
 */
@SuppressWarnings("deprecation")
class CameraEngine {

    interface Callback {
        void onReady();

        void onSaved(String path);

        void onError(String msg);
    }

    private final Context ctx;
    private final CameraPreviewView previewView;
    private final CameraPreviewView finderView;
    private final Callback cb;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private Camera camera;
    private Camera.Parameters params;
    private int cameraId = -1;
    private Camera.CameraInfo cameraInfo = new Camera.CameraInfo();
    private SurfaceTexture previewSurface;
    private MediaRecorder recorder;
    private File recordingFile;
    private Uri recordingUri;
    private boolean binding;
    boolean dualPreview = false;

    private int displayOrientation;
    private int expCompMin = 0;
    private int expCompMax = 0;
    private float expCompStep = 1f;
    private float zoomMin = 1f;
    private float zoomMax = 1f;
    private List<Integer> zoomRatios;
    private List<String> supportedFocusModes = new ArrayList<>();

    CameraEngine(Context ctx, CameraPreviewView background, CameraPreviewView finder, Callback cb) {
        this.ctx = ctx;
        this.previewView = background;
        this.finderView = finder;
        this.cb = cb;
    }

    void start() {
        previewView.setSurfaceListener(new CameraPreviewView.SurfaceListener() {
            @Override
            public void onSurfaceAvailable(SurfaceTexture surface) {
                previewSurface = surface;
                bind();
            }

            @Override
            public void onSurfaceDestroyed() {
                previewSurface = null;
                closeCamera();
            }
        });
        if (previewView.getSurfaceTexture() != null) {
            previewSurface = previewView.getSurfaceTexture();
            bind();
        }
    }

    // ------------------------------------------------------------------ bind

    boolean bind() {
        if (binding) {
            return true;
        }
        if (previewSurface == null) {
            return true; // surface not ready yet; onSurfaceAvailable will bind
        }
        long start = SystemClock.uptimeMillis();
        binding = true;
        closeCamera();
        try {
            cameraId = findCamera(CamState.lensFacing == 1);
            if (cameraId < 0) {
                throw new RuntimeException("找不到可用的摄像头");
            }
            camera = Camera.open(cameraId);
            Camera.getCameraInfo(cameraId, cameraInfo);
            displayOrientation = computeOrientation(cameraInfo);
            params = camera.getParameters();
            readCapabilities();

            applyPictureSize();
            applyPreviewSize();
            applyFocusMode();
            applyFlash();
            applyExposure();
            applyZoom();
            applyManualExposure();
            params.setRotation(displayOrientation);
            camera.setParameters(params);

            camera.setPreviewTexture(previewSurface);
            camera.startPreview();
            previewView.setRotationDegrees(displayOrientation);
            if (finderView != null) {
                finderView.setRotationDegrees(displayOrientation);
            }
            binding = false;
            Log.i("VRCamBind", "bind took " + (SystemClock.uptimeMillis() - start)
                    + "ms cam=" + cameraId + " rot=" + displayOrientation);
            cb.onReady();
            return true;
        } catch (Exception e) {
            binding = false;
            closeCamera();
            Log.e("VRCamError", "bind failed", e);
            cb.onError("相机设置无法应用: " + e.getClass().getSimpleName() + " | "
                    + (e.getMessage() == null ? "" : e.getMessage()));
            return false;
        }
    }

    void rebind() {
        bind();
    }

    boolean isBinding() {
        return binding;
    }

    boolean rebindChecked() {
        return bind();
    }

    private int findCamera(boolean front) {
        int want = front ? Camera.CameraInfo.CAMERA_FACING_FRONT
                : Camera.CameraInfo.CAMERA_FACING_BACK;
        int count = Camera.getNumberOfCameras();
        Camera.CameraInfo info = new Camera.CameraInfo();
        for (int i = 0; i < count; i++) {
            Camera.getCameraInfo(i, info);
            if (info.facing == want) {
                return i;
            }
        }
        return -1;
    }

    boolean hasFrontCamera() {
        return findCamera(true) >= 0;
    }

    private int displayDegrees() {
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) {
                return 0;
            }
            switch (wm.getDefaultDisplay().getRotation()) {
                case Surface.ROTATION_90:
                    return 90;
                case Surface.ROTATION_180:
                    return 180;
                case Surface.ROTATION_270:
                    return 270;
                default:
                    return 0;
            }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** Standard Camera1 orientation formula. */
    private int computeOrientation(Camera.CameraInfo info) {
        int degrees = displayDegrees();
        int result;
        if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
            result = (info.orientation + degrees) % 360;
            result = (360 - result) % 360;
        } else {
            result = (info.orientation - degrees + 360) % 360;
        }
        return result;
    }

    private void readCapabilities() {
        expCompMin = params.getMinExposureCompensation();
        expCompMax = params.getMaxExposureCompensation();
        float step = params.getExposureCompensationStep();
        expCompStep = step > 0 ? step : 1f;

        zoomRatios = params.getZoomRatios();
        if (zoomRatios != null && !zoomRatios.isEmpty()) {
            zoomMin = zoomRatios.get(0) / 100f;
            zoomMax = zoomRatios.get(zoomRatios.size() - 1) / 100f;
        } else {
            zoomMin = 1f;
            zoomMax = 1f;
        }

        List<String> modes = params.getSupportedFocusModes();
        supportedFocusModes = modes == null ? new ArrayList<String>() : modes;
        StringBuilder sb = new StringBuilder();
        boolean auto = false;
        for (String m : supportedFocusModes) {
            sb.append(m).append(',');
            if (Camera.Parameters.FOCUS_MODE_AUTO.equals(m)
                    || Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE.equals(m)
                    || Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO.equals(m)) {
                auto = true;
            }
        }
        CamState.afModes = sb.toString();
        CamState.afCapable = auto;
        CamState.manualFocusCapable = false; // Camera1 has no lens focus distance API
        CamState.maxDiopter = 0f;
        CamState.apertureVal = 0f;
        CamState.expMinNs = 1_000_000L;
        CamState.expMaxNs = 1_000_000_000L;
        CamState.isoMin = 50;
        CamState.isoMax = 3200;
        if ((!auto && (CamState.focusMode == 1 || CamState.focusMode == 2))
                || CamState.focusMode == 3) {
            CamState.focusMode = 0;
        }
    }

    private static float ratioOf(Camera.Size s) {
        return s.width > 0 && s.height > 0 ? (float) s.width / s.height : 0f;
    }

    private Camera.Size pickSize(List<Camera.Size> sizes, int wantW, int wantH, float targetRatio) {
        if (sizes == null || sizes.isEmpty()) {
            return null;
        }
        Camera.Size best = null;
        long bestScore = Long.MAX_VALUE;
        for (Camera.Size s : sizes) {
            if (Math.abs(ratioOf(s) - targetRatio) > 0.12f) {
                continue;
            }
            long dw = (long) s.width - wantW;
            long dh = (long) s.height - wantH;
            long score = dw * dw + dh * dh;
            if (score < bestScore) {
                bestScore = score;
                best = s;
            }
        }
        if (best == null) {
            for (Camera.Size s : sizes) {
                long dw = (long) s.width - wantW;
                long dh = (long) s.height - wantH;
                long score = dw * dw + dh * dh;
                if (score < bestScore) {
                    bestScore = score;
                    best = s;
                }
            }
        }
        return best;
    }

    private float targetRatio() {
        return CamState.ratioIdx == 0 ? 4f / 3f : 16f / 9f;
    }

    private void applyPreviewSize() {
        int sw = 1280, sh = 720;
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                android.graphics.Point p = new android.graphics.Point();
                wm.getDefaultDisplay().getSize(p);
                sw = Math.max(p.x, p.y);
                sh = Math.min(p.x, p.y);
            }
        } catch (Throwable ignored) {
        }
        Camera.Size s = pickSize(params.getSupportedPreviewSizes(), sw, sh, targetRatio());
        if (s != null) {
            params.setPreviewSize(s.width, s.height);
            previewView.setPreviewSize(s.width, s.height);
            if (finderView != null) {
                finderView.setPreviewSize(s.width, s.height);
            }
        }
        List<Integer> fps = params.getSupportedPreviewFrameRates();
        if (fps != null && fps.contains(30)) {
            params.setPreviewFrameRate(30);
        }
    }

    private void applyPictureSize() {
        int[] wh = CamState.resSize(CamState.captureRes);
        Camera.Size s = pickSize(params.getSupportedPictureSizes(), wh[0], wh[1], targetRatio());
        if (s != null) {
            params.setPictureSize(s.width, s.height);
        }
    }

    private void applyFocusMode() {
        List<String> modes = supportedFocusModes;
        String want;
        switch (CamState.focusMode) {
            case 0:
                want = Camera.Parameters.FOCUS_MODE_FIXED;
                break;
            case 2:
                want = Camera.Parameters.FOCUS_MODE_AUTO;
                if (!modes.contains(want)) {
                    want = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE;
                }
                break;
            case 3:
                want = null;
                break;
            default:
                want = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE;
                if (!modes.contains(want)) {
                    want = Camera.Parameters.FOCUS_MODE_AUTO;
                }
                break;
        }
        if (want != null && modes.contains(want)) {
            params.setFocusMode(want);
        }
        if (CamState.focusMode != 2) {
            params.setFocusAreas(null);
            params.setMeteringAreas(null);
        }
    }

    void applyManualFocus() {
        // Camera1 has no lens focus distance control; UI disables the mode.
    }

    void focusAt(float viewX, float viewY) {
        if (camera == null || params == null
                || !supportedFocusModes.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
            return;
        }
        try {
            int w = previewView.getWidth();
            int h = previewView.getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float nx = viewX / w * 2f - 1f;
            float ny = viewY / h * 2f - 1f;
            int rot = displayOrientation;
            if (rot == 180) {
                nx = -nx;
                ny = -ny;
            } else if (rot == 90) {
                float t = nx;
                nx = -ny;
                ny = t;
            } else if (rot == 270) {
                float t = nx;
                nx = ny;
                ny = -t;
            }
            int cx = Math.max(-1000, Math.min(1000, Math.round(nx * 1000)));
            int cy = Math.max(-1000, Math.min(1000, Math.round(ny * 1000)));
            int half = 100;
            Camera.Area area = new Camera.Area(new android.graphics.Rect(
                    Math.max(-1000, cx - half), Math.max(-1000, cy - half),
                    Math.min(1000, cx + half), Math.min(1000, cy + half)), 1000);
            List<Camera.Area> areas = new ArrayList<>();
            areas.add(area);
            params.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            params.setFocusAreas(areas);
            params.setMeteringAreas(areas);
            camera.setParameters(params);
            camera.startPreview();
            camera.autoFocus(null);
        } catch (Throwable t) {
            Log.w("VRCamFocus", "focusAt failed: " + t);
            if (CamState.toastOn) {
                Toast.makeText(ctx, "对焦不可用", Toast.LENGTH_SHORT).show();
            }
        }
    }

    // ---------------------------------------------------------------- optics

    private static final class RangeFloat {
        final float lower;
        final float upper;

        RangeFloat(float lo, float hi) {
            lower = lo;
            upper = hi;
        }
    }

    private RangeFloat zoomRange() {
        return new RangeFloat(zoomMin, zoomMax);
    }

    private float zoomRatioFor(RangeFloat rng, float norm) {
        float min = rng.lower;
        float max = Math.max(min, rng.upper);
        float base = CamState.ZOOM_BASE;
        if (min < 0.999f) {
            if (norm <= base) {
                float t = Math.max(0f, norm) / base;
                return (float) (min * Math.pow(1f / min, t));
            }
            float t = Math.min(1f, (norm - base) / (1f - base));
            return (float) Math.pow(max, t);
        }
        if (norm <= base) {
            return min;
        }
        float t = Math.min(1f, (norm - base) / (1f - base));
        return (float) (min * Math.pow(max / min, t));
    }

    void applyZoom() {
        if (camera == null || params == null || zoomRatios == null || zoomRatios.isEmpty()) {
            return;
        }
        float r = zoomRatioFor(zoomRange(), CamState.zoomNorm);
        int want = Math.round(r * 100);
        int best = 0;
        int diff = Integer.MAX_VALUE;
        for (int i = 0; i < zoomRatios.size(); i++) {
            int d = Math.abs(zoomRatios.get(i) - want);
            if (d < diff) {
                diff = d;
                best = i;
            }
        }
        try {
            params.setZoom(best);
            camera.setParameters(params);
        } catch (Throwable ignored) {
        }
    }

    String zoomLabel() {
        if (camera == null || zoomRatios == null || zoomRatios.isEmpty()) {
            return "1.0x";
        }
        return String.format(Locale.US, "%.1fx", zoomRatioFor(zoomRange(), CamState.zoomNorm));
    }

    void applyExposure() {
        if (camera == null || params == null || expCompMax <= expCompMin) {
            return;
        }
        int idx = Math.round(expCompMin + CamState.expNorm * (expCompMax - expCompMin));
        idx = Math.max(expCompMin, Math.min(expCompMax, idx));
        try {
            params.setExposureCompensation(idx);
            camera.setParameters(params);
        } catch (Throwable ignored) {
        }
    }

    String exposureLabel() {
        if (camera == null || expCompMax <= expCompMin) {
            return "0.0";
        }
        int idx = Math.round(expCompMin + CamState.expNorm * (expCompMax - expCompMin));
        return String.format(Locale.US, "%+.1f", idx * expCompStep);
    }

    private void applyManualExposure() {
        if (!CamState.manualExposure()) {
            return;
        }
        // Camera1 has no standard shutter/ISO setters; some HALs accept these
        // vendor keys. Best effort only — AE compensation still works.
        try {
            params.set("iso", String.valueOf(CamState.exposureIso()));
            long ns = CamState.exposureNs();
            String speed = String.format(Locale.US, "%.6f", ns / 1_000_000_000d);
            params.set("shutter-speed", speed);
        } catch (Throwable ignored) {
        }
    }

    void applyFlash() {
        if (camera == null || params == null) {
            return;
        }
        List<String> modes = params.getSupportedFlashModes();
        if (modes == null) {
            return;
        }
        String want;
        switch (CamState.flash) {
            case 1:
                want = Camera.Parameters.FLASH_MODE_ON;
                break;
            case 2:
                want = Camera.Parameters.FLASH_MODE_AUTO;
                break;
            default:
                want = Camera.Parameters.FLASH_MODE_OFF;
        }
        if (!modes.contains(want)) {
            want = Camera.Parameters.FLASH_MODE_OFF;
        }
        if (modes.contains(want)) {
            params.setFlashMode(want);
            try {
                camera.setParameters(params);
            } catch (Throwable ignored) {
            }
        }
    }

    // --------------------------------------------------------------- capture

    void capturePhoto(final boolean mirror) {
        if (camera == null) {
            cb.onError("相机尚未就绪");
            return;
        }
        final String name = "VRCam_" + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
                .format(new Date()) + ".jpg";
        final boolean plain = CamState.filterIdx == 0 && CamState.lutIdx < 0
                && !mirror && !ShotMeta.frame && CamState.captureRes < 4;
        try {
            camera.takePicture(null, null, (data, cam) -> io.execute(() -> {
                try {
                    if (plain) {
                        writeJpeg(name, data);
                    } else {
                        Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length);
                        if (bmp == null) {
                            throw new IOException("解码照片失败");
                        }
                        Bitmap out = render(bmp, displayOrientation, mirror, CamState.filterIdx);
                        bmp.recycle();
                        int[] want = presetTarget();
                        if (CamState.lutIdx >= 0) {
                            Lut lut = LutStore.get(CamState.lutIdx);
                            if (lut != null) {
                                Bitmap graded = lut.apply(out, CamState.lutStrength);
                                out.recycle();
                                out = graded;
                            }
                        }
                        if (ShotMeta.frame) {
                            Bitmap framed = null;
                            if (want != null) {
                                try {
                                    framed = PhotoFrame.compose(out, want[0], want[1]);
                                } catch (Throwable t) {
                                    Log.w("VRCamFrame", "target failed, falling back", t);
                                }
                                if (framed == null && want[0] > 7680) {
                                    try {
                                        framed = PhotoFrame.compose(out, 7680, 4320);
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                            if (framed == null) {
                                try {
                                    framed = PhotoFrame.compose(out);
                                } catch (Throwable t) {
                                    Log.e("VRCamFrame", "frame failed", t);
                                }
                            }
                            if (framed != null) {
                                out.recycle();
                                out = framed;
                            }
                        } else if (want != null) {
                            out = scaleTo(out, want[0], want[1]);
                        }
                        writeJpeg(name, out);
                        out.recycle();
                    }
                    main.post(() -> cb.onSaved("Pictures/VRCam"));
                } catch (Exception e) {
                    Log.e("VRCamError", "save failed", e);
                    main.post(() -> cb.onError("保存失败: " + e.getMessage()));
                } finally {
                    main.post(() -> {
                        try {
                            if (camera != null && recorder == null) {
                                camera.startPreview();
                            }
                        } catch (Throwable ignored) {
                        }
                    });
                }
            }));
        } catch (Exception e) {
            cb.onError("拍照失败: " + e.getMessage());
        }
    }

    private void writeJpeg(String name, byte[] data) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Images.Media.DISPLAY_NAME, name);
            cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            cv.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/VRCam");
            cv.put(MediaStore.Images.Media.IS_PENDING, 1);
            Uri uri = ctx.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) {
                throw new IOException("无法创建照片文件");
            }
            OutputStream os = ctx.getContentResolver().openOutputStream(uri);
            if (os == null) {
                throw new IOException("无法写入照片文件");
            }
            os.write(data);
            os.close();
            ContentValues done = new ContentValues();
            done.put(MediaStore.Images.Media.IS_PENDING, 0);
            ctx.getContentResolver().update(uri, done, null, null);
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_PICTURES), "VRCam");
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IOException("无法创建 Pictures/VRCam 目录");
            }
            File out = new File(dir, name);
            FileOutputStream fos = new FileOutputStream(out);
            fos.write(data);
            fos.close();
            android.media.MediaScannerConnection.scanFile(ctx,
                    new String[]{out.getAbsolutePath()}, new String[]{"image/jpeg"}, null);
        }
    }

    private void writeJpeg(String name, Bitmap bmp) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        if (!bmp.compress(Bitmap.CompressFormat.JPEG, 95, bos)) {
            throw new IOException("JPEG 编码失败");
        }
        writeJpeg(name, bos.toByteArray());
    }

    /** Target picture size for the 8K / 16K presets, null for the normal ones. */
    private int[] presetTarget() {
        if (CamState.captureRes < 4) {
            return null;
        }
        return CamState.resSize(CamState.captureRes);
    }

    private Bitmap scaleTo(Bitmap b, int w, int h) {
        try {
            Bitmap sc = Bitmap.createScaledBitmap(b, w, h, true);
            if (sc != b) {
                b.recycle();
            }
            return sc;
        } catch (Throwable t) {
            Log.w("VRCamUpscale", "scale " + w + "x" + h + " failed: " + t);
            return b;
        }
    }

    private Bitmap render(Bitmap src, int rotation, boolean mirror, int filter) {
        Matrix m = new Matrix();
        m.postRotate(rotation);
        if (mirror) {
            m.postScale(-1f, 1f);
        }
        RectF bounds = new RectF(0, 0, src.getWidth(), src.getHeight());
        m.mapRect(bounds);
        m.postTranslate(-bounds.left, -bounds.top);

        int w = Math.max(1, Math.round(bounds.width()));
        int h = Math.max(1, Math.round(bounds.height()));
        Bitmap dst = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(dst);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        if (filter > 0) {
            paint.setColorFilter(new ColorMatrixColorFilter(colorMatrix(filter)));
        }
        canvas.drawBitmap(src, m, paint);
        return dst;
    }

    private ColorMatrix colorMatrix(int filter) {
        ColorMatrix cm = new ColorMatrix();
        switch (filter) {
            case 1:
                cm.setSaturation(0f);
                break;
            case 2:
                cm.setScale(1.10f, 1.02f, 0.88f, 1f);
                break;
            case 3:
                cm.setScale(0.92f, 1.00f, 1.12f, 1f);
                break;
            case 4:
                cm.setSaturation(0.85f);
                ColorMatrix contrast = new ColorMatrix(new float[]{
                        0.92f, 0, 0, 0, 12,
                        0, 0.92f, 0, 0, 8,
                        0, 0, 0.90f, 0, 4,
                        0, 0, 0, 1, 0});
                cm.postConcat(contrast);
                break;
            default:
                break;
        }
        return cm;
    }

    // ---------------------------------------------------------------- record

    boolean startRecording() {
        if (camera == null || previewSurface == null) {
            cb.onError("视频模式尚未就绪");
            return false;
        }
        if (recorder != null) {
            return true;
        }
        final String name = "VRCam_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .format(new Date()) + ".mp4";
        MediaRecorder mr = new MediaRecorder();
        try {
            camera.unlock();
            mr.setCamera(camera);
            mr.setAudioSource(CamState.audioGranted ? MediaRecorder.AudioSource.MIC
                    : MediaRecorder.AudioSource.DEFAULT);
            mr.setVideoSource(MediaRecorder.VideoSource.CAMERA);
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            mr.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            mr.setVideoFrameRate(30);
            mr.setVideoEncodingBitRate(8_000_000);
            mr.setOrientationHint(displayOrientation);
            mr.setPreviewDisplay(new Surface(previewSurface));
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Video.Media.DISPLAY_NAME, name);
                cv.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
                cv.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/VRCam");
                cv.put(MediaStore.Video.Media.IS_PENDING, 1);
                recordingUri = ctx.getContentResolver().insert(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv);
                if (recordingUri == null) {
                    throw new IOException("无法创建视频文件");
                }
                mr.setOutputFile(ctx.getContentResolver()
                        .openFileDescriptor(recordingUri, "w").getFileDescriptor());
                recordingFile = null;
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_MOVIES), "VRCam");
                if (!dir.exists() && !dir.mkdirs()) {
                    throw new IOException("无法创建 Movies/VRCam 目录");
                }
                recordingFile = new File(dir, name);
                recordingUri = null;
                mr.setOutputFile(recordingFile.getAbsolutePath());
            }
            mr.setOnErrorListener((r, what, extra) -> {
                Log.e("VRCamError", "MediaRecorder error " + what + "/" + extra);
                main.post(() -> {
                    releaseRecorder();
                    CamState.recording = false;
                    cb.onError("录制失败，已停止 (" + what + ")");
                });
            });
            mr.prepare();
            mr.start();
            recorder = mr;
            CamState.recording = true;
            return true;
        } catch (Throwable t) {
            Log.e("VRCamError", "startRecording failed", t);
            releaseRecorder();
            closeCamera();
            bind();
            CamState.recording = false;
            cb.onError("无法开始录制: " + t.getClass().getSimpleName());
            return false;
        }
    }

    void stopRecording() {
        if (recorder != null) {
            try {
                recorder.stop();
                if (recordingUri != null) {
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.Video.Media.IS_PENDING, 0);
                    ctx.getContentResolver().update(recordingUri, done, null, null);
                } else if (recordingFile != null) {
                    android.media.MediaScannerConnection.scanFile(ctx,
                            new String[]{recordingFile.getAbsolutePath()},
                            new String[]{"video/mp4"}, null);
                }
                main.post(() -> cb.onSaved("Movies/VRCam"));
            } catch (Throwable t) {
                Log.e("VRCamError", "stopRecording failed", t);
                main.post(() -> cb.onError("录制失败，已停止"));
            }
        }
        releaseRecorder();
        CamState.recording = false;
        closeCamera();
        bind();
    }

    private void releaseRecorder() {
        if (recorder != null) {
            try {
                recorder.reset();
            } catch (Throwable ignored) {
            }
            try {
                recorder.release();
            } catch (Throwable ignored) {
            }
            recorder = null;
        }
        recordingFile = null;
        recordingUri = null;
        try {
            if (camera != null) {
                camera.lock();
            }
        } catch (Throwable ignored) {
        }
    }

    // --------------------------------------------------------------- cleanup

    private void closeCamera() {
        if (camera != null) {
            try {
                camera.stopPreview();
            } catch (Throwable ignored) {
            }
            try {
                camera.release();
            } catch (Throwable ignored) {
            }
            camera = null;
        }
        params = null;
    }

    void release() {
        releaseRecorder();
        closeCamera();
        io.shutdown();
    }
}
