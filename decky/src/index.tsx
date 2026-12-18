/** Decky Loader plugin entrypoint for Nightjar on SteamOS / Steam Deck. */

import { definePlugin } from "@decky/api";
import { FaTv } from "react-icons/fa";
import { NightjarPanel, PluginErrorBoundary } from "./panel";

export default definePlugin(() => ({
  name: "Nightjar",
  titleView: <div>Nightjar</div>,
  content: (
    <PluginErrorBoundary>
      <NightjarPanel />
    </PluginErrorBoundary>
  ),
  icon: <FaTv />,
  onDismount() {
    // No persistent background listeners to tear down.
  },
}));
