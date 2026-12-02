# FedOps Chart

환경별 설치 절차는 [Platform README](https://github.com/gachon-CCLab/FedOps-Platform#readme)를 참고함.
게시된 차트에는 해당 빌드의 이미지 digest와 profiles/sites 예시가 함께 포함됨.

`deployment.provider`는 환경 구분이며 클라우드 인프라를 생성하지 않음.
`deployment.topology=single-node`는 지정 노드 배치, `multi-node`는 분산 가능한 배치임.
기본 카카오클라우드 구성은 `profiles/kakaocloud-single-node.yaml`을 사용하며 로컬 디스크를 유지함.

## 외부 Secret 계약

| 기본 Secret 이름 | 필요한 키 |
|---|---|
| fedops-web | MONGO_URI, JWT_SECRET |
| fedops-performance | MONGODB_URI |
| fedops-registry | MONGODB_URI, AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY |
| fedops-mongo | MONGO_INITDB_ROOT_USERNAME, MONGO_INITDB_ROOT_PASSWORD |
| fedops-registry-mongo | MONGO_INITDB_ROOT_USERNAME, MONGO_INITDB_ROOT_PASSWORD |
| fedops-minio | MINIO_ROOT_USER, MINIO_ROOT_PASSWORD |
| fedops-task-storage | ACCESS_KEY_ID, ACCESS_SECRET_KEY, BUCKET_NAME |
| fedops-smtp (자체 이메일 인증 선택 시에만) | SPRING_MAIL_USERNAME, SPRING_MAIL_PASSWORD |

Secret은 Chart에 포함하지 않음. 신규 설치의 기본 이름 구성에서는 저장소의 bootstrap 스크립트를 사용할 수 있음. 기본 external 모드에서는 SMTP 설정이 필요 없으며 메인 FedOps HTTPS 이메일 인증 API에 접근할 수 있어야 함.

설치 설정은 profiles/sites로 통일함. `tests/static-values.yaml`은 정적 검사 전용으로 실제 배포하지 않음.

## 자체 이메일 인증 선택

기본 외부 인증 모드를 사용하면 아래 설정은 필요 없음. 자체 SMTP를 사용할 때만 사이트 파일에 추가함. 다음은 STARTTLS SMTP 구성 예시이며 실제 서버 주소·포트·발신 주소로 변경함.

```yaml
emailVerification:
  mode: internal
smtp:
  host: smtp.example.org
  port: 587
  auth: true
  starttls: true
  starttlsRequired: true
  ssl: false
  fromAddress: '' # 비우면 SMTP Secret의 사용자명 사용
  fromName: FedOps
```

`secrets.smtp`가 가리키는 Secret(기본 `fedops-smtp`)에 `SPRING_MAIL_USERNAME`과 `SPRING_MAIL_PASSWORD`를 별도로 준비함. 비밀번호는 사이트 파일이나 Git에 넣지 않음. SMTP 서버 또는 테스트 메일함 자체는 이 설정으로 설치되지 않음.
