package com.hizeric.battlegrounds.config;

/** One mutable reference so a reload republishes settings to every long-lived consumer. */
public final class SettingsHolder {

    private volatile PluginSettings value;

    public SettingsHolder(PluginSettings value) {
        this.value = value;
    }

    public PluginSettings get() {
        return value;
    }

    public void set(PluginSettings value) {
        this.value = value;
    }
}
