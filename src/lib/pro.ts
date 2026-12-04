import { createContext, useContext } from "react";

/** Why the Pro dialog opened: the feature the user just tried, or a plain visit. */
export type ProReason = "live" | "camera" | "info";

/** Opens the Stream My Drone Pro dialog from anywhere in the app. */
export const OpenProContext = createContext<(reason: ProReason) => void>(() => undefined);

export function useOpenPro() {
  return useContext(OpenProContext);
}
