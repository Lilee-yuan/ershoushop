package cn.shiguang.product;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Result;
import java.math.BigDecimal;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/** 商品公开读接口：分类、列表、搜索、详情、首页聚合。匿名可访问。 */
@RestController
@RequestMapping("/api/product")
class ProductController {
    private final ProductService service;
    ProductController(ProductService service) { this.service = service; }

    @GetMapping("/categories")
    Result<?> categories() {
        return Result.ok(service.categories());
    }

    @GetMapping("/list")
    Result<?> list(@RequestParam(defaultValue = "1") int page,
                   @RequestParam(defaultValue = "20") int size,
                   @RequestParam(required = false) String keyword,
                   @RequestParam(required = false) Long categoryId) {
        if (page < 1) page = 1;
        if (size < 1 || size > 50) size = 20;
        return Result.ok(service.list(keyword, categoryId, page, size));
    }

    /** 独立搜索端点：关键词必填，价格区间与品相筛选，排序 newest/price_asc/price_desc。 */
    @GetMapping("/search")
    Result<?> search(@RequestParam String keyword,
                    @RequestParam(required = false) BigDecimal minPrice,
                    @RequestParam(required = false) BigDecimal maxPrice,
                    @RequestParam(required = false) String grade,
                    @RequestParam(defaultValue = "newest") String sort,
                    @RequestParam(defaultValue = "1") int page,
                    @RequestParam(defaultValue = "20") int size) {
        if (keyword == null || keyword.isBlank()) throw new BusinessException(ErrorCode.INVALID);
        if (page < 1) page = 1;
        if (size < 1 || size > 50) size = 20;
        return Result.ok(service.search(keyword.trim(), minPrice, maxPrice, grade, sort, page, size));
    }

    @GetMapping("/{id}")
    Result<?> detail(@PathVariable long id) {
        return Result.ok(service.detail(id));
    }

    @GetMapping("/{id}/recommendations")
    Result<?> recommendations(@PathVariable long id) {
        return Result.ok(service.recommendations(id));
    }

    @GetMapping("/home")
    Result<?> home() {
        return Result.ok(service.home());
    }
}
