import { invoke } from "@tauri-apps/api/core";
import type {
  BridgeSnapshot,
  DetectionSettings,
  DiagnosticItem,
  ErrorPayload,
  FfmpegCapabilities,
  LicenseState,
  NativeProductionSettings,
  RtmpDestinationKind,
} from "../types";

export function getSnapshot() {
  return invoke<BridgeSnapshot>("get_snapshot");
}

export function selectInterface(name: string) {
  return invoke<void>("select_interface", { name });
}

export function startTestDrone(path: string) {
  return invoke<void>("start_test_drone", { path });
}

export function stopTestDrone() {
  return invoke<void>("stop_test_drone");
}

export function startCaptureCard(device: string, audio: string | null) {
  return invoke<void>("start_capture_card", { device, audio });
}

export function stopCaptureCard() {
  return invoke<void>("stop_capture_card");
}

export function activatePreviewFallback() {
  return invoke<string>("activate_preview_fallback");
}

export function stopPreviewFallback() {
  return invoke<void>("stop_preview_fallback");
}

export function reportPreviewStatus(connected: boolean, detail?: string) {
  return invoke<void>("report_preview_status", { connected, detail });
}

export function saveObsConnection(host: string, port: number, password: string) {
  return invoke<void>("save_obs_connection", { host, port, password });
}

export function openObs() {
  return invoke<void>("open_obs");
}

export function openTikTokLiveStudio() {
  return invoke<void>("open_tiktok_live_studio");
}

export function prepareObs(
  layout: "Landscape" | "Portrait",
  fitMode: "Fit" | "Fill",
) {
  return invoke<void>("prepare_obs", { layout, fitMode });
}

export function prepareNativeProduction(settings: NativeProductionSettings) {
  return invoke<void>("prepare_native_production", { settings });
}

export function setObsVirtualCamera(active: boolean) {
  return invoke<boolean>("set_obs_virtual_camera", { active });
}

export function setObsMonitoring(active: boolean) {
  return invoke<void>("set_obs_monitoring", { active });
}

export function activateVirtualCameraExtension() {
  return invoke<void>("activate_virtual_camera_extension");
}

export function setNativeVirtualCamera(active: boolean) {
  return invoke<void>("set_native_virtual_camera", { active });
}

export function setRecording(active: boolean) {
  return invoke<string | null>("set_recording", { active });
}

export function setNativeRecording(active: boolean) {
  return invoke<string | null>("set_native_recording", { active });
}

export function upsertRtmpDestination(
  id: string | null,
  name: string,
  kind: RtmpDestinationKind,
  server: string,
  key: string | null,
  enabled: boolean,
) {
  return invoke<string>("upsert_rtmp_destination", {
    destination: { id, name, kind, server, key, enabled },
  });
}

export function removeRtmpDestination(id: string) {
  return invoke<void>("remove_rtmp_destination", { id });
}

export function setRtmpDestinationEnabled(id: string, enabled: boolean) {
  return invoke<void>("set_rtmp_destination_enabled", { id, enabled });
}

export function setVisionSettings(settings: DetectionSettings) {
  return invoke<void>("set_vision_settings", { settings });
}

export function resetVisionCounter() {
  return invoke<void>("reset_vision_counter");
}

export function hasHomebrew() {
  return invoke<boolean>("has_homebrew");
}

export function installFfmpeg() {
  return invoke<FfmpegCapabilities>("install_ffmpeg");
}

export function openAboutLink(target: "github" | "linkedin" | "email" | "homebrew") {
  return invoke<void>("open_about_link", { target });
}

export function startLive() {
  return invoke<void>("start_live");
}

export function stopLive() {
  return invoke<void>("stop_live");
}

export function refreshLicense() {
  return invoke<LicenseState>("refresh_license");
}

/** Activates a Polar licence key on this computer. */
export function activateLicense(key: string) {
  return invoke<LicenseState>("activate_license", { key });
}

/** Frees this computer's activation so the key can be used elsewhere. */
export function deactivateLicense() {
  return invoke<LicenseState>("deactivate_license");
}

export function openPurchasePage() {
  return invoke<void>("open_purchase_page");
}

export function openLicensePortal() {
  return invoke<void>("open_license_portal");
}

export function getDiagnostics() {
  return invoke<DiagnosticItem[]>("get_diagnostics");
}

export function getFfmpegCapabilities() {
  return invoke<FfmpegCapabilities>("get_ffmpeg_capabilities");
}

export function normalizeError(error: unknown): ErrorPayload {
  // Backend commands reject with ErrorPayload ({ code, messageKey, detail, actionKey }).
  if (
    typeof error === "object" &&
    error !== null &&
    "code" in error &&
    ("messageKey" in error || "detail" in error)
  ) {
    const candidate = error as Partial<ErrorPayload>;
    return {
      code: candidate.code ?? "UNKNOWN",
      messageKey: candidate.messageKey ?? "errors.message.unknown",
      detail: candidate.detail ?? "Unknown backend error",
      actionKey: candidate.actionKey ?? "errors.action.unknown",
    };
  }
  return {
    code: "UNKNOWN",
    messageKey: "errors.message.unknown",
    detail: error instanceof Error ? error.message : String(error),
    actionKey: "errors.action.unknown",
  };
}
