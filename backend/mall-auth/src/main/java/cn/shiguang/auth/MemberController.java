package cn.shiguang.auth;

import cn.shiguang.common.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@NeedLogin
@RestController
@RequestMapping("/api/member")
class MemberController {
    private final JdbcTemplate db;
    MemberController(JdbcTemplate db) {this.db=db;}

    record Profile(@NotBlank @Size(max=80) String nickname,
                   @Size(max=512) @Pattern(regexp="^$|https://[^\\s]+|/api/file/[0-9a-f]{32}") String avatar) {}

    @GetMapping("/me")
    Result<?> me(@CurrentUser Identity user) {
        return Result.ok(db.queryForMap("""
            SELECT CAST(id AS CHAR) AS id,nickname,avatar,member_level AS memberLevel,
            (SELECT COUNT(*) FROM order_master WHERE member_id=m.id) AS orderCount
            FROM member m WHERE id=?
            """,user.id()));
    }

    @PutMapping("/profile")
    Result<?> update(@CurrentUser Identity user,@Valid @RequestBody Profile p) {
        db.update("UPDATE member SET nickname=?,avatar=? WHERE id=?",p.nickname().trim(),p.avatar(),user.id());
        return me(user);
    }

    record Address(@NotBlank @Size(max=60) String recipient,
                   @NotBlank @Pattern(regexp="1[3-9][0-9]{9}") String phone,
                   @NotBlank @Size(max=160) String region,
                   @NotBlank @Size(max=255) String detail,boolean isDefault) {}

    private static final String SELECT = """
        SELECT CAST(id AS CHAR) AS id,recipient,phone,region,detail,is_default AS isDefault
        FROM member_address WHERE member_id=?
        """;

    @GetMapping("/address")
    Result<?> list(@CurrentUser Identity user) {
        return Result.ok(db.queryForList(SELECT+" ORDER BY is_default DESC,id DESC",user.id()));
    }

    @GetMapping("/address/{id}")
    Result<?> one(@CurrentUser Identity user,@PathVariable long id) {
        var rows=db.queryForList(SELECT+" AND id=?",user.id(),id);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        return Result.ok(rows.get(0));
    }

    /** 串行化同一会员的地址写入，配合 default_owner 唯一约束。 */
    private void lock(long owner) {
        db.queryForObject("SELECT id FROM member WHERE id=? FOR UPDATE",Long.class,owner);
    }

    private void clear(long owner) {
        db.update("UPDATE member_address SET is_default=0 WHERE member_id=? AND is_default=1",owner);
    }

    @PostMapping("/address")
    @Transactional
    public Result<?> add(@CurrentUser Identity user,@Valid @RequestBody Address a) {
        long owner=user.id();
        lock(owner);
        boolean first=db.queryForObject("SELECT COUNT(*) FROM member_address WHERE member_id=?",Long.class,owner)==0;
        if (a.isDefault()) clear(owner);
        db.update("INSERT INTO member_address(member_id,recipient,phone,region,detail,is_default) VALUES (?,?,?,?,?,?)",
            owner,a.recipient(),a.phone(),a.region(),a.detail(),first || a.isDefault());
        return one(user,db.queryForObject("SELECT LAST_INSERT_ID()",Long.class));
    }

    @PutMapping("/address/{id}")
    @Transactional
    public Result<?> edit(@CurrentUser Identity user,@PathVariable long id,@Valid @RequestBody Address a) {
        lock(user.id());
        one(user,id);
        if (a.isDefault()) clear(user.id());
        db.update("""
            UPDATE member_address SET recipient=?,phone=?,region=?,detail=?,is_default=IF(?,1,is_default)
            WHERE member_id=? AND id=?
            """,a.recipient(),a.phone(),a.region(),a.detail(),a.isDefault(),user.id(),id);
        return one(user,id);
    }

    @PutMapping("/address/{id}/default")
    @Transactional
    public Result<?> choose(@CurrentUser Identity user,@PathVariable long id) {
        lock(user.id());
        one(user,id);
        clear(user.id());
        db.update("UPDATE member_address SET is_default=1 WHERE member_id=? AND id=?",user.id(),id);
        return one(user,id);
    }

    @DeleteMapping("/address/{id}")
    @Transactional
    public Result<Void> remove(@CurrentUser Identity user,@PathVariable long id) {
        lock(user.id());
        if (db.update("DELETE FROM member_address WHERE member_id=? AND id=?",user.id(),id)==0)
            throw new BusinessException(ErrorCode.MISSING);
        db.update("UPDATE member_address SET is_default=1 WHERE member_id=? ORDER BY is_default DESC,id DESC LIMIT 1",user.id());
        return Result.ok(null);
    }
}
