package com.exe.morphia3d.controller;

final class ViteReadinessLog {

    private static final java.util.regex.Pattern ANSI_CONTROL_SEQUENCE =
            java.util.regex.Pattern.compile("\\u001B\\[[0-?]*[ -/]*[@-~]");

    private ViteReadinessLog() {
    }

    static boolean containsExpectedUrl(String output, int port) {
        String terminalIndependentOutput = ANSI_CONTROL_SEQUENCE.matcher(output).replaceAll("");
        return terminalIndependentOutput.contains("http://127.0.0.1:" + port + "/");
    }
}
