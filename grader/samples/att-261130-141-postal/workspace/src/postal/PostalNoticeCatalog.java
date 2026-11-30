package postal;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

public class PostalNoticeCatalog {
    private final List<Notice> notices;
    private final List<Notice> archivedNotices;

    public PostalNoticeCatalog() {
        this.notices = new ArrayList<>();
        this.archivedNotices = new ArrayList<>();
    }

    public Notice createDraft(String title, String body, String department,
                              String targetScreen, Importance importance,
                              String contactName, String contactDetails) {
        Notice notice = new Notice(title, body, department, targetScreen,
                importance, contactName, contactDetails);
        notices.add(notice);
        return notice;
    }

    public void approvePublication(Notice notice, String approver) {
        Objects.requireNonNull(notice, "Notice is required");
        notice.approve(approver);
    }

    public List<Notice> getDrafts() {
        return notices.stream()
                .filter(notice -> notice.getStatus() == Status.DRAFT)
                .toList();
    }

    public List<Notice> getPublishedNotices() {
        return notices.stream()
                .filter(notice -> notice.getStatus() == Status.PUBLISHED)
                .toList();
    }

    public List<Notice> getArchivedNotices() {
        return List.copyOf(archivedNotices);
    }

    public Map<String, List<Notice>> groupPublishedByScreen() {
        return notices.stream()
                .filter(notice -> notice.getStatus() == Status.PUBLISHED)
                .collect(Collectors.groupingBy(Notice::getTargetScreen));
    }

    public List<Notice> getPublishedForScreen(String targetScreen) {
        requireText(targetScreen, "Target screen");
        return notices.stream()
                .filter(notice -> notice.getStatus() == Status.PUBLISHED)
                .filter(notice -> notice.getTargetScreen().equals(targetScreen))
                .toList();
    }

    public SearchSummary search(String keyword) {
        requireText(keyword, "Keyword");
        List<Notice> matches = notices.stream()
                .filter(notice -> notice.getTitle().contains(keyword)
                        || notice.getBody().contains(keyword)
                        || notice.getDepartment().contains(keyword))
                .toList();
        return new SearchSummary(keyword, matches);
    }

    public void archive(Notice notice) {
        Objects.requireNonNull(notice, "Notice is required");
        if (notice.getStatus() != Status.PUBLISHED || !notices.contains(notice)) {
            throw new IllegalStateException("Only published notices can be archived");
        }
        notice.markArchived();
        notices.remove(notice);
        archivedNotices.add(notice);
    }

    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " is required");
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value;
    }

    public enum Importance {
        NORMAL,
        IMPORTANT,
        URGENT
    }

    public enum Status {
        DRAFT,
        PUBLISHED,
        ARCHIVED
    }

    public static final class Notice {
        private String title;
        private String body;
        private String department;
        private String targetScreen;
        private Importance importance;
        private String contactName;
        private String contactDetails;
        private final LocalDateTime createdAt;
        private LocalDateTime publishedAt;
        private LocalDateTime archivedAt;
        private String approver;
        private Status status;

        private Notice(String title, String body, String department,
                       String targetScreen, Importance importance,
                       String contactName, String contactDetails) {
            this.title = requireText(title, "Title");
            this.body = requireText(body, "Body");
            this.department = requireText(department, "Department");
            this.targetScreen = requireText(targetScreen, "Target screen");
            this.importance = Objects.requireNonNull(importance, "Importance is required");
            this.contactName = requireText(contactName, "Contact name");
            this.contactDetails = requireText(contactDetails, "Contact details");
            this.createdAt = LocalDateTime.now();
            this.status = Status.DRAFT;
        }

        public void reviseDraft(String title, String body, String department,
                                String targetScreen, Importance importance,
                                String contactName, String contactDetails) {
            if (status != Status.DRAFT) {
                throw new IllegalStateException("Only drafts can be revised");
            }
            String checkedTitle = requireText(title, "Title");
            String checkedBody = requireText(body, "Body");
            String checkedDepartment = requireText(department, "Department");
            String checkedScreen = requireText(targetScreen, "Target screen");
            Importance checkedImportance = Objects.requireNonNull(importance, "Importance is required");
            String checkedName = requireText(contactName, "Contact name");
            String checkedDetails = requireText(contactDetails, "Contact details");
            this.title = checkedTitle;
            this.body = checkedBody;
            this.department = checkedDepartment;
            this.targetScreen = checkedScreen;
            this.importance = checkedImportance;
            this.contactName = checkedName;
            this.contactDetails = checkedDetails;
        }

        private void approve(String approver) {
            if (status != Status.DRAFT) {
                throw new IllegalStateException("Only drafts can be approved");
            }
            this.approver = requireText(approver, "Approver");
            this.publishedAt = LocalDateTime.now();
            this.status = Status.PUBLISHED;
        }

        private void markArchived() {
            this.archivedAt = LocalDateTime.now();
            this.status = Status.ARCHIVED;
        }

        public String getTitle() {
            return title;
        }

        public String getBody() {
            return body;
        }

        public String getDepartment() {
            return department;
        }

        public String getTargetScreen() {
            return targetScreen;
        }

        public Importance getImportance() {
            return importance;
        }

        public String getContactName() {
            return contactName;
        }

        public String getContactDetails() {
            return contactDetails;
        }

        public LocalDateTime getCreatedAt() {
            return createdAt;
        }

        public LocalDateTime getPublishedAt() {
            return publishedAt;
        }

        public LocalDateTime getArchivedAt() {
            return archivedAt;
        }

        public String getApprover() {
            return approver;
        }

        public Status getStatus() {
            return status;
        }
    }

    public static final class SearchSummary {
        private final String keyword;
        private final List<Notice> results;

        private SearchSummary(String keyword, List<Notice> results) {
            this.keyword = keyword;
            this.results = List.copyOf(results);
        }

        public String getKeyword() {
            return keyword;
        }

        public List<Notice> getResults() {
            return results;
        }

        public int getResultCount() {
            return results.size();
        }

        public long getPublishedCount() {
            return results.stream()
                    .filter(notice -> notice.getStatus() == Status.PUBLISHED)
                    .count();
        }

        public String formatSummary() {
            return "Search: " + keyword + ", results: " + getResultCount();
        }
    }
}
