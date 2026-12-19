package cn.shiguang.recycle;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 二手服装品相清单（用户自查与管理端质检共用同一把尺子）。
 *
 * 与图书清单同一套规则：4 个维度必选、100 分起扣、按固定扣分表折算分数与品相等级；
 * 缺失项或命中“不回收”项时不进入报价，避免仅凭口头自评等级定价。
 */
final class ClothingConditionRubric {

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
        new Question("fabric", "面料与表面", "检查正面、袖口与下摆的面料状态", List.of(
            new Option("PRISTINE", "干净平整，无起球污渍", 0, false),
            new Option("SLIGHT_PILLING", "轻微起球 / 浮毛 / 浅色痕迹", 8, false),
            new Option("VISIBLE_WEAR", "明显起球、褪色或污渍", 20, false),
            new Option("TORN", "破洞、撕裂或大面积污渍", 45, true)
        )),
        new Question("shape", "版型与结构", "检查领口、门襟、拉链、缝线", List.of(
            new Option("INTACT", "版型完好，拉链纽扣正常", 0, false),
            new Option("MINOR", "轻微变形 / 褶皱 / 线头", 5, false),
            new Option("VISIBLE", "明显变形、开线或五金损坏", 18, false),
            new Option("SEVERELY_DAMAGED", "严重破损、缺件或无法穿着", 45, true)
        )),
        new Question("label", "配件与水洗标", "检查吊牌、水洗标、备用扣与配件", List.of(
            new Option("COMPLETE", "水洗标清晰，配件齐全", 0, false),
            new Option("PARTIAL", "缺吊牌 / 备用扣等小配件", 6, false),
            new Option("NO_LABEL", "水洗标或主标缺失，无法核对信息", 12, false)
        )),
        new Question("authenticity", "正品与卫生", "核对品牌标识、走线与气味", List.of(
            new Option("GENUINE", "正品，无异味霉变", 0, false),
            new Option("STORAGE_ODOR", "正品，有轻微存放气味", 5, false),
            new Option("SUSPECT", "疑似仿品 / 无法确认为正品", 0, true),
            new Option("UNHYGIENIC", "明显异味、霉变或虫蛀", 45, true)
        ))
    );

    private ClothingConditionRubric() {}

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
                "请完成服装品相自查：" + String.join("、", missing), selections, defects, answers);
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
