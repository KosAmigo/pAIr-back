"""Python 빌드: 실행하지 않고 문법만 검사한다. 오류는 javac 처럼 '파일:줄:열: error: 내용' 으로 낸다."""
import pathlib
import sys

failed = False
for path in sorted(pathlib.Path(sys.argv[1]).rglob("*.py")):
    try:
        compile(path.read_bytes(), str(path), "exec")
    except (SyntaxError, ValueError) as e:
        failed = True
        print(f"{path}:{getattr(e, 'lineno', None) or 1}:{getattr(e, 'offset', None) or 1}: error: {getattr(e, 'msg', e)}")
sys.exit(1 if failed else 0)
