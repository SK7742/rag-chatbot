package com.shivam.learning;

import java.util.Arrays;

public enum ApiVersion {
    V1_0(Values.V1_0),
    V1_1(Values.V1_1),
    V1_2(Values.V1_2),
    V1_3(Values.V1_3);

    private final String version;

    ApiVersion(String version) {
        this.version = version;
    }

    public String getVersion() {
        return version;
    }

    public static ApiVersion from(String value) {
        return Arrays.stream(values())
                .filter(v -> v.version.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unsupported API version: " + value));
    }

    public static final class Values {
        public static final String V1_0 = "1.0";
        public static final String V1_1 = "1.1";
        public static final String V1_2 = "1.2";
        public static final String V1_3 = "1.3";

        private Values() {}
    }
}