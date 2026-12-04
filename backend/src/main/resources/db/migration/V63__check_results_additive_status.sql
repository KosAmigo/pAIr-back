-- 가산식 채점이 저장하는 상태값(AWARDED 얻음, NOT_SHOWN 못 보임, PARTIAL 일부)을 check_results.status 에 허용한다.
-- CHECK 에 값을 더하기만 하므로 옛 코드(감점식 값만 씀)도 그대로 돈다. 옛 값은 모두 남긴다.
ALTER TABLE check_results DROP CONSTRAINT check_results_status_check;
ALTER TABLE check_results ADD CONSTRAINT check_results_status_check
    CHECK (status IN ('DEDUCTED', 'PASSED', 'SPLIT', 'NO_EVIDENCE', 'SKIPPED', 'AWARDED', 'NOT_SHOWN', 'PARTIAL'));
