package cn.shiguang.ai;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import javax.imageio.*;
import javax.imageio.stream.ImageOutputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * 图片预处理工具（可选执行）：解码后重编码，天然剥离 EXIF/GPS 等元数据；超大边等比压缩。
 * 与阶段四上传接口的重编码策略一致，供 OCR / 多模态模型调用前做轻量预处理。
 */
public final class ImagePreprocessor {
    private ImagePreprocessor() {}

    /**
     * 剥离元数据并按需压缩。输出格式保持 JPEG / PNG。
     *
     * @param input   原始图片字节（JPEG/PNG）
     * @param maxEdge 最长边上限（像素），<=0 表示不缩放
     * @param quality JPEG 压缩质量 0~1（PNG 忽略）
     */
    public static byte[] stripAndCompress(byte[] input, int maxEdge, float quality) {
        try {
            BufferedImage src = ImageIO.read(new ByteArrayInputStream(input));
            if (src == null) throw new IllegalArgumentException("不支持的图片格式");
            boolean jpeg = isJpeg(input);
            BufferedImage out = src;
            int w = src.getWidth(), h = src.getHeight();
            int edge = Math.max(w, h);
            if (maxEdge > 0 && edge > maxEdge) {
                double ratio = (double) maxEdge / edge;
                int nw = Math.max(1, (int) Math.round(w * ratio));
                int nh = Math.max(1, (int) Math.round(h * ratio));
                BufferedImage scaled = new BufferedImage(nw, nh, jpeg ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = scaled.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(src, 0, 0, nw, nh, null);
                g.dispose();
                out = scaled;
            } else if (jpeg && src.getType() != BufferedImage.TYPE_INT_RGB) {
                // JPEG 不支持 alpha 通道，统一转 RGB 后再重编码。
                BufferedImage rgb = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = rgb.createGraphics();
                g.drawImage(src, 0, 0, Color.WHITE, null);
                g.dispose();
                out = rgb;
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            if (jpeg) {
                ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
                ImageWriteParam param = writer.getDefaultWriteParam();
                if (param.canWriteCompressed()) {
                    param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    param.setCompressionQuality(Math.min(1f, Math.max(0.1f, quality)));
                }
                try (ImageOutputStream ios = new MemoryCacheImageOutputStream(baos)) {
                    writer.setOutput(ios);
                    writer.write(null, new IIOImage(out, null, null), param);
                } finally {
                    writer.dispose();
                }
            } else if (!ImageIO.write(out, "png", baos)) {
                throw new IllegalStateException("PNG 编码失败");
            }
            return baos.toByteArray();
        } catch (IOException e) {
            throw new IllegalArgumentException("图片预处理失败：" + e.getMessage(), e);
        }
    }

    private static boolean isJpeg(byte[] d) {
        return d.length >= 3 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8 && (d[2] & 0xFF) == 0xFF;
    }
}
