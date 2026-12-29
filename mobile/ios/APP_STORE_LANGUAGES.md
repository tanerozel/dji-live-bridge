# App Store: extra languages for search

Written 2026-12-27. Only the fields App Store search reads: name, subtitle and keywords. The live page has
English (U.S.) and Turkish; every other store shows the English text.

**Status:** all 14 languages are in the App Store Connect 1.6 draft since 2026-12-28 (submitted for review 2026-12-29), with their own
description, promotional text, What's New, 10 pictures and preview video. All texts: `app-store-texts-1.6.json`.
Codex reviewed the 14 translated descriptions on 2026-12-28 (139 fixes, then a second read of the result); the draft was updated
and read back. No native speaker has read the translations yet.

- Name, subtitle and keywords below are the 2026-12-29 version (search analysis: `../ASO_1.6.md`), in the draft and read back.
- English and Turkish are in their own listing files; English (U.K.) was added on 2026-12-29 as a copy of English (U.S.).
- App Store Connect copies the English description, promotional text and screenshots into a new language;
  all of them were replaced for 1.6.
- Name and subtitle go in **App Information**, keywords on the version page, both per language. They go
  live with the next version (1.6).
- No platform names here, and DJI only once, in the name ("for DJI", owner's decision 2026-12-29); never in keywords (Guideline 2.3.7).
- Subtitles say "easy", never "easiest": Guideline 2.3.7 forbids unverifiable claims.

## German (`de-DE`)

| Field | Text |
| --- | --- |
| Name | Stream My Drone: Live für DJI |
| Subtitle | Einfach live streamen ohne PC |
| Keywords | `drohne,livestream,streaming,rtmp,rtmps,multistream,übertragung,senden,kamera,server,plattformen,fpv` |

## French (`fr-FR`)

| Field | Text |
| --- | --- |
| Name | Stream My Drone pour DJI |
| Subtitle | Diffusez en direct facilement |
| Keywords | `diffuser,live,streaming,rtmp,rtmps,multistream,transmission,caméra,serveur,plateformes,aérien,fpv` |

## Italian (`it`)

| Field | Text |
| --- | --- |
| Name | Stream My Drone: live per DJI |
| Subtitle | Vai in diretta con facilità |
| Keywords | `droni,trasmettere,streaming,dirette,rtmp,rtmps,multistream,server,piattaforme,riprese aeree,fpv` |

## Spanish (Spain) (`es-ES`)

| Field | Text |
| --- | --- |
| Name | Stream My Drone para DJI |
| Subtitle | Emite en directo fácilmente |
| Keywords | `dron,transmitir,transmisión,emitir,streaming,live,vivo,rtmp,rtmps,multistream,plataformas,cámara,fpv` |

## Spanish (Mexico) (`es-MX`)

| Field | Text |
| --- | --- |
| Name | Stream My Drone para DJI |
| Subtitle | Transmite en vivo fácilmente |
| Keywords | `dron,transmitir,transmisión,directo,streaming,live,rtmp,multistream,plataformas,cámara,fpv,rtmps` |

## Portuguese (Brazil) (`pt-BR`)

| Field | Text |
| --- | --- |
| Name | Stream My Drone: Live com DJI |
| Subtitle | Transmita ao vivo facilmente |
| Keywords | `transmitir,transmissão,fazer,streaming,rtmp,rtmps,multistream,servidor,plataformas,câmera,celular` |

## Indonesian (`id`)

| Field | Text |
| --- | --- |
| Name | Stream My Drone untuk DJI |
| Subtitle | Siaran langsung jadi mudah |
| Keywords | `streaming,rtmp,multistream,siarkan,serentak,platform,server,kamera,udara,laptop,komputer,fpv,live` |

## Japanese (`ja`)

| Field | Text |
| --- | --- |
| Name | Stream My Drone ライブ配信（DJI対応） |
| Subtitle | パソコン不要、ドローン映像をかんたん生中継 |
| Keywords | `生放送,生配信,同時配信,マルチ配信,配信アプリ,空撮,ストリーミング,録画,動画,カメラ,スマホ,rtmp,rtmps,サーバー,multistream,live,fpv` |

## Korean (`ko`)

| Field | Text |
| --- | --- |
| Name | Stream My Drone DJI 드론용 라이브 방송 |
| Subtitle | 컴퓨터 없이 간편하게 동시 송출 |
| Keywords | `실시간,스트리밍,생방송,생중계,중계,항공,촬영,녹화,영상,카메라,서버,조종기,플랫폼,rtmp,rtmps,multistream,live,streaming,fpv` |

## Chinese (Simplified) (`zh-Hans`)

| Field | Text |
| --- | --- |
| Name | Stream My Drone 无人机直播（支持大疆） |
| Subtitle | 无需电脑，轻松在多个平台同时直播 |
| Keywords | `航拍,实时,视频,转播,串流,推流,遥控器,摄像头,飞手,录制,麦克风,服务器,多平台,直播软件,rtmp,rtmps,multistream,live,streaming,fpv` |

## Chinese (Traditional) (`zh-Hant`)

| Field | Text |
| --- | --- |
| Name | Stream My Drone 空拍機直播（支援 DJI） |
| Subtitle | 免用電腦，輕鬆在多個平台同步開播 |
| Keywords | `無人機,空拍,航拍機,航拍,串流,推流,即時,攝影,轉播,實況,遙控器,飛手,錄影,麥克風,伺服器,多平台,rtmp,rtmps,multistream,live,streaming,fpv` |

## Russian (`ru`)

| Field | Text |
| --- | --- |
| Name | Stream My Drone: стрим с DJI |
| Subtitle | Прямой эфир с дрона — легко |
| Keywords | `прямая,трансляция,дрон,стриминг,квадрокоптер,коптер,съемка,аэросъемка,камера,rtmp,rtmps,мультистрим` |

## Arabic (`ar-SA`)

| Field | Text |
| --- | --- |
| Name | Stream My Drone: يدعم DJI |
| Subtitle | بث مباشر من الدرون بسهولة |
| Keywords | `درون,مسيرة,بدون طيار,تصوير,جوي,كاميرا,لايف,ستريم,نقل,منصات,rtmp,rtmps,multistream,live,streaming,fpv` |

## Hindi (`hi`)

| Field | Text |
| --- | --- |
| Name | Stream My Drone: DJI के लिए |
| Subtitle | ड्रोन से आसान लाइव स्ट्रीमिंग |
| Keywords | `प्रसारण,स्ट्रीम,कैमरा,हवाई,live,streaming,rtmp,rtmps,multistream,broadcast,camera,server,fpv` |
