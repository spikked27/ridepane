package com.ridepane.mirror;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Surface;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Locale;

/** Encodes a MediaProjection surface as AVC without copying pixels through Java. */
final class HardwareAvcEncoder implements AutoCloseable {
    interface Listener {
        void onConfig(String codec, int width, int height);
        void onFrame(byte[] annexB, boolean key, long presentationTimeUs);
        void onError(Exception error);
    }

    private final MediaCodec codec;
    private final Surface input;
    private final Listener listener;
    private final int width;
    private final int height;
    private final Thread drain;
    private volatile boolean closed;
    private volatile int fps;
    private byte[] sps;
    private byte[] pps;
    private long fpsWindow;
    private int fpsFrames;

    HardwareAvcEncoder(int width, int height, int bitrate, Listener listener) throws Exception {
        this.listener = listener;
        MediaCodecInfo hardware = null;
        boolean supportsCbr = false;
        for (MediaCodecInfo candidate : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (!candidate.isEncoder() || !candidate.isHardwareAccelerated()) continue;
            for (String type : candidate.getSupportedTypes()) {
                if (!MediaFormat.MIMETYPE_VIDEO_AVC.equalsIgnoreCase(type)) continue;
                MediaCodecInfo.CodecCapabilities capabilities = candidate.getCapabilitiesForType(type);
                boolean surface = false;
                for (int color : capabilities.colorFormats)
                    if (color == MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface) surface = true;
                MediaCodecInfo.VideoCapabilities video = capabilities.getVideoCapabilities();
                int alignedWidth = width - width % video.getWidthAlignment();
                int alignedHeight = height - height % video.getHeightAlignment();
                if (surface && video.areSizeAndRateSupported(alignedWidth, alignedHeight, 30)) {
                    width = alignedWidth;
                    height = alignedHeight;
                    hardware = candidate;
                    supportsCbr = capabilities.getEncoderCapabilities().isBitrateModeSupported(
                            MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
                    break;
                }
            }
            if (hardware != null) break;
        }
        if (hardware == null) throw new IllegalStateException("No hardware H.264 encoder on this phone");
        this.width = width;
        this.height = height;
        codec = MediaCodec.createByCodecName(hardware.getName());
        try {
            MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
            format.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, 30f);
            // Supply another frame on an idle screen so a newly paired viewer gets a keyframe.
            format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            format.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
            if (supportsCbr) format.setInteger(MediaFormat.KEY_BITRATE_MODE,
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            input = codec.createInputSurface();
            codec.start();
        } catch (Exception error) {
            codec.release();
            throw error;
        }
        drain = new Thread(this::drainLoop, "Ridepane H.264 encoder");
        drain.setDaemon(true);
        drain.start();
    }

    Surface surface() { return input; }
    int width() { return width; }
    int height() { return height; }
    int fps() { return fps; }

    void requestKeyFrame() {
        if (closed) return;
        try {
            Bundle parameters = new Bundle();
            parameters.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            codec.setParameters(parameters);
        } catch (IllegalStateException ignored) { }
    }

    private void drainLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        try {
            while (!closed) {
                int index = codec.dequeueOutputBuffer(info, 10_000);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat format = codec.getOutputFormat();
                    ByteBuffer config = format.getByteBuffer("csd-0");
                    sps = parameterSet(config, 7);
                    pps = parameterSet(format.getByteBuffer("csd-1"), 8);
                    if (pps == null) pps = parameterSet(config, 8);
                    if (sps == null || sps.length < 4 || pps == null)
                        throw new IllegalStateException("Hardware encoder did not supply AVC parameter sets");
                    String name = String.format(Locale.US, "avc1.%02X%02X%02X", sps[1] & 255, sps[2] & 255, sps[3] & 255);
                    listener.onConfig(name, width, height);
                } else if (index >= 0) {
                    try {
                        if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            ByteBuffer output = codec.getOutputBuffer(index);
                            if (output == null) throw new IllegalStateException("Encoder output unavailable");
                            output.position(info.offset); output.limit(info.offset + info.size);
                            byte[] encoded = new byte[info.size]; output.get(encoded);
                            boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                            byte[] annexB = annexB(encoded);
                            if (key) {
                                if (sps == null || pps == null) throw new IllegalStateException("Key frame before AVC configuration");
                                ByteArrayOutputStream frame = new ByteArrayOutputStream(sps.length + pps.length + annexB.length + 8);
                                startCode(frame); frame.write(sps);
                                startCode(frame); frame.write(pps);
                                frame.write(annexB);
                                annexB = frame.toByteArray();
                            }
                            listener.onFrame(annexB, key, info.presentationTimeUs);
                            long now = SystemClock.uptimeMillis();
                            if (fpsWindow == 0) fpsWindow = now;
                            fpsFrames++;
                            if (now - fpsWindow >= 1000) {
                                fps = Math.round(fpsFrames * 1000f / (now - fpsWindow));
                                fpsFrames = 0; fpsWindow = now;
                            }
                        }
                    } finally { codec.releaseOutputBuffer(index, false); }
                }
            }
        } catch (Exception error) {
            if (!closed) listener.onError(error);
        }
    }

    private static byte[] parameterSet(ByteBuffer source, int type) {
        if (source == null) return null;
        ByteBuffer copy = source.duplicate();
        byte[] bytes = new byte[copy.remaining()]; copy.get(bytes);
        if (bytes.length == 0) return null;
        int position = 0;
        while (position < bytes.length) {
            int start = position + startCodeLength(bytes, position);
            if (start == bytes.length) break;
            int end = start + 1;
            while (end < bytes.length && startCodeLength(bytes, end) == 0) end++;
            if ((bytes[start] & 31) == type) return java.util.Arrays.copyOfRange(bytes, start, end);
            position = end;
        }
        return null;
    }

    private static int startCodeLength(byte[] data, int offset) {
        if (offset + 3 < data.length && data[offset] == 0 && data[offset + 1] == 0
                && data[offset + 2] == 0 && data[offset + 3] == 1) return 4;
        if (offset + 2 < data.length && data[offset] == 0 && data[offset + 1] == 0
                && data[offset + 2] == 1) return 3;
        return 0;
    }

    private static void startCode(ByteArrayOutputStream out) {
        out.write(0); out.write(0); out.write(0); out.write(1);
    }

    private static byte[] annexB(byte[] data) {
        if (startCodeLength(data, 0) != 0) return data;
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length + 16);
        int offset = 0;
        while (offset + 4 <= data.length) {
            int length = ((data[offset] & 255) << 24) | ((data[offset + 1] & 255) << 16)
                    | ((data[offset + 2] & 255) << 8) | (data[offset + 3] & 255);
            offset += 4;
            if (length <= 0 || length > data.length - offset)
                throw new IllegalArgumentException("Invalid AVC frame from hardware encoder");
            startCode(out); out.write(data, offset, length); offset += length;
        }
        if (offset != data.length) throw new IllegalArgumentException("Incomplete AVC frame");
        return out.toByteArray();
    }

    @Override public void close() {
        closed = true;
        try { drain.join(500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        try { codec.stop(); } catch (Exception ignored) { }
        codec.release();
        input.release();
    }
}
