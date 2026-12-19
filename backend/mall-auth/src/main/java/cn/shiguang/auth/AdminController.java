package cn.shiguang.auth;

import cn.shiguang.common.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin")
class AdminController implements ApplicationRunner {
    private final JdbcTemplate db;
    private final Sessions sessions;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);
    @Value("${demo.admin.password:}") String password;

    AdminController(JdbcTemplate db, Sessions sessions) {
        this.db=db;
        this.sessions=sessions;
    }

    /** 只在显式本地模式创建演示账号，生产身份由独立渠道配置。 */
    public void run(ApplicationArguments args) {
        if (!sessions.local || password.isBlank()) return;
        if (password.length()<16) throw new IllegalStateException("本地密码至少 16 位");
        db.update("""
            INSERT INTO admin_account(username,password_hash,role_code,development)
            VALUES ('local-admin',?,'ADMIN',TRUE)
            ON DUPLICATE KEY UPDATE password_hash=IF(development,?,password_hash)
            """,encoder.encode(password),encoder.encode(password));
    }

    record Credentials(@NotBlank @Size(max=64) String username,@NotBlank @Size(max=72) String password) {}
    record Account(long id, String hash, String role) {}

    @PostMapping("/login")
    Result<Sessions.Login> login(@Valid @RequestBody Credentials form, HttpServletRequest req) {
        sessions.limit(req.getRemoteAddr(),"admin");
        var accounts=db.query("SELECT id,password_hash,role_code FROM admin_account WHERE username=? AND enabled AND (NOT development OR ?)",
                (rs,n)->new Account(rs.getLong(1),rs.getString(2),rs.getString(3)),form.username(),sessions.local);
        if (accounts.isEmpty() || !encoder.matches(form.password(),accounts.get(0).hash()))
            throw new BusinessException(ErrorCode.LOGIN);
        var a=accounts.get(0);
        return Result.ok(sessions.issue(a.id(),a.role(),null,0,null));
    }

    @NeedLogin({"ADMIN","OPERATOR"})
    @GetMapping("/members")
    Result<?> members(@RequestParam(defaultValue="1") int page) {
        if (page<1 || page>1000000) throw new BusinessException(ErrorCode.INVALID);
        return Result.ok(db.queryForList("""
            SELECT CAST(id AS CHAR) AS id,nickname,member_level AS memberLevel,status
            FROM member ORDER BY id DESC LIMIT 20 OFFSET ?
            """,(page-1)*20));
    }

    record Status(@NotNull @Pattern(regexp="ACTIVE|DISABLED") String status) {}

    @NeedLogin("ADMIN")
    @PutMapping("/members/{id}/status")
    @Transactional
    public Result<Void> change(@CurrentUser Identity user,@PathVariable long id,@Valid @RequestBody Status form) {
        if (db.update("UPDATE member SET status=?,auth_version=auth_version+1 WHERE id=? AND status<>?",
                form.status(),id,form.status())==0) throw new BusinessException(ErrorCode.CONFLICT);
        db.update("INSERT INTO member_status_log(admin_id,member_id,new_status) VALUES (?,?,?)",user.id(),id,form.status());
        return Result.ok(null);
    }
}
