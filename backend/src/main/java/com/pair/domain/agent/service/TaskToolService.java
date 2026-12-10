package com.pair.domain.agent.service;

import static com.pair.domain.agent.service.AgentTextService.DEFAULT_LIMIT;
import static com.pair.domain.agent.service.AgentTextService.clip;
import static com.pair.domain.agent.service.AgentTextService.optInt;
import static com.pair.domain.agent.service.AgentTextService.req;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.pair.domain.agent.dto.AgentToolDto;
import com.pair.domain.agent.dto.ReviewMaterialDto;
import com.pair.domain.agent.exception.AgentToolException;
import com.pair.domain.task.entity.DocumentPage;
import com.pair.domain.task.entity.QuestionChoice;
import com.pair.domain.task.entity.ShortAnswerKey;
import com.pair.domain.task.entity.Task;
import com.pair.domain.task.entity.TaskFile;
import com.pair.domain.task.entity.TaskQuestion;
import com.pair.domain.task.repository.DocumentPageRepository;
import com.pair.domain.task.repository.QuestionChoiceRepository;
import com.pair.domain.task.repository.ShortAnswerKeyRepository;
import com.pair.domain.task.repository.TaskDefRepository;
import com.pair.domain.task.repository.TaskFileRepository;
import com.pair.domain.task.repository.TaskQuestionRepository;
import com.pair.domain.task.repository.TaskRepository;

/** 과제 읽기 묶음(등록 도구). 운영 에이전트 4개는 안 쓴다. 수정 에이전트(예정)와 attempt-reader-test 가 쓴다. taskCode 는 과제 원본 code(응시 기록의 taskId 가 그 값). get_answer_key 는 채점·생성 전용 */
@Service
@RequiredArgsConstructor
public class TaskToolService implements AgentToolService {

    private final TaskRepository taskRepo;
    private final TaskFileRepository files;
    private final DocumentPageRepository pages;
    private final TaskQuestionRepository questions;
    private final QuestionChoiceRepository choices;
    private final ShortAnswerKeyRepository shortKeys;
    private final TaskDefRepository defs;

    @Override
    public List<AgentToolDto> tools() {
        return List.of(
                new AgentToolDto("list_task_files",
                        "List the files the candidate could see in this task (path, type, size, page count for PDFs).",
                        "{\"type\":\"object\",\"properties\":{\"taskCode\":{\"type\":\"string\"}},\"required\":[\"taskCode\"],\"additionalProperties\":false}",
                        this::listTaskFiles),
                new AgentToolDto("read_task_file",
                        "Read a task file the candidate could see. Text files come with line numbers (fromLine..toLine to limit). PDFs are read by page (page, 1-based); without page all pages are returned, truncated.",
                        "{\"type\":\"object\",\"properties\":{\"taskCode\":{\"type\":\"string\"},\"path\":{\"type\":\"string\"},\"page\":{\"type\":\"integer\",\"minimum\":1},\"fromLine\":{\"type\":\"integer\",\"minimum\":1},\"toLine\":{\"type\":\"integer\",\"minimum\":1}},\"required\":[\"taskCode\",\"path\"],\"additionalProperties\":false}",
                        this::readTaskFile),
                new AgentToolDto("get_answer_key",
                        "Get the hidden answer material of a task (hidden test/checklist files, question answers with correct choices, the planted trap and its evidence). For grading and generation only; never quote it to the candidate.",
                        "{\"type\":\"object\",\"properties\":{\"taskCode\":{\"type\":\"string\"}},\"required\":[\"taskCode\"],\"additionalProperties\":false}",
                        this::getAnswerKey));
    }

    String listTaskFiles(JsonNode args) {
        Task t = task(req(args, "taskCode"));
        List<TaskFile> list = files.findByTaskIdAndVisibilityOrderByPathAsc(t.getId(), TaskFile.VISIBLE);
        if (list.isEmpty()) return "(no files)";
        Map<Long, Long> pageCounts = new HashMap<>();
        for (Object[] row : pages.countByFiles(list.stream().map(TaskFile::getId).toList())) pageCounts.put((Long) row[0], (Long) row[1]);
        StringBuilder sb = new StringBuilder();
        for (TaskFile f : list) {
            sb.append(f.getPath()).append(" (").append(f.getMimeType()).append(", ").append(f.getSizeBytes()).append(" bytes");
            if (pageCounts.containsKey(f.getId())) sb.append(", ").append(pageCounts.get(f.getId())).append(" pages");
            sb.append(")\n");
        }
        return sb.toString().stripTrailing();
    }

    String readTaskFile(JsonNode args) {
        Task t = task(req(args, "taskCode"));
        String path = req(args, "path");
        TaskFile f = files.findByTaskIdAndPath(t.getId(), path).filter(x -> TaskFile.VISIBLE.equals(x.getVisibility()))
                .orElseThrow(() -> new AgentToolException("No such task file: " + path + ". Use list_task_files to see the files."));
        if (f.getContent() != null) return AgentTextService.numberedLines(f.getContent(), optInt(args, "fromLine"), optInt(args, "toLine"), DEFAULT_LIMIT * 2);
        List<DocumentPage> all = pages.findByTaskFileIdOrderByPageNoAsc(f.getId());
        if (all.isEmpty()) throw new AgentToolException("This file has no readable text: " + path);
        Integer page = optInt(args, "page");
        if (page != null) {
            return all.stream().filter(p -> p.getPageNo().equals(page)).findFirst().map(p -> "--- " + p.getPageNo() + "쪽 ---\n" + clip(p.getText().strip(), DEFAULT_LIMIT * 2))
                    .orElseThrow(() -> new AgentToolException("No page " + page + "; the file has pages 1.." + all.size()));
        }
        StringBuilder sb = new StringBuilder();
        for (DocumentPage p : all) sb.append("--- ").append(p.getPageNo()).append("쪽 ---\n").append(p.getText().strip()).append('\n');
        return clip(sb.toString(), DEFAULT_LIMIT * 2);
    }

    /**
     * 저장된 과제에서 검수 에이전트가 읽을 글(응시자에게 보이는 것만): 설명, 요구사항, 보이는 파일(PDF 는 쪽마다 "--- N쪽 ---"), 문항과 보기.
     * 정답 표시, 숨은 파일은 넣지 않는다. 생성 중인 초안에서는 같은 모양을 taskgen 의 ReviewMaterialService 가 만든다
     */
    public ReviewMaterialDto visibleMaterial(String taskCode) {
        Task t = task(taskCode);
        Map<String, String> out = new LinkedHashMap<>();
        out.put("task/description.md", t.getDescription() == null ? "" : t.getDescription());
        out.put("task/requirements.md", t.getRequirements() == null ? "" : t.getRequirements());
        for (TaskFile f : files.findByTaskIdAndVisibilityOrderByPathAsc(t.getId(), TaskFile.VISIBLE)) {
            if (f.getContent() != null) {
                out.put(f.getPath(), f.getContent());
                continue;
            }
            StringBuilder sb = new StringBuilder();
            for (DocumentPage p : pages.findByTaskFileIdOrderByPageNoAsc(f.getId())) sb.append("--- ").append(p.getPageNo()).append("쪽 ---\n").append(p.getText().strip()).append('\n');
            if (!sb.isEmpty()) out.put(f.getPath(), sb.toString());
        }
        StringBuilder qs = new StringBuilder();
        for (TaskQuestion q : questions.findByTaskIdAndStageOrderBySeqAsc(t.getId(), "TASK")) {
            qs.append("[문항 ").append(q.getSeq()).append("] ").append(q.getContent().strip()).append('\n');
            for (QuestionChoice c : choices.findByQuestionIdOrderByIdAsc(q.getId())) qs.append("  보기").append(c.getSeq()).append(' ').append(c.getContent().strip()).append('\n');
        }
        if (!qs.isEmpty()) out.put("task/questions.md", qs.toString());
        return new ReviewMaterialDto(out);
    }

    String getAnswerKey(JsonNode args) {
        String code = req(args, "taskCode");
        Task t = task(code);
        StringBuilder sb = new StringBuilder();
        List<TaskFile> hidden = files.findByTaskIdAndVisibilityOrderByPathAsc(t.getId(), TaskFile.HIDDEN);
        if (!hidden.isEmpty()) {
            sb.append("## Hidden files\n");
            for (TaskFile f : hidden) sb.append("### ").append(f.getPath()).append('\n').append(clip(f.getContent() == null ? "(binary)" : f.getContent(), 4000)).append('\n');
        }
        List<TaskQuestion> qs = questions.findByTaskIdAndStageOrderBySeqAsc(t.getId(), "TASK");
        if (!qs.isEmpty()) {
            sb.append("## Questions\n");
            for (TaskQuestion q : qs) {
                sb.append("Q").append(q.getSeq()).append(" [").append(q.getQuestionType()).append(q.getPoints() == null ? "" : ", " + q.getPoints() + " pts").append("] ").append(q.getContent().strip()).append('\n');
                for (QuestionChoice c : choices.findByQuestionIdOrderByIdAsc(q.getId())) {
                    sb.append("  ").append(c.isCorrect() ? "[correct] " : "[wrong]   ").append(c.getSeq()).append(". ").append(c.getContent().strip()).append('\n');
                }
                var accepted = shortKeys.findByQuestionIdOrderByIdAsc(q.getId());
                if (!accepted.isEmpty()) sb.append("  accepted answers: ").append(accepted.stream().map(ShortAnswerKey::getAccepted).collect(Collectors.joining(" | "))).append('\n');
            }
        }
        String trap = null;
        try {
            trap = defs.trapNotes(code);
        } catch (RuntimeException e) {
        }
        if (trap != null) sb.append(trap);
        if (sb.isEmpty()) return "(this task has no hidden answer material)";
        return clip(sb.toString().stripTrailing(), DEFAULT_LIMIT * 2);
    }

    private Task task(String code) {
        return taskRepo.findByCode(code).filter(t -> t.getParentTaskId() == null)
                .orElseThrow(() -> new AgentToolException("Task not found: " + code + " (use the original task code)"));
    }
}
