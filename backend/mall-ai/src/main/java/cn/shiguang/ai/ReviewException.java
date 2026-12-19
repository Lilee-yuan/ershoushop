package cn.shiguang.ai;

import java.util.Map;

/** 步骤判定需要人工介入：引擎捕获后保存断点（state + nextStepIndex），任务转 REVIEW。 */
class ReviewException extends RuntimeException {
    private final String reason;
    private final Map<String, Object> data;

    ReviewException(String reason, String message, Map<String, Object> data) {
        super(message);
        this.reason = reason;
        this.data = data == null ? Map.of() : data;
    }

    String reason() { return reason; }

    Map<String, Object> data() { return data; }
}

/** 执行租约丢失：旧执行者的写回必须中止（版本/租约条件更新影响 0 行）。 */
class LeaseLostException extends RuntimeException {
    LeaseLostException() { super("任务租约已丢失，放弃写回"); }
}
