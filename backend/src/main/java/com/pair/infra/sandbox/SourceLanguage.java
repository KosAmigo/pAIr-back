package com.pair.infra.sandbox;

import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

/** 과제 언어. 파일 확장자로 정한다. */
public enum SourceLanguage {
    JAVA("(?m)@Test", ".java"),
    PYTHON("(?m)^\\s*(?:async\\s+)?def\\s+test_", ".py"),
    CPP("(?m)^\\s*TEST(?:_F|_P)?\\s*\\(", ".cpp", ".h", ".hpp");

    private final Pattern testDeclaration;
    private final List<String> extensions;

    SourceLanguage(String testDeclaration, String... extensions) {
        this.testDeclaration = Pattern.compile(testDeclaration);
        this.extensions = List.of(extensions);
    }

    public boolean isSource(String path) {
        return extensions.stream().anyMatch(path::endsWith);
    }

    public static boolean isAnySource(String path) {
        for (SourceLanguage l : values()) if (l.isSource(path)) return true;
        return false;
    }

    /**
     * 응시자는 파일을 새로 만들 수 있으므로, paths 에는 믿을 수 있는 파일(과제 원본, 숨은 테스트)을 넘긴다.
     * 해당하는 파일이 없으면 JAVA.
     */
    public static SourceLanguage of(Collection<String> paths) {
        for (SourceLanguage l : values()) if (paths.stream().anyMatch(l::isSource)) return l;
        return JAVA;
    }

    /** 테스트 파일 한 개에 선언된 테스트 수 */
    public int countTests(String content) {
        return (int) testDeclaration.matcher(content).results().count();
    }
}
