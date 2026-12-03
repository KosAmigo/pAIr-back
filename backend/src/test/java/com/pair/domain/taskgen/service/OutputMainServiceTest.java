package com.pair.domain.taskgen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.pair.domain.taskgen.dto.CommandListDto;
import com.pair.domain.taskgen.dto.CommandListDto.ArgType;
import com.pair.domain.taskgen.dto.CommandListDto.Command;
import com.pair.domain.taskgen.dto.CommandListDto.Kind;
import com.pair.domain.taskgen.dto.CommandListDto.Literal;
import com.pair.domain.taskgen.dto.CommandListDto.Output;

class OutputMainServiceTest {

    private final OutputMainService service = new OutputMainService();

    /** 작은 예제: 장바구니(Shop). 실행 테스트도 이 명령 목록을 쓴다 */
    static CommandListDto shop() {
        return new CommandListDto("Shop", "shop.Shop", "shop.shop", "shop/shop.h", "shop/date.h", null, null,
                List.of(new Literal(ArgType.INT, "100")),
                List.of(new Command("ADD", Kind.ACTION, List.of(ArgType.STRING, ArgType.INT), "add", null),
                        new Command("TOTAL", Kind.QUERY, List.of(), "total", Output.INT),
                        new Command("NAMES", Kind.QUERY, List.of(), "names", Output.LIST),
                        new Command("HAS", Kind.QUERY, List.of(ArgType.STRING), "has", Output.BOOL),
                        new Command("LABEL", Kind.QUERY, List.of(ArgType.STRING), "label", Output.STRING),
                        new Command("MONTH", Kind.QUERY, List.of(ArgType.DATE), "monthOf", Output.INT),
                        new Command("HOUR", Kind.QUERY, List.of(ArgType.DATETIME), "hourOf", Output.INT),
                        new Command("LAST", Kind.QUERY, List.of(), "lastName", Output.NONE),
                        new Command("FLAG", Kind.QUERY, List.of(ArgType.BOOL), "flag", Output.BOOL)));
    }

    private static CommandListDto simple(Command... commands) {
        return new CommandListDto("Shop", null, null, null, null, null, null, List.of(), List.of(commands));
    }

    @Test
    void 같은_명령_목록으로_세_언어_Main_이_만들어진다() {
        String java = service.javaMain(shop());
        String python = service.pythonMain(shop());
        String cpp = service.cppMain(shop());

        assertThat(java).contains("import shop.Shop;", "public static void main", "new Shop(toLong(\"100\"))",
                "case \"ADD\" ->", "obj.add(t.get(1), toLong(t.get(2)));", "toDateTime(t.get(1))", "result = \"ERROR\";");
        assertThat(python).contains("from shop.shop import Shop", "obj = Shop(to_int(\"100\"))", "if c == \"ADD\":",
                "obj.month_of(to_date(t[1]))", "result = 'ERROR'");
        assertThat(cpp).contains("#include \"shop/shop.h\"", "#include \"shop/date.h\"", "Shop obj = Shop(toLong(\"100\"))",
                "if (c == \"TOTAL\")", "obj.monthOf(toDate(t[1]))", "result = \"ERROR\";", "return Date{y, m, d};");
        assertThat(java + python + cpp).doesNotContain("@@");
    }

    @Test
    void C언어_도우미_함수는_안_써도_경고가_나지_않도록_maybe_unused_를_붙인다() {
        String cpp = service.cppMain(shop());
        assertThat(cpp).contains("[[maybe_unused]] static string fmt(bool v)", "[[maybe_unused]] static string fmt(const string& v)",
                "[[maybe_unused]] static string fmt(const char* v)", "[[maybe_unused]] static string fmt(T v)",
                "[[maybe_unused]] static string fmt(const vector<T>& v)", "[[maybe_unused]] static long long toLong(",
                "[[maybe_unused]] static bool toBool(", "[[maybe_unused]] static void need(",
                "[[maybe_unused]] static Date toDate(", "[[maybe_unused]] static DateTime toDateTime(");
    }

    @Test
    void 날짜_인자가_없으면_C언어_날짜_도우미를_넣지_않는다() {
        var list = new CommandListDto("Counter", null, null, null, null, null, null, List.of(),
                List.of(new Command("GET", Kind.QUERY, List.of(), "get", Output.INT)));
        assertThat(service.cppMain(list)).doesNotContain("toDate").contains("#include \"counter.h\"");
        assertThat(service.pythonMain(list)).contains("from counter import Counter");
        assertThat(service.javaMain(list)).doesNotContain("import ;");
    }

    @Test
    void C플러스플러스_예약어_메서드_이름은_Main이_부를_수_없어_거절한다() {
        var reserved = simple(new Command("TPL", Kind.QUERY, List.of(), "template", Output.INT));
        assertThatThrownBy(() -> service.cppMain(reserved)).hasMessageContaining("예약어");
        var fine = simple(new Command("TPL", Kind.QUERY, List.of(), "templateOf", Output.INT));
        assertThat(service.cppMain(fine)).contains("templateOf");
    }

    @Test
    void 명령_목록이_틀리면_만들지_않는다() {
        var dup = simple(new Command("A", Kind.ACTION, List.of(), "a", null), new Command("A", Kind.ACTION, List.of(), "b", null));
        assertThatThrownBy(() -> service.javaMain(dup)).hasMessageContaining("겹칩니다");

        var lower = simple(new Command("add", Kind.ACTION, List.of(), "a", null));
        assertThatThrownBy(() -> service.pythonMain(lower)).hasMessageContaining("대문자");

        var noOutput = simple(new Command("TOTAL", Kind.QUERY, List.of(), "total", null));
        assertThatThrownBy(() -> service.cppMain(noOutput)).hasMessageContaining("출력 변환");

        var noDateHeader = simple(new Command("D", Kind.QUERY, List.of(ArgType.DATE), "d", Output.INT));
        assertThatThrownBy(() -> service.cppMain(noDateHeader)).hasMessageContaining("cppDateHeader");

        var injection = new CommandListDto("Shop; rm", null, null, null, null, null, null, List.of(),
                List.of(new Command("A", Kind.ACTION, List.of(), "a", null)));
        assertThatThrownBy(() -> service.javaMain(injection)).hasMessageContaining("클래스 이름");
    }
}
