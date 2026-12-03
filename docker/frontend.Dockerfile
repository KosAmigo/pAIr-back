# syntax=docker/dockerfile:1.7
# 프론트 이미지. 빌드 컨텍스트는 pAIr-front/frontend (docker-compose.yml 의 frontend 서비스)
FROM node:22-alpine AS build
WORKDIR /src
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
# VITE_ 값(토스 클라이언트 키 등)은 pAIr-front/frontend 의 .env, .env.local 에서 읽혀 번들에 박힌다. 바꾸려면 그 파일을 고치고 다시 빌드한다.
# 여기서 ARG 로 빈 값을 넘기면 .env 의 값을 덮어쓰므로 ARG 는 쓰지 않는다 (.dockerignore 에서도 .env 를 빼지 않는다)
RUN npm run build

FROM nginx:1.27-alpine
# 보안 헤더. Caddy 는 그대로 넘기기만 하므로 화면과 /api 응답 모두 여기서 붙는다.
# nginx 는 location 안에 add_header 가 하나라도 있으면 server 의 add_header 를 물려받지 않으므로, add_header 를 쓰는 location 에서도 이 파일을 include 한다.
# - HSTS: HTTPS 로 받은 응답에만 브라우저가 따른다(로컬 http 에서는 무시된다)
# - X-Frame-Options, frame-ancestors: 남의 사이트가 우리 화면을 iframe 에 넣지 못하게(클릭재킹). 자료 PDF 를 우리 화면 iframe 에 띄우므로 SAMEORIGIN
# - CSP: 우리 출처 밖에서 받는 것은 토스 결제(*.tosspayments.com), 감독 모델(jsdelivr 의 MediaPipe wasm, googleapis 의 모델 파일)뿐이다.
#   wasm-unsafe-eval 은 MediaPipe wasm 컴파일, style 'unsafe-inline' 은 CodeMirror 가 넣는 style 때문. 인라인 스크립트와 eval 은 막는다.
#   새 외부 주소(스크립트, API, iframe)를 쓰면 여기에 더해야 한다. 안 더하면 브라우저가 막고 콘솔에 "Refused to ..." 가 찍힌다
COPY <<"EOF2" /etc/nginx/snippets/security-headers.conf
add_header Strict-Transport-Security "max-age=31536000; includeSubDomains" always;
add_header X-Content-Type-Options "nosniff" always;
add_header X-Frame-Options "SAMEORIGIN" always;
add_header Referrer-Policy "strict-origin-when-cross-origin" always;
add_header Content-Security-Policy "default-src 'self'; script-src 'self' 'wasm-unsafe-eval' https://*.tosspayments.com https://cdn.jsdelivr.net; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob: https:; font-src 'self' data:; connect-src 'self' ws: wss: https://*.tosspayments.com https://cdn.jsdelivr.net https://storage.googleapis.com; frame-src 'self' blob: https://*.tosspayments.com; worker-src 'self' blob:; media-src 'self' blob:; frame-ancestors 'self'; base-uri 'self'; object-src 'none'" always;
EOF2
# 정적 파일을 서빙하고 /api, /ws 는 백엔드 컨테이너로 넘긴다 (개발 서버의 proxy 와 같은 역할)
COPY <<"EOF2" /etc/nginx/conf.d/default.conf
server {
    listen 80;
    root /usr/share/nginx/html;
    # 컨테이너 이름은 요청할 때 풀어서, 백엔드가 늦게 떠도 nginx 가 죽지 않게 한다
    resolver 127.0.0.11 valid=10s;
    set $backend http://backend:8180;
    client_max_body_size 5m;
    include /etc/nginx/snippets/security-headers.conf;

    location /api/ {
        proxy_pass $backend;
        proxy_set_header Host $host;
        # 요청 ID: nginx 가 요청마다 만든 값을 백엔드 로그(RequestIdFilter)와 응답 헤더 X-Request-Id 에 쓴다. 응답자가 보낸 값은 덮어쓴다
        proxy_set_header X-Request-Id $request_id;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        # AI 답변은 글자가 오는 대로 흘려 보내므로 버퍼링을 끈다
        proxy_buffering off;
        proxy_read_timeout 300s;
    }

    location /ws/ {
        proxy_pass $backend;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection "upgrade";
        proxy_set_header Host $host;
        proxy_read_timeout 3600s;
    }

    # 추론 서버(RunPod) → 백엔드 이벤트 콜백·주소 등록. 둘 다 서명(HMAC)으로 보호된다.
    # 이 두 경로만 정확히 연다. /internal/ 아래의 다른 내부 API(샌드박스 등)는 밖에 열지 않는다
    location ~ ^/internal/vision/(events|register)$ {
        proxy_pass $backend;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
    }

    # 다시 빌드하면 assets/ 파일 이름이 바뀐다. index.html 을 브라우저가 캐시하면 옛 파일을 계속 불러오므로 항상 새로 받게 한다
    location = /index.html {
        add_header Cache-Control "no-cache";
        include /etc/nginx/snippets/security-headers.conf;
    }

    location / {
        try_files $uri /index.html;
    }
}
EOF2
COPY --from=build /src/dist /usr/share/nginx/html
EXPOSE 80
