//! Stream My Drone Pro: a one-time purchase that unlocks going live to the
//! platforms and the virtual camera. Everything else (receiving the drone,
//! preview, recording, AI Vision) stays free.
//!
//! The desktop app is sold outside the app stores through Polar (polar.sh),
//! the merchant of record. A Polar checkout link sells the product; its
//! "License Keys" benefit gives the buyer a key, shown on the order page and
//! in Polar's customer portal. The buyer pastes the key into the app, which
//! registers this computer as one activation of it and checks it again on
//! every launch.
//!
//! Polar's customer-portal licence-key endpoints need no token: they are made
//! for desktop apps and only answer for a key the caller already has. The key
//! is not a secret in the way a stream key is (it unlocks the app, not an
//! account), so it lives in `license.json` next to `config.json`.
//!
//! Setting up the benefit in Polar: prefix `SMD`, no expiry, activations
//! limited (the app always activates) and "customers can deactivate" on, so a
//! buyer can free a computer they no longer have from the customer portal.

use std::{
    fs,
    path::{Path, PathBuf},
    time::{Duration, SystemTime, UNIX_EPOCH},
};

use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use time::{OffsetDateTime, format_description::well_known::Rfc3339};
use tokio::sync::Mutex;

use crate::error::{BridgeError, BridgeResult};

/// Whether Stream My Drone Pro is on sale. While it is false every feature is
/// free and the app shows nothing about Pro: the Polar account is not approved
/// yet, so nobody could buy it. Set it to true once Polar can take payments.
pub const SALES_OPEN: bool = false;

/// Polar → Settings → General → Organization ID.
/// Release builds fail without it (`scripts/check-license-config.sh`).
pub const POLAR_ORGANIZATION_ID: &str = "d63dabac-e657-4df3-b759-a8c5b2af24ff";
/// Polar → Benefits → the "License Keys" benefit of Stream My Drone Pro → ID.
/// Keys of any other benefit of the organization unlock nothing.
pub const POLAR_BENEFIT_ID: &str = "b216a8c1-930a-4955-87aa-21a0e0d095f1";
/// Polar → Products → Checkout Links → the link of Stream My Drone Pro.
pub const CHECKOUT_URL: &str =
    "https://buy.polar.sh/polar_cl_KH8aiJb1O6Y1Flxd54bwwIFTdyARXIMyBtnCc2ZbiCz";
/// Polar's customer portal of the organization (`https://polar.sh/<slug>/portal`),
/// where a buyer finds a lost key and frees computers.
pub const CUSTOMER_PORTAL_URL: &str = "https://polar.sh/streammydrone/portal";

const API_BASE: &str = "https://api.polar.sh/v1/customer-portal/license-keys";
const SANDBOX_API_BASE: &str = "https://sandbox-api.polar.sh/v1/customer-portal/license-keys";
const CACHE_FILE: &str = "license.json";
/// A purchase confirmed once keeps working this long without internet, so a
/// virtual camera session in a field with a weak uplink is not interrupted.
const OFFLINE_GRACE: Duration = Duration::from_secs(30 * 24 * 60 * 60);
const REQUEST_TIMEOUT: Duration = Duration::from_secs(10);
const MAX_KEY_LENGTH: usize = 200;

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize)]
pub enum LicenseStatus {
    #[default]
    Checking,
    Free,
    Pro,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LicenseState {
    pub status: LicenseStatus,
    /// False while Pro is not on sale (`SALES_OPEN`): everything is unlocked and
    /// the app shows no Pro chip, card or dialog.
    pub offered: bool,
    /// The activated key as Polar masks it for display, if there is one.
    pub display_key: Option<String>,
    /// False when this build has no Polar settings.
    pub purchase_available: bool,
    /// True when the customer portal link is set.
    pub portal_available: bool,
    /// Why the last check failed (network, Polar), if it did.
    pub last_error: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct LicenseCache {
    key: Option<String>,
    display_key: Option<String>,
    /// This computer's activation of `key`.
    activation_id: Option<String>,
    /// When Polar last confirmed `key` for this activation.
    verified_active_unix: Option<u64>,
}

impl LicenseCache {
    fn activation(&self) -> Option<(String, String)> {
        Some((self.key.clone()?, self.activation_id.clone()?))
    }
}

/// Where the licence calls go. Release builds always use the constants above;
/// debug builds can point at Polar's sandbox to test buying with a test card:
/// `SMD_LICENSE_LOCKED=1 SMD_POLAR_SANDBOX=1 SMD_POLAR_ORGANIZATION_ID=… SMD_POLAR_BENEFIT_ID=… SMD_POLAR_CHECKOUT_URL=…`.
#[derive(Debug, Clone)]
struct Polar {
    api: &'static str,
    organization_id: String,
    benefit_id: String,
    checkout_url: String,
    portal_url: String,
}

impl Polar {
    fn current() -> Self {
        let production = Self {
            api: API_BASE,
            organization_id: POLAR_ORGANIZATION_ID.into(),
            benefit_id: POLAR_BENEFIT_ID.into(),
            checkout_url: CHECKOUT_URL.into(),
            portal_url: CUSTOMER_PORTAL_URL.into(),
        };
        if !cfg!(debug_assertions) || std::env::var_os("SMD_POLAR_SANDBOX").is_none() {
            return production;
        }
        let env = |name: &str| std::env::var(name).unwrap_or_default();
        Self {
            api: SANDBOX_API_BASE,
            organization_id: env("SMD_POLAR_ORGANIZATION_ID"),
            benefit_id: env("SMD_POLAR_BENEFIT_ID"),
            checkout_url: env("SMD_POLAR_CHECKOUT_URL"),
            portal_url: env("SMD_POLAR_PORTAL_URL"),
        }
    }

    fn is_configured(&self) -> bool {
        !self.organization_id.is_empty()
            && !self.benefit_id.is_empty()
            && !self.checkout_url.is_empty()
    }
}

/// What Polar said about a key.
#[derive(Debug, PartialEq, Eq)]
enum Verdict {
    Valid {
        display_key: Option<String>,
    },
    /// Unknown, revoked (refunded), disabled, expired, for another product,
    /// or this computer's activation was removed in the customer portal.
    Invalid,
}

pub struct LicenseManager {
    cache_path: PathBuf,
    polar: Polar,
    client: reqwest::Client,
    inner: Mutex<(LicenseCache, LicenseState)>,
}

impl LicenseManager {
    pub fn new(app_support_dir: &Path) -> Self {
        let cache_path = app_support_dir.join(CACHE_FILE);
        // A file from the RevenueCat era has none of these fields and reads as empty.
        let cache = fs::read(&cache_path)
            .ok()
            .and_then(|bytes| serde_json::from_slice::<LicenseCache>(&bytes).ok())
            .filter(|cache| cache.activation().is_some())
            .unwrap_or_default();
        let polar = Polar::current();
        let status = if unlocked_without_purchase() || within_grace(cache.verified_active_unix) {
            LicenseStatus::Pro
        } else if polar.is_configured() && cache.activation().is_some() {
            LicenseStatus::Checking
        } else {
            LicenseStatus::Free
        };
        let state = LicenseState {
            status,
            offered: pro_offered(),
            display_key: cache.display_key.clone(),
            purchase_available: pro_offered() && polar.is_configured(),
            portal_available: !polar.portal_url.is_empty(),
            last_error: None,
        };
        let client = reqwest::Client::builder()
            .timeout(REQUEST_TIMEOUT)
            .build()
            .unwrap_or_default();
        Self {
            cache_path,
            polar,
            client,
            inner: Mutex::new((cache, state)),
        }
    }

    pub async fn state(&self) -> LicenseState {
        self.inner.lock().await.1.clone()
    }

    /// Asks Polar again. A failed check keeps a purchase confirmed within the
    /// offline grace period; otherwise the app counts as free.
    pub async fn refresh(&self) -> LicenseState {
        if unlocked_without_purchase() || !self.polar.is_configured() {
            return self.state().await;
        }
        let activation = self.inner.lock().await.0.activation();
        let Some((key, activation_id)) = activation else {
            let mut guard = self.inner.lock().await;
            guard.1.status = LicenseStatus::Free;
            return guard.1.clone();
        };
        let result = self.validate(&key, &activation_id).await;
        let mut guard = self.inner.lock().await;
        let (cache, state) = &mut *guard;
        // The key may have been replaced or removed while the request was in flight.
        if cache.activation() != Some((key, activation_id)) {
            return state.clone();
        }
        match result {
            Ok(Verdict::Valid { display_key }) => {
                cache.verified_active_unix = Some(now_unix());
                if display_key.is_some() {
                    cache.display_key = display_key;
                }
                state.status = LicenseStatus::Pro;
                state.display_key = cache.display_key.clone();
                state.last_error = None;
            }
            Ok(Verdict::Invalid) => {
                tracing::warn!("Polar no longer accepts the licence key of this computer");
                *cache = LicenseCache::default();
                state.status = LicenseStatus::Free;
                state.display_key = None;
                state.last_error = Some("The license key is no longer valid".into());
            }
            Err(error) => {
                tracing::warn!(%error, "licence check failed");
                state.status = if within_grace(cache.verified_active_unix) {
                    LicenseStatus::Pro
                } else {
                    LicenseStatus::Free
                };
                state.last_error = Some(error.to_string());
            }
        }
        if let Err(error) = write_cache(&self.cache_path, cache) {
            tracing::warn!(%error, "could not save the licence cache");
        }
        state.clone()
    }

    /// The current state when it is Pro, otherwise a fresh check.
    pub async fn ensure_checked(&self) -> LicenseState {
        let state = self.state().await;
        if state.status == LicenseStatus::Pro {
            state
        } else {
            self.refresh().await
        }
    }

    pub fn checkout_url(&self) -> BridgeResult<String> {
        if !pro_offered() || !self.polar.is_configured() {
            return Err(unavailable());
        }
        Ok(self.polar.checkout_url.clone())
    }

    pub fn portal_url(&self) -> BridgeResult<String> {
        if self.polar.portal_url.is_empty() {
            return Err(unavailable());
        }
        Ok(self.polar.portal_url.clone())
    }

    /// Registers this computer as an activation of `input`. Nothing is saved
    /// unless Polar accepts the key, so a typo cannot remove a working one.
    pub async fn activate(&self, input: &str) -> BridgeResult<LicenseState> {
        let key = normalize_key(input)
            .ok_or_else(|| BridgeError::LicenseInvalid("No license key was entered".into()))?;
        if !pro_offered() || !self.polar.is_configured() {
            return Err(unavailable());
        }
        let previous = self.inner.lock().await.0.activation();
        if previous
            .as_ref()
            .is_some_and(|(current, _)| *current == key)
        {
            let state = self.refresh().await;
            if state.status == LicenseStatus::Pro {
                return Ok(state);
            }
        }
        let response = self
            .post(
                "activate",
                json!({
                    "key": key,
                    "organization_id": self.polar.organization_id,
                    "label": computer_label(),
                }),
            )
            .await?;
        let status = response.status();
        if status == reqwest::StatusCode::NOT_FOUND {
            return Err(BridgeError::LicenseInvalid(
                "Polar does not know this key".into(),
            ));
        }
        if status == reqwest::StatusCode::FORBIDDEN {
            let detail = error_detail(response).await;
            return Err(BridgeError::LicenseLimit(detail));
        }
        if !status.is_success() {
            return Err(BridgeError::License(format!(
                "Polar answered HTTP {status}"
            )));
        }
        let body: Value = response.json().await?;
        let Some(activation_id) = body["id"].as_str().map(str::to_owned) else {
            return Err(BridgeError::License("Polar sent no activation".into()));
        };
        let verdict = verdict(
            &body["license_key"],
            &self.polar.benefit_id,
            OffsetDateTime::now_utc(),
        );
        let Verdict::Valid { display_key } = verdict else {
            // Activated a key of another product: give the slot back.
            self.deactivate_remote(&key, &activation_id).await.ok();
            return Err(BridgeError::LicenseInvalid(
                "The key is not for Stream My Drone Pro".into(),
            ));
        };
        // Replacing a key: free this computer's slot on the old one.
        if let Some((old_key, old_activation)) = previous.filter(|(old, _)| *old != key) {
            self.deactivate_remote(&old_key, &old_activation).await.ok();
        }
        let mut guard = self.inner.lock().await;
        let (cache, state) = &mut *guard;
        *cache = LicenseCache {
            key: Some(key),
            display_key: display_key.or_else(|| cache.display_key.take()),
            activation_id: Some(activation_id),
            verified_active_unix: Some(now_unix()),
        };
        write_cache(&self.cache_path, cache)?;
        *state = LicenseState {
            status: LicenseStatus::Pro,
            offered: true,
            display_key: cache.display_key.clone(),
            purchase_available: true,
            portal_available: !self.polar.portal_url.is_empty(),
            last_error: None,
        };
        Ok(state.clone())
    }

    /// Frees this computer's activation, so the key can be used on another one.
    pub async fn deactivate(&self) -> BridgeResult<LicenseState> {
        let activation = self.inner.lock().await.0.activation();
        if let Some((key, activation_id)) = activation {
            self.deactivate_remote(&key, &activation_id).await?;
        }
        let mut guard = self.inner.lock().await;
        let (cache, state) = &mut *guard;
        *cache = LicenseCache::default();
        write_cache(&self.cache_path, cache)?;
        state.display_key = None;
        state.last_error = None;
        if !unlocked_for_development() {
            state.status = LicenseStatus::Free;
        }
        Ok(state.clone())
    }

    async fn validate(&self, key: &str, activation_id: &str) -> BridgeResult<Verdict> {
        let response = self
            .post(
                "validate",
                json!({
                    "key": key,
                    "organization_id": self.polar.organization_id,
                    "activation_id": activation_id,
                    "benefit_id": self.polar.benefit_id,
                }),
            )
            .await?;
        let status = response.status();
        if status == reqwest::StatusCode::NOT_FOUND {
            return Ok(Verdict::Invalid);
        }
        if !status.is_success() {
            return Err(BridgeError::License(format!(
                "Polar answered HTTP {status}"
            )));
        }
        let body: Value = response.json().await?;
        Ok(verdict(
            &body,
            &self.polar.benefit_id,
            OffsetDateTime::now_utc(),
        ))
    }

    async fn deactivate_remote(&self, key: &str, activation_id: &str) -> BridgeResult<()> {
        let response = self
            .post(
                "deactivate",
                json!({
                    "key": key,
                    "organization_id": self.polar.organization_id,
                    "activation_id": activation_id,
                }),
            )
            .await?;
        let status = response.status();
        // Already gone (removed in the customer portal, or the key was refunded).
        if status.is_success() || status == reqwest::StatusCode::NOT_FOUND {
            Ok(())
        } else {
            Err(BridgeError::License(format!(
                "Polar answered HTTP {status}"
            )))
        }
    }

    async fn post(&self, endpoint: &str, body: Value) -> BridgeResult<reqwest::Response> {
        Ok(self
            .client
            .post(format!("{}/{endpoint}", self.polar.api))
            .header("Accept", "application/json")
            .json(&body)
            .send()
            .await?)
    }
}

/// Development builds keep every feature, so working on the app does not need
/// a purchase. `SMD_LICENSE_LOCKED=1` runs the real licence flow instead, to
/// test buying. Release builds never unlock this way.
fn unlocked_for_development() -> bool {
    cfg!(debug_assertions) && !locked_for_testing()
}

/// `SMD_LICENSE_LOCKED=1` in a debug build: the real licence flow, even
/// before Pro is on sale.
fn locked_for_testing() -> bool {
    cfg!(debug_assertions) && std::env::var_os("SMD_LICENSE_LOCKED").is_some()
}

/// Whether the app sells Pro at all; see `SALES_OPEN`.
fn pro_offered() -> bool {
    SALES_OPEN || locked_for_testing()
}

/// Every feature without a key: Pro is not on sale, or a development build.
fn unlocked_without_purchase() -> bool {
    !pro_offered() || unlocked_for_development()
}

fn unavailable() -> BridgeError {
    BridgeError::License("Purchasing is not available in this build".into())
}

fn within_grace(verified_active_unix: Option<u64>) -> bool {
    verified_active_unix
        .is_some_and(|verified| now_unix().saturating_sub(verified) <= OFFLINE_GRACE.as_secs())
}

fn now_unix() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |duration| duration.as_secs())
}

fn write_cache(path: &Path, cache: &LicenseCache) -> BridgeResult<()> {
    let temporary = path.with_extension("json.tmp");
    fs::write(&temporary, serde_json::to_vec_pretty(cache)?)?;
    fs::rename(temporary, path)?;
    Ok(())
}

/// A pasted key without the spaces and line breaks an email or a PDF adds.
/// Polar compares keys exactly, so the case is kept.
fn normalize_key(input: &str) -> Option<String> {
    let key = input
        .chars()
        .filter(|character| !character.is_whitespace())
        .collect::<String>();
    (!key.is_empty() && key.len() <= MAX_KEY_LENGTH).then_some(key)
}

/// How this computer is listed among the key's activations in Polar's
/// customer portal, so a buyer can tell which one to free.
fn computer_label() -> String {
    let name = if cfg!(target_os = "macos") {
        std::process::Command::new("scutil")
            .args(["--get", "ComputerName"])
            .output()
            .ok()
            .filter(|output| output.status.success())
            .map(|output| String::from_utf8_lossy(&output.stdout).trim().to_owned())
    } else {
        std::env::var("COMPUTERNAME").ok()
    };
    let name = name
        .filter(|name| !name.is_empty())
        .unwrap_or_else(|| "Computer".into());
    let label = format!("{name} ({})", std::env::consts::OS);
    label.chars().take(100).collect()
}

async fn error_detail(response: reqwest::Response) -> String {
    let status = response.status();
    response
        .json::<Value>()
        .await
        .ok()
        .and_then(|body| body["detail"].as_str().map(str::to_owned))
        .unwrap_or_else(|| format!("Polar answered HTTP {status}"))
}

/// Whether a Polar licence key object (the answer of `validate`, or
/// `license_key` in the answer of `activate`) unlocks Pro: granted, not
/// expired, and issued by the Stream My Drone Pro benefit.
fn verdict(key: &Value, benefit_id: &str, now: OffsetDateTime) -> Verdict {
    let granted = key["status"].as_str() == Some("granted");
    let own_benefit = key["benefit_id"].as_str() == Some(benefit_id);
    let unexpired = match &key["expires_at"] {
        Value::Null => true,
        Value::String(date) => OffsetDateTime::parse(date, &Rfc3339).is_ok_and(|date| date > now),
        _ => false,
    };
    if granted && own_benefit && unexpired {
        Verdict::Valid {
            display_key: key["display_key"].as_str().map(str::to_owned),
        }
    } else {
        Verdict::Invalid
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const BENEFIT: &str = "1d1c1b2a-0000-4000-8000-000000000001";

    fn now() -> OffsetDateTime {
        OffsetDateTime::parse("2026-12-04T12:00:00Z", &Rfc3339).unwrap()
    }

    fn key(status: &str, benefit: &str, expires_at: Value) -> Value {
        json!({
            "id": "6c1e5c9a-0000-4000-8000-000000000002",
            "organization_id": "0f0e0d0c-0000-4000-8000-000000000003",
            "benefit_id": benefit,
            "key": "SMD-1C285B2D-6CE6-4BC7-B8BE-ADB6A7E304DA",
            "display_key": "****-E304DA",
            "status": status,
            "limit_activations": 3,
            "usage": 0,
            "limit_usage": null,
            "validations": 4,
            "last_validated_at": "2026-12-04T11:00:00Z",
            "expires_at": expires_at
        })
    }

    /// Until Polar can take payments every feature must stay open, with no
    /// Pro chip, card or purchase in the app.
    #[test]
    fn while_sales_are_closed_everything_is_unlocked() {
        if SALES_OPEN || locked_for_testing() {
            return;
        }
        let dir = std::env::temp_dir().join(format!("smd-license-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        let manager = LicenseManager::new(&dir);
        let state = tokio::runtime::Builder::new_current_thread()
            .build()
            .unwrap()
            .block_on(manager.ensure_checked());
        assert_eq!(state.status, LicenseStatus::Pro);
        assert!(!state.offered);
        assert!(!state.purchase_available);
        assert!(manager.checkout_url().is_err());
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn granted_key_of_the_pro_benefit_is_valid() {
        assert_eq!(
            verdict(&key("granted", BENEFIT, Value::Null), BENEFIT, now()),
            Verdict::Valid {
                display_key: Some("****-E304DA".into())
            }
        );
    }

    #[test]
    fn revoked_disabled_or_foreign_keys_are_invalid() {
        for status in ["revoked", "disabled"] {
            assert_eq!(
                verdict(&key(status, BENEFIT, Value::Null), BENEFIT, now()),
                Verdict::Invalid
            );
        }
        let other = "1d1c1b2a-0000-4000-8000-000000000009";
        assert_eq!(
            verdict(&key("granted", other, Value::Null), BENEFIT, now()),
            Verdict::Invalid
        );
        assert_eq!(verdict(&json!({}), BENEFIT, now()), Verdict::Invalid);
    }

    #[test]
    fn expiry_is_honoured() {
        let past = json!("2026-11-01T00:00:00Z");
        let future = json!("2027-01-01T00:00:00Z");
        assert_eq!(
            verdict(&key("granted", BENEFIT, past), BENEFIT, now()),
            Verdict::Invalid
        );
        assert!(matches!(
            verdict(&key("granted", BENEFIT, future), BENEFIT, now()),
            Verdict::Valid { .. }
        ));
    }

    #[test]
    fn pasted_keys_lose_whitespace_but_keep_case() {
        assert_eq!(
            normalize_key("  SMD-1c28 5B2D\n-6CE6 ").as_deref(),
            Some("SMD-1c285B2D-6CE6")
        );
        assert_eq!(normalize_key(" \n "), None);
        assert_eq!(normalize_key(&"A".repeat(MAX_KEY_LENGTH + 1)), None);
    }

    #[test]
    fn revenuecat_cache_reads_as_no_licence() {
        let old = br#"{ "code": "SMD-AAAA-BBBB-CCCC-DDDD", "verifiedActiveUnix": 1764000000 }"#;
        let cache = serde_json::from_slice::<LicenseCache>(old).unwrap();
        assert!(cache.activation().is_none());
    }

    #[test]
    fn computer_label_is_short_and_names_the_system() {
        let label = computer_label();
        assert!(label.chars().count() <= 100);
        assert!(label.contains(std::env::consts::OS));
    }
}
