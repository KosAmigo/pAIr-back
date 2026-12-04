"""Python 빌드: 실행하지 않고 문법과 정의되지 않은 이름을 검사한다. 오류는 javac 처럼 '파일:줄:열: error: 내용' 으로 낸다."""
import ast
import pathlib
import sys

from pyflakes import checker, messages

failed = False
for path in sorted(pathlib.Path(sys.argv[1]).rglob("*.py")):
    source = path.read_bytes()
    try:
        tree = ast.parse(source, str(path))
        compile(tree, str(path), "exec")
    except (SyntaxError, ValueError) as e:
        failed = True
        print(f"{path}:{getattr(e, 'lineno', None) or 1}:{getattr(e, 'offset', None) or 1}: error: {getattr(e, 'msg', e)}")
        continue
    # 안 쓰는 import 같은 스타일 경고는 빼고, 실행하면 NameError 가 나는 것만 오류로 본다(컴파일 언어의 '심볼을 찾을 수 없음' 과 같다)
    for m in checker.Checker(tree, str(path)).messages:
        if isinstance(m, messages.UndefinedName):
            failed = True
            print(f"{path}:{m.lineno}:{m.col + 1}: error: name '{m.message_args[0]}' is not defined")
sys.exit(1 if failed else 0)
