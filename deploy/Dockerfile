# syntax=docker/dockerfile:1.7
# 阶段十一 · 后端镜像优化：多阶段构建 + 依赖预热 + Spring Boot 分层（layers）缓存。
# 变更源码时仅重建 application 层；依赖不变时 dependencies 层完全命中缓存。

# ---------- 1) 构建阶段：先仅复制 POM 预热 Maven 依赖缓存，再复制源码打包 ----------
FROM maven:3.9-eclipse-temurin-17 AS builder
WORKDIR /build
COPY backend/pom.xml ./
COPY backend/mall-common/pom.xml mall-common/pom.xml
COPY backend/mall-auth/pom.xml mall-auth/pom.xml
COPY backend/mall-product/pom.xml mall-product/pom.xml
COPY backend/mall-trade/pom.xml mall-trade/pom.xml
COPY backend/mall-recycle/pom.xml mall-recycle/pom.xml
COPY backend/mall-ai/pom.xml mall-ai/pom.xml
COPY backend/mall-boot/pom.xml mall-boot/pom.xml
RUN mvn -B -ntp -q -DskipTests dependency:go-offline || true
COPY backend/ .
RUN mvn -B -ntp -q clean package -DskipTests

# ---------- 2) 分层提取：dependencies / spring-boot-loader / snapshot-dependencies / application ----------
FROM eclipse-temurin:17-jre AS layers
WORKDIR /app
COPY --from=builder /build/mall-boot/target/mall-boot-1.0-SNAPSHOT.jar app.jar
RUN java -Djarmode=layertools -jar app.jar extract

# ---------- 3) 运行阶段：非 root、时区数据、curl 仅用于 HEALTHCHECK ----------
FROM eclipse-temurin:17-jre
WORKDIR /app
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl tzdata \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system app && useradd --system --gid app --home /app app \
    && mkdir -p /app/uploads /app/logs && chown -R app:app /app
ENV TZ=Asia/Shanghai \
    JAVA_OPTS="-XX:MaxRAMPercentage=75 -Dfile.encoding=UTF-8"
USER app
COPY --from=layers --chown=app:app /app/dependencies/ ./
COPY --from=layers --chown=app:app /app/spring-boot-loader/ ./
COPY --from=layers --chown=app:app /app/snapshot-dependencies/ ./
COPY --from=layers --chown=app:app /app/application/ ./
EXPOSE 8080
# 生产（prod profile）下业务端口 8080 仅由 nginx 反代访问，管理端口 8082 仅内网供 Prometheus 抓取。
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS org.springframework.boot.loader.launch.JarLauncher"]
