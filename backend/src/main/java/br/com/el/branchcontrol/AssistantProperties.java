package br.com.el.branchcontrol;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("branch-control.assistant")
public record AssistantProperties(
        @DefaultValue("false") String enabled,
        @DefaultValue("http://127.0.0.1:11434") String baseUrl,
        @DefaultValue("qwen3:4b") String model,
        @DefaultValue("120") String timeoutSeconds) {}
