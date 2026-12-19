package cn.shiguang.product;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.CurrentUser;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Identity;
import cn.shiguang.common.NeedLogin;
import cn.shiguang.common.Result;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/**
 * 图片上传与读取：上传需会员或运营人员登录（阶段八管理端上传图片发起 AI 管线复用本接口）；读取公开。
 * 上传仅 JPEG/PNG，重编码剥离 EXIF；资源 ID 为 32 位十六进制随机串。
 */
@RestController
class FileController {
    private static final String ID_PATTERN = "[0-9a-f]{32}";
    private final FileService service;

    FileController(FileService service) { this.service = service; }

    @NeedLogin({"MEMBER", "ADMIN", "OPERATOR"})
    @PostMapping("/api/file/upload")
    Result<?> upload(@CurrentUser Identity user, @RequestParam("file") MultipartFile file) {
        return Result.ok(service.upload(file));
    }

    /**
     * 读取原图；列表卡片可带 ?w= 取缩略图（档位 240/320/400/480/640，生成后长期缓存）。
     * 未带或宽度不在档位内时原样返回原图，保持旧客户端兼容。
     */
    @GetMapping("/api/file/{resourceId}")
    ResponseEntity<Resource> download(@PathVariable String resourceId,
                                      @RequestParam(value = "w", required = false) Integer w) {
        if (resourceId == null || !resourceId.matches(ID_PATTERN))
            throw new BusinessException(ErrorCode.INVALID);
        int width = w == null ? 0 : w;
        boolean thumbWanted = width == 240 || width == 320 || width == 400 || width == 480 || width == 640;
        for (String ext : new String[] {"jpg", "png"}) {
            Path p = service.resolve(resourceId, ext);
            if (Files.isRegularFile(p)) {
                MediaType ct = "jpg".equals(ext) ? MediaType.IMAGE_JPEG : MediaType.IMAGE_PNG;
                if (thumbWanted) {
                    Path thumb = service.resolveThumb(resourceId, ext, width);
                    if (thumb != null) {
                        p = thumb;
                        ct = MediaType.IMAGE_JPEG;
                    }
                }
                return ResponseEntity.ok()
                    .contentType(ct)
                    .cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePublic())
                    .body(new FileSystemResource(p));
            }
        }
        throw new BusinessException(ErrorCode.MISSING);
    }
}
