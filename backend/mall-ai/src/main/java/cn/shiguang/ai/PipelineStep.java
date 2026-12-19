package cn.shiguang.ai;

/**
 * 管线步骤（责任链节点）：每个步骤一个独立类，新增步骤只需实现本接口并声明 taskType + order，
 * 由 PipelineRegistry 自动按 order 排序组装，不改主管线流程。
 */
interface PipelineStep {
    /** 所属任务类型：GOODS_BOOK_PIPELINE / GOODS_CLOTHING_PIPELINE。 */
    String taskType();

    /** 链内顺序（升序，从 0 开始连续）。 */
    int order();

    /** 步骤编码，落入 ai_task.steps_json 明细。 */
    String name();

    void execute(PipelineContext ctx) throws Exception;
}
