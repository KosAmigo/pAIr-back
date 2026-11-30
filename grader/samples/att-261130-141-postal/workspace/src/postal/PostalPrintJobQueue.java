package postal;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class PostalPrintJobQueue {
    public enum Status {
        WAITING,
        PRINTING,
        ON_HOLD,
        COMPLETED
    }

    public record StatusChange(Status previousStatus, Status newStatus,
                               LocalDateTime changedAt, String note) {
        public StatusChange {
            Objects.requireNonNull(previousStatus, "Previous status is required");
            Objects.requireNonNull(newStatus, "New status is required");
            Objects.requireNonNull(changedAt, "Change time is required");
            Objects.requireNonNull(note, "Change note is required");
        }
    }

    public static final class Job {
        private final String jobId;
        private final String requestingDepartment;
        private String printer;
        private final String paperType;
        private Status status;
        private String operatorMemo;
        private final List<StatusChange> statusHistory;

        public Job(String jobId, String requestingDepartment, String printer,
                   String paperType, String operatorMemo) {
            this.jobId = requireText(jobId, "Job identifier");
            this.requestingDepartment = requireText(requestingDepartment, "Requesting department");
            this.printer = requireText(printer, "Printer");
            this.paperType = requireText(paperType, "Paper type");
            this.operatorMemo = Objects.requireNonNull(operatorMemo, "Operator memo is required");
            this.status = Status.WAITING;
            this.statusHistory = new ArrayList<>();
        }

        public String getJobId() {
            return jobId;
        }

        public String getRequestingDepartment() {
            return requestingDepartment;
        }

        public String getPrinter() {
            return printer;
        }

        public String getPaperType() {
            return paperType;
        }

        public Status getStatus() {
            return status;
        }

        public String getOperatorMemo() {
            return operatorMemo;
        }

        public void setOperatorMemo(String operatorMemo) {
            this.operatorMemo = Objects.requireNonNull(operatorMemo, "Operator memo is required");
        }

        public List<StatusChange> getStatusHistory() {
            return List.copyOf(statusHistory);
        }

        public void changeStatus(Status newStatus, String note) {
            Objects.requireNonNull(newStatus, "New status is required");
            Objects.requireNonNull(note, "Change note is required");
            statusHistory.add(new StatusChange(status, newStatus, LocalDateTime.now(), note));
            status = newStatus;
        }

        public void hold(String note) {
            changeStatus(Status.ON_HOLD, note);
        }

        public void resume(String note) {
            changeStatus(Status.WAITING, note);
        }

        public void moveToPrinter(String printer) {
            this.printer = requireText(printer, "Printer");
        }

        public String formatForQueue() {
            return "Job: " + jobId
                    + " | Department: " + requestingDepartment
                    + " | Printer: " + printer
                    + " | Paper: " + paperType
                    + " | Status: " + status
                    + " | Memo: " + operatorMemo;
        }
    }

    private final List<Job> jobs;
    private final List<Job> archivedJobs;

    public PostalPrintJobQueue() {
        jobs = new ArrayList<>();
        archivedJobs = new ArrayList<>();
    }

    public void addJob(Job job) {
        jobs.add(Objects.requireNonNull(job, "Job is required"));
    }

    public Job findJob(String jobId) {
        Objects.requireNonNull(jobId, "Job identifier is required");
        return jobs.stream()
                .filter(job -> job.getJobId().equals(jobId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Job not found: " + jobId));
    }

    public void holdJob(String jobId, String note) {
        findJob(jobId).hold(note);
    }

    public void resumeJob(String jobId, String note) {
        findJob(jobId).resume(note);
    }

    public void moveJob(String jobId, String printer) {
        findJob(jobId).moveToPrinter(printer);
    }

    public void changeJobStatus(String jobId, Status status, String note) {
        findJob(jobId).changeStatus(status, note);
    }

    public void updateJobMemo(String jobId, String memo) {
        findJob(jobId).setOperatorMemo(memo);
    }

    public List<Job> getJobs() {
        return List.copyOf(jobs);
    }

    public List<Job> getWaitingJobs() {
        return jobs.stream()
                .filter(job -> job.getStatus() == Status.WAITING)
                .toList();
    }

    public List<String> getWaitingListDisplay() {
        return getWaitingJobs().stream()
                .map(Job::formatForQueue)
                .toList();
    }

    public List<Job> getArchivedJobs() {
        return List.copyOf(archivedJobs);
    }

    public void archiveCompletedJobs() {
        List<Job> completedJobs = jobs.stream()
                .filter(job -> job.getStatus() == Status.COMPLETED)
                .toList();
        archivedJobs.addAll(completedJobs);
        jobs.removeAll(completedJobs);
    }

    private static String requireText(String value, String fieldName) {
        Objects.requireNonNull(value, fieldName + " is required");
        if (value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return value;
    }
}
