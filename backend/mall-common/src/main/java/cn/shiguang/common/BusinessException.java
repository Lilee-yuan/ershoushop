package cn.shiguang.common;

public class BusinessException extends RuntimeException {
    final ErrorCode error;

    public BusinessException(ErrorCode error) {
        super(error.message);
        this.error = error;
    }

    /** 携带具体原因的版本，错误码仍用于 HTTP 状态与客户端判定。 */
    public BusinessException(ErrorCode error, String message) {
        super(message);
        this.error = error;
    }

    /** 供跨包调用方判断错误类型（如缓存层识别 MISSING 以写入空值缓存）。 */
    public ErrorCode code() {
        return error;
    }
}
