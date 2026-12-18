/*
 * Probes whether the host SteamOS Gamescope WSI Vulkan layer loads cleanly inside
 * the Flatpak sandbox and exposes `vkNegotiateLoaderLayerInterfaceVersion`.
 *
 * Adapted from Nonary/moonlight-qt (`packaging/flatpak/probe-gamescope-wsi.c`,
 * GPL-3.0, commit 505f4a75450c).
 */
#include <dlfcn.h>

int main(void)
{
    void *layer = dlopen("/var/run/host/usr/lib/libVkLayer_FROG_gamescope_wsi_x86_64.so",
                         RTLD_NOW | RTLD_LOCAL);
    if (!layer)
        return 1;

    int usable = dlsym(layer, "vkNegotiateLoaderLayerInterfaceVersion") != 0;
    dlclose(layer);
    return usable ? 0 : 1;
}
