# 응시자 코드 실행용 샌드박스 이미지. 빌드: sh docker/sandbox/build.sh
# 과제 생성기(개발용 컴퓨터의 docker 모드)와 운영 샌드박스 서버가 같은 이미지를 쓰도록 버전을 고정한다.
# 베이스는 태그 + digest 로 고정한다(태그만으론 21-jdk 처럼 Ubuntu 버전이 통째로 바뀐다). 올릴 때는 태그와 digest 를 같이 바꾸고,
# src/main/resources/sandbox/expected-versions.properties 와 ../deploy 안내(샌드박스 서버 재배포)도 함께 챙긴다.
FROM eclipse-temurin:21.0.13.1_2-jdk-noble@sha256:a6f73619f3c753f282c0c407c5b9b97ca0885745153883fe9aa3aa1c0ee5b22b
# Python 과제(pytest, 이름 검사용 pyflakes), C++ 과제(g++, GoogleTest). 패키지 패치 버전은 Ubuntu 24.04 저장소를 따르고, 주 버전이 바뀌면 아래 확인에서 빌드가 멈춘다
RUN apt-get update && apt-get install -y --no-install-recommends python3 python3-pytest python3-pyflakes g++ libgtest-dev && rm -rf /var/lib/apt/lists/*
RUN python3 --version | grep -q '^Python 3\.12\.' && g++ -dumpversion | grep -q '^13' && javac -version 2>&1 | grep -q '^javac 21\.' \
    || { echo '언어 버전이 기대와 다릅니다(Java 21, Python 3.12, g++ 13). 베이스 이미지를 확인하세요.' >&2; exit 1; }
# 실행 환경을 한 가지로 맞춘다(시간대·로캘). 과제 생성기의 서버 JVM 실행(LocalJvmRunner)도 같은 값을 쓴다
ENV TZ=UTC LANG=C.UTF-8
ADD https://repo1.maven.org/maven2/org/junit/platform/junit-platform-console-standalone/1.12.2/junit-platform-console-standalone-1.12.2.jar /opt/junit.jar
COPY run.sh /opt/run.sh
COPY pycheck.py /opt/pycheck.py
COPY versions.sh /opt/versions.sh
RUN chmod 644 /opt/junit.jar /opt/pycheck.py && chmod 755 /opt/run.sh /opt/versions.sh && useradd -u 10001 -m runner
# javac 가 뜨는 시간을 줄이는 클래스 데이터 공유(CDS) 파일. run.sh 의 javac 가 읽는다
RUN echo 'public class Main { public static void main(String[] a) { System.out.println(new java.util.Scanner(System.in).nextInt()); } }' > /tmp/Main.java \
    && javac -J-XX:+UseSerialGC -J-XX:ArchiveClassesAtExit=/opt/javac.jsa -d /tmp/warm /tmp/Main.java \
    && chmod 644 /opt/javac.jsa && rm -rf /tmp/Main.java /tmp/warm
USER runner
WORKDIR /tmp
