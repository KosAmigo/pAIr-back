# 응시자 코드 실행용 샌드박스 이미지. 빌드: sh docker/sandbox/build.sh
FROM eclipse-temurin:21-jdk
# Python 과제(pytest), C++ 과제(g++, GoogleTest)
RUN apt-get update && apt-get install -y --no-install-recommends python3 python3-pytest g++ libgtest-dev && rm -rf /var/lib/apt/lists/*
ADD https://repo1.maven.org/maven2/org/junit/platform/junit-platform-console-standalone/1.12.2/junit-platform-console-standalone-1.12.2.jar /opt/junit.jar
COPY run.sh /opt/run.sh
COPY pycheck.py /opt/pycheck.py
RUN chmod 644 /opt/junit.jar /opt/pycheck.py && chmod 755 /opt/run.sh && useradd -u 10001 -m runner
USER runner
WORKDIR /tmp
