package postal;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public final class PostalTrackingTimeline {
    public enum Stage {
        ACCEPTED,
        IN_TRANSIT,
        DELIVERED
    }

    public record ProcessingPoint(String name, String address, String contact) {
        public ProcessingPoint {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(address, "address");
            Objects.requireNonNull(contact, "contact");
        }
    }

    public record StageDetails(
            Stage stage,
            ProcessingPoint point,
            LocalDateTime processedAt,
            String description) {
        public StageDetails {
            Objects.requireNonNull(stage, "stage");
            Objects.requireNonNull(point, "point");
            Objects.requireNonNull(processedAt, "processedAt");
            Objects.requireNonNull(description, "description");
        }
    }

    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final String trackingNumber;
    private final Map<Stage, StageDetails> detailsByStage;
    private final Map<Stage, Boolean> expandedByStage;
    private Stage currentStage;
    private Stage selectedStage;

    public PostalTrackingTimeline(String trackingNumber, Stage currentStage) {
        this.trackingNumber = Objects.requireNonNull(trackingNumber, "trackingNumber");
        this.currentStage = Objects.requireNonNull(currentStage, "currentStage");
        this.selectedStage = currentStage;
        this.detailsByStage = new EnumMap<>(Stage.class);
        this.expandedByStage = new EnumMap<>(Stage.class);
        for (Stage stage : Stage.values()) {
            expandedByStage.put(stage, false);
        }
    }

    public String trackingNumber() {
        return trackingNumber;
    }

    public Stage currentStage() {
        return currentStage;
    }

    public void setCurrentStage(Stage stage) {
        currentStage = Objects.requireNonNull(stage, "stage");
    }

    public Stage selectedStage() {
        return selectedStage;
    }

    public void selectStage(Stage stage) {
        selectedStage = Objects.requireNonNull(stage, "stage");
    }

    public String statusText(Stage stage) {
        return switch (Objects.requireNonNull(stage, "stage")) {
            case ACCEPTED -> "접수";
            case IN_TRANSIT -> "이동 중";
            case DELIVERED -> "배달 완료";
        };
    }

    public String statusDescription(Stage stage) {
        return switch (Objects.requireNonNull(stage, "stage")) {
            case ACCEPTED -> "우편물이 접수되었습니다.";
            case IN_TRANSIT -> "우편물이 처리 지점 사이를 이동하고 있습니다.";
            case DELIVERED -> "우편물이 배달되었습니다.";
        };
    }

    public String iconName(Stage stage) {
        return switch (Objects.requireNonNull(stage, "stage")) {
            case ACCEPTED -> "receipt";
            case IN_TRANSIT -> "transport";
            case DELIVERED -> "delivered";
        };
    }

    public String iconDescription(Stage stage) {
        return switch (Objects.requireNonNull(stage, "stage")) {
            case ACCEPTED -> "접수 단계 아이콘";
            case IN_TRANSIT -> "이동 단계 아이콘";
            case DELIVERED -> "배달 단계 아이콘";
        };
    }

    public void setDetails(StageDetails details) {
        Objects.requireNonNull(details, "details");
        detailsByStage.put(details.stage(), details);
    }

    public Optional<StageDetails> details(Stage stage) {
        return Optional.ofNullable(detailsByStage.get(Objects.requireNonNull(stage, "stage")));
    }

    public Optional<ProcessingPoint> processingPoint(Stage stage) {
        return details(stage).map(StageDetails::point);
    }

    public Optional<String> processingTimeText(Stage stage) {
        return details(stage).map(value -> value.processedAt().format(TIME_FORMAT));
    }

    public Optional<String> detailDescription(Stage stage) {
        return details(stage).map(StageDetails::description);
    }

    public boolean isExpanded(Stage stage) {
        return expandedByStage.get(Objects.requireNonNull(stage, "stage"));
    }

    public void setExpanded(Stage stage, boolean expanded) {
        expandedByStage.put(Objects.requireNonNull(stage, "stage"), expanded);
    }

    public void toggleExpanded(Stage stage) {
        setExpanded(stage, !isExpanded(stage));
    }

    public String expansionActionText(Stage stage) {
        return isExpanded(stage) ? "상세 설명 접기" : "상세 설명 펼치기";
    }

    public Optional<Stage> previousStage(Stage stage) {
        return switch (Objects.requireNonNull(stage, "stage")) {
            case ACCEPTED -> Optional.empty();
            case IN_TRANSIT -> Optional.of(Stage.ACCEPTED);
            case DELIVERED -> Optional.of(Stage.IN_TRANSIT);
        };
    }

    public Optional<Stage> nextStage(Stage stage) {
        return switch (Objects.requireNonNull(stage, "stage")) {
            case ACCEPTED -> Optional.of(Stage.IN_TRANSIT);
            case IN_TRANSIT -> Optional.of(Stage.DELIVERED);
            case DELIVERED -> Optional.empty();
        };
    }

    public Optional<Stage> previousSelectedStage() {
        return previousStage(selectedStage);
    }

    public Optional<Stage> nextSelectedStage() {
        return nextStage(selectedStage);
    }

    public void selectPreviousStage() {
        previousSelectedStage().ifPresent(this::selectStage);
    }

    public void selectNextStage() {
        nextSelectedStage().ifPresent(this::selectStage);
    }

    public String agentSummary() {
        StringBuilder summary = new StringBuilder();
        summary.append("운송장 번호: ").append(trackingNumber);
        summary.append(" | 현재 상태: ").append(statusText(currentStage));
        summary.append(" | ").append(statusDescription(currentStage));
        details(currentStage).ifPresent(value -> {
            summary.append(" | 처리 지점: ").append(value.point().name());
            summary.append(" | 처리 시각: ").append(value.processedAt().format(TIME_FORMAT));
            summary.append(" | 상세 내용: ").append(value.description());
        });
        return summary.toString();
    }

    public Optional<String> processingPointText(Stage stage) {
        return processingPoint(stage).map(point ->
                "처리 지점: " + point.name()
                        + " | 주소: " + point.address()
                        + " | 연락처: " + point.contact());
    }
}
