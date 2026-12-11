package com.pair.domain.taskgen.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.pair.domain.agent.dto.ReviewMaterialDto;

/**
 * 일관성 에이전트가 첫 입력으로 받는 후보 쌍. 자료 전체에서 숫자와 날짜를 코드로 뽑아, 둘레 글자(같은 대상을 가리키는 말)가 겹치는데
 * 값이 다른 두 곳을 짝지어 점수순으로 낸다. 결정적이고 모델 호출이 없다(비용 0).
 * 모순이라는 뜻이 아니다: 서로 다른 대상이 우연히 비슷한 말을 쓴 경우도 들어오므로 판단은 에이전트가 두 곳을 읽고 한다
 */
final class ConsistencyCandidateService {

    static final int MAX_PAIRS = 30;
    /** 비개발은 후보 순위가 덜 날카로워(날짜가 많다) 더 많이 보여준다 */
    static final int WIDE_PAIRS = 50;
    private static final int LINE_CLIP = 140;
    private static final int HOT_GRAM = 300;
    private static final int NEAR_BUCKET = 400;

    private static final Pattern DATE = Pattern.compile("(?<!\\d)((?:19|20)\\d{2})\\s*(?:[-./]|년)\\s*(\\d{1,2})\\s*(?:[-./]|월)\\s*(\\d{1,2})(?!\\d)|(?<!\\d)(\\d{1,2})\\s*월\\s*(\\d{1,2})\\s*일");
    private static final Pattern NUMBER = Pattern.compile("(?<![A-Za-z_\\d.,-])(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?(?![\\d,]\\d)");

    private ConsistencyCandidateService() {
    }

    /** 숫자나 날짜 하나: kind 는 D(날짜) 또는 N(숫자), canon 은 비교용 값, grams 는 둘레 글자의 두 글자 조각 */
    record Token(String path, int line, char kind, String canon, String raw, String lineText, String key, Set<String> grams) {}

    /** 후보 쌍 하나 */
    record Pair(Token a, Token b, int score) {}

    /** 에이전트 첫 입력에 붙일 글. 후보가 없으면 없다고 적는다 */
    static String section(ReviewMaterialDto m) {
        return section(m, false);
    }

    /**
     * wide(비개발)이면 앞뒤 글을 양쪽 약 200자(문장 경계까지)로 넓히고, 같은 대상을 가리킬 가능성이 높은 쌍(앞뒤 글에 드문 같은 말이 둘 이상)을
     * 표시해 앞세운다. PDF 는 쪽 단위 한 줄이라 짧은 앞뒤 글로는 같은 대상인지 알 수 없기 때문이다
     */
    static String section(ReviewMaterialDto m, boolean wide) {
        List<Pair> pairs = pairs(m, wide ? WIDE_PAIRS : MAX_PAIRS, wide);
        StringBuilder sb = new StringBuilder("[Candidate pairs] (found by code: same subject words, different numbers or dates; many are NOT contradictions, so read both places before reporting)\n");
        if (pairs.isEmpty()) return sb.append("(none found; search the task texts' numbers and dates with search_text)\n").toString();
        if (wide) sb.append("Pairs marked [LIKELY SAME SUBJECT] share rare words (names, items, events) in the text around both values: judge those first.\n");
        Map<String, Integer> df = wide ? stemFrequency(tokens(m, true)) : Map.of();
        int total = wide ? tokens(m, true).size() : 0;
        int i = 1;
        for (Pair p : pairs) {
            List<String> shared = wide ? sharedWords(p.a(), p.b(), df, total) : List.of();
            sb.append(i++).append(". ").append(p.a().raw()).append(" vs ").append(p.b().raw());
            if (shared.size() >= LIKELY_WORDS) sb.append("  [LIKELY SAME SUBJECT: ").append(String.join(", ", shared)).append(']');
            sb.append('\n')
                    .append("   a) ").append(p.a().path()).append(':').append(p.a().line()).append("| ").append(p.a().lineText().strip()).append('\n')
                    .append("   b) ").append(p.b().path()).append(':').append(p.b().line()).append("| ").append(p.b().lineText().strip()).append('\n');
        }
        return sb.toString();
    }

    private static final int WIDE_CLIP = 200;
    private static final int WIDE_MIN = 100;
    private static final int LIKELY_WORDS = 2;
    private static final Pattern WORD = Pattern.compile("[\\p{L}]{3,}");

    /** 글 조각의 낱말 어근(앞 세 글자) 집합. 조사가 붙어도 같은 말로 본다 */
    private static Set<String> stems(String text) {
        Set<String> out = new HashSet<>();
        Matcher w = WORD.matcher(text.toLowerCase());
        while (w.find()) out.add(w.group().substring(0, 3));
        return out;
    }

    private static Map<String, Integer> stemFrequency(List<Token> tokens) {
        Map<String, Integer> df = new HashMap<>();
        for (Token t : tokens) for (String s : stems(t.lineText())) df.merge(s, 1, Integer::sum);
        return df;
    }

    /** 두 쪽 앞뒤 글에 함께 나오는, 자료 전체에서 흔하지 않은 말(어근). 같은 대상일 가능성의 단서 */
    private static List<String> sharedWords(Token a, Token b, Map<String, Integer> df, int total) {
        Set<String> common = stems(a.lineText());
        common.retainAll(stems(b.lineText()));
        int hot = Math.max(8, total / 5);
        return common.stream().filter(s -> df.getOrDefault(s, 0) <= hot).sorted().limit(6).toList();
    }

    static List<Pair> pairs(ReviewMaterialDto m) {
        return pairs(m, MAX_PAIRS);
    }

    static List<Pair> pairs(ReviewMaterialDto m, int limit) {
        return pairs(m, limit, false);
    }

    static List<Pair> pairs(ReviewMaterialDto m, int limit, boolean wide) {
        return rank(m, wide).stream().sorted(Comparator.comparingInt(Pair::score).reversed().thenComparing(p -> p.a().path()).thenComparingInt(p -> p.a().line()))
                .limit(limit).toList();
    }

    private static List<Pair> rank(ReviewMaterialDto m, boolean wide) {
        List<Token> tokens = tokens(m, wide);
        Map<String, List<Integer>> index = new HashMap<>();
        for (int i = 0; i < tokens.size(); i++) {
            for (String g : tokens.get(i).grams()) index.computeIfAbsent(tokens.get(i).kind() + g, k -> new ArrayList<>()).add(i);
        }
        Map<String, Integer> counts = new HashMap<>();
        for (Token t : tokens) counts.merge(t.kind() + t.canon(), 1, Integer::sum);
        Map<String, Pair> best = new HashMap<>();
        for (int i = 0; i < tokens.size(); i++) {
            Token a = tokens.get(i);
            Map<Integer, Integer> shared = new HashMap<>();
            for (String g : a.grams()) {
                List<Integer> posting = index.get(a.kind() + g);
                if (posting.size() > HOT_GRAM) continue;
                for (int j : posting) if (j > i) shared.merge(j, 1, Integer::sum);
            }
            for (var e : shared.entrySet()) {
                Token b = tokens.get(e.getKey());
                if (e.getValue() >= (a.kind() == 'D' ? 2 : 3) && comparable(a, b)) offer(best, counts, a, b, e.getValue());
            }
        }
        nearValues(tokens, counts, best);
        return new ArrayList<>(best.values());
    }

    /** 값이 자료 전체에서 한 번만 나오는 쪽을 앞세운다(같은 값이 둘 이상이면 서로 맞는 말일 가능성이 크다) */
    private static int singleton(Map<String, Integer> counts, Token a, Token b) {
        int n = counts.get(a.kind() + a.canon()) + counts.get(b.kind() + b.canon());
        return n == 2 ? 3 : 0;
    }

    private static void offer(Map<String, Pair> best, Map<String, Integer> counts, Token a, Token b, int shared) {
        int score = shared + (a.path().equals(b.path()) ? 0 : 4) + (a.path().startsWith("task/") || b.path().startsWith("task/") ? 3 : 0) + closeness(a, b) + singleton(counts, a, b);
        String id = a.kind() + (a.canon().compareTo(b.canon()) < 0 ? a.canon() + "|" + b.canon() : b.canon() + "|" + a.canon());
        Pair old = best.get(id);
        if (old == null || old.score() < score) best.put(id, new Pair(a, b, score));
    }

    /**
     * 둘레 글이 달라도 값이 서로 다른 파일에서 한두 자리만 다르면(1000 과 1003, 날짜가 같은 달 일주일 안) 후보로 낸다.
     * 사례 파일(입력, 기대 출력)은 둘레에 말이 없어 글 겹침으로는 요구사항과 짝지어지지 않기 때문이다
     */
    private static void nearValues(List<Token> tokens, Map<String, Integer> counts, Map<String, Pair> best) {
        Map<String, List<Token>> buckets = new HashMap<>();
        for (Token t : tokens) {
            String key = t.kind() == 'D' ? "D" + t.canon().substring(0, Math.min(7, t.canon().length() - 3)) : t.canon().matches("\\d{3,}") ? "N" + t.canon().substring(0, t.canon().length() - 1) + t.canon().length() : null;
            if (key != null) buckets.computeIfAbsent(key, k -> new ArrayList<>()).add(t);
        }
        for (List<Token> bucket : buckets.values()) {
            if (bucket.size() > NEAR_BUCKET) continue;
            for (int i = 0; i < bucket.size(); i++) {
                for (int j = i + 1; j < bucket.size(); j++) {
                    Token a = bucket.get(i), b = bucket.get(j);
                    if (!comparable(a, b) || closeness(a, b) < 3) continue;
                    Set<String> common = new HashSet<>(a.grams());
                    common.retainAll(b.grams());
                    offer(best, counts, a, b, common.size());
                }
            }
        }
    }

    /** 값이 다르고, 같은 줄이 아니며, 같은 CSV 안이면 같은 행 이름(첫 칸)일 때만 비교한다(다른 행끼리 값이 다른 것은 당연하다) */
    private static boolean comparable(Token a, Token b) {
        if (a.canon().equals(b.canon())) return false;
        if (a.path().equals(b.path()) && a.line() == b.line()) return false;
        return !(a.path().equals(b.path()) && a.path().endsWith(".csv") && !a.key().equals(b.key()));
    }

    /** 값이 가까울수록(실수로 한두 자리 틀린 모양) 점수를 더한다 */
    private static int closeness(Token a, Token b) {
        try {
            if (a.kind() == 'D') {
                String x = a.canon().substring(a.canon().length() - 5), y = b.canon().substring(b.canon().length() - 5);
                if (!x.substring(0, 2).equals(y.substring(0, 2))) return 0;
                int d = Math.abs(Integer.parseInt(x.substring(3)) - Integer.parseInt(y.substring(3)));
                return d <= 7 ? 3 : d <= 31 ? 1 : 0;
            }
            BigDecimal x = new BigDecimal(a.canon()), y = new BigDecimal(b.canon());
            BigDecimal max = x.abs().max(y.abs());
            if (max.signum() == 0) return 0;
            double rel = x.subtract(y).abs().divide(max, 6, java.math.RoundingMode.HALF_UP).doubleValue();
            return rel < 0.02 ? 3 : rel < 0.1 ? 1 : 0;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    static List<Token> tokens(ReviewMaterialDto m) {
        return tokens(m, false);
    }

    static List<Token> tokens(ReviewMaterialDto m, boolean wide) {
        List<Token> out = new ArrayList<>();
        for (String path : m.paths()) {
            String[] lines = m.text(path).split("\\R", -1);
            boolean csv = path.endsWith(".csv");
            String[] header = csv && lines.length > 0 ? lines[0].split(",", -1) : new String[0];
            for (int n = 0; n < lines.length; n++) {
                String line = lines[n];
                if (line.isBlank() || (csv && n == 0)) continue;
                String key = csv ? line.split(",", 2)[0].strip() : "";
                Set<int[]> taken = new HashSet<>();
                Matcher d = DATE.matcher(line);
                while (d.find()) {
                    String canon = d.group(1) != null ? "%s-%02d-%02d".formatted(d.group(1), Integer.parseInt(d.group(2)), Integer.parseInt(d.group(3)))
                            : "%02d-%02d".formatted(Integer.parseInt(d.group(4)), Integer.parseInt(d.group(5)));
                    taken.add(new int[] {d.start(), d.end()});
                    out.add(token(path, n + 1, 'D', canon, d.group(), line, key, d.start(), d.end(), csv, header, wide));
                }
                Matcher num = NUMBER.matcher(line);
                while (num.find()) {
                    if (overlaps(taken, num.start(), num.end())) continue;
                    String canon = num.group().replace(",", "");
                    if (!canon.contains(".") && canon.length() < 2) continue;
                    try {
                        canon = new BigDecimal(canon).stripTrailingZeros().toPlainString();
                    } catch (NumberFormatException e) {
                        continue;
                    }
                    out.add(token(path, n + 1, 'N', canon, num.group(), line, key, num.start(), num.end(), csv, header, wide));
                }
            }
        }
        return out;
    }

    private static boolean overlaps(Set<int[]> taken, int s, int e) {
        return taken.stream().anyMatch(t -> s < t[1] && e > t[0]);
    }

    private static Token token(String path, int line, char kind, String canon, String raw, String text, String key, int start, int end, boolean csv, String[] header, boolean wide) {
        String context;
        if (csv) {
            int col = (int) text.substring(0, start).chars().filter(c -> c == ',').count();
            context = (col < header.length ? header[col] : "") + " " + key;
        } else {
            context = text.substring(Math.max(0, start - 14), start) + " | " + text.substring(end, Math.min(text.length(), end + 8));
        }
        String window = wide && !csv ? sentenceWindow(text, start, end) : text.substring(Math.max(0, start - LINE_CLIP / 2), Math.min(text.length(), end + LINE_CLIP / 2));
        return new Token(path, line, kind, canon, raw, window, key, grams(context));
    }

    /** 값 앞뒤 글: 양쪽 최대 200자, 문장 경계가 100자 밖이면 거기서 끊는다(너무 짧아지지 않게 양쪽 100자는 항상 준다) */
    static String sentenceWindow(String text, int start, int end) {
        int left = Math.max(0, start - WIDE_CLIP);
        for (int i = start - 1; i >= left; i--) {
            if (boundary(text, i) && start - i > WIDE_MIN) {
                left = i + 1;
                break;
            }
        }
        int right = Math.min(text.length(), end + WIDE_CLIP);
        for (int i = end + WIDE_MIN; i < right; i++) {
            if (boundary(text, i)) {
                right = i + 1;
                break;
            }
        }
        return text.substring(left, right);
    }

    private static boolean boundary(String text, int i) {
        char c = text.charAt(i);
        if (c == '。' || c == '\n') return true;
        return (c == '.' || c == '!' || c == '?') && (i + 1 >= text.length() || Character.isWhitespace(text.charAt(i + 1)));
    }

    /** 글자(한글, 영문)만 남겨 두 글자 조각으로 나눈다. 둘레 앞과 뒤를 따로 나눠 합친다 */
    static Set<String> grams(String context) {
        Set<String> out = new HashSet<>();
        for (String part : context.split("\\|")) {
            StringBuilder letters = new StringBuilder();
            for (char c : part.toLowerCase().toCharArray()) if (Character.isLetter(c)) letters.append(c);
            for (int i = 0; i + 2 <= letters.length(); i++) out.add(letters.substring(i, i + 2));
        }
        return out;
    }
}
