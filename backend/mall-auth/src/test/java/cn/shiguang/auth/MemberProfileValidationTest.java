package cn.shiguang.auth;

import static org.junit.jupiter.api.Assertions.*;

import jakarta.validation.Validator;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

/**
 * 会员资料头像字段校验：允许空、HTTPS 外链与站内上传文件路径（/api/file/<32位hex>），
 * 拒绝 http、脚本协议、路径穿越和其他任意相对路径。
 */
class MemberProfileValidationTest {
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private boolean valid(String avatar) {
        return validator.validate(new MemberController.Profile("拾光会员", avatar)).isEmpty();
    }

    @Test
    void avatarAcceptsEmptyHttpsAndUploadedFile() {
        assertTrue(valid(""));
        assertTrue(valid("https://cdn.example.com/avatar.png"));
        assertTrue(valid("/api/file/" + "a1b2c3d4e5f60718293a4b5c6d7e8f90"));
    }

    @Test
    void avatarRejectsUnsafeOrMalformedPaths() {
        assertFalse(valid("http://cdn.example.com/avatar.png"));
        assertFalse(valid("javascript:alert(1)"));
        assertFalse(valid("/api/file/../secret"));
        assertFalse(valid("/api/file/" + "xyz"));
        assertFalse(valid("/api/file/a1b2c3d4e5f60718293a4b5c6d7e8f90/extra"));
        assertFalse(valid("/uploads/avatar.png"));
    }
}
