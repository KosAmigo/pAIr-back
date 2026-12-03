package com.pair.infra.sandbox;

import java.util.List;

/**
 * 코드를 컴파일·실행할 때 모든 실행기가 같게 쓰는 옵션. 컨테이너 안(docker/sandbox/run.sh)과 서버 JVM 실행({@link LocalJvmRunner})이
 * 같은 값을 써야 과제 생성기에서 통과한 코드가 운영 샌드박스에서도 같은 결과를 낸다. run.sh 가 이 값을 그대로 쓰는지는 SandboxOptionsParityTest 가 본다.
 * Python·C++ 명령은 run.sh 한 곳에만 있고, docker·remote 실행기와 생성기가 모두 그 이미지로 돈다.
 */
public final class SandboxOptions {

    /** javac 공통 옵션 (-d, -cp 는 실행기마다 다르다) */
    public static final List<String> JAVAC_ARGS = List.of("-encoding", "UTF-8", "-proc:none");

    /** 테스트·프로그램을 돌리는 JVM 의 공통 옵션: 인코딩, 시간대, 로캘 */
    public static final List<String> JVM_ARGS = List.of(
            "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
            "-Duser.timezone=UTC", "-Duser.language=en", "-Duser.country=US");

    private SandboxOptions() {}
}
