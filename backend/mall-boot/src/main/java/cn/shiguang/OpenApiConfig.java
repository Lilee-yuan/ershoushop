package cn.shiguang;

import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.*;

@Configuration
@SecurityScheme(name="bearer",type=SecuritySchemeType.HTTP,scheme="bearer",bearerFormat="JWT")
class OpenApiConfig {
    @Bean
    OperationCustomizer securedOperations() {
        return (op,method) -> {
            if (method.hasMethodAnnotation(cn.shiguang.common.NeedLogin.class)
                    || method.getBeanType().isAnnotationPresent(cn.shiguang.common.NeedLogin.class)) {
                op.addSecurityItem(new io.swagger.v3.oas.models.security.SecurityRequirement().addList("bearer"));
                if (op.getParameters()!=null) op.getParameters().removeIf(p -> "user".equals(p.getName()));
            }
            return op;
        };
    }
}
