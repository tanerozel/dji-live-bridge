import { useEffect, useState } from "react";
import type { TranslationParams } from "../i18n";
import { activateLicense, deactivateLicense, normalizeError, openLicensePortal, openPurchasePage } from "../lib/backend";
import type { ProReason } from "../lib/pro";
import type { LicenseState } from "../types";

type Translate = (key: string, params?: TranslationParams) => string;

/** Licence errors whose own message is clearer than the backend's English detail. */
const EXPLAINED_ERRORS = new Set(["LICENSE_INVALID", "LICENSE_LIMIT", "LICENSE_REQUIRED"]);

export function ProDialog({
  license,
  reason,
  t,
  onClose,
}: {
  license: LicenseState;
  reason: ProReason;
  t: Translate;
  onClose: () => void;
}) {
  const [bought, setBought] = useState(false);
  const [busy, setBusy] = useState<"buy" | "activate" | "deactivate" | "portal">();
  const [error, setError] = useState<string>();
  const [key, setKey] = useState("");
  const pro = license.status === "Pro";

  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.key === "Escape") onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  const run = async (name: NonNullable<typeof busy>, operation: () => Promise<unknown>) => {
    setBusy(name);
    setError(undefined);
    try {
      await operation();
    } catch (caught) {
      const payload = normalizeError(caught);
      setError(
        EXPLAINED_ERRORS.has(payload.code)
          ? `${t(payload.messageKey)} ${t(payload.actionKey)}`
          : payload.detail || t(payload.messageKey),
      );
    } finally {
      setBusy(undefined);
    }
  };

  const buy = () =>
    run("buy", async () => {
      await openPurchasePage();
      setBought(true);
    });

  const activate = () =>
    run("activate", async () => {
      await activateLicense(key);
      setKey("");
    });

  const deactivate = () => run("deactivate", deactivateLicense);
  const portal = () => run("portal", openLicensePortal);

  const portalLink = (label: string) =>
    license.portalAvailable && (
      <button className="link" disabled={busy !== undefined} onClick={() => void portal()}>{label}</button>
    );

  return (
    <div className="modal-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}>
      <section className="modal card pro-dialog" role="dialog" aria-modal="true" aria-labelledby="pro-title">
        <header className="card-head">
          <div>
            <span className="pro-badge">PRO</span>
            <h2 id="pro-title">{pro ? t("pro.activeTitle") : t("pro.title")}</h2>
            {!pro && reason !== "info" && <p className="hint">{t(`pro.reason.${reason}`)}</p>}
          </div>
          <button className="ghost" aria-label={t("common.close")} onClick={onClose}>✕</button>
        </header>

        {pro ? (
          <>
            <p className="body-text">{t("pro.activeBody")}</p>
            <div className="row-start">
              <button className="primary" onClick={onClose}>{t("pro.continue")}</button>
            </div>
          </>
        ) : (
          <>
            <ul className="pro-features">
              <li>{t("pro.feature.live")}</li>
              <li>{t("pro.feature.multi")}</li>
              <li>{t("pro.feature.camera")}</li>
              <li>{t("pro.feature.once")}</li>
            </ul>
            <p className="hint">{t("pro.freeNote")}</p>

            {license.purchaseAvailable ? (
              <>
                <div className="row-start">
                  <button className="primary" disabled={busy !== undefined} onClick={() => void buy()}>
                    {busy === "buy" ? <span className="spinner" /> : null}{t("pro.buy")}
                  </button>
                </div>
                {bought && <p className="callout">{t("pro.afterBuy")}</p>}
              </>
            ) : (
              <p className="callout">{t("pro.unavailable")}</p>
            )}
          </>
        )}

        {!pro && license.lastError && !error && <p className="hint warn-text">{license.lastError}</p>}
        {error && <p className="hint warn-text" role="alert">{error}</p>}

        {license.purchaseAvailable && (
          <div className="pro-code">
            {pro ? (
              license.displayKey && (
                <>
                  <span className="hint">{t("pro.keyLabel")}</span>
                  <code>{license.displayKey}</code>
                  <p className="hint">{t("pro.keyHelp")}</p>
                  <div className="row-start">
                    <button className="soft" disabled={busy !== undefined} onClick={() => void deactivate()}>
                      {busy === "deactivate" ? <span className="spinner" /> : null}{t("pro.deactivate")}
                    </button>
                    {portalLink(t("pro.portal"))}
                  </div>
                </>
              )
            ) : (
              <>
                <label className="hint" htmlFor="pro-key">{t("pro.keyEnter")}</label>
                <div className="row-start">
                  <input
                    id="pro-key"
                    className="pro-code-input"
                    placeholder="SMD-XXXXXXXX-XXXX-XXXX-XXXX-XXXXXXXXXXXX"
                    value={key}
                    autoFocus={bought}
                    spellCheck={false}
                    autoComplete="off"
                    onChange={(event) => setKey(event.target.value)}
                    onKeyDown={(event) => { if (event.key === "Enter" && key.trim()) void activate(); }}
                  />
                  <button className="primary" disabled={!key.trim() || busy !== undefined} onClick={() => void activate()}>
                    {busy === "activate" ? <span className="spinner" /> : null}{t("pro.activate")}
                  </button>
                </div>
                {portalLink(t("pro.lostKey"))}
              </>
            )}
          </div>
        )}
      </section>
    </div>
  );
}
