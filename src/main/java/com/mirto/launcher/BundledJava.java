package com.mirto.launcher;

/** Selectable entry of the bundled-runtime combo box. */
public class BundledJava {
    private String version;

    public BundledJava(String version) {
        this.version = version;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    @Override
    public String toString() {
        return version;
    }
}
