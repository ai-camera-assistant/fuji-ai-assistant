package com.hermes.fujiapp;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.MeteringRectangle;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;

import java.nio.ByteBuffer;

/** 原生 Camera2 手机取景：全幅预览、捏合变焦、点按对焦、全分辨率拍照 */
public class NativeCam {
    public interface Listener {
        void onShot(byte[] jpeg);

        void onError(String msg);
    }

    private final MainActivity act;
    private final TextureView tv;
    private CameraManager mgr;
    private CameraCharacteristics ch;
    private String camId;
    private CameraDevice dev;
    private CameraCaptureSession sess;
    private ImageReader jpegReader;
    private HandlerThread th;
    private Handler h;
    private CaptureRequest.Builder prevReq;
    private float zoom = 1f, maxZoom = 1f;
    private boolean opened = false;
    private Size previewSize;
    private int sensorOrientation = 90;
    public Listener listener;

    public NativeCam(MainActivity a, TextureView t) {
        act = a;
        tv = t;
    }

    public float getMaxZoom() {
        return maxZoom;
    }

    public float getZoom() {
        return zoom;
    }

    public boolean start() {
        try {
            mgr = (CameraManager) act.getSystemService(Context.CAMERA_SERVICE);
            for (String id : mgr.getCameraIdList()) {
                CameraCharacteristics c = mgr.getCameraCharacteristics(id);
                Integer f = c.get(CameraCharacteristics.LENS_FACING);
                if (f != null && f == CameraCharacteristics.LENS_FACING_BACK) {
                    camId = id;
                    ch = c;
                    break;
                }
            }
            if (camId == null) return false;
            Float mz = ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
            maxZoom = mz == null ? 1f : mz;
            Integer so = ch.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensorOrientation = so == null ? 90 : so;
            if (act.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                return false;
            th = new HandlerThread("nativecam");
            th.start();
            h = new Handler(th.getLooper());
            mgr.openCamera(camId, st, h);
            return true;
        } catch (Exception e) {
            if (listener != null) listener.onError("相机打开失败 " + e);
            return false;
        }
    }

    private final CameraDevice.StateCallback st = new CameraDevice.StateCallback() {
        public void onOpened(CameraDevice c) {
            dev = c;
            opened = true;
            openSession();
        }

        public void onDisconnected(CameraDevice c) {
            c.close();
        }

        public void onError(CameraDevice c, int e) {
            c.close();
        }
    };

    private Size pickSize(Size[] sizes, int maxW) {
        Size best = null;
        for (Size s : sizes) {
            float ar = (float) s.getWidth() / s.getHeight();
            if (Math.abs(ar - 4f / 3f) > 0.03f) continue;
            if (s.getWidth() <= maxW && (best == null || s.getWidth() > best.getWidth())) best = s;
        }
        if (best == null) {
            for (Size s : sizes) if (s.getWidth() <= maxW && (best == null || s.getWidth() > best.getWidth())) best = s;
        }
        return best == null ? sizes[0] : best;
    }

    public int displayRotation() {
        return act.getWindowManager().getDefaultDisplay().getRotation();
    }

    public void configureTransform(int viewWidth, int viewHeight) {
        try {
            if (previewSize == null || viewWidth <= 0 || viewHeight <= 0) return;
            int rotation = displayRotation();
            android.graphics.Matrix matrix = new android.graphics.Matrix();
            android.graphics.RectF viewRect = new android.graphics.RectF(0, 0, viewWidth, viewHeight);
            android.graphics.RectF bufferRect = new android.graphics.RectF(0, 0, previewSize.getHeight(), previewSize.getWidth());
            float centerX = viewRect.centerX(), centerY = viewRect.centerY();
            if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
                bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY());
                matrix.setRectToRect(viewRect, bufferRect, android.graphics.Matrix.ScaleToFit.FILL);
                float scale = Math.max((float) viewHeight / previewSize.getHeight(), (float) viewWidth / previewSize.getWidth());
                matrix.postScale(scale, scale, centerX, centerY);
                matrix.postRotate(90 * (rotation - 2), centerX, centerY);
            } else if (rotation == Surface.ROTATION_180) {
                matrix.postRotate(180, centerX, centerY);
            }
            tv.setTransform(matrix);
        } catch (Exception e) {
        }
    }

    private void openSession() {
        try {
            CameraCharacteristics c = ch;
            android.hardware.camera2.params.StreamConfigurationMap map =
                    c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Size pv = pickSize(map.getOutputSizes(android.graphics.SurfaceTexture.class), 1440);
            previewSize = pv;
            Size js = pickSize(map.getOutputSizes(ImageFormat.JPEG), 6000);
            tv.getSurfaceTexture().setDefaultBufferSize(pv.getWidth(), pv.getHeight());
            Surface ps = new Surface(tv.getSurfaceTexture());
            jpegReader = ImageReader.newInstance(js.getWidth(), js.getHeight(), ImageFormat.JPEG, 2);
            jpegReader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                public void onImageAvailable(ImageReader r) {
                    Image img = null;
                    try {
                        img = r.acquireNextImage();
                        if (img == null) return;
                        ByteBuffer buf = img.getPlanes()[0].getBuffer();
                        byte[] data = new byte[buf.remaining()];
                        buf.get(data);
                        if (listener != null) listener.onShot(data);
                    } catch (Exception e) {
                    } finally {
                        if (img != null) img.close();
                    }
                }
            }, h);
            final Surface jsf = jpegReader.getSurface();
            dev.createCaptureSession(java.util.Arrays.asList(ps, jsf),
                    new CameraCaptureSession.StateCallback() {
                        public void onConfigured(CameraCaptureSession s) {
                            sess = s;
                            try {
                                prevReq = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                                prevReq.addTarget(ps);
                                prevReq.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                                prevReq.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON);
                                sess.setRepeatingRequest(prevReq.build(), null, h);
                            } catch (Exception e) {
                            }
                        }

                        public void onConfigureFailed(CameraCaptureSession s) {
                        }
                    }, h);
        } catch (Exception e) {
            if (listener != null) listener.onError("预览失败 " + e);
        }
    }

    public void setZoom(float z) {
        if (z < 1f) z = 1f;
        if (z > maxZoom) z = maxZoom;
        zoom = z;
        try {
            if (sess == null || prevReq == null) return;
            Rect active = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            int cw = (int) (active.width() / zoom), chh = (int) (active.height() / zoom);
            int cx = active.left + (active.width() - cw) / 2;
            int cy = active.top + (active.height() - chh) / 2;
            prevReq.set(CaptureRequest.SCALER_CROP_REGION, new Rect(cx, cy, cx + cw, cy + chh));
            sess.setRepeatingRequest(prevReq.build(), null, h);
        } catch (Exception e) {
        }
    }

    /** nx,ny 为画面内的归一化坐标（0..1） */
    public void focusAt(float nx, float ny) {
        try {
            if (sess == null || prevReq == null) return;
            Rect active = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            Rect crop = prevReq.get(CaptureRequest.SCALER_CROP_REGION);
            if (crop == null) crop = active;
            int ax = crop.left + (int) (crop.width() * nx);
            int ay = crop.top + (int) (crop.height() * ny);
            int r = Math.max(80, crop.width() / 12);
            MeteringRectangle mr = new MeteringRectangle(
                    Math.max(active.left, ax - r), Math.max(active.top, ay - r),
                    Math.min(r * 2, active.width()), Math.min(r * 2, active.height()),
                    MeteringRectangle.METERING_WEIGHT_MAX);
            prevReq.set(CaptureRequest.CONTROL_AF_REGIONS, new MeteringRectangle[]{mr});
            prevReq.set(CaptureRequest.CONTROL_AE_REGIONS, new MeteringRectangle[]{mr});
            prevReq.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO);
            prevReq.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START);
            sess.setRepeatingRequest(prevReq.build(), null, h);
            prevReq.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE);
        } catch (Exception e) {
        }
    }

    public void takePhoto() {
        try {
            if (sess == null || dev == null) return;
            CaptureRequest.Builder b = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            b.addTarget(jpegReader.getSurface());
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON);
            int rot = displayRotation();
            int degrees = rot == Surface.ROTATION_90 ? 90 : (rot == Surface.ROTATION_180 ? 180 : (rot == Surface.ROTATION_270 ? 270 : 0));
            int orient = ((sensorOrientation - degrees) % 360 + 360) % 360;
            b.set(CaptureRequest.JPEG_ORIENTATION, orient);
            Rect crop = prevReq.get(CaptureRequest.SCALER_CROP_REGION);
            if (crop != null) b.set(CaptureRequest.SCALER_CROP_REGION, crop);
            sess.capture(b.build(), null, h);
        } catch (Exception e) {
            if (listener != null) listener.onError("拍照失败 " + e);
        }
    }

    public void stop() {
        try {
            if (sess != null) sess.close();
        } catch (Exception e) {
        }
        try {
            if (dev != null) dev.close();
        } catch (Exception e) {
        }
        try {
            if (jpegReader != null) jpegReader.close();
        } catch (Exception e) {
        }
        try {
            if (th != null) th.quitSafely();
        } catch (Exception e) {
        }
        sess = null;
        dev = null;
        prevReq = null;
    }
}
