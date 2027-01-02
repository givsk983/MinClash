<p align="center">
  <img src="images/minclash.svg" width="88" height="88" alt="">
</p>
<h1 align="center">MinClash</h1>
<p align="center"><strong>루팅한 Android 기기용 투명 프록시 클라이언트</strong></p>

<p align="center">
  <a href="https://github.com/givsk983/MinClash/releases/latest"><img src="https://img.shields.io/github/v/release/givsk983/MinClash?color=21866e" alt="최신 릴리스"></a>
  <a href="https://github.com/givsk983/MinClash/releases"><img src="https://img.shields.io/github/downloads/givsk983/MinClash/total?color=21866e" alt="릴리스 첨부 파일 누적 다운로드 수"></a>
  <img src="https://img.shields.io/badge/Android-9%2B-34495e" alt="Android 9+">
  <img src="https://img.shields.io/badge/CPU-ARM64-34495e" alt="ARM64">
</p>

<p align="center">
  <a href="../README.md">简体中文</a> · <a href="README.en.md">English</a> · <a href="README.ja.md">日本語</a> · <strong>한국어</strong>
</p>
<p align="center">
  <a href="https://github.com/givsk983/MinClash/releases/latest"><strong>최신 버전 다운로드</strong></a> ·
  <a href="guide.zh-CN.md">사용 가이드(중국어)</a> ·
  <a href="../CHANGELOG.md">변경 내역(중국어)</a> ·
  <a href="https://github.com/givsk983/MinClash/issues">문제 신고</a>
</p>

MinClash는 TUN을 통해 기기의 트래픽을 분배합니다. 브라우저는 지정한 프록시 그룹을 거치고, 지도 앱은 직접 연결하며, 나머지 앱은 구독 규칙을 따르도록 설정할 수 있습니다. 사용 중인 앱의 경로를 바꾸려면 알림에서 노드 이름을 누르세요.

<p align="center">
  <img src="images/overview.png" width="30%" alt="개요 화면의 첫 연결 안내">
  <img src="images/profiles.png" width="30%" alt="프로필과 라우팅 규칙">
  <img src="images/settings.png" width="30%" alt="모듈 및 연결 설정">
</p>
<p align="center"><sub>개요 · 프로필 · 설정(v4.5.1, 중국어 화면)</sub></p>

## 주요 기능

- **프로필별 라우팅** — 구독과 로컬 YAML 파일마다 앱, 도메인, IP 주소별 규칙을 따로 저장합니다. 구독을 업데이트해도 직접 설정한 규칙은 유지됩니다.
- **노드 선택** — 규칙, 글로벌, 직접 연결 모드를 지원합니다. 그룹 전체의 지연 시간을 측정하고, 지연 시간순으로 정렬하거나 측정에 실패한 노드를 숨길 수 있습니다. 자주 쓰는 노드는 즐겨찾기에 추가할 수 있습니다.
- **구독 관리** — 매일 자동 업데이트, 사용량 조회, 만료 알림을 지원합니다. 프로필과 규칙, 즐겨찾기를 하나의 파일로 암호화해 백업할 수 있습니다.
- **트래픽 확인** — 실시간 속도와 지연 시간을 확인하고 최근 7일간의 업로드 및 다운로드 사용량을 앱별로 볼 수 있습니다.
- **네트워크 설정** — IPv4 / IPv6 듀얼 스택, 네트워크 전환 후 자동 복구, 업스트림 DNS 지정, 앱별 WebRTC 규칙을 지원합니다.
- **핫스팟 공유와 트래픽 유출 방지** — 핫스팟에 연결된 기기와 프록시를 공유하거나 프록시를 사용할 수 없을 때 지정한 앱의 연결을 차단할 수 있습니다. 두 기능은 동시에 사용할 수 없습니다.

## 처음 설치하기

TUN을 지원하는 커널과 **Android 9 이상**을 사용하는 루팅된 **ARM64** 기기가 필요합니다.

1. [Releases](https://github.com/givsk983/MinClash/releases/latest)에서 `MinClash.apk`를 설치하고 루트 권한을 부여하세요. APK에 모듈이 포함되어 있어 ZIP을 따로 받을 필요가 없습니다.
2. **설정 → 내장 모듈**(设置 → 内置模块)에서 아래 표에 따라 설치 방법을 선택하세요.
3. **개요**(概览)에서 Clash / Mihomo 형식의 HTTPS 구독을 추가해 활성화하거나 로컬 YAML 파일을 가져오세요.
4. **启动 TUN**을 누르세요. 연결되면 **代理组与节点**에서 노드를 선택하세요.

| 루트 환경 | 설치 방법 |
| --- | --- |
| KernelSU, APatch, Magisk | **安装内置模块**을 누르고 설치가 끝나면 기기를 재부팅하세요. 직접 설치할 수 없다면 ZIP을 내보내 루트 관리자에서 설치하세요. |
| SKRoot Lite, Pro, Skroot-Next | 권한이 부여된 `su -c`만 사용할 수 있다면 [독립 모드 요구 사항](guide.zh-CN.md#skroot-独立模式)을 확인하고 **SKRoot 独立安装**을 선택하세요. 재부팅은 필요하지 않습니다. 앱별 트래픽 유출 방지와 부팅 초기 보호는 지원하지 않습니다. |

## 자주 묻는 질문

**지금 사용하는 앱만 경로를 바꾸려면 어떻게 하나요?**

**设置 → 通知栏控制**에서 알림 제어를 켜고 안내에 따라 다른 앱 위에 표시할 권한과 사용 정보 접근 권한을 허용하세요. 대상 앱을 사용하는 중에 알림에서 노드 이름을 누르고 앱 이름과 패키지 이름을 확인하세요. 직접 연결 또는 프록시 그룹을 선택한 후 **保存并应用**을 누르세요. 변경 사항은 **규칙 모드에서 새로 맺는 연결**에 적용됩니다. **跟随订阅规则**를 선택하면 앱별 설정이 해제됩니다.

그룹 전체의 노드를 바꾸려면 설정에서 **节点浮窗**을 검색하고 **节点浮窗使用「代理组与节点」** 옵션을 켜세요.

**앱을 업데이트할 때 모듈을 다시 설치해야 하나요?**

APK를 덮어 설치하면 기존 모듈이 유지되며 재부팅할 필요가 없습니다. 모듈의 새 기능이나 수정 사항이 필요할 때 **设置 → 内置模块**의 안내에 따라 업데이트하세요.

**Rust 모듈로 전환하기 전에 무엇을 확인해야 하나요?**

배포판에 내장된 모듈은 Rust 코어인 meow-rs만 사용합니다. App 4.7.0과 모듈 1.4.0부터 Go Mihomo 모듈, 앱별 TUN 우회, TUN 스택 선택 기능이 제거되었습니다. 0.x 또는 듀얼 코어 모듈을 사용 중이라면 루트 관리자에서 새 모듈을 설치한 뒤 재부팅하세요.

## 문서(중국어)

[설치 및 사용법](guide.zh-CN.md#安装和使用) · [SKRoot](guide.zh-CN.md#skroot-独立模式) · [소스에서 빌드하기](guide.zh-CN.md#构建) · [테스트 및 검증](guide.zh-CN.md#验证)

## 감사의 글

[meow-rs](https://github.com/meow-rs/meow-rs) (Rust 코어) · [Mihomo](https://github.com/MetaCubeX/mihomo) (이전 버전 코어) · [SnakeYAML](https://bitbucket.org/snakeyaml/snakeyaml) (YAML 파서)

[외부 구성 요소 및 라이선스(중국어)](../THIRD_PARTY_NOTICES.md)
