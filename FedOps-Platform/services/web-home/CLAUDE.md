# FedOps-Scafolding

프로젝트 지침은 `AGENTS.md` 한 곳에서 관리한다(Codex와 공유). 아래 import로 전문이 로드된다.

@AGENTS.md

## Claude Code 전용

- 브라우저 확인은 `.claude/launch.json`의 `fedops-scafolding`(포트 4316)으로 dev 서버를 띄워서 한다. 사용자에게 "직접 확인해 보세요"라고 하지 말고 렌더 결과·콘솔 에러를 직접 검증해 보고한다.
- 사용자는 코드를 읽지 않는다. 검증한 것과 검증하지 못한 것을 텍스트로 명시하고, 리스크가 있으면 코드가 아니라 문장으로 알린다.
