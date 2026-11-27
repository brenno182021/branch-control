package br.com.el.branchcontrol;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("branch-control.ide")
public record IdeProperties(@DefaultValue("false") boolean enabled,
        @DefaultValue("") String vscodePath, @DefaultValue("") String intellijPath,
        @DefaultValue("") String eclipsePath, @DefaultValue("") String eclipseWorkspace) {}
