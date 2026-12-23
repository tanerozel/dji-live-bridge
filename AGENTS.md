# Stream My Drone — agent instructions

Applies to Codex, Claude Code and any other coding agent working in this repo.

## Building the macOS app (read before running any build)

**The only supported build command is `npm run build:mac`.**

- Never run `tauri build`, `tauri bundle` or `npm run tauri -- build`. `scripts/tauri.sh` blocks them on purpose.
- Why: Tauri signs the bundled `mediamtx` sidecar with the app's restricted entitlements
  (`system-extension.install`, `application-groups`). Without a provisioning profile macOS SIGKILLs the
  sidecar at launch (exit 137), MediaMTX never starts, and the app shows
  `HTTP error: error sending request for url (http://127.0.0.1:9997/v3/paths/list)`.
- `build:mac` builds the `.app`, re-signs the sidecars with minimal entitlements (`scripts/sign-sidecars.sh`; only camera/microphone),
  verifies the bundle (`scripts/verify-bundle.sh`), creates the `.dmg` from the fixed app, and verifies the
  app inside the DMG. If any check fails the build fails — do not work around it.
- Do not run `scripts/sign-sidecars.sh` by hand, do not use the DMG Tauri generates, and do not add
  `--deep` to a `codesign` call (it re-applies the restricted entitlements to the sidecar).
- Check any installed/built app: `npm run verify:bundle -- "<path to Stream My Drone.app>"`.
- `cargo` may be missing from `PATH`; `build:mac` finds the pinned toolchain itself. For manual cargo use
  `~/.rustup/toolchains/<channel from rust-toolchain.toml>-aarch64-apple-darwin/bin`.
- Quit the app before building. `build:mac` refuses to run while it is open and stops an orphaned
  MediaMTX that holds ports 1935/8554/9997.

Signing details: identity `Developer ID Application: Taner Ozel (GXDXLCQ92M)` (override with
`APPLE_SIGNING_IDENTITY`).

**Notarization is mandatory, not optional.** macOS only activates a Developer ID signed system
extension when the app is notarized; otherwise the virtual camera fails with
`code=8 domain=OSSystemExtensionErrorDomain desc=code signature invalid`. `build:mac` notarizes
and staples both the `.app` and the `.dmg` using the notarytool keychain profile `dji-live-bridge`
(override with `NOTARY_PROFILE`), and `verify-bundle.sh` fails if the ticket is missing.
- If the profile is missing, create it once:
  `xcrun notarytool store-credentials dji-live-bridge --key <AuthKey.p8> --key-id <id> --issuer <issuer>`.
  Never commit the `.p8` key or put credentials in the repo.
- `NOTARIZE=0 npm run build:mac` is only for UI-only iteration; that build's camera will not work.
- After re-signing anything inside an already stapled app, the ticket is invalid: rebuild instead.
- Replacing `/Applications/Stream My Drone.app` makes macOS deactivate the old camera extension; the
  user must press Start Virtual Camera (which re-requests activation) and may need to approve or reboot.

## Bundled FFmpeg

Releases ship two architectures: `aarch64-apple-darwin` and `x86_64-apple-darwin`. Build each with
`npm run build:mac <triple>`; the Intel one cross-compiles from an Apple Silicon Mac (build.rs picks
the target architecture for the Objective-C bridge, and `build-ffmpeg.sh x86_64` needs `nasm`).

The app ships its own FFmpeg and ffprobe so users install nothing. They are built by
`./scripts/build-ffmpeg.sh` into `src-tauri/binaries/ffmpeg-<triple>` (not checked in) and
`npm run build:mac` refuses to start if they are missing.

- The build is **LGPL**: `--disable-gpl` and no external libraries. Never enable GPL or libx264;
  `verify-bundle.sh` fails the build if `--enable-gpl` appears.
- That means **no GPL-only filters** in the pipeline: use `gblur` (not `boxblur`), `colorlevels`
  (not `eq`), and H.264 through `h264_videotoolbox`. A unit test enforces this.
- FFmpeg's licence texts must stay in `Contents/Resources/licenses`; the build script copies them.

## AI Vision (desktop)

On-device animal detection lives in `src-tauri/src/vision/` (overview in `vision/mod.rs`). A tap FFmpeg
reads `/drone` and feeds small pictures to a detector on ONNX Runtime (`ort`, linked statically;
CoreML on macOS, CPU on Windows); the boxes are drawn by the app into a `yuva420p` picture that the
production and virtual-camera FFmpegs read as an extra input (`ffmpeg::video_filter_args`).

- Only permissively licensed weights: Ultralytics YOLOv5/v8/11 are AGPL-3.0 and must not be added.
  Models are downloaded on first use with a pinned SHA-256 (`vision/models.rs`), never bundled.
- COCO and Objects365 have no goat class. Goats, donkeys, poultry, pigs and deer come only from OWLv2
  (open vocabulary, the macOS default): its prompts are pre-tokenised in `OWL_PROMPTS`, and its graph is
  folded to static shapes on first load (`fold_shapes` in `vision/onnx.rs`) because CoreML fails on
  the original. The animal list (`DetectionProfile::classes`) is farm-first; colours follow its order
  in both `overlay.rs` and `Vision.tsx`.
- The overlay feed must never wait on inference: FFmpeg stalls the video while an overlay input
  stalls. Writers only clone the latest `Scene`.
- With AI Vision off, the production and camera FFmpeg arguments must stay exactly as before
  (a unit test checks this).
- Windows links pyke's ONNX Runtime, which always contains DirectML; `build.rs` delay-loads the
  DirectX DLLs so the app starts without them. Keep that if `ort` is upgraded.
- ONNX Runtime 1.28 has no Intel macOS prebuilt. `build:mac x86_64-apple-darwin` builds the pinned
  Microsoft source with CoreML via `scripts/build-onnxruntime-macos.sh` and caches a combined static
  archive under `src-tauri/target/onnxruntime/`. This requires full Xcode and `uv`; no runtime dylib
  is shipped. An existing compatible static build can be supplied with `ORT_LIB_LOCATION`.
- `cargo test --release -- --ignored` runs the real-model and end-to-end tests; they need the model
  files and a drone clip (see `vision/onnx.rs` and `vision/e2e.rs`) and the app must not be running.

## The website (docs/)

`docs/` is **generated** — never edit a file in it by hand, the next build overwrites it.

- Sources: `site/content/<lang>.json` (one file per language, all with the same key shape) and
  `site/styles.css`. The generator is `scripts/build-site.mjs`.
- The standalone mobile privacy policy source is `site/privacy-policy.html`; the generator copies it to `docs/privacy-policy.html`.
- Rebuild with `npm run build:site`, verify with `npm run check:site` (the latter rebuilds first).
- Every language gets its own URL (English at `/`, the rest at `/<code>/`) with its own canonical
  link and a full set of `hreflang` alternates; `check-site.mjs` fails if any of that is wrong, if a
  page is still in English, or if the JSON-LD does not parse.
- `docs/sitemap.xml`, `docs/robots.txt`, `docs/llms.txt` and `docs/llms-full.txt` are generated too.
- Blog: `site/blog/<lang>.json` (labels; a language without one has no blog), `site/blog/posts.json` (order)
  and `site/blog/posts/<id>/<lang>.json` (one post). English is required; every translation must have the
  same shape as `en.json` (same sections, blocks and steps) and its own slug. Posts are in all 15 site
  languages; a new post needs a file per language. Slugs are translated for Latin-script languages and stay
  English for ar, hi, ja, ko, ru, zh and zh-Hant. A post must link to other posts by the slug of its own language.
- The download buttons link to the files of one release. After a desktop release is published, raise
  `DESKTOP_RELEASE` in the generator and rebuild; never before, or the buttons lead nowhere.
- The home page's phone steps and phone questions are read from the `phone-live-stream` post.
- CI (`.github/workflows/site.yml`) rebuilds the site and fails if the committed `docs/` differs.

## Checks before finishing a change

```sh
cargo fmt --manifest-path src-tauri/Cargo.toml --all -- --check
cargo clippy --locked --all-targets --manifest-path src-tauri/Cargo.toml -- -D warnings
cargo test --locked --manifest-path src-tauri/Cargo.toml
npm run typecheck && npm run lint
```

## Runtime invariants

- Stream keys live only in the macOS Keychain; never in config files, logs, or process arguments.
- Every child process (MediaMTX, FFmpeg) must be stopped on app exit. macOS quit emits `RunEvent::Exit`,
  not only `ExitRequested`; keep both handled (`src-tauri/src/lib.rs`).
- If MediaMTX dies at startup the error must say why (`sidecar_exit_message` in `src-tauri/src/mediamtx.rs`).
