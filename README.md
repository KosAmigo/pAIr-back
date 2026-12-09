# pAIr-back

<a href="https://github.com/KosAmigo"><img src="https://raw.githubusercontent.com/KosAmigo/.github/main/profile/buttons/home.svg" alt="프로젝트 소개"></a>
<a href="https://kosamigo.github.io/.github/"><img src="https://raw.githubusercontent.com/KosAmigo/.github/main/profile/buttons/preview.svg" alt="서버 없이 보기"></a>

[![Backend CI](https://github.com/KosAmigo/pAIr-back/actions/workflows/backend-ci.yml/badge.svg?branch=develop)](https://github.com/KosAmigo/pAIr-back/actions/workflows/backend-ci.yml?query=branch%3Adevelop)

AI 활용 역량 진단 플랫폼 pAIr의 백엔드입니다. 자가진단과 기업 실전 시험에서 응시자가 AI와 함께 과제를 푸는 과정을 기록하고, AI로 채점하고, 카메라 감독 결과와 함께 리포트로 만듭니다.

## 이 저장소가 맡는 것

REST API, AI 채팅 스트리밍(SSE), 감독용 WebSocket, 스케줄러, 채점 작업자, 코드 실행 샌드박스 서버, 배포 스크립트와 모니터링 설정을 한 저장소에서 관리합니다. Spring Boot 하나가 이 역할을 모두 맡습니다.

| 저장소 | 내용 |
| --- | --- |
| [pAIr-front](https://github.com/KosAmigo/pAIr-front) | React 웹 화면(응시, 기업 콘솔, 관리자) |
| [pAIr-vision](https://github.com/KosAmigo/pAIr-vision) | GPU 추론 서버(카메라 감독) |
| [pAIr-docs](https://github.com/KosAmigo/pAIr-docs) | 서비스 소개, 아키텍처, API, 운영 문서 |

## 주요 기능

| 기능 | 내용 | 위치 |
| --- | --- | --- |
| 채점 큐와 AI 채점 | Redis 스트림 큐, 배치 채점, 실패 복구, 루브릭 기반 점수와 리포트 | `domain/scoring`, `domain/report` |
| 코드 실행 샌드박스 | 일회용 Docker 컨테이너에서 빌드와 실행. 별도 서버로 분리해 `remote` 모드로 호출 | `domain/sandbox`, `infra/sandbox` |
| AI 과제 생성 | 생성, 자동 검사, 재시도 파이프라인 | `domain/taskgen`, `domain/agent` |
| RAG | 채점 자료를 pgvector에 임베딩해 채점에 활용 | `domain/scoring`, `poc/rag` |
| 실전 시험과 감독 | 회차, 입장, 감독 이벤트, 증거 사진, 서버 추론 연동 | `domain/exam`, `domain/compose` |
| 결제와 크레딧 | 크레딧 원장, 토스페이먼츠 테스트 모드 결제, 환불 | `domain/credit`, `infra/payment` |
| 블루그린 배포 | 두 벌 컨테이너와 nginx 라우터로 무중단 배포, 실패 시 자동 롤백 | `deploy/`, `.github/workflows/deploy.yml` |
| 모니터링 | Prometheus 지표, 경보, Grafana 대시보드 | `monitoring/` |

## 기술 스택

| 구분 | 사용 기술 |
| --- | --- |
| 언어, 프레임워크 | Java 21, Spring Boot 3.5.8, Gradle |
| 데이터 | PostgreSQL(pgvector), Spring Data JPA, Flyway, Redis, ShedLock |
| AI | Spring AI(OpenAI, Anthropic). 호출은 `infra/ai/ModelClient`로 통일 |
| 저장소, 문서 | AWS S3, Apache POI(xlsx), PDFBox |
| 운영 | Docker, Docker Compose, GitHub Actions, GHCR, Prometheus, Alertmanager, Grafana |

## 폴더 구조

| 폴더 | 내용 |
| --- | --- |
| `backend/` | Spring Boot 애플리케이션(`build.gradle`, `src`, 샌드박스 이미지 `docker/sandbox`) |
| `deploy/` | 블루그린 배포(`bluegreen.sh`, `router/`, `rehearsal/`), DB 백업, 샌드박스 서버 갱신, 사용자 데이터 내보내기 스크립트 |
| `docker/` | 백엔드, 프런트 Dockerfile |
| `docker-compose.yml`, `docker-compose.prod.yml` | 로컬 개발용, 운영용 구성 |
| `monitoring/` | Prometheus, Alertmanager, Grafana 설정 |
| `grader/` | 채점 툴이 공유하는 프롬프트 버전과 실험 스크립트(자세한 설명은 `grader/README.md`) |
| `loadtest/` | 제출 부하 시험 도구 |
| `poc/` | 샌드박스, RAG, 과제 생성의 기술 검증 코드 |
| `.github/workflows/` | CI, 배포, 릴리스, 샌드박스 이미지, Qodana |

## 패키지 구조

`backend/src/main/java/com/pair` 아래는 세 층입니다.

```
com.pair
├── global/   config, error, security          공통 설정, 오류 응답, 인증, 호출 제한
├── infra/    ai, sandbox, storage, payment, mail, xlsx   외부 연동
└── domain/<기능>/   controller, service, dto, repository, entity, exception
```

도메인은 `auth`, `company`, `credit`, `task`, `question`, `attempt`, `scoring`, `report`, `taskgen`, `agent`, `exam`, `compose`, `rating`, `taskstar`, `grader`, `stats`, `notification`, `taskissue`, `clienterror`, `sandbox` 등입니다. 폴더 이름과 클래스 이름 규칙은 빌드가 강제하며 어기면 `./gradlew build`와 앱 기동이 실패합니다. 규칙 원본은 [CLAUDE.md](CLAUDE.md)와 `global/config/PackageRulesConfig`입니다.

## 빠른 시작

필요한 것: JDK 21, Docker, PostgreSQL(pgvector 확장). 기본 설정은 공용 DB를 가리키므로 로컬 DB를 쓰려면 `PAIR_DB_URL`을 바꿉니다.

```powershell
# 1. 메일 서버(Mailpit)와 보조 서비스. 필요하면 --profile redis, --profile monitoring
docker compose up -d

# 2. 저장소 루트에 application-secret.yml 작성(git 제외): DB, AI 키, JWT 비밀값 등

# 3. 서버 실행(포트 8180, 관리 포트 8181)
cd backend
./gradlew bootRun
```

- 코드 실행은 기본 `docker` 모드라 Docker가 켜져 있어야 합니다. 샌드박스 서버만 따로 띄우려면 `./gradlew bootRunSandbox`입니다.
- 프런트는 [pAIr-front](https://github.com/KosAmigo/pAIr-front)에서 실행하고 `/api`가 8180으로 연결됩니다.

주요 환경 변수(이름만)

| 묶음 | 변수 |
| --- | --- |
| DB, Redis | `PAIR_DB_URL`, `PAIR_DB_USER`, `PAIR_DB_PASSWORD`, `PAIR_REDIS_HOST` |
| AI | `OPENAI_API_KEY`, `ANTHROPIC_API_KEY` |
| 인증, 결제 | `PAIR_JWT_SECRET`, `PAIR_TOSS_SECRET_KEY`(테스트 키만 허용) |
| 저장소 | `PAIR_SNAPSHOT_STORAGE`, `PAIR_TASKFILE_STORAGE`, `PAIR_S3_BUCKET` |
| 코드 실행 | `PAIR_RUN_MODE`(`docker`, `remote`, `local`), `PAIR_RUN_REMOTE_URL`, `PAIR_RUN_REMOTE_TOKEN` |
| 채점, 감독 | `PAIR_SCORING_QUEUE_ENABLED`, `PAIR_SERVER_VISION_ENABLED`, `PAIR_VISION_INFERENCE_URL` |

## 테스트

`backend/` 폴더에서 실행합니다.

| 명령 | 내용 |
| --- | --- |
| `./gradlew build` | 빠른 테스트(약 1분)와 패키지 규칙 검사 |
| `./gradlew fullTest` | `@Tag("slow")`를 포함한 전체 테스트(약 5분, Docker 필요) |

GitHub Actions는 브랜치 push마다 전체 테스트(pgvector 컨테이너)와 Qodana를 돌립니다.

## 배포

`main` push로 GitHub Actions가 테스트와 이미지 빌드(GHCR)를 하고, EC2에서 `deploy/bluegreen.sh deploy`로 비어 있는 색에 새 버전을 띄웁니다. 헬스 확인 뒤 라우터를 전환하고, 옛 버전은 진행 중인 AI 스트림과 채점을 마친 뒤 종료합니다. 실패하면 자동 롤백하고, 수동 롤백은 `deploy.yml`을 `action: rollback`으로 실행합니다. DB 마이그레이션(Flyway)은 옛 코드와 함께 돌아도 깨지지 않는 변경만 한 번에 넣습니다.

## 자세한 문서

| 문서 | 내용 |
| --- | --- |
| [아키텍처](https://github.com/KosAmigo/pAIr-docs/blob/main/아키텍처.md) | 시스템 구성, 백엔드 구조, 인증 |
| [API](https://github.com/KosAmigo/pAIr-docs/blob/main/API.md) | 엔드포인트 정리 |
| [AI 기능](https://github.com/KosAmigo/pAIr-docs/blob/main/AI_기능.md) | 채점, 과제 생성, 에이전트 |
| [실행과 운영](https://github.com/KosAmigo/pAIr-docs/blob/main/실행과_운영.md) | 로컬 실행, 배포, 모니터링, 데이터 보관 |
| [기술 검증과 개선](https://github.com/KosAmigo/pAIr-docs/blob/main/기술검증_및_개선/README.md) | 팀원별 기술 검증과 개선 기록 |
