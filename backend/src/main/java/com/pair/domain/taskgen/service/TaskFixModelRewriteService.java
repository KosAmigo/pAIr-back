package com.pair.domain.taskgen.service;

import com.pair.global.config.TaskGenProperties;
import com.pair.infra.ai.ModelClient;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** TaskFixRewriteService 의 운영 구현: ModelClient.text 로 그 글만 다시 쓴다. 모델 이름은 설정(pair.task-fix.model)에서 읽는다 */
@Service
public class TaskFixModelRewriteService implements TaskFixRewriteService {

    static final String SYSTEM = """
            You fix ONE stored Korean text of a hiring assessment: a business document, a task description, a requirements list or a question.
            You receive numbered problems found by a reviewer and the current text. Pages are separated by a line "%s".
            Rules:
            - Fix only the listed problems. Keep everything else, the headings, the head-information block, the voice and the sentence endings exactly as they are.
            - Never add, drop or change a number, a date, a name, a unit or a fact, and never add a rule or a result the text does not already state. The numbers in your text must be exactly the numbers in the current text.
            - Never reveal an answer, a calculation step or a trap. If a problem cannot be fixed without a new fact, leave that part unchanged.
            - Return only the fixed text with the same page separators. No explanation, no code fence, and never repeat the labels "PROBLEMS:" or "CURRENT TEXT:" or any note about what you changed.
            """.formatted(PAGE_MARK) + TaskPromptService.KOREAN_STYLE;

    private static final int MAX_TOKENS = 8000;

    private final ModelClient client;
    private final TaskGenProperties props;
    private final String model;

    public TaskFixModelRewriteService(ModelClient client, TaskGenProperties props, @Value("${pair.task-fix.model:claude-sonnet-5-5}") String model) {
        this.client = client;
        this.props = props;
        this.model = model;
    }

    @Override
    public Rewritten rewrite(String instruction, String text) {
        JobCallService.checkCanceled(); // 마무리 수정 비용은 호출한 쪽이 Rewritten.cost 로 작업 비용에 더하므로 여기서는 취소만 확인한다
        ModelClient.TextResult r = client.text(model, SYSTEM, "PROBLEMS:\n" + instruction + "\n\nCURRENT TEXT:\n" + text, MAX_TOKENS, null);
        Map<String, TaskGenProperties.Price> prices = props.pricing();
        TaskGenProperties.Price p = prices == null ? null : prices.get(model);
        double cost = p == null ? 0 : (r.inputTokens() * p.input() + r.outputTokens() * p.output()) / 1_000_000.0;
        return new Rewritten(r.text(), cost);
    }
}
