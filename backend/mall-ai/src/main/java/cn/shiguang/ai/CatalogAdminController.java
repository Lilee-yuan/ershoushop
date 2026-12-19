package cn.shiguang.ai;

import cn.shiguang.common.CurrentUser;
import cn.shiguang.common.Identity;
import cn.shiguang.common.NeedLogin;
import cn.shiguang.common.Result;
import org.springframework.web.bind.annotation.*;

/**
 * 阶段十三 · 管理端商品管理接口（员工登录 ADMIN/OPERATOR）：
 *  - 商品列表/详情（含上架前检查清单）：/api/admin/products
 *  - 保存资料（分类/主图/售价/服装属性；标题描述变化转待审内容）
 *  - 审核通过、上架/重新上架/发布内容修订、下架、图书库存盘点
 *  - 分类维护：/api/admin/categories（只维护图书/服装大类下的子分类）
 */
@RestController
@RequestMapping("/api/admin")
@NeedLogin({"ADMIN", "OPERATOR"})
class CatalogAdminController {
    private final CatalogAdminService catalog;

    CatalogAdminController(CatalogAdminService catalog) { this.catalog = catalog; }

    @GetMapping("/products")
    Result<?> list(@RequestParam(required = false) String status,
                   @RequestParam(required = false) String type,
                   @RequestParam(required = false) Long categoryId,
                   @RequestParam(required = false) String keyword,
                   @RequestParam(defaultValue = "1") int page,
                   @RequestParam(defaultValue = "20") int size) {
        return Result.ok(catalog.list(status, type, categoryId, keyword, page, size));
    }

    @GetMapping("/products/{id}")
    Result<?> detail(@PathVariable long id) {
        return Result.ok(catalog.detail(id));
    }

    /** 保存资料：分类/主图/划线价/售价/图书 SKU 售价/服装属性与瑕疵直接生效；标题/描述变化转待审内容。 */
    @PutMapping("/products/{id}")
    Result<?> update(@PathVariable long id, @RequestBody CatalogAdminService.UpdateReq req, @CurrentUser Identity user) {
        return Result.ok(catalog.update(id, req, user.id()));
    }

    /** 审核通过当前待审内容版本（标题/描述）。 */
    @PostMapping("/products/{id}/approve")
    Result<?> approve(@PathVariable long id, @CurrentUser Identity user) {
        return Result.ok(catalog.approve(id, user.id()));
    }

    /** 上架 / 重新上架 / 发布已审核的内容修订（含商品级校验与主张核实）。 */
    @PostMapping("/products/{id}/publish")
    Result<?> publish(@PathVariable long id, @CurrentUser Identity user) {
        return Result.ok(catalog.publishNow(id, user.id()));
    }

    /** 下架在售商品（已生成订单不受影响，可稍后重新上架）。 */
    @PostMapping("/products/{id}/off-shelf")
    Result<?> offShelf(@PathVariable long id, @CurrentUser Identity user) {
        return Result.ok(catalog.takeOffShelf(id, user.id()));
    }

    /** 图书 SKU 库存盘点调整（正数补录、负数报损；调整后不能为负）。 */
    @PostMapping("/products/{id}/stock-adjust")
    Result<?> adjustStock(@PathVariable long id, @RequestBody CatalogAdminService.StockAdjustReq req,
                          @CurrentUser Identity user) {
        return Result.ok(catalog.adjustStock(id, req, user.id()));
    }

    @GetMapping("/categories")
    Result<?> categories() {
        return Result.ok(catalog.categories());
    }

    @PostMapping("/categories")
    Result<?> createCategory(@RequestBody CatalogAdminService.CategoryReq req) {
        return Result.ok(catalog.createCategory(req));
    }

    @PutMapping("/categories/{id}")
    Result<?> renameCategory(@PathVariable long id, @RequestBody CatalogAdminService.CategoryReq req) {
        return Result.ok(catalog.renameCategory(id, req));
    }

    @DeleteMapping("/categories/{id}")
    Result<?> deleteCategory(@PathVariable long id) {
        return Result.ok(catalog.deleteCategory(id));
    }
}
