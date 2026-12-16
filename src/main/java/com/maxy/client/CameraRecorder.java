package com.maxy.client;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.WritableByteChannel;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;

import com.maxy.MaxYMod;
import com.mojang.blaze3d.pipeline.RenderTarget;

import net.minecraft.client.Minecraft;

/**
 * Films the main render target frame by frame into an ffmpeg pipe (raw BGR in, H.264 out). Each rendered frame is one
 * video frame at {@link #FPS}, whatever the game's real frame rate. Needs ffmpeg on the PATH, or
 * {@code -Dmaxy.ffmpeg=<path>}; {@code -Dmaxy.record.codec} picks the encoder (default NVENC H.264).
 */
final class CameraRecorder {
    static final int FPS = Integer.getInteger("maxy.record.fps", 60);
    private static final String FFMPEG = System.getProperty("maxy.ffmpeg", "ffmpeg");
    private static final String CODEC = System.getProperty("maxy.record.codec", "h264_nvenc");

    private final String name;
    private final Process process;
    private final WritableByteChannel out;
    private final ByteBuffer pixels;
    private final int width;
    private final int height;

    private CameraRecorder(String name, Process process, int width, int height) {
        this.name = name;
        this.process = process;
        this.out = Channels.newChannel(process.getOutputStream());
        this.pixels = ByteBuffer.allocateDirect(width * height * 3);
        this.width = width;
        this.height = height;
    }

    /** Null (logged) when ffmpeg does not start. */
    static CameraRecorder start(String name, int width, int height) {
        File dir = new File(Minecraft.getInstance().gameDirectory, "recordings");
        dir.mkdirs();
        ProcessBuilder builder = new ProcessBuilder(FFMPEG, "-hide_banner", "-loglevel", "warning", "-y",
                "-f", "rawvideo", "-pix_fmt", "bgr24", "-s", width + "x" + height, "-framerate", String.valueOf(FPS),
                "-i", "-", "-vf", "vflip,scale=trunc(iw/2)*2:trunc(ih/2)*2", "-c:v", CODEC, "-preset", "p7",
                "-rc", "vbr", "-cq", "16", "-b:v", "0", "-pix_fmt", "yuv420p",
                new File(dir, name + ".mp4").getAbsolutePath());
        builder.redirectErrorStream(true).redirectOutput(new File(dir, name + ".log"));
        try {
            return new CameraRecorder(name, builder.start(), width, height);
        } catch (IOException failure) {
            MaxYMod.LOGGER.error("[MaxYCam] ffmpeg did not start ({}): {}", FFMPEG, failure.toString());
            return null;
        }
    }

    String name() {
        return this.name;
    }

    /** Sends the frame just drawn; false when the recording cannot go on (window resized, ffmpeg gone). */
    boolean frame(RenderTarget target) {
        if (target.width != this.width || target.height != this.height) {
            MaxYMod.LOGGER.error("[MaxYCam] window resized while recording {}, stopped", this.name);
            return false;
        }
        int read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int pack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int alignment = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, target.frameBufferId);
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        this.pixels.clear();
        GL11.glReadPixels(0, 0, this.width, this.height, GL12.GL_BGR, GL11.GL_UNSIGNED_BYTE, this.pixels);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, alignment);
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pack);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
        try {
            this.pixels.rewind();
            while (this.pixels.hasRemaining()) {
                this.out.write(this.pixels);
            }
            return true;
        } catch (IOException failure) {
            MaxYMod.LOGGER.error("[MaxYCam] recording {} failed: {}", this.name, failure.toString());
            return false;
        }
    }

    /** Closes the pipe; ffmpeg finishes the file on its own. */
    void finish() {
        try {
            this.out.close();
        } catch (IOException ignored) {
            // ffmpeg already gone: its log says why.
        }
        this.process.onExit().thenAccept(done -> MaxYMod.LOGGER.info(
                "[MaxYCam] recording {} written, ffmpeg exit {}", this.name, done.exitValue()));
    }
}
