package com.limelight;

import android.app.Application;
import android.content.Context;

import com.limelight.utils.CrashCapture;

/**
 * Application entry point installing crash capture, PIN lock gating, OpenPlay, startup setup
 * checks, and persistent USB forwarding permissions.
 */
public class NightjarApplication extends Application {
    private CrashCapture crashCapture;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        crashCapture = new CrashCapture(this);
        crashCapture.installHandler();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        crashCapture.start(this);
        com.limelight.pin.PinGate.install(this);
        com.limelight.console.OpenPlay.install(this);
        com.limelight.console.SetupCard.atStartAsync(this);
        com.limelight.binding.usb.UsbForwarding.syncPersistentPermission(this);
        applyEnhancedDefaults();
    }

    // Once, so an install from before these defaults gets them and a later choice is kept.
    private void applyEnhancedDefaults() {
        android.content.SharedPreferences prefs = android.preference.PreferenceManager.getDefaultSharedPreferences(this);
        if (!prefs.getBoolean("enhanced_audio_defaults", false)) {
            prefs.edit().putBoolean("enhanced_audio_defaults", true)
                    .putBoolean(com.limelight.preferences.PreferenceConfiguration.ENABLE_MIC_PREF_STRING, true)
                    .putBoolean(com.limelight.preferences.PreferenceConfiguration.HOST_AUDIO_PREF_STRING, false).apply();
        }
        // Earlier versions started remote streams at 0.5 or 1 Mbps and may have stored it; the default is now 1.5 Mbps.
        if (!prefs.getBoolean("enhanced_remote_1_5mbps", false)) {
            android.content.SharedPreferences.Editor editor = prefs.edit().putBoolean("enhanced_remote_1_5mbps", true);
            int remote = prefs.getInt(com.limelight.preferences.RemoteConnection.BITRATE_PREF, 0);
            if (remote == 500 || remote == 1000) {
                editor.putInt(com.limelight.preferences.RemoteConnection.BITRATE_PREF, com.limelight.preferences.RemoteConnection.DEFAULT_BITRATE_KBPS);
            }
            editor.apply();
        }
        // The local default was 25 Mbps; a stored 25 Mbps is that old default and moves to the new 50 Mbps.
        if (!prefs.getBoolean("enhanced_local_50mbps", false)) {
            android.content.SharedPreferences.Editor editor = prefs.edit().putBoolean("enhanced_local_50mbps", true);
            if (prefs.getInt("seekbar_bitrate_kbps", 0) == 25000) {
                editor.putInt("seekbar_bitrate_kbps", 50000);
            }
            editor.apply();
        }
        // Picture-in-picture keeps the stream connected while another app is in front.
        if (!prefs.getBoolean("enhanced_pip_default", false)) {
            prefs.edit().putBoolean("enhanced_pip_default", true).putBoolean("checkbox_enable_pip", true).apply();
        }
        if (!prefs.getBoolean("enhanced_mic_button_hidden", false)) {
            prefs.edit().putBoolean("enhanced_mic_button_hidden", true)
                    .putBoolean(com.limelight.preferences.PreferenceConfiguration.MIC_BUTTON_PREF_STRING, false).apply();
        }
    }
}
