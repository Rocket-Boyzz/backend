# 대표 이미지 업로드: 내용으로 형식·최소 구조 판정, 설정 크기 검사, 저장소 추상화(local·s3), 스트리밍 업로드 후 DB 저장

- 상태: 확정
- 날짜: 2026-10-29
- 범위: backend
- 결정한 사람: Jh A
- 관련: Jira ROC-121(선행 ROC-113), Confluence 백엔드 API 명세서 §6 `POST /product-images` · 데이터 스키마 productImage · 요구사항 §8 · FR-015 · 공통 ADR-018·ADR-020·ADR-022 · 08 S-17, `2026-10-29-product-draft-api.md`, `2026-10-28-unlisted-http-status.md`

## 배경
ADR-020은 이미지를 백엔드(`POST /product-images`, `multipart/form-data`)를 거쳐 S3에 저장하고, DB에는 `storageKey`·`mimeType`·`byteSize`만 두며, 허용 형식은 image/jpeg·image/png·image/webp(잠정), 최대 크기는 설정으로 검사(PoC 5MB), 업로드 실패는 502 `UPLOAD_FAILED`로 정했다.
API 명세서 §6 [초안]은 201 응답 `{ id, imageType, mimeType, byteSize, url, createdAt }`와 오류 400 `UNSUPPORTED_IMAGE_TYPE`(허용 형식 안내)·400 `IMAGE_TOO_LARGE`(최대 크기 안내)·502 `UPLOAD_FAILED`(재시도 안내)를 정했다.
multipart 파트 이름, 형식을 무엇으로 판정할지, multipart 한도와 크기 검사의 관계, 저장소 구성, storageKey 모양, 공개 URL, 업로드와 DB 저장의 순서·실패 처리는 정하지 않았다. ROC-121을 구현하려면 이 부분을 정해야 했다.

## 결정
- 요청: `POST /api/v1/product-images`, `multipart/form-data`, 파트 이름 `file` 1개. 그 밖의 필드는 받지 않는다(다른 파트는 무시).
  - 경로 규칙 `/product-images/**`가 기업만 통과시킨다(`2026-10-29-role-access-rules.md`). 비회원 401 `UNAUTHORIZED`, 소비자·운영자 403 `FORBIDDEN`.
  - `imageType`은 항상 `upload`, `companyId`는 토큰의 기업(`Ownership.requireCompany`). 요청 값으로 받지 않는다.
  - `multipart/form-data`가 아닌 요청은 415 `UNSUPPORTED_MEDIA_TYPE`(`2026-10-28-unlisted-http-status.md`).
- 검증 순서(앞에서 걸린 하나만 응답)
  1. `file` 파트 없음·여러 개·0바이트 → 400 `INVALID_INPUT`, `details.fields: [{ field: "file", reason }]`. 경계가 깨진 multipart 본문도 400 `INVALID_INPUT`.
  2. 크기 > `rocket.product-image.max-bytes` → 400 `IMAGE_TOO_LARGE`, 메시지 "이미지는 최대 5MB까지 올릴 수 있습니다.", `details.maxBytes`(바이트). 크기를 형식보다 먼저 본다. multipart 한도를 넘어 내용을 볼 수 없는 파일도 같은 결과가 나오게 하려는 것이다.
  3. 형식·최소 구조 → 400 `UNSUPPORTED_IMAGE_TYPE`, `details.allowedTypes: ["image/jpeg","image/png","image/webp"]`.
- 형식은 **파일 내용으로만** 판정한다. 요청 파트의 Content-Type과 파일 이름 확장자는 믿지 않는다. 둘이 내용과 달라도 내용 기준으로 저장한다(예: `photo.png`인데 내용이 JPEG면 `image/jpeg`, `.jpg`). 구현: `productimage.ImageFormat`.
  - 매직 바이트에 더해 라이브러리 없이 형식별 최소 구조를 본다. 앞부분만 이미지로 꾸미고 뒤에 HTML·스크립트를 붙인 파일을 거르기 위해서다.
    - JPEG: `FF D8`(SOI) 뒤 둘째 마커 `FF xx`(xx = C0~FE), 파일 끝 `FF D9`(EOI).
    - PNG: 서명 `89 50 4E 47 0D 0A 1A 0A`, 오프셋 12가 `IHDR`, 파일 끝 12바이트가 IEND 청크(길이 0, CRC `AE 42 60 82`).
    - WebP: `RIFF` + 길이(리틀 엔디언) = 파일 길이 − 8, `WEBP`, 오프셋 12가 `VP8 `·`VP8L`·`VP8X`.
  - 판정에는 앞 16바이트와 끝 12바이트만 읽는다(끝부분은 앞을 건너뛰어 읽음). 파일 전체를 메모리에 올리지 않는다.
  - 완전한 디코딩이 아니다. 중간 데이터가 깨진 파일, JPEG·PNG 중간에 끼워 넣은 다른 내용, 구조를 맞춘 WebP 뒤의 덧붙임은 통과할 수 있다(아래 "확인 필요").
- 가로·세로(px)는 검사하지 않는다(08 S-17 미정, 스키마도 저장하지 않음).
- 크기 설정과 multipart 한도
  - `rocket.product-image.max-bytes=5MB`(잠정, `DataSize`. 단위 없이 쓰면 바이트).
  - Spring multipart 한도는 그보다 크게 둔다: `spring.servlet.multipart.max-file-size=6MB`, `max-request-size=7MB`. 최대 크기를 조금 넘는 파일은 애플리케이션이 직접 검사해 정확한 `IMAGE_TOO_LARGE`를 준다. 최대 크기를 바꾸면 한도도 함께 바꾼다.
  - 한도를 넘는 요청(`MaxUploadSizeExceededException`)도 이 API에서는 `IMAGE_TOO_LARGE` + `maxBytes`로 바꾼다. 공통 처리에 맡기면 413 → 400 `INVALID_INPUT`이 된다. 이를 위해 `spring.servlet.multipart.resolve-lazily=true`로 multipart를 컨트롤러에서 처음 읽게 하고, 컨트롤러가 그 예외를 변환한다(다른 경로의 multipart 동작은 그대로다. 지금 multipart를 받는 API는 이것뿐이다).
- 저장소 추상화 `productimage.storage.ImageStorage`: `put(key, content, length, contentType)`, `delete(key)`, `publicUrl(key)`. 구현이 저장소 오류를 `ImageStorageException`으로 감싸고, 서비스는 그 예외만 업로드 실패로 본다.
  - `content`는 열 때마다 새 스트림을 주는 공급자(Spring `InputStreamSource`, 여기서는 multipart 파일)다. 저장은 multipart 임시 파일에서 스트림으로 보내고 `byte[]`로 읽지 않는다. S3 재시도 때 처음부터 다시 읽을 수 있다. multipart는 `file-size-threshold` 기본값(0)이라 항상 임시 파일로 받는다.
  - `rocket.storage.type=local`(기본): `rocket.storage.local.dir`(기본 `./build/local-storage`, 커밋되지 않음) 아래 key 경로에 `Files.copy`로 쓴다. 로컬 개발용이고 파일을 내려 주는 엔드포인트는 없다. 기동할 때 "운영에서는 STORAGE_TYPE=s3 필요" WARN 로그를 남긴다. 폴더 밖을 가리키는 key는 `ImageStorageException`으로 거부한다.
  - `rocket.storage.type=s3`: AWS SDK for Java v2 `S3Client`(`software.amazon.awssdk:bom:2.57.6`, `s3`). 동기 클라이언트라 기본 HTTP 클라이언트 `apache5-client`만 쓰고 비동기용 `netty-nio-client`는 의존성에서 뺐다. `rocket.storage.s3.bucket`·`rocket.storage.s3.region`. 자격 증명은 SDK 기본 체인(OS 환경변수 `AWS_ACCESS_KEY_ID`·`AWS_SECRET_ACCESS_KEY`, `~/.aws` 프로필, IAM 역할)이 읽고, 코드·설정 파일에는 두지 않는다(ADR-018). 버킷·리전이 비면 기동하지 않는다. `PutObject`는 `RequestBody.fromContentProvider(ContentStreamProvider.fromInputStreamSupplier(...), 길이, 형식)`로 판정한 Content-Type과 길이를 넣어 보낸다.
  - S3 호출 상한(설정): `rocket.storage.s3.api-call-timeout=30s`(재시도 포함 전체), `api-call-attempt-timeout=10s`(시도 한 번), `max-retries=2`(처음 시도 뒤 재시도, 표준 재시도 전략의 최대 시도 = 3). 저장소가 느려도 요청 스레드가 오래 묶이지 않게 한다. 넘으면 502 `UPLOAD_FAILED`.
- storageKey = `product-images/{imageId}.{jpg|png|webp}`. `imageId`(= DB `id`)는 서버가 만든 uuid라 겹치지 않는다. 확장자는 판정한 형식으로 정한다.
  - 기업 ID를 넣지 않는다. 공개 URL에 그대로 드러나 이미지 주소만으로 기업 uuid가 노출되기 때문이다. 소유 기업은 DB `companyId`로 안다.
- 공개 URL = `rocket.storage.public-base-url` + "/" + storageKey(끝의 `/`는 뗀다). CloudFront·S3 공개 주소는 배포 때 `IMAGE_PUBLIC_BASE_URL`로 넣는다. `local`에서 비우면 자리표시 `http://localhost:8080/local-storage`를 쓰고, `s3`에서 비우면 기동하지 않는다. URL은 DB에 저장하지 않고 응답할 때 조립한다.
- 순서: 검증 → 저장소 업로드(트랜잭션 밖) → DB insert(짧은 트랜잭션).
  - 업로드 실패 → 502 `UPLOAD_FAILED` "이미지를 저장하지 못했습니다. 잠시 후 다시 시도해 주세요.", `details`는 비운다. 원인(예외)은 key와 함께 ERROR 로그에만 남긴다. DB 행은 만들지 않는다. 시간 초과 뒤 실제로는 저장됐을 수 있어 같은 key로 `delete`를 시도한다(실패해도 502 유지, 로그).
  - DB insert 실패 → 올린 파일 `delete`를 시도(보상 삭제)하고 원래 오류를 그대로 응답한다(지금은 500 `INTERNAL_ERROR`). 삭제도 실패하면 ERROR 로그를 남기고 원래 오류를 유지한다.
  - 업로드를 DB 트랜잭션 밖에서 하는 이유: 저장소 응답을 기다리는 동안 DB 연결을 잡지 않기 위해서다.
- 로그에 파일 내용·원래 파일 이름·자격 증명을 남기지 않는다. key(이미지 ID)만 남긴다.
- 오류 코드 추가(`ErrorCode`): `UNSUPPORTED_IMAGE_TYPE`(400), `IMAGE_TOO_LARGE`(400), `UPLOAD_FAILED`(502). 이름은 명세 그대로, 메시지는 명세에 없어 정했다. 공통 502 코드가 없어 `ErrorCode.fromStatus(502)`도 `UPLOAD_FAILED`를 돌려준다(아래 "확인 필요").
- 엔티티 `ProductImage`: 쓰기 가능하게 바꿨다. `@Immutable`은 INSERT 뒤 DB 기본값 `createdAt`을 읽어 오지 못해(Hibernate 잠금 오류) 빼고, 모든 컬럼을 `updatable=false`로 둬 고치지 않는다. ID를 애플리케이션이 정해서 `Persistable`로 새 행임을 알린다(SELECT 없이 INSERT). 마이그레이션은 바꾸지 않았다.
- 환경변수(`.env.example`, 값 없이): `STORAGE_TYPE`, `IMAGE_PUBLIC_BASE_URL`, `S3_BUCKET`, `S3_REGION`, `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`. S3 시간 상한·재시도는 `application.properties` 기본값을 쓴다(환경변수 없음). AWS 키는 SDK가 OS 환경변수에서 읽으므로 `.env`에 써도 전달되지 않는다(로컬에서 S3를 쓰려면 셸 환경변수로).

## 고려한 대안
- 요청 파트의 Content-Type·확장자로 형식 판정: 클라이언트가 마음대로 정할 수 있어 이미지가 아닌 파일이 저장된다. 내용으로 판정했다.
- 이미지 디코딩(ImageIO 등)으로 판정·px 검사: WebP는 JDK 기본 디코더가 없어 라이브러리가 더 필요하고, px 정책(S-17)이 미정이며, 디코딩 자체가 공격 표면·메모리 부담이 된다. 매직 바이트와 최소 구조만 본다.
- 매직 바이트만 판정: 앞부분만 꾸민 HTML·스크립트 파일이 이미지로 저장된다. 끝부분·길이 구조 검사를 더했다.
- 업로드 파일을 `byte[]`로 읽어 저장: 동시 업로드마다 최대 5MB씩 힙을 쓴다. 임시 파일에서 스트리밍한다.
- storageKey에 기업 ID 포함(`product-images/{companyId}/...`): 기업별 정리가 쉽지만 공개 URL로 기업 uuid가 노출된다. 빼고 DB `companyId`로 찾는다.
- multipart 한도 초과를 공통 처리(`GlobalExceptionHandler`)에서 경로로 골라 `IMAGE_TOO_LARGE`로 변환: 공통 처리기가 이 API의 경로와 최대 크기 설정을 알아야 한다. 지연 해석으로 업로드 API 안에서 변환했다.
- multipart 한도 = 최대 크기: 최대 크기를 조금 넘는 파일도 서블릿 컨테이너가 먼저 끊어 처리 경로가 둘로 나뉜다. 한도를 1MB 크게 두었다.
- DB 행을 먼저 만들고 업로드(실패 시 행 삭제): 행을 지우지 않고 상태로 표현한다는 공통 DB 규칙과 맞지 않고, 업로드 동안 트랜잭션을 열어 두게 된다.
- presigned URL로 브라우저가 S3에 직접 업로드: ADR-020에서 근거 문서가 검토하지 않았다고 했다. 범위 밖.
- 테스트에 LocalStack 등 S3 대체 컨테이너: 새 컨테이너 의존을 늘리지 않으려고 API 테스트는 메모리 가짜 저장소, S3 구현은 `S3Client` mock 단위 테스트로 확인했다.

## 영향
- 바뀌는 것: backend `productimage`(업로드 API·서비스·형식 판정·설정, `ProductImage` 쓰기), `productimage.storage`(새 패키지), `ErrorCode`(3개 추가), `build.gradle`(AWS SDK BOM·s3, netty 제외), `application.properties`(`rocket.product-image.*`, `rocket.storage.*`, `spring.servlet.multipart.*`), `.env.example`, README.
- frontend: 파트 이름 `file`로 1개를 보낸다. `error.code`로 안내를 나누고 `UNSUPPORTED_IMAGE_TYPE`은 `details.allowedTypes`, `IMAGE_TOO_LARGE`는 `details.maxBytes`로 안내를 만든다. `UPLOAD_FAILED`는 재시도 안내. 응답 `id`를 수정본 저장의 `mainProductImageId`로 쓴다.
- 배포: `STORAGE_TYPE=s3`, `S3_BUCKET`, `S3_REGION`, `IMAGE_PUBLIC_BASE_URL`과 S3 쓰기 권한(IAM 역할 권장, `s3:PutObject`·`s3:DeleteObject`)이 필요하다. `local`로 기동하면 WARN 로그가 남는다. Tomcat은 읽지 않은 본문이 `server.tomcat.max-swallow-size`(기본 2MB)를 넘으면 응답 뒤 연결을 끊는다. `max-request-size`(7MB)보다 훨씬 큰 요청은 클라이언트에 따라 응답 대신 연결 끊김으로 보일 수 있다.
- 수정해야 할 문서: 백엔드 API 명세서 §6(파트 이름, `details.allowedTypes`·`maxBytes`, 검증 순서, 415, 오류 메시지), 데이터 스키마 productImage(storageKey 형식).

## 확인 필요
- 최대 용량·px 정책(08 S-17) 확정. 정해지면 `rocket.product-image.max-bytes`와 multipart 한도를 함께 바꾸고, px 검사가 필요하면 별도 Task로 붙인다. 허용 형식도 잠정이다.
- 버킷 공개 여부, CloudFront 앞단, 서명 URL(ADR-022 배포 구성). 지금 응답 `url`은 `IMAGE_PUBLIC_BASE_URL` + key라 공개 읽기가 가능한 주소를 전제한다.
- 고아 파일 정리: 정리 주기·기준이 없다. 다음 경우 저장소(또는 저장소·DB)에 쓰이지 않는 파일이 남는다.
  - 업로드 실패·DB 실패 뒤 보상 삭제도 실패한 경우
  - put 직후(DB insert 전) 프로세스가 끝난 경우(배포·장애). 보상 삭제가 돌지 않는다.
  - 올렸지만 수정본에 쓰지 않은 이미지(DB 행도 남음)
- 형식 검사의 남는 위험: 완전한 디코딩이 아니어서 구조만 맞춘 파일(JPEG·PNG 중간 삽입, WebP 덧붙임, 깨진 이미지 데이터)은 통과한다. 이미지를 내려 주는 쪽에서 막아야 한다.
- 배포 때 정할 보안 항목(ADR-022): 이미지 응답에 `X-Content-Type-Options: nosniff`와 저장한 Content-Type, 이미지 도메인을 API·프론트와 분리(쿠키·스크립트 실행 범위 차단), 버킷 목록 조회(ListBucket) 비공개.
- `ErrorCode.fromStatus(502)`가 `UPLOAD_FAILED`를 돌려준다. 502 상태를 가진 다른 Spring 예외가 생기면 이미지 업로드 실패로 잘못 응답한다. 공통 502 코드(예: `BAD_GATEWAY`)를 둘지 ROC-14에서 정한다.
- 운영 제작 이미지(`imageType` internal, `companyId` NULL)를 올리는 경로가 없다. 운영자 API 또는 수동 등록 방식을 정해야 한다.
- 로컬 저장 이미지를 브라우저에서 볼 방법(서빙 엔드포인트)은 범위 밖으로 두었다.
- 오류 코드 이름과 메시지는 제안이다. ROC-14(공통 오류 코드 목록 확정)에서 확정한다.
