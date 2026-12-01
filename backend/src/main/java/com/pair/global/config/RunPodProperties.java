package com.pair.global.config;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.lang.NonNull;

/**
 * 콘솔 버튼으로 켜고 끄는 RunPod 추론 서버(Pod) 설정 (application.yml 의 pair.vision.runpod).
 * apiKey 가 비어 있으면 이 기능은 꺼진 것으로 본다(상태는 OFF, 켜기는 503). apiKey 는 환경 변수·비밀 설정으로만 받고 로그·응답에 남기지 않는다.
 * Pod 안의 추론 서버 키·콜백 비밀은 값이 아니라 RunPod Secrets 이름만 넘긴다({{ RUNPOD_SECRET_이름 }}).
 *
 * @param apiKey RunPod API 키 (Bearer)
 * @param baseUrl RunPod REST 주소
 * @param registryAuthId (선택) 비공개 이미지를 쓸 때 RunPod 에 등록한 레지스트리 인증 id. 기본 이미지(GHCR 공개)는 필요 없어 비워 둔다
 * @param globalVolumeId (선택) RunPod Global 볼륨 id. 기본 이미지에는 모델이 들어 있어 필요 없다. 붙이면 Pod 가 볼륨의 데이터센터에 묶인다
 * @param volumeMountPath Global 볼륨을 Pod 안에서 붙일 경로
 * @param gpuIds 시도할 GPU 종류 (RunPod GPU type id, 앞에서부터 하나씩. 여유가 없으면 다음)
 * @param image 추론 서버 이미지. 기본은 코드·패키지·모델을 모두 넣어 둔 GHCR 공개 이미지(pAIr-vision 의 Dockerfile.gpu)
 * @param containerDiskGb 컨테이너 디스크(GB)
 * @param podName Pod 이름 (백엔드가 재시작한 뒤 이 이름으로 켜져 있는 Pod 를 다시 찾는다)
 * @param cloud SECURE 또는 COMMUNITY
 * @param callbackUrl 추론 서버가 이벤트를 보낼 백엔드 주소 (VISION_CALLBACK_URL)
 * @param apiKeySecretName 추론 서버 인증 키가 든 RunPod Secret 이름 (VISION_API_KEY)
 * @param callbackSecretName 콜백 서명 비밀이 든 RunPod Secret 이름 (VISION_CALLBACK_SECRET)
 * @param autoStopEnabled 응시자 0명이 이어지면 자동으로 끄는지
 * @param autoStopIdleMinutes 응시자 0명이 이만큼 이어지면 끈다
 * @param autoStopIntervalMs 자동 끄기 점검 주기
 * @param bootTimeoutMinutes Pod 를 만든 뒤 준비됨까지 이만큼 걸리면 오류로 본다
 */
@ConfigurationProperties(prefix = "pair.vision.runpod")
public record RunPodProperties(
        String apiKey,
        String baseUrl,
        String registryAuthId,
        String globalVolumeId,
        String volumeMountPath,
        List<String> gpuIds,
        String image,
        int containerDiskGb,
        String podName,
        String cloud,
        String callbackUrl,
        String apiKeySecretName,
        String callbackSecretName,
        boolean autoStopEnabled,
        int autoStopIdleMinutes,
        long autoStopIntervalMs,
        int bootTimeoutMinutes) {

    /** 설치를 끝낸 추론 서버 이미지(pAIr-vision 저장소 main 푸시마다 GitHub Actions 가 빌드, 패키지는 공개). 켜면 설치 없이 서버가 바로 뜬다 */
    public static final String DEFAULT_IMAGE = "ghcr.io/kosamigo/pair-vision:gpu";
    public static final String DEFAULT_VOLUME_PATH = "/pair-vision-vol";

    public RunPodProperties {
        apiKey = blankToEmpty(apiKey);
        registryAuthId = blankToEmpty(registryAuthId);
        globalVolumeId = blankToEmpty(globalVolumeId);
        volumeMountPath = blankToEmpty(volumeMountPath).isEmpty() ? DEFAULT_VOLUME_PATH : blankToEmpty(volumeMountPath);
        callbackUrl = blankToEmpty(callbackUrl);
        if (baseUrl == null || baseUrl.isBlank()) baseUrl = "https://api.runpod.io";
        gpuIds = gpuIds == null ? List.of() : gpuIds.stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
        if (image == null || image.isBlank()) image = DEFAULT_IMAGE;
        if (containerDiskGb <= 0) containerDiskGb = 40;
        if (podName == null || podName.isBlank()) podName = "pair-vision";
        if (cloud == null || cloud.isBlank()) cloud = "SECURE";
        if (apiKeySecretName == null || apiKeySecretName.isBlank()) apiKeySecretName = "vision_api_key";
        if (callbackSecretName == null || callbackSecretName.isBlank()) callbackSecretName = "vision_callback_secret";
        if (autoStopIdleMinutes <= 0) autoStopIdleMinutes = 60;
        if (autoStopIntervalMs <= 0) autoStopIntervalMs = 30_000;
        if (bootTimeoutMinutes <= 0) bootTimeoutMinutes = 10;
    }

    private static String blankToEmpty(String s) {
        return s == null ? "" : s.trim();
    }

    /** 켜기에 필요한 설정이 모두 있는지 */
    public boolean configured() {
        return !apiKey.isEmpty() && !gpuIds.isEmpty() && !callbackUrl.isEmpty();
    }

    /** 키가 있어 RunPod 를 조회·끌 수 있는지 (켜기 설정이 덜 되어도 이미 켜진 Pod 는 끌 수 있어야 한다) */
    public boolean lacksApiKey() {
        return apiKey.isEmpty();
    }

    /** 비밀 값이 로그에 찍히지 않도록 toString 은 키를 가린다 */
    @Override
    @NonNull
    public String toString() {
        return "RunPodProperties[baseUrl=" + baseUrl + ", gpuIds=" + gpuIds + ", image=" + image + ", globalVolumeId=" + globalVolumeId + ", podName=" + podName + ", apiKey=***]";
    }
}
