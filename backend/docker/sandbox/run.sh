#!/bin/sh
# 컨테이너 안에서 컴파일(+테스트). 사용: run.sh build|run   (소스: /workspace/src 읽기 전용, 표식: $PAIR_MARK)
# 표식으로 시작하는 줄만 러너가 구조 정보로 읽는다. 응시자 코드는 표식을 모르므로 흉내낼 수 없다(테스트 단계에선 환경변수도 지운다).
# 언어는 확장자로 고른다. 서버가 한 언어의 파일만 넘긴다.
# cases/ 폴더가 있으면 출력 비교형: 테스트 대신 입력마다 프로그램을 따로 돌려 출력을 보낸다(비교는 서버가 한다).
M="$PAIR_MARK"
OUT=/tmp/classes
mkdir -p "$OUT" /tmp/reports
# 짧게 돌고 끝나는 컴파일러용 JVM 옵션. 응시자 코드를 실행하는 java 에는 붙이지 않는다(계산이 많은 코드가 느려진다)
FAST="-J-XX:TieredStopAtLevel=1 -J-XX:+UseSerialGC -J-XX:SharedArchiveFile=/opt/javac.jsa"

compiled() {
  echo "$M COMPILED"
  [ "$1" = build ] && exit 0
}
compile_failed() { echo "$M COMPILE-FAILED"; exit 0; }
finish() {
  echo "$M JUNIT-EXIT $1"
  for f in /tmp/reports/TEST-*.xml; do
    [ -f "$f" ] || continue
    echo "$M FILE"; cat "$f"; echo; echo "$M END"
  done
  exit 0
}

# 입력 하나당 5초, 표준 출력은 64KB 까지. 출력은 표식 줄과 섞이지 않게 base64 로 보낸다.
# 시간 초과(124)가 3번 나오면 남은 사례는 돌리지 않는다: 끝나지 않는 코드가 사례 수 × 5초 동안 실행 자리를 잡지 않게 한다
run_cases() {
  timeouts=0
  for input in /workspace/src/cases/*.in; do
    [ -f "$input" ] || continue
    name=$(basename "$input" .in)
    env -u PAIR_MARK "$@" < "$input" > /tmp/case.out 2> /tmp/case.err
    code=$?
    [ -s /tmp/case.err ] && { echo "── $name (표준 오류)"; head -c 4000 /tmp/case.err; echo; }
    echo "$M CASE $code $name"
    head -c 65536 /tmp/case.out | base64 -w 0
    echo
    echo "$M END"
    [ "$code" = 124 ] && timeouts=$((timeouts + 1))
    if [ "$timeouts" -ge 3 ]; then
      echo "시간 초과가 3번 나와 남은 사례는 실행하지 않았습니다."
      break
    fi
  done
  finish 0
}

if [ -d /workspace/src/cases ]; then
  if [ -n "$(find /workspace/src -name '*.java')" ]; then
    find /workspace/src -name '*.java' > /tmp/files.txt
    echo '$ javac'
    javac -encoding UTF-8 -proc:none $FAST -d "$OUT" @/tmp/files.txt 2>&1 || compile_failed
    compiled "$1"
    run_cases timeout -k 1 5 java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Duser.timezone=UTC -Duser.language=en -Duser.country=US -cp "$OUT" Main
  elif [ -n "$(find /workspace/src -name '*.py')" ]; then
    echo '$ python syntax check'
    env -u PAIR_MARK python3 -I /opt/pycheck.py /workspace/src 2>&1 || compile_failed
    compiled "$1"
    run_cases env PYTHONPATH=/workspace/src/src PYTHONDONTWRITEBYTECODE=1 PYTHONIOENCODING=utf-8 \
      timeout -k 1 5 python3 /workspace/src/src/main.py
  else
    echo '$ g++'
    find /workspace/src -name '*.cpp' -exec sh -c \
      'g++ -std=c++20 -Wall -Wno-unused-function -pthread -I /workspace/src/src -o "$0" "$@"' "$OUT/app" {} + 2>&1 || compile_failed
    [ -x "$OUT/app" ] || { echo '[ERROR] 컴파일할 .cpp 파일이 없습니다.'; compile_failed; }
    compiled "$1"
    run_cases timeout -k 1 5 "$OUT/app"
  fi
elif [ -n "$(find /workspace/src -name '*.java')" ]; then
  find /workspace/src -name '*.java' > /tmp/files.txt
  echo '$ javac'
  javac -encoding UTF-8 -proc:none $FAST -d "$OUT" -cp /opt/junit.jar @/tmp/files.txt 2>&1 || compile_failed
  compiled "$1"
  echo '$ junit execute --scan-class-path'
  env -u PAIR_MARK java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Duser.timezone=UTC -Duser.language=en -Duser.country=US \
    -jar /opt/junit.jar execute --class-path "$OUT" --scan-class-path --disable-banner --disable-ansi-colors \
    --details=tree --details-theme=ascii --reports-dir /tmp/reports 2>&1
  finish $?
elif [ -n "$(find /workspace/src -name '*.py')" ]; then
  echo '$ python syntax check'
  env -u PAIR_MARK python3 -I /opt/pycheck.py /workspace/src 2>&1 || compile_failed
  compiled "$1"
  echo '$ pytest'
  cd /workspace/src || exit 1
  # 설정 파일과 conftest.py 는 읽지 않는다
  env -u PAIR_MARK PYTHONPATH=/workspace/src/src PYTHONDONTWRITEBYTECODE=1 PYTHONIOENCODING=utf-8 \
    python3 -m pytest -c /dev/null --rootdir=/workspace/src --noconftest --import-mode=importlib \
    -p no:cacheprovider --color=no -v --junitxml=/tmp/reports/TEST-pytest.xml . 2>&1
  finish $?
else
  echo '$ g++'
  find /workspace/src -name '*.cpp' -exec sh -c \
    'g++ -std=c++20 -Wall -Wno-unused-function -pthread -I /workspace/src/src -o "$0" "$@" -lgtest_main -lgtest' "$OUT/tests" {} + 2>&1 || compile_failed
  [ -x "$OUT/tests" ] || { echo '[ERROR] 컴파일할 .cpp 파일이 없습니다.'; compile_failed; }
  compiled "$1"
  echo '$ googletest'
  env -u PAIR_MARK "$OUT/tests" --gtest_color=no --gtest_output=xml:/tmp/reports/TEST-gtest.xml 2>&1
  finish $?
fi
