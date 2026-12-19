package cn.shiguang.ai;

/** 管线任务类型常量。 */
final class PipelineTypes {
    static final String BOOK = "GOODS_BOOK_PIPELINE";
    static final String CLOTHING = "GOODS_CLOTHING_PIPELINE";
    /** 阶段九：商品内容生成（标题/描述/属性补全），按 PRODUCT:{id} 逐条独立任务。 */
    static final String CONTENT = "GOODS_CONTENT_GENERATE";

    private PipelineTypes() {}
}
