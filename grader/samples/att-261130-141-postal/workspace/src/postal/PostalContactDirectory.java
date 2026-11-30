package postal;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class PostalContactDirectory {
    public record ContactEntry(
            String departmentName,
            String centerType,
            String responsibility,
            String primaryContact,
            String alternateContact,
            String mailboxAddress) {
        public ContactEntry {
            Objects.requireNonNull(departmentName, "departmentName");
            Objects.requireNonNull(centerType, "centerType");
            Objects.requireNonNull(responsibility, "responsibility");
            Objects.requireNonNull(primaryContact, "primaryContact");
            Objects.requireNonNull(alternateContact, "alternateContact");
            Objects.requireNonNull(mailboxAddress, "mailboxAddress");
        }
    }

    public record ChangeEntry(
            LocalDateTime changedAt,
            String departmentName,
            String action,
            ContactEntry previousEntry,
            ContactEntry currentEntry) {
        public ChangeEntry {
            Objects.requireNonNull(changedAt, "changedAt");
            Objects.requireNonNull(departmentName, "departmentName");
            Objects.requireNonNull(action, "action");
        }
    }

    public record SearchResult(
            String departmentName,
            String centerType,
            String responsibility,
            String primaryContact,
            String alternateContact,
            String mailboxAddress) {
    }

    public record ConsultationGuide(
            String departmentName,
            String responsibility,
            String primaryContact,
            String mailboxAddress) {
    }

    public record OperationsGuide(
            String departmentName,
            String centerType,
            String responsibility,
            String primaryContact,
            String alternateContact,
            String mailboxAddress) {
    }

    private final List<ContactEntry> contacts;
    private final List<ChangeEntry> changeHistory;

    public PostalContactDirectory() {
        this.contacts = new ArrayList<>();
        this.changeHistory = new ArrayList<>();
    }

    public void addContact(ContactEntry entry) {
        Objects.requireNonNull(entry, "entry");
        contacts.add(entry);
        changeHistory.add(new ChangeEntry(
                LocalDateTime.now(), entry.departmentName(), "등록", null, entry));
    }

    public void updateContact(ContactEntry previousEntry, ContactEntry currentEntry) {
        Objects.requireNonNull(previousEntry, "previousEntry");
        Objects.requireNonNull(currentEntry, "currentEntry");
        int index = contacts.indexOf(previousEntry);
        if (index < 0) {
            throw new IllegalArgumentException("연락처를 찾을 수 없습니다");
        }
        contacts.set(index, currentEntry);
        changeHistory.add(new ChangeEntry(
                LocalDateTime.now(), currentEntry.departmentName(), "변경",
                previousEntry, currentEntry));
    }

    public void removeContact(ContactEntry entry) {
        Objects.requireNonNull(entry, "entry");
        if (!contacts.remove(entry)) {
            throw new IllegalArgumentException("연락처를 찾을 수 없습니다");
        }
        changeHistory.add(new ChangeEntry(
                LocalDateTime.now(), entry.departmentName(), "삭제", entry, null));
    }

    public List<ContactEntry> getContacts() {
        return List.copyOf(contacts);
    }

    public List<ChangeEntry> getChangeHistory() {
        return List.copyOf(changeHistory);
    }

    public List<ChangeEntry> getChangeHistory(String departmentName) {
        Objects.requireNonNull(departmentName, "departmentName");
        List<ChangeEntry> result = new ArrayList<>();
        for (ChangeEntry change : changeHistory) {
            if (change.departmentName().equals(departmentName)) {
                result.add(change);
            }
        }
        return List.copyOf(result);
    }

    public List<SearchResult> search(String keyword) {
        Objects.requireNonNull(keyword, "keyword");
        List<SearchResult> result = new ArrayList<>();
        for (ContactEntry entry : contacts) {
            if (matches(entry, keyword)) {
                result.add(toSearchResult(entry));
            }
        }
        return List.copyOf(result);
    }

    public List<SearchResult> searchByCenterType(String centerType) {
        Objects.requireNonNull(centerType, "centerType");
        List<SearchResult> result = new ArrayList<>();
        for (ContactEntry entry : contacts) {
            if (entry.centerType().equals(centerType)) {
                result.add(toSearchResult(entry));
            }
        }
        return List.copyOf(result);
    }

    public List<ConsultationGuide> createConsultationGuides(String keyword) {
        Objects.requireNonNull(keyword, "keyword");
        List<ConsultationGuide> guides = new ArrayList<>();
        for (ContactEntry entry : contacts) {
            if (matches(entry, keyword)) {
                guides.add(new ConsultationGuide(
                        entry.departmentName(), entry.responsibility(),
                        entry.primaryContact(), entry.mailboxAddress()));
            }
        }
        return List.copyOf(guides);
    }

    public List<OperationsGuide> createOperationsGuides(String keyword) {
        Objects.requireNonNull(keyword, "keyword");
        List<OperationsGuide> guides = new ArrayList<>();
        for (ContactEntry entry : contacts) {
            if (matches(entry, keyword)) {
                guides.add(new OperationsGuide(
                        entry.departmentName(), entry.centerType(),
                        entry.responsibility(), entry.primaryContact(),
                        entry.alternateContact(), entry.mailboxAddress()));
            }
        }
        return List.copyOf(guides);
    }

    public String formatConsultationGuide(ConsultationGuide guide) {
        Objects.requireNonNull(guide, "guide");
        return "부서: " + guide.departmentName()
                + "\n담당 업무: " + guide.responsibility()
                + "\n대표 연락처: " + guide.primaryContact()
                + "\n업무함: " + guide.mailboxAddress();
    }

    public String formatOperationsGuide(OperationsGuide guide) {
        Objects.requireNonNull(guide, "guide");
        return "부서: " + guide.departmentName()
                + "\n센터 구분: " + guide.centerType()
                + "\n담당 업무: " + guide.responsibility()
                + "\n대표 연락처: " + guide.primaryContact()
                + "\n대체 담당자: " + guide.alternateContact()
                + "\n업무함: " + guide.mailboxAddress();
    }

    public String formatSearchResult(SearchResult result) {
        Objects.requireNonNull(result, "result");
        return result.departmentName() + " | " + result.centerType()
                + " | " + result.responsibility() + " | " + result.primaryContact()
                + " | " + result.alternateContact() + " | " + result.mailboxAddress();
    }

    private boolean matches(ContactEntry entry, String keyword) {
        return entry.departmentName().contains(keyword)
                || entry.centerType().contains(keyword)
                || entry.responsibility().contains(keyword)
                || entry.primaryContact().contains(keyword)
                || entry.alternateContact().contains(keyword)
                || entry.mailboxAddress().contains(keyword);
    }

    private SearchResult toSearchResult(ContactEntry entry) {
        return new SearchResult(
                entry.departmentName(), entry.centerType(), entry.responsibility(),
                entry.primaryContact(), entry.alternateContact(), entry.mailboxAddress());
    }
}
