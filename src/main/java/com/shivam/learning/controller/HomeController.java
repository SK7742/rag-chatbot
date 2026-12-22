package com.shivam.learning.controller;

import com.shivam.learning.ApiVersion;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequestMapping("/api")
public class HomeController {

    @GetMapping(path = "/home", version = ApiVersion.Values.V1_0 + "+")
    public String home(@RequestHeader(value = "API-Version", defaultValue = ApiVersion.Values.V1_0) String rawVersion) {
        ApiVersion version = ApiVersion.from(rawVersion);
        log.info("Handling request for API version: {}", version.getVersion());
        switch (version) {
            case V1_0:
                return "Hello from v1.0!";
            case V1_1:
            case V1_2:
            case V1_3:
                return "Hello from " + version.getVersion() + "!";
            default:
                throw new IllegalArgumentException("Unsupported API version: " + version);
        }
    }

    @GetMapping(path = "/error-demo", version = ApiVersion.Values.V1_0 + "+")
    public String errorDemo() {
        log.error("Triggering sample failure for Elastic CLM verification");
        throw new IllegalStateException("Sample error for log search testing");
    }
}
