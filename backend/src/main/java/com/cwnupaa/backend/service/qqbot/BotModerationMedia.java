package com.cwnupaa.backend.service.qqbot;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

/** Reads image attachments only from QQ's official gateway download endpoint. */
final class BotModerationMedia {
    private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(3)).build();

    static boolean trusted(String value) {
        if (value == null || value.length() > 4096) return false;
        try {
            var uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && "multimedia.nt.qq.com.cn".equalsIgnoreCase(uri.getHost())
                    && uri.getPort() == -1 && uri.getRawUserInfo() == null && uri.getRawFragment() == null
                    && "/download".equals(uri.getRawPath());
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static String imageData(String value) {
        if (!trusted(value)) return null;
        var request = HttpRequest.newBuilder(URI.create(value)).timeout(Duration.ofSeconds(4)).GET().build();
        var pending = HTTP.sendAsync(request, SafeHttpBody.limited(3 * 1024 * 1024));
        try {
            var response = pending.get(4, TimeUnit.SECONDS);
            return response.statusCode() == 200 ? encodeImage(response.body()) : null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception unavailable) {
            return null;
        } finally {
            pending.cancel(true);
        }
    }

    static String encodeImage(byte[] bytes) throws IOException {
        BufferedImage image;
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return null;
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width<=0 || height<=0 || width>8192 || height>8192 || (long)width*height>16_000_000) return null;
                var options = reader.getDefaultReadParam();
                int sample = Math.max(1,Math.max(width,height)/1280);
                options.setSourceSubsampling(sample,sample,0,0);
                image = reader.read(0,options);
            } finally { reader.dispose(); }
        }
        double scale = Math.min(1d, 1280d / Math.max(image.getWidth(),image.getHeight()));
        int width = Math.max(1,(int)(image.getWidth()*scale));
        int height = Math.max(1,(int)(image.getHeight()*scale));
        var rgb = new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB);
        var graphics = rgb.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0,0,width,height);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(image,0,0,width,height,null);
        } finally { graphics.dispose(); }
        var output = new ByteArrayOutputStream();
        try (var imageOutput = new MemoryCacheImageOutputStream(output)) {
            if (!ImageIO.write(rgb,"jpeg",imageOutput)) return null;
        }
        return "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(output.toByteArray());
    }
}
