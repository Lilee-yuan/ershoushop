package cn.shiguang.common;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.context.request.WebRequest;

/** 保留框架的 HTTP 状态码，客户端不接收堆栈或数据库信息。 */
@Slf4j
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return new ResponseEntity<>(Result.failure(status.is4xxClientError()
                ? ErrorCode.INVALID : ErrorCode.INTERNAL), headers, status);
    }

    @ExceptionHandler(BusinessException.class)

    ResponseEntity<Result<Void>> business(BusinessException ex) {
        return ResponseEntity.status(ex.error.status).body(Result.failure(ex.error, ex.getMessage()));
    }

    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    Result<Void> unexpected(Exception ex) {
        log.error("请求处理失败", ex);
        return Result.failure(ErrorCode.INTERNAL);
    }
}
