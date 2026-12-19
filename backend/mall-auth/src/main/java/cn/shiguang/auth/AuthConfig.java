package cn.shiguang.auth;

import cn.shiguang.common.*;
import jakarta.servlet.http.*;
import java.util.*;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.method.support.*;
import org.springframework.web.servlet.*;
import org.springframework.web.servlet.config.annotation.*;

@Configuration
class AuthConfig implements WebMvcConfigurer, HandlerInterceptor, HandlerMethodArgumentResolver {
    private final Sessions sessions;
    AuthConfig(Sessions sessions) { this.sessions=sessions; }

    /** 匿名可访问的接口（按匹配模式精确放行，新增公开接口须显式登记）。 */
    private static final Set<String> PUBLIC_PATHS = Set.of(
        "/api/auth/login", "/api/admin/login",
        "/api/product/categories", "/api/product/list", "/api/product/home", "/api/product/{id}",
        "/api/product/{id}/recommendations",
        "/api/product/search",
        // 商品评价为公开只读（提交评价 POST /api/review 需登录）。
        "/api/product/{id}/reviews",
        // 小程序运营位内容（首页 Banner / 公告 / 热搜词）为公开只读；管理端 /api/admin/ops/* 仍需员工登录。
        "/api/ops/content",
        // 拾光回声：近 7 天回收统计为匿名只读的聚合数据（不含会员明细），供首页信任条展示。
        "/api/ops/echo",
        // 在线估价试算不落库、不涉及会员数据，未登录也可先看预估回收价。
        "/api/recycle/estimate",
        // 图片资源公开读取；上传接口 POST /api/file/upload 需登录，不在白名单。
        "/api/file/{resourceId}",
        // 支付/退款回调由微信服务器发起，无会员 token；mock 模式下的验签隔离与真实模式验签见 PayController。
        "/api/pay/notify", "/api/pay/refund-notify");

    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**");
    }

    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        if (!(handler instanceof HandlerMethod method)) return true;
        String path = String.valueOf(req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        if (PUBLIC_PATHS.contains(path)) return true;
        Identity user = sessions.validate(req.getHeader("Authorization"));
        NeedLogin policy = method.getMethodAnnotation(NeedLogin.class);
        if (policy==null) policy=method.getBeanType().getAnnotation(NeedLogin.class);
        if (policy==null || !Arrays.asList(policy.value()).contains(user.role())
                || (path.startsWith("/api/admin/") && user.role().equals("MEMBER")))
            throw new BusinessException(ErrorCode.FORBIDDEN);
        req.setAttribute(Identity.class.getName(), user);
        return true;
    }

    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) { resolvers.add(this); }
    public boolean supportsParameter(MethodParameter p) {
        return p.hasParameterAnnotation(CurrentUser.class) && p.getParameterType()==Identity.class;
    }
    public Object resolveArgument(MethodParameter p, ModelAndViewContainer c, NativeWebRequest req, WebDataBinderFactory f) {
        return req.getAttribute(Identity.class.getName(),NativeWebRequest.SCOPE_REQUEST);
    }
}
