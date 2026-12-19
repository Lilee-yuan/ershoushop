package cn.shiguang.ai;

import java.util.*;
import org.springframework.stereotype.Component;

/** 步骤注册表：按任务类型收集全部 PipelineStep，按 order 升序组成责任链。 */
@Component
class PipelineRegistry {
    private final Map<String, List<PipelineStep>> chains;

    PipelineRegistry(List<PipelineStep> steps) {
        Map<String, List<PipelineStep>> grouped = new LinkedHashMap<>();
        for (PipelineStep s : steps) grouped.computeIfAbsent(s.taskType(), k -> new ArrayList<>()).add(s);
        Map<String, List<PipelineStep>> out = new LinkedHashMap<>();
        for (var e : grouped.entrySet()) {
            List<PipelineStep> chain = new ArrayList<>(e.getValue());
            chain.sort(Comparator.comparingInt(PipelineStep::order));
            for (int i = 0; i < chain.size(); i++) {
                if (chain.get(i).order() != i) {
                    throw new IllegalStateException("管线 " + e.getKey() + " 步骤顺序不连续：" + chain.get(i).name());
                }
            }
            out.put(e.getKey(), List.copyOf(chain));
        }
        this.chains = Map.copyOf(out);
    }

    boolean supports(String taskType) { return chains.containsKey(taskType); }

    List<PipelineStep> chain(String taskType) {
        return chains.getOrDefault(taskType, List.of());
    }

    Set<String> taskTypes() { return chains.keySet(); }
}
