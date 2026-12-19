package cn.shiguang.product;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * 图片存储：仅接受 JPEG/PNG（magic bytes 判别，不看扩展名）。
 * 像素与大小校验防解压炸弹；解码后重编码落盘，EXIF 等元数据天然剥离。
 * 资源 ID 为 32 位十六进制随机串，文件名仅由服务端生成的 ID 拼接，杜绝路径穿越。
 */
@Service
class FileService {
    private static final long MAX_BYTES = 5 * 1024 * 1024;   // 5MB
    private static final int MIN_EDGE = 100;                 // 最小像素
    private static final int MAX_EDGE = 10000;               // 最大像素
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path storageDir;

    FileService(@Value("${file.storage-dir:.local/uploads}") String storageDir) {
        try {
            this.storageDir = Path.of(storageDir).toAbsolutePath().normalize();
            Files.createDirectories(this.storageDir);
        } catch (IOException e) {
            throw new IllegalStateException("图片存储目录不可用: " + storageDir, e);
        }
    }

    Map<String, Object> upload(MultipartFile file) {
        if (file == null || file.isEmpty()) throw new BusinessException(ErrorCode.INVALID);
        if (file.getSize() > MAX_BYTES) throw new BusinessException(ErrorCode.INVALID);

        byte[] data;
        try (var in = file.getInputStream()) {
            data = in.readNBytes((int) MAX_BYTES + 1);
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.INTERNAL);
        }
        if (data.length == 0 || data.length > MAX_BYTES) throw new BusinessException(ErrorCode.INVALID);

        String format = sniff(data);
        if (format == null) throw new BusinessException(ErrorCode.INVALID); // 仅 JPEG/PNG

        BufferedImage img;
        try {
            img = ImageIO.read(new ByteArrayInputStream(data));
        } catch (Exception e) {
            img = null;
        }
        if (img == null) throw new BusinessException(ErrorCode.INVALID);
        int w = img.getWidth(), h = img.getHeight();
        if (w < MIN_EDGE || h < MIN_EDGE || w > MAX_EDGE || h > MAX_EDGE)
            throw new BusinessException(ErrorCode.INVALID);

        // EXIF 剥离：重编码后仅保留像素数据。
        byte[] clean;
        try (var baos = new ByteArrayOutputStream()) {
            if (!ImageIO.write(img, format, baos) || baos.size() == 0 || baos.size() > MAX_BYTES)
                throw new BusinessException(ErrorCode.INTERNAL);
            clean = baos.toByteArray();
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.INTERNAL);
        }

        String resourceId = randomId();
        String ext = "JPEG".equals(format) ? "jpg" : "png";
        try {
            Files.write(storageDir.resolve(resourceId + "." + ext), clean);
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.INTERNAL);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("resourceId", resourceId);
        out.put("url", "/api/file/" + resourceId);
        out.put("contentType", "JPEG".equals(format) ? "image/jpeg" : "image/png");
        out.put("width", w);
        out.put("height", h);
        out.put("size", clean.length);
        return out;
    }

    Path resolve(String resourceId, String ext) {
        return storageDir.resolve(resourceId + "." + ext);
    }

    /**
     * 列表页缩略图：按固定档位宽度等比缩小并重编码为 JPEG，落盘缓存（storageDir/thumbs）。
     * 生成失败返回 null，调用方回退原图；同一文件并发生成时经临时文件原子替换，不会读到半截数据。
     */
    Path resolveThumb(String resourceId, String ext, int width) {
        Path source = resolve(resourceId, ext);
        if (!Files.isRegularFile(source)) return null;
        Path dir = storageDir.resolve("thumbs");
        Path target = dir.resolve(resourceId + "-w" + width + ".jpg");
        if (Files.isRegularFile(target)) return target;
        Path tmp = null;
        try {
            Files.createDirectories(dir);
            BufferedImage src = ImageIO.read(source.toFile());
            if (src == null || src.getWidth() <= 0 || src.getHeight() <= 0) return null;
            int sw = src.getWidth(), sh = src.getHeight();
            int tw = Math.min(width, sw);
            int th = Math.max(1, (int) Math.round((double) sh * tw / sw));
            BufferedImage dst = new BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = dst.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g.setColor(Color.WHITE); // PNG 透明底转 JPEG 时铺白
                g.fillRect(0, 0, tw, th);
                g.drawImage(src, 0, 0, tw, th, null);
            } finally {
                g.dispose();
            }
            byte[] bytes = encodeJpeg(dst, 0.78f);
            tmp = Files.createTempFile(dir, resourceId, ".tmp");
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return target;
        } catch (Exception e) {
            if (tmp != null) {
                try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
            }
            return null;
        }
    }

    private static byte[] encodeJpeg(BufferedImage img, float quality) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             ImageOutputStream ios = ImageIO.createImageOutputStream(baos)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(quality);
            }
            writer.setOutput(ios);
            writer.write(null, new IIOImage(img, null, null), param);
            ios.flush();
            return baos.toByteArray();
        } finally {
            writer.dispose();
        }
    }

    /** 魔数判别真实格式，忽略客户端声明的 content type。 */
    private String sniff(byte[] d) {
        if (d.length >= 3 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8 && (d[2] & 0xFF) == 0xFF)
            return "JPEG";
        if (d.length >= 8 && (d[0] & 0xFF) == 0x89 && (d[1] & 0xFF) == 0x50 && (d[2] & 0xFF) == 0x4E
            && (d[3] & 0xFF) == 0x47 && (d[4] & 0xFF) == 0x0D && (d[5] & 0xFF) == 0x0A
            && (d[6] & 0xFF) == 0x1A && (d[7] & 0xFF) == 0x0A)
            return "PNG";
        return null;
    }

    private String randomId() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder(32);
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
