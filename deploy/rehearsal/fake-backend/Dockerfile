# 블루그린 리허설용 가짜 백엔드. 실제 백엔드와 같은 포트(앱 8180, 관리 8181)와 경로 일부만 흉내 낸다
FROM python:3.12-alpine
ARG VERSION=v1
ARG MODE=normal
ENV VERSION=$VERSION MODE=$MODE
COPY server.py /server.py
EXPOSE 8180 8181
CMD ["python", "-u", "/server.py"]
