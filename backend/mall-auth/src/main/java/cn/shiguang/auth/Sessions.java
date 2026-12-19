package cn.shiguang.auth;

import cn.shiguang.common.*;
import com.auth0.jwt.*;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class Sessions {
    record Login(String token, String id, String role) {}
    private final Algorithm algorithm;
    private final JWTVerifier verifier;
    private final StringRedisTemplate redis;
    private final JdbcTemplate db;
    final boolean local;
    private static final DefaultRedisScript<Long> COUNT = new DefaultRedisScript<>(
        "local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],60) end; return n", Long.class);
    /** 仅本地开发默认值：固定而非随机，重启后已发 token 仍可验签通过。生产必须显式配置 JWT_SECRET。 */
    private static final String LOCAL_DEV_SECRET = "dev-only-jwt-secret-shiguang-local-2026-not-for-prod";

    Sessions(@Value("${jwt.secret:}") String secret, Environment env, StringRedisTemplate redis, JdbcTemplate db) {
        local = env.acceptsProfiles(Profiles.of("local & !prod"));
        if (secret.isBlank() && local) secret = LOCAL_DEV_SECRET;
        if (secret.isBlank() || secret.length()<32) throw new IllegalStateException("JWT_SECRET 至少 32 位");
        algorithm = Algorithm.HMAC256(secret);
        verifier = JWT.require(algorithm).withIssuer("shiguang").build();
        this.redis = redis;
        this.db = db;
    }

    void limit(String ip, String scope) {
        Long count = redis.execute(COUNT, List.of("mall:login:"+scope+":"+ip));
        if (count == null || count>10) throw new BusinessException(ErrorCode.LIMITED);
    }

    Login issue(long id, String role, String openId, long version, String sessionKey) {
        Duration ttl = role.equals("MEMBER") ? Duration.ofDays(7) : Duration.ofHours(8);
        String sid = UUID.randomUUID().toString();
        Instant now = Instant.now();
        var jwt = JWT.create().withIssuer("shiguang").withSubject(Long.toString(id)).withJWTId(sid)
            .withClaim("role",role).withClaim("version",version).withIssuedAt(now).withExpiresAt(now.plus(ttl));
        if (sessionKey!=null) {
            jwt.withClaim("memberId",Long.toString(id)).withClaim("openId",openId);
            redis.opsForValue().set("wx:session:"+id,sessionKey,ttl);
        }
        redis.opsForValue().set("mall:sid:"+sid,role,ttl);
        return new Login(jwt.sign(algorithm),Long.toString(id),role);
    }

    /** Redis 负责退出，数据库版本号使停用前的令牌在重新启用后仍然失效。 */
    Identity validate(String header) {
        if (header==null || !header.startsWith("Bearer ")) throw new BusinessException(ErrorCode.LOGIN);
        try {
            var token = verifier.verify(header.substring(7));
            String role = token.getClaim("role").asString();
            long id = Long.parseLong(token.getSubject());
            if (role==null || !role.equals(redis.opsForValue().get("mall:sid:"+token.getId())))
                throw new BusinessException(ErrorCode.LOGIN);
            Integer count = role.equals("MEMBER")
                ? db.queryForObject("SELECT COUNT(*) FROM member WHERE id=? AND status='ACTIVE' AND auth_version=?",Integer.class,id,token.getClaim("version").asLong())
                : db.queryForObject("SELECT COUNT(*) FROM admin_account WHERE id=? AND enabled AND role_code=? AND (NOT development OR ?)",Integer.class,id,role,local);
            if (count==null || count!=1) throw new BusinessException(ErrorCode.LOGIN);
            return new Identity(id,role,token.getId());
        } catch (JWTVerificationException | NumberFormatException e) {
            throw new BusinessException(ErrorCode.LOGIN);
        }
    }

    void logout(Identity user) { redis.delete("mall:sid:"+user.sessionId()); }
}
