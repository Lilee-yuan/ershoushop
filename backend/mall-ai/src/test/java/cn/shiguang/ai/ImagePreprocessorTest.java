package cn.shiguang.ai;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 图片预处理：重编码剥离元数据、超长边压缩。 */
class ImagePreprocessorTest {
    @Test
    void stripsPngTextMetadataAndKeepsValidImage() throws Exception {
        BufferedImage img = new BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 200; x++) for (int y = 0; y < 100; y++) img.setRGB(x, y, 0x336699);
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        ImageIO.write(img, "png", raw);
        byte[] withMeta = insertTextChunk(raw.toByteArray(), "Comment", "secret-camera-meta");
        assertTrue(contains(withMeta, "secret-camera-meta"));

        byte[] clean = ImagePreprocessor.stripAndCompress(withMeta, 0, 0.8f);
        assertFalse(contains(clean, "secret-camera-meta"));
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(clean));
        assertNotNull(decoded);
        assertEquals(200, decoded.getWidth());
        assertEquals(100, decoded.getHeight());
    }

    @Test
    void scalesDownToMaxEdge() {
        BufferedImage img = new BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try {
            ImageIO.write(img, "png", raw);
        } catch (Exception e) {
            fail(e);
        }
        byte[] out = ImagePreprocessor.stripAndCompress(raw.toByteArray(), 100, 0.8f);
        try {
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(out));
            assertNotNull(decoded);
            assertEquals(100, decoded.getWidth());
            assertEquals(50, decoded.getHeight());
        } catch (Exception e) {
            fail(e);
        }
    }

    /** 在 IEND 前插入一个 tEXt 块，模拟带相机元数据的 PNG。 */
    private static byte[] insertTextChunk(byte[] png, String keyword, String text) {
        byte[] data = (keyword + "\u0000" + text).getBytes(StandardCharsets.ISO_8859_1);
        CRC32 crc = new CRC32();
        byte[] type = "tEXt".getBytes(StandardCharsets.US_ASCII);
        crc.update(type);
        crc.update(data);
        ByteBuffer chunk = ByteBuffer.allocate(4 + 4 + data.length + 4);
        chunk.putInt(data.length).put(type).put(data).putInt((int) crc.getValue());
        int iendStart = png.length - 12; // 末尾为 IEND 块：4 长度 + 4 类型 + 0 数据 + 4 CRC
        byte[] out = new byte[png.length + chunk.capacity()];
        System.arraycopy(png, 0, out, 0, iendStart);
        System.arraycopy(chunk.array(), 0, out, iendStart, chunk.capacity());
        System.arraycopy(png, iendStart, out, iendStart + chunk.capacity(), 12);
        return out;
    }

    private static boolean contains(byte[] data, String needle) {
        byte[] n = needle.getBytes(StandardCharsets.ISO_8859_1);
        outer:
        for (int i = 0; i <= data.length - n.length; i++) {
            for (int j = 0; j < n.length; j++) if (data[i + j] != n[j]) continue outer;
            return true;
        }
        return false;
    }
}
