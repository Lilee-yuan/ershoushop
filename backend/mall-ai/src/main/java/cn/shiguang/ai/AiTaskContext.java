package cn.shiguang.ai;

/** 当前线程正在执行的 AI 任务上下文：让调用日志自动带上 task_id 与模板版本，无需改 Llm/Ocr 接口签名。 */
final class AiTaskContext {
    private static final ThreadLocal<Long> CURRENT = new ThreadLocal<>();
    private static final ThreadLocal<String> TEMPLATE_VERSION = new ThreadLocal<>();

    private AiTaskContext() {}

    static void set(Long taskId) { CURRENT.set(taskId); }

    static Long taskId() { return CURRENT.get(); }

    static void setTemplateVersion(String tag) { TEMPLATE_VERSION.set(tag); }

    static String templateVersion() { return TEMPLATE_VERSION.get(); }

    static void clear() {
        CURRENT.remove();
        TEMPLATE_VERSION.remove();
    }
}
