#!/bin/sh
# 이 이미지의 언어 버전을 key=value 줄로 낸다. 샌드박스 서버의 /internal/version 과 과제 생성기의 _gen/report.json 이 쓴다.
echo "java=$(javac -version 2>&1 | sed 's/^javac //')"
echo "python=$(python3 --version 2>&1 | sed 's/^Python //')"
echo "gpp=$(g++ -dumpfullversion 2>&1)"
echo "junit=1.12.2"
