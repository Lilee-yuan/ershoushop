package cn.shiguang.auth;

import cn.shiguang.common.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
class LoginController {
    private final JdbcTemplate db;
    private final WxApi wx;
    private final Sessions sessions;
    LoginController(JdbcTemplate db, WxApi wx, Sessions sessions) {
        this.db=db;
        this.wx=wx;
        this.sessions=sessions;
    }

    record Code(@NotBlank @Size(max=256) String code) {}

    @PostMapping("/login")
    Result<Sessions.Login> login(@Valid @RequestBody Code code, HttpServletRequest req) {
        sessions.limit(req.getRemoteAddr(),"wx");
        var s=wx.exchange(code.code());
        db.update("""
            INSERT INTO member(appid,openid,unionid,nickname) VALUES (?,?,?,'拾光会员')
            ON DUPLICATE KEY UPDATE unionid=COALESCE(unionid,?)
            """,s.appid(),s.openid(),s.unionid(),s.unionid());
        return db.queryForObject("SELECT id,status,auth_version FROM member WHERE appid=? AND openid=?",
            (rs,n) -> {
                if (!"ACTIVE".equals(rs.getString("status"))) throw new BusinessException(ErrorCode.FORBIDDEN);
                return Result.ok(sessions.issue(rs.getLong("id"),"MEMBER",s.openid(),rs.getLong("auth_version"),s.key()));
            },s.appid(),s.openid());
    }

    @NeedLogin({"MEMBER","ADMIN","OPERATOR"})
    @PostMapping("/logout")
    Result<Void> logout(@CurrentUser Identity user) {
        sessions.logout(user);
        return Result.ok(null);
    }
}
