package cn.shiguang.common;

/** 面向小程序和运营端的统一响应。 */
public record Result<T>(int code, String message, T data) {
    public static <T> Result<T> ok(T data) {
        return new Result<>(0, "成功", data);
    }

    public static Result<Void> failure(ErrorCode error) {
        return new Result<>(error.code, error.message, null);
    }

    /** 业务异常携带的具体原因（用于审核/发布等可操作提示，不含堆栈或数据库信息）。 */
    public static Result<Void> failure(ErrorCode error, String message) {
        return new Result<>(error.code, message == null || message.isBlank() ? error.message : message, null);
    }
}
