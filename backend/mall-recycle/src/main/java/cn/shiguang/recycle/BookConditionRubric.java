package cn.shiguang.recycle;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 二手图书品相清单（用户自查与管理端质检共用同一把尺子）。
 *
 * 设计目标：品相不再靠口头选一个等级，而是把可观察、可核对的事实逐项勾选，
 * 由系统按固定扣分表折算成分数与品相等级，保证同一本书在任何环节得到同一结论。
 * 规则：4 个维度必选；100 分起扣；命中“不回收”项或缺项时判为无效，不进入报价。
 */
final class BookConditionRubric {

    record Option(String code, String label, int deduction, boolean reject) {}
    record Question(String key, String label, String hint, List<Option> options) {
        Option find(String code) {
            if (code == null) return null;
            for (Option o : options) if (o.code().equals(code)) return o;
            return null;
        }
    }
    record Selection(String key, String label, String option, String optionLabel, int deduction, boolean reject) {}
    record Result(boolean valid, boolean accepted, int score, String grade, String gradeLabel,
                  String error, List<Selection> selections, List<String> defects, Map<String, String> answers) {
        /** 4 个维度是否都已作答（命中不回收项也算完成核对，只是 valid=false）。 */
        boolean complete() {
            return answers != null && answers.size() == QUESTIONS.size();
        }
    }

    static final String GRADE_LIKE_NEW = "LIKE_NEW";
    static final String GRADE_GOOD = "GOOD";
    static final String GRADE_ACCEPTABLE = "ACCEPTABLE";
    static final int MIN_RECYCLE_SCORE = 50;

    static final List<Question> QUESTIONS = List.of(
        new Question("cover", "封面封底", "观察封面、封底与书角", List.of(
            new Option("AS_NEW", "完好如新", 0, false),
            new Option("LIGHT_WEAR", "轻微磨损 / 小折痕", 5, false),
            new Option("VISIBLE_WEAR", "明显磨损 / 折痕 / 小破损", 15, false),
            new Option("DAMAGED", "撕裂 / 脱落 / 严重污损", 40, true)
        )),
        new Question("spine", "书脊", "观察书脊是否开裂、压扁或褪色", List.of(
            new Option("INTACT", "完好，字迹清晰", 0, false),
            new Option("FADED", "轻微褪色 / 压痕", 5, false),
            new Option("CRACKED", "开裂 / 破损", 15, false)
        )),
        new Question("inner", "内页与切口", "翻看内页、切口与装订", List.of(
            new Option("CLEAN", "干净完整，无划线缺页", 0, false),
            new Option("LIGHT_MARKS", "轻微泛黄或少量划线笔记", 8, false),
            new Option("HEAVY_MARKS", "明显污渍水渍或大量划线", 22, false),
            new Option("MISSING", "缺页 / 撕页 / 脱胶 / 虫蛀", 45, true)
        )),
        new Question("authenticity", "正版与完整性", "核对版权页与印刷质量", List.of(
            new Option("GENUINE", "正版，正文完整", 0, false),
            new Option("LIBRARY", "正版，有馆藏章或签名", 5, false),
            new Option("SUSPECT", "疑似盗版 / 影印 / 拼凑", 0, true)
        ))
    );

    private BookConditionRubric() {}

    /** 按清单评分：缺失项 / 命中不回收项 / 低于回收分数线均返回 valid=false 并带原因。 */
    static Result evaluate(Map<String, String> raw) {
        Map<String, String> answers = new LinkedHashMap<>();
        List<Selection> selections = new ArrayList<>();
        List<String> defects = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        int score = 100;
        String rejectReason = null;
        for (Question q : QUESTIONS) {
            String code = raw == null ? null : raw.get(q.key());
            Option opt = q.find(code);
            if (opt == null) {
                missing.add(q.label());
                continue;
            }
            answers.put(q.key(), opt.code());
            selections.add(new Selection(q.key(), q.label(), opt.code(), opt.label(), opt.deduction(), opt.reject()));
            score -= opt.deduction();
            if (opt.reject()) {
                if (rejectReason == null) rejectReason = q.label() + "：" + opt.label();
            } else if (opt.deduction() > 0) {
                defects.add(q.label() + "：" + opt.label());
            }
        }
        if (!missing.isEmpty()) {
            return new Result(false, false, 0, null, null,
                "请完成品相自查：" + String.join("、", missing), selections, defects, answers);
        }
        if (rejectReason != null) {
            return new Result(false, false, 0, null, null,
                "暂不回收（" + rejectReason + "）", selections, defects, answers);
        }
        if (score < MIN_RECYCLE_SCORE) {
            return new Result(false, false, score, null, null,
                "品相评分 " + score + " 分，低于回收标准（" + MIN_RECYCLE_SCORE + " 分）", selections, defects, answers);
        }
        String grade;
        String label;
        if (score >= 90) {
            grade = GRADE_LIKE_NEW;
            label = "几乎全新";
        } else if (score >= 70) {
            grade = GRADE_GOOD;
            label = "品相良好";
        } else {
            grade = GRADE_ACCEPTABLE;
            label = "可接受";
        }
        return new Result(true, true, score, grade, label, null, selections, defects, answers);
    }
}
