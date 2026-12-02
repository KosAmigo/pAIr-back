-- 응시 중 언어 전환: null 이면 응시 과제의 기준 언어(보통 java). 새 칼럼은 nullable 이라 이전 코드도 그대로 돈다.
ALTER TABLE attempts ADD COLUMN language varchar(10) NULL;
