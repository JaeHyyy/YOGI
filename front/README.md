# front

A new Flutter project.

## Getting Started

This project is a starting point for a Flutter application.

A few resources to get you started if this is your first Flutter project:

- [Learn Flutter](https://docs.flutter.dev/get-started/learn-flutter)
- [Write your first Flutter app](https://docs.flutter.dev/get-started/codelab)
- [Flutter learning resources](https://docs.flutter.dev/reference/learning-resources)

For help getting started with Flutter development, view the
[online documentation](https://docs.flutter.dev/), which offers tutorials,
samples, guidance on mobile development, and a full API reference.

## 공유 메모 개발 환경

1. Supabase 프로젝트를 준비하고 SQL Editor에서
   `../supabase/migrations/20261205000100_shared_memos.sql`을 한 번 실행합니다.
2. Authentication 설정에서 Anonymous Sign-Ins를 켭니다.
3. Windows에서 Flutter 의존성을 설치하고 Android 기기에서 실행합니다.

```powershell
cd C:\YOGI\front
flutter pub get
flutter run --dart-define=SUPABASE_URL=https://PROJECT_REF.supabase.co --dart-define=SUPABASE_PUBLISHABLE_KEY=YOUR_PUBLISHABLE_KEY
```

앱에는 publishable key를 사용합니다. 두 설정 없이 실행하면 메모는 현재
앱의 메모리에만 저장됩니다. 익명 계정은 기기의 앱 데이터에 세션을 보관합니다.
공유 메모의 첨부 사진은 URL을 아는 사람이 볼 수 있습니다.

같은 장소에서 기기 A로 글과 사진을 붙이고 기기 B에서 위치 권한을 허용한 다음
**주변**을 누릅니다. 반경 150m 안에 있는 메모가 가까운 순서로 최대 30개 표시됩니다.
A의 **내메모**에서 삭제한 후 B의 **주변**을 다시 눌러 삭제를 확인합니다.

## Android 벽면 메모

공유 메모 스키마 이후 `../supabase/migrations/20261205000200_wall_memo_anchors.sql`을 적용합니다.
Google Cloud 프로젝트에서 ARCore API를 켜고, Android OAuth 클라이언트에 앱의
application ID와 설치 APK 서명 인증서의 SHA-1을 등록합니다.
앱은 키리스 인증으로 각 Cloud Anchor를 365일 동안 호스팅합니다.
장기 서비스에서는 만료 전 연장 정책이 필요합니다.

Android에서 메모를 작성하고 카메라로 벽 주변을 비춘 뒤 원하는 지점을 탭합니다.
포스트잇이 나타나면 위치를 여러 각도에서 스캔한 뒤 **이 자리에 붙이기**를 누릅니다.
두 번째 휴대폰에 같은 APK를 설치하고 그 벽을 비춰 같은 지점에 표시되는지 확인합니다.
위치 권한은 근처 앵커를 검색하는 데 쓰이며, 화면에 그리는 위치는 ARCore가 정합니다.
