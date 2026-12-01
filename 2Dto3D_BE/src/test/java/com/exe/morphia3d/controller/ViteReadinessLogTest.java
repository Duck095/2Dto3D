package com.exe.morphia3d.controller;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ViteReadinessLogTest {

    @Test
    void acceptsAnsiColoredViteUrlFromCiConsoleOutput() {
        String coloredUrl = "\u001B[36mhttp://127.0.0.1:\u001B[1m53127\u001B[22m/\u001B[39m";

        assertThat(ViteReadinessLog.containsExpectedUrl(coloredUrl, 53127)).isTrue();
    }

    @Test
    void acceptsPlainViteUrlAndRejectsDifferentPort() {
        assertThat(ViteReadinessLog.containsExpectedUrl("Local: http://127.0.0.1:53127/", 53127)).isTrue();
        assertThat(ViteReadinessLog.containsExpectedUrl("Local: http://127.0.0.1:53128/", 53127)).isFalse();
    }
}
